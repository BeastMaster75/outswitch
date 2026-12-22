package com.outswitch.sync

import android.content.Context
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.outswitch.accessibility.AccessibilityServicePresence
import com.outswitch.accessibility.AndroidAccessibilityLivenessProbe
import com.outswitch.accessibility.FileHeartbeatStore
import com.outswitch.dpm.PairedKeyStore
import com.outswitch.policy.AndroidInstalledPackagesProvider
import com.outswitch.policy.AndroidQuarantineDetector
import com.outswitch.policy.DevicePolicyGatewayImpl
import com.outswitch.policy.PolicyReconciler
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import java.time.Instant

/**
 * Process-wide runtime dependencies shared by MainActivity, SyncService, and PairReceiver so
 * policy apply/reconcile calls serialize on one coordinator, nonce replay protection persists
 * across SyncService stop/start restarts, and UI reflects live service state.
 */
object AppRuntime {
    val syncStateHolder = SyncServiceStateHolder()
    val nonceCache = NonceCache()

    @Volatile
    private var coordinator: PolicyCoordinator? = null
    private val lock = Any()

    fun policyCoordinator(context: Context): PolicyCoordinator {
        coordinator?.let { return it }
        synchronized(lock) {
            coordinator?.let { return it }
            val appContext = context.applicationContext
            val gateway = DevicePolicyGatewayImpl(appContext)
            val created = PolicyCoordinator(
                policyStore = PolicyStore.forFilesDir(appContext.filesDir),
                pairedKeyStore = PairedKeyStore.forFilesDir(appContext.filesDir),
                gateway = gateway,
                installedPackagesProvider = AndroidInstalledPackagesProvider(appContext.packageManager),
                accessibilityLiveness = AndroidAccessibilityLivenessProbe(
                    appContext,
                    FileHeartbeatStore.forFilesDir(appContext.filesDir),
                ),
                accessibilityServiceShipped = AccessibilityServicePresence(appContext),
                reconciler = PolicyReconciler(
                    gateway = gateway,
                    quarantineDetector = AndroidQuarantineDetector(appContext.packageManager),
                ),
            )
            coordinator = created
            return created
        }
    }

    /** Finishes a stored policy whose apply was cut short, for example by process death. */
    fun recoverStoredPolicy(context: Context) {
        runCatching { policyCoordinator(context).reconcileCurrent() }
            .onFailure { Log.e("AppRuntime", "Could not re-apply the stored policy", it) }
    }

    @VisibleForTesting
    internal fun setCoordinatorForTests(testCoordinator: PolicyCoordinator?) {
        synchronized(lock) { coordinator = testCoordinator }
    }

    fun createSyncServer(
        pairedKeyStore: PairedKeyStore,
        coordinator: PolicyCoordinator,
        port: Int = OutswitchServer.DEFAULT_PORT,
        host: String = "0.0.0.0",
        clockEpochSeconds: () -> Long = { Instant.now().epochSecond },
        onAuthenticatedRequest: () -> Unit = {},
    ): EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration> =
        embeddedServer(CIO, port = port, host = host) {
            configureOutswitchServer(
                pairedKeyStore = pairedKeyStore,
                nonceCache = nonceCache,
                coordinator = coordinator,
                clockEpochSeconds = clockEpochSeconds,
                onAuthenticatedRequest = onAuthenticatedRequest,
            )
        }
}
