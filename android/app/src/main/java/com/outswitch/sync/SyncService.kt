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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class SyncService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleMutex = Mutex()

    @Volatile
    private var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null

    @Volatile
    private var watchdog: IdleWatchdog? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopServerAndService()
            return START_NOT_STICKY
        }

        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )

        serviceScope.launch {
            startServerLocked()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        val currentWatchdog = watchdog
        val currentServer = server
        watchdog = null
        server = null
        currentWatchdog?.stop()
        AppRuntime.syncStateHolder.markStopped()
        serviceScope.cancel()
        if (currentServer != null) {
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { currentServer.stop(150, 500) }
            }
        }
        super.onDestroy()
    }

    private suspend fun startServerLocked() {
        lifecycleMutex.withLock {
            if (server != null) {
                watchdog?.touch()
                return
            }
            val newWatchdog = IdleWatchdog(
                timeoutMs = IdleWatchdog.DEFAULT_IDLE_TIMEOUT_MS,
                scope = serviceScope,
                onTimeout = { stopServerAndService() },
            )
            val newServer = AppRuntime.createSyncServer(
                pairedKeyStore = PairedKeyStore.forFilesDir(filesDir),
                coordinator = AppRuntime.policyCoordinator(applicationContext),
                onAuthenticatedRequest = { newWatchdog.touch() },
            )
            try {
                newServer.start(wait = false)
                server = newServer
                watchdog = newWatchdog
                newWatchdog.start()
                AppRuntime.syncStateHolder.markRunning(OutswitchServer.DEFAULT_PORT)
            } catch (t: Throwable) {
                newWatchdog.stop()
                runCatching { newServer.stop(100, 300) }
                AppRuntime.syncStateHolder.markStopped(t.message ?: "failed to start sync server")
                ServiceCompat.stopForeground(this@SyncService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun stopServerAndService() {
        serviceScope.launch {
            lifecycleMutex.withLock {
                watchdog?.stop()
                watchdog = null
                val current = server
                server = null
                if (current != null) {
                    runCatching { current.stop(150, 500) }
                }
            }
            AppRuntime.syncStateHolder.markStopped()
            ServiceCompat.stopForeground(this@SyncService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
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

    companion object {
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
