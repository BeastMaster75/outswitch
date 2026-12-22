package com.outswitch.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import com.outswitch.dpm.PairedKeyStore
import com.outswitch.sync.AppRuntime
import com.outswitch.sync.PolicyStore
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

class OutswitchAccessibilityService : AccessibilityService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val reconcileExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private val reconcileQueued = AtomicBoolean(false)

    private var receiverRegistered = false
    private var heartbeatFailed = false
    private var lastActionUptimeMs: Long? = null
    private var lastEventPackage: String? = null

    /** Modification times of the policy and key files that [cachedModules] was read from. */
    private var cachedFileTimes: Pair<Long, Long>? = null
    private var cachedModules: List<String> = emptyList()

    /** Robolectric cannot look up nodes by view ID, so tests replace this. */
    @VisibleForTesting
    internal var hasViewId: (AccessibilityNodeInfo?, String) -> Boolean = { root, id ->
        // The apps may keep Reels/Shorts containers loaded off screen behind the normal feed.
        root?.findAccessibilityNodeInfosByViewId(id)?.any { it.isVisibleToUser } == true
    }

    private val recheckRunnable = Runnable { blockOpenSurface() }

    private val heartbeatRunnable = object : Runnable {
        override fun run() {
            val recovering = heartbeatFailed
            writeHeartbeat()
            // The apps may have been suspended while the heartbeat was missing.
            if (recovering && !heartbeatFailed) triggerReconcile()
            // A new policy can enable a module while its surface is open and idle, with no event to follow.
            blockOpenSurface()
            mainHandler.postDelayed(this, HEARTBEAT_INTERVAL_MS)
        }
    }

    private val packageAddedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (intent?.action == Intent.ACTION_PACKAGE_ADDED) {
                triggerReconcile()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        mainHandler.removeCallbacks(heartbeatRunnable)
        writeHeartbeat()
        mainHandler.postDelayed(heartbeatRunnable, HEARTBEAT_INTERVAL_MS)
        registerPackageAddedReceiver()
        triggerReconcile()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val eventType = event.eventType
        if (eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) {
            return
        }

        lastEventPackage = event.packageName?.toString()
        blockOpenSurface()
    }

    private fun blockOpenSurface() {
        val modules = currentEnabledModules()
        if (modules.isEmpty()) return

        val nowUptimeMs = SystemClock.uptimeMillis()
        val lastAction = lastActionUptimeMs
        if (lastAction != null && !SurfaceBlockRules.shouldAct(lastAction, nowUptimeMs)) {
            // A surface reopened this soon may send no further event, so look again afterwards.
            mainHandler.removeCallbacks(recheckRunnable)
            mainHandler.postAtTime(recheckRunnable, lastAction + SurfaceBlockRules.MIN_BLOCK_INTERVAL_MS)
            return
        }

        // Fetch rootInActiveWindow at most once per check to avoid repeated Binder IPC across probes.
        val root by lazy(LazyThreadSafetyMode.NONE) { rootInActiveWindow }
        val shouldBlock = SurfaceBlockRules.shouldBlock(
            packageName = lastEventPackage,
            enabledModules = modules,
        ) { id -> hasViewId(root, id) }
        if (shouldBlock) {
            lastActionUptimeMs = nowUptimeMs
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
    }

    override fun onInterrupt() {
        // No audio/haptic feedback is produced; nothing to interrupt.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        stopCallbacksAndClearHeartbeat()
        unregisterPackageAddedReceiver()
        triggerReconcile()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        stopCallbacksAndClearHeartbeat()
        unregisterPackageAddedReceiver()
        reconcileExecutor.shutdown()
        super.onDestroy()
    }

    private fun currentEnabledModules(): List<String> {
        val policyFile = File(filesDir, PolicyStore.POLICY_FILE_NAME)
        val keyFile = File(filesDir, PairedKeyStore.KEY_FILE_NAME)
        val fileTimes = policyFile.lastModified() to keyFile.lastModified()
        if (fileTimes == cachedFileTimes) return cachedModules

        cachedModules = if (policyFile.isFile && PairedKeyStore.forFilesDir(filesDir).isPaired()) {
            // An unreadable policy changes nothing, as in reconcile(): keep blocking what was
            // blocked, and leave the file times alone so the next event reads it again.
            val stored = PolicyStore.forFilesDir(filesDir).load() ?: return cachedModules
            stored.policy.baseline.accessibilityModules
        } else {
            emptyList()
        }
        cachedFileTimes = fileTimes
        return cachedModules
    }

    private fun writeHeartbeat() {
        // A missed heartbeat (e.g. full storage) only ages liveness; a crash would stop the blocking too.
        runCatching {
            FileHeartbeatStore.forFilesDir(filesDir).write(
                Heartbeat(
                    uptimeMs = SystemClock.uptimeMillis(),
                    bootCount = currentBootCount(this),
                ),
            )
        }.onFailure { Log.w("OutswitchAccessibility", "Could not write the heartbeat", it) }
            .also { heartbeatFailed = it.isFailure }
    }

    private fun stopCallbacksAndClearHeartbeat() {
        mainHandler.removeCallbacks(heartbeatRunnable)
        mainHandler.removeCallbacks(recheckRunnable)
        FileHeartbeatStore.forFilesDir(filesDir).clear()
    }

    private fun registerPackageAddedReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply {
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(
            this,
            packageAddedReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        receiverRegistered = true
    }

    private fun unregisterPackageAddedReceiver() {
        if (!receiverRegistered) return
        receiverRegistered = false
        runCatching { unregisterReceiver(packageAddedReceiver) }
    }

    private fun triggerReconcile() {
        // A batch of app updates needs one run, not one per package.
        if (!reconcileQueued.compareAndSet(false, true)) return
        val appContext = applicationContext
        try {
            reconcileExecutor.execute {
                reconcileQueued.set(false)
                AppRuntime.recoverStoredPolicy(appContext)
            }
        } catch (_: RejectedExecutionException) {
            // Service is already shutting down.
        }
    }

    private companion object {
        const val HEARTBEAT_INTERVAL_MS = 60_000L
    }
}
