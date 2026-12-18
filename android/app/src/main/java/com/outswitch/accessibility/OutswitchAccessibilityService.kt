package com.outswitch.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import com.outswitch.dpm.PairedKeyStore
import com.outswitch.sync.AppRuntime
import com.outswitch.sync.PolicyStore
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

class OutswitchAccessibilityService : AccessibilityService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val reconcileExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private var isConnected = false
    private var receiverRegistered = false
    private var lastActionUptimeMs: Long? = null

    private var cachedPolicyMtimeMs: Long = Long.MIN_VALUE
    private var cachedKeyMtimeMs: Long = Long.MIN_VALUE
    private var cachedModules: List<String> = emptyList()

    private val heartbeatRunnable = object : Runnable {
        override fun run() {
            if (!isConnected) return
            writeHeartbeat()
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
        isConnected = true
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

        val modules = currentEnabledModules()
        if (modules.isEmpty()) return

        // Fetch rootInActiveWindow at most once per event to avoid repeated Binder IPC across probes.
        val root by lazy(LazyThreadSafetyMode.NONE) { rootInActiveWindow }
        val shouldBlock = SurfaceBlockRules.shouldBlock(
            packageName = event.packageName?.toString(),
            enabledModules = modules,
        ) { id ->
            root?.findAccessibilityNodeInfosByViewId(id)?.isNotEmpty() == true
        }
        if (!shouldBlock) return

        val nowUptimeMs = SystemClock.uptimeMillis()
        if (SurfaceBlockRules.shouldAct(lastActionUptimeMs, nowUptimeMs)) {
            lastActionUptimeMs = nowUptimeMs
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
    }

    override fun onInterrupt() {
        // No audio/haptic feedback is produced; nothing to interrupt.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        stopHeartbeatAndClear()
        unregisterPackageAddedReceiver()
        triggerReconcile()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        stopHeartbeatAndClear()
        unregisterPackageAddedReceiver()
        reconcileExecutor.shutdown()
        super.onDestroy()
    }

    private fun currentEnabledModules(): List<String> {
        val policyFile = File(filesDir, PolicyStore.POLICY_FILE_NAME)
        val keyFile = File(filesDir, PairedKeyStore.KEY_FILE_NAME)
        val policyMtime = if (policyFile.isFile) policyFile.lastModified() else -1L
        val keyMtime = if (keyFile.isFile) keyFile.lastModified() else -1L
        if (policyMtime != cachedPolicyMtimeMs || keyMtime != cachedKeyMtimeMs) {
            cachedModules = if (policyMtime >= 0L && PairedKeyStore.forFilesDir(filesDir).isPaired()) {
                PolicyStore.forFilesDir(filesDir).load()?.policy?.baseline?.accessibilityModules.orEmpty()
            } else {
                emptyList()
            }
            cachedPolicyMtimeMs = policyMtime
            cachedKeyMtimeMs = keyMtime
        }
        return cachedModules
    }

    private fun writeHeartbeat() {
        val bootCount = Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
        FileHeartbeatStore.forFilesDir(filesDir).write(
            Heartbeat(
                uptimeMs = SystemClock.uptimeMillis(),
                bootCount = bootCount,
            ),
        )
    }

    private fun stopHeartbeatAndClear() {
        isConnected = false
        mainHandler.removeCallbacks(heartbeatRunnable)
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
        val appContext = applicationContext
        try {
            reconcileExecutor.execute {
                AppRuntime.policyCoordinator(appContext).reconcileCurrent()
            }
        } catch (_: RejectedExecutionException) {
            // Service is already shutting down.
        }
    }

    private companion object {
        const val HEARTBEAT_INTERVAL_MS = 60_000L
    }
}
