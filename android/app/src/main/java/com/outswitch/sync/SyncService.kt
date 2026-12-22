package com.outswitch.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.outswitch.MainActivity
import com.outswitch.R
import com.outswitch.dpm.PairedKeyStore
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

class SyncService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycle = SyncServerLifecycle<RunningServer>(
        mutex = lifecycleMutex,
        dispatcher = Dispatchers.IO,
        stopServer = { running ->
            running.watchdog.stop()
            runCatching { running.server.stop(150, 500) }
        },
        onStopped = { AppRuntime.syncStateHolder.markStopped() },
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopServerAndService(startId)
            return START_NOT_STICKY
        }

        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )

        serviceScope.launch(start = CoroutineStart.UNDISPATCHED) { startServer(startId) }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        lifecycle.close()
        serviceScope.cancel()
        super.onDestroy()
    }

    private suspend fun startServer(startId: Int) {
        lifecycle.start(onAlreadyRunning = { it.renew(startId) }) {
            AppRuntime.recoverStoredPolicy(applicationContext)
            val watchdog = IdleWatchdog(
                timeoutMs = IdleWatchdog.DEFAULT_IDLE_TIMEOUT_MS,
                scope = serviceScope,
                onTimeout = ::stopIfIdle,
            )
            val server = AppRuntime.createSyncServer(
                pairedKeyStore = PairedKeyStore.forFilesDir(filesDir),
                coordinator = AppRuntime.policyCoordinator(applicationContext),
                onAuthenticatedRequest = { watchdog.touch() },
            )
            try {
                server.start(wait = false)
                watchdog.start()
                AppRuntime.syncStateHolder.markRunning(OutswitchServer.DEFAULT_PORT)
                RunningServer(server, watchdog, startId)
            } catch (t: Throwable) {
                watchdog.stop()
                runCatching { server.stop(100, 300) }
                AppRuntime.syncStateHolder.markStopped(t.message ?: "failed to start sync server")
                stopSelfResult(startId)
                null
            }
        }
    }

    /** Stops the server, and the service too unless a newer start arrived after [startId]. */
    private fun stopServerAndService(startId: Int) {
        serviceScope.launch(start = CoroutineStart.UNDISPATCHED) {
            lifecycle.stop()
            stopSelfResult(startId)
        }
    }

    /** A start that got the lock before this one re-armed the watchdog, so its server is kept. */
    private fun stopIfIdle() {
        serviceScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val stopped = lifecycle.stop(onlyIf = { !it.watchdog.isRunning }) ?: return@launch
            stopSelfResult(stopped.startId)
        }
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.sync_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.sync_channel_description)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent(this),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_outswitch)
            .setContentTitle(getString(R.string.sync_notification_title))
            .setContentText(getString(R.string.sync_notification_text, OutswitchServer.DEFAULT_PORT))
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.sync_stop_action), stopPendingIntent)
            .build()
    }

    private class RunningServer(
        val server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>,
        val watchdog: IdleWatchdog,
        startId: Int,
    ) {
        /** The newest start this server answers; only touched under the lifecycle lock. */
        @Volatile
        var startId = startId
            private set

        fun renew(newStartId: Int) {
            startId = newStartId
            watchdog.start()
        }
    }

    companion object {
        private val lifecycleMutex = Mutex()
        private const val CHANNEL_ID = "outswitch_sync"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_START = "com.outswitch.action.START_SYNC"
        const val ACTION_STOP = "com.outswitch.action.STOP_SYNC"

        fun startIntent(context: Context): Intent =
            Intent(context, SyncService::class.java).setAction(ACTION_START)

        fun stopIntent(context: Context): Intent =
            Intent(context, SyncService::class.java).setAction(ACTION_STOP)
    }
}
