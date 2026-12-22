package com.outswitch.reconcile

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.outswitch.MainActivity
import com.outswitch.OutswitchApplication
import com.outswitch.dpm.PairReceiver
import com.outswitch.dpm.PairResult
import com.outswitch.dpm.PairedKeyStore
import com.outswitch.policy.InstalledPackagesProvider
import com.outswitch.policy.PolicyReconciler
import com.outswitch.policy.RestrictionFloor
import com.outswitch.sync.ApplyOutcome
import com.outswitch.sync.AppRuntime
import com.outswitch.sync.FakeQuarantineDetector
import com.outswitch.sync.PolicyCoordinator
import com.outswitch.sync.PolicyStore
import com.outswitch.sync.RecordingDevicePolicyGateway
import com.outswitch.sync.SyncTestFixtures
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class ReconcileTriggersTest {
    private lateinit var context: Context
    private lateinit var gateway: RecordingDevicePolicyGateway
    private lateinit var keyStore: PairedKeyStore
    private lateinit var policyStore: PolicyStore
    private lateinit var installedPackages: MutableSet<String>
    private lateinit var coordinator: PolicyCoordinator
    private val workerExecutor = Executors.newSingleThreadExecutor()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        cleanFilesDir()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        installedPackages = mutableSetOf(
            "com.outswitch",
            "com.android.chrome",
            "com.zhiliaoapp.musically",
            "org.mozilla.firefox",
        )
        gateway = RecordingDevicePolicyGateway(
            deviceOwner = true,
            dpmInstalledPackages = installedPackages,
        )
        keyStore = PairedKeyStore.forFilesDir(context.filesDir)
        policyStore = PolicyStore.forFilesDir(context.filesDir)
        coordinator = PolicyCoordinator(
            policyStore = policyStore,
            pairedKeyStore = keyStore,
            gateway = gateway,
            installedPackagesProvider = InstalledPackagesProvider { installedPackages.toSet() },
            accessibilityLiveness = { true },
            accessibilityServiceShipped = { true },
            reconciler = PolicyReconciler(gateway, FakeQuarantineDetector()),
            nowClock = { Instant.parse("2026-01-01T12:00:00Z") },
        )
        AppRuntime.setCoordinatorForTests(coordinator)
    }

    @After
    fun tearDown() {
        AppRuntime.setCoordinatorForTests(null)
        WorkManager.getInstance(context).cancelAllWork()
        cleanFilesDir()
        workerExecutor.shutdownNow()
    }

    private fun bootAndWait() {
        BootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        Thread.getAllStackTraces().keys
            .filter { it.name == BootReceiver.THREAD_NAME }
            .forEach { it.join(TimeUnit.SECONDS.toMillis(5)) }
    }

    private fun cleanFilesDir() {
        File(context.filesDir, PairedKeyStore.KEY_FILE_NAME).delete()
        File(context.filesDir, PolicyStore.POLICY_FILE_NAME).delete()
        File(context.filesDir, PolicyStore.TRACKED_TARGETS_FILE_NAME).delete()
    }

    @Test
    fun `manifest declares RECEIVE_BOOT_COMPLETED and BootReceiver without Direct Boot`() {
        val pm = context.packageManager
        val pkgInfo = pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        val requested = pkgInfo.requestedPermissions?.toSet() ?: emptySet()
        assertTrue(Manifest.permission.RECEIVE_BOOT_COMPLETED in requested)

        assertEquals(OutswitchApplication::class.java.name, context.applicationInfo.className)

        val bootComponent = ComponentName(context, BootReceiver::class.java)
        val receiverInfo = pm.getReceiverInfo(bootComponent, PackageManager.GET_META_DATA)
        assertTrue(receiverInfo.exported)
        assertFalse(receiverInfo.directBootAware)

        val bootMatches = pm.queryBroadcastReceivers(Intent(Intent.ACTION_BOOT_COMPLETED), 0)
            .map { it.activityInfo.name }
        assertTrue(BootReceiver::class.java.name in bootMatches)

        val lockedBootMatches = pm.queryBroadcastReceivers(Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED), 0)
            .map { it.activityInfo.name }
        assertFalse(BootReceiver::class.java.name in lockedBootMatches)
    }

    @Test
    fun `boot receiver reconciles stored policy and enqueues 15-minute periodic work`() {
        val queuedWorkerTasks = mutableListOf<Runnable>()
        val workerRanCount = AtomicInteger(0)
        val config = Configuration.Builder()
            .setExecutor(Executor { queuedWorkerTasks += it })
            .setTaskExecutor(SynchronousExecutor())
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters,
                ): ListenableWorker = object : Worker(appContext, workerParameters) {
                    override fun doWork(): Result {
                        workerRanCount.incrementAndGet()
                        return ReconcileWorker(appContext, workerParameters).doWork()
                    }
                }
            })
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, config)

        keyStore.pairBase64(SyncTestFixtures.keyAPubB64())
        policyStore.saveCanonical(SyncTestFixtures.exampleConfigJson())

        bootAndWait()

        // Verify BootReceiver directly invoked reconcileCurrent() before any WorkManager worker ran.
        assertEquals(0, workerRanCount.get())
        assertTrue(gateway.isUninstallBlocked("com.outswitch"))
        assertTrue(gateway.isUninstallBlocked("com.android.chrome"))
        assertEquals(
            setOf("com.outswitch", "com.android.chrome"),
            gateway.getUserControlDisabledPackages().toSet(),
        )
        assertTrue(gateway.getAutoTimeEnabled())
        assertTrue(gateway.getAutoTimeZoneEnabled())
        assertEquals(
            RestrictionFloor.RESTRICTION_FLOOR + UserManager.DISALLOW_CONFIG_TETHERING,
            gateway.getUserRestrictions(),
        )
        assertFalse(UserManager.DISALLOW_DEBUGGING_FEATURES in gateway.getUserRestrictions())
        assertFalse(UserManager.DISALLOW_CONFIG_VPN in gateway.getUserRestrictions())
        assertEquals("family.adguard-dns.com", gateway.getGlobalPrivateDnsHost())
        assertTrue(gateway.isApplicationHidden("com.zhiliaoapp.musically"))
        assertTrue(gateway.isApplicationHidden("org.mozilla.firefox"))
        assertNotNull(gateway.getApplicationRestrictions("com.android.chrome"))

        // Drain queued WorkManager executor tasks so the initial run settles back to ENQUEUED.
        while (queuedWorkerTasks.isNotEmpty()) {
            queuedWorkerTasks.removeAt(0).run()
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(1, workerRanCount.get())

        val workInfos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(ReconcileScheduler.UNIQUE_WORK_NAME)
            .get()
        assertEquals(1, workInfos.size)
        val workInfo = workInfos.single()
        assertEquals(WorkInfo.State.ENQUEUED, workInfo.state)
        assertEquals(TimeUnit.MINUTES.toMillis(15), workInfo.periodicityInfo?.repeatIntervalMillis)
    }

    @Test
    fun `boot receiver ignores non-BOOT_COMPLETED intents and survives transient reconcile failure`() {
        BootReceiver().onReceive(context, Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED))
        BootReceiver().onReceive(context, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        BootReceiver().onReceive(context, null)

        assertTrue(gateway.mutatorCalls.isEmpty())
        assertTrue(
            WorkManager.getInstance(context)
                .getWorkInfosForUniqueWork(ReconcileScheduler.UNIQUE_WORK_NAME)
                .get()
                .isEmpty(),
        )

        keyStore.pairBase64(SyncTestFixtures.keyAPubB64())
        gateway.onAnyMutator = { throw IOException("transient binder failure") }

        bootAndWait()

        val workInfos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(ReconcileScheduler.UNIQUE_WORK_NAME)
            .get()
        assertEquals(1, workInfos.size)
    }

    @Test
    fun `periodic work uses 15-minute interval, unconstrained, KEEP policy across app start, boot, and pairing`() {
        val workManager = WorkManager.getInstance(context)

        // App start path
        (context as OutswitchApplication).onCreate()
        val initialInfos = workManager.getWorkInfosForUniqueWork(ReconcileScheduler.UNIQUE_WORK_NAME).get()
        assertEquals(1, initialInfos.size)
        val initialInfo = initialInfos.single()
        val initialId = initialInfo.id
        assertEquals(TimeUnit.MINUTES.toMillis(15), initialInfo.periodicityInfo?.repeatIntervalMillis)
        assertEquals(NetworkType.NOT_REQUIRED, initialInfo.constraints.requiredNetworkType)
        assertFalse(initialInfo.constraints.requiresCharging())
        assertFalse(initialInfo.constraints.requiresBatteryNotLow())
        assertFalse(initialInfo.constraints.requiresDeviceIdle())
        assertFalse(initialInfo.constraints.requiresStorageNotLow())

        // Repeated schedule + BootReceiver preserve same UUID (ExistingPeriodicWorkPolicy.KEEP)
        ReconcileScheduler.ensurePeriodicScheduled(context)
        bootAndWait()
        val afterBootInfos = workManager.getWorkInfosForUniqueWork(ReconcileScheduler.UNIQUE_WORK_NAME).get()
        assertEquals(1, afterBootInfos.size)
        assertEquals(initialId, afterBootInfos.single().id)

        // Fresh WorkManager: PairReceiver refuses -> does NOT schedule
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        PairReceiver().onReceive(
            context,
            Intent().putExtra(PairReceiver.EXTRA_PUBKEY, "invalid-b64"),
        )
        assertTrue(
            WorkManager.getInstance(context)
                .getWorkInfosForUniqueWork(ReconcileScheduler.UNIQUE_WORK_NAME)
                .get()
                .isEmpty(),
        )

        // PairReceiver accepts -> reconciles AND schedules; second refused call keeps UUID
        PairReceiver().onReceive(
            context,
            Intent().putExtra(PairReceiver.EXTRA_PUBKEY, SyncTestFixtures.keyAPubB64()),
        )
        val pairedInfos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(ReconcileScheduler.UNIQUE_WORK_NAME)
            .get()
        assertEquals(1, pairedInfos.size)
        assertEquals(RestrictionFloor.RESTRICTION_FLOOR, gateway.getUserRestrictions())
        val pairedId = pairedInfos.single().id

        PairReceiver().onReceive(
            context,
            Intent().putExtra(PairReceiver.EXTRA_PUBKEY, SyncTestFixtures.keyBPubB64()),
        )
        assertEquals(
            pairedId,
            WorkManager.getInstance(context)
                .getWorkInfosForUniqueWork(ReconcileScheduler.UNIQUE_WORK_NAME)
                .get()
                .single()
                .id,
        )

        // MainActivity onPaired schedules periodic work as well
        cleanFilesDir()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        activity.uiController.pairPastedKey(SyncTestFixtures.keyAPubB64())
        val activityInfos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(ReconcileScheduler.UNIQUE_WORK_NAME)
            .get()
        assertEquals(1, activityInfos.size)
    }

    @Test
    fun `pairing schedules periodic backstop even when immediate reconcile hits a transient failure`() {
        gateway.onAnyMutator = { throw IOException("transient binder failure") }

        PairReceiver().onReceive(
            context,
            Intent().putExtra(PairReceiver.EXTRA_PUBKEY, SyncTestFixtures.keyAPubB64()),
        )
        assertTrue(keyStore.isPaired())
        val receiverInfos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(ReconcileScheduler.UNIQUE_WORK_NAME)
            .get()
        assertEquals(1, receiverInfos.size)
        assertEquals(WorkInfo.State.ENQUEUED, receiverInfos.single().state)

        cleanFilesDir()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertEquals(PairResult.Accepted, activity.uiController.pairPastedKey(SyncTestFixtures.keyAPubB64()))
        assertTrue(keyStore.isPaired())
        val activityInfos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(ReconcileScheduler.UNIQUE_WORK_NAME)
            .get()
        assertEquals(1, activityInfos.size)
        assertEquals(WorkInfo.State.ENQUEUED, activityInfos.single().state)
    }

    @Test
    fun `ReconcileWorker returns success, retry on transient exceptions, and failure on IllegalArgumentException`() {
        keyStore.pairBase64(SyncTestFixtures.keyAPubB64())
        policyStore.saveCanonical(SyncTestFixtures.exampleConfigJson())

        val worker = TestWorkerBuilder.from(context, ReconcileWorker::class.java, workerExecutor).build()
        assertEquals(ListenableWorker.Result.success(), worker.doWork())
        assertEquals("family.adguard-dns.com", gateway.getGlobalPrivateDnsHost())
        assertTrue(gateway.isApplicationHidden("com.zhiliaoapp.musically"))

        // Not Device Owner -> still returns success no-op
        gateway.deviceOwner = false
        assertEquals(
            ListenableWorker.Result.success(),
            TestWorkerBuilder.from(context, ReconcileWorker::class.java, workerExecutor).build().doWork(),
        )
        gateway.deviceOwner = true

        // Transient IOException -> Result.retry()
        gateway.onAnyMutator = { throw IOException("storage offline") }
        gateway.dnsHostState = null
        assertEquals(
            ListenableWorker.Result.retry(),
            TestWorkerBuilder.from(context, ReconcileWorker::class.java, workerExecutor).build().doWork(),
        )

        // Transient IllegalStateException -> Result.retry()
        gateway.onAnyMutator = { throw IllegalStateException("binder busy") }
        assertEquals(
            ListenableWorker.Result.retry(),
            TestWorkerBuilder.from(context, ReconcileWorker::class.java, workerExecutor).build().doWork(),
        )

        // Non-transient IllegalArgumentException -> Result.failure()
        gateway.onAnyMutator = { throw IllegalArgumentException("invalid invariant") }
        assertEquals(
            ListenableWorker.Result.failure(),
            TestWorkerBuilder.from(context, ReconcileWorker::class.java, workerExecutor).build().doWork(),
        )
    }

    @Test
    fun `worker retries when Android reports the Private DNS host unreachable, after applying the rest`() {
        keyStore.pairBase64(SyncTestFixtures.keyAPubB64())
        policyStore.saveCanonical(SyncTestFixtures.exampleConfigJson())
        gateway.dnsResult = DevicePolicyManager.PRIVATE_DNS_SET_ERROR_HOST_NOT_SERVING
        fun attempt(count: Int) = TestWorkerBuilder.from(context, ReconcileWorker::class.java, workerExecutor)
            .setRunAttemptCount(count)
            .build()
            .doWork()

        assertEquals(ListenableWorker.Result.retry(), attempt(0))
        assertNull(gateway.getGlobalPrivateDnsHost())
        assertTrue(gateway.isApplicationHidden("org.mozilla.firefox"))
        assertNotNull(gateway.getApplicationRestrictions("com.android.chrome"))
        assertEquals(ListenableWorker.Result.failure(), attempt(3))

        gateway.dnsResult = DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR
        assertEquals(ListenableWorker.Result.success(), attempt(1))
        assertEquals("family.adguard-dns.com", gateway.getGlobalPrivateDnsHost())
    }

    @Test
    fun `triggers serialize with policy apply and status reads under shared PolicyCoordinator`() {
        keyStore.pairBase64(SyncTestFixtures.keyAPubB64())
        val activeMutators = AtomicInteger(0)
        val maxConcurrentMutators = AtomicInteger(0)
        val enteredMutator = CountDownLatch(1)
        val releaseMutator = CountDownLatch(1)
        gateway.onAnyMutator = {
            val active = activeMutators.incrementAndGet()
            maxConcurrentMutators.accumulateAndGet(active, ::maxOf)
            enteredMutator.countDown()
            try {
                assertTrue(releaseMutator.await(5, TimeUnit.SECONDS))
            } finally {
                activeMutators.decrementAndGet()
            }
        }

        val pool = Executors.newFixedThreadPool(4)
        try {
            val applyFuture = pool.submit(Callable {
                coordinator.applyPolicy(SyncTestFixtures.exampleConfigJson())
            })
            assertTrue(enteredMutator.await(5, TimeUnit.SECONDS))

            // While applyPolicy holds PolicyCoordinator's lock mid-mutator (after saving the
            // policy file), launch concurrent triggers and status reads; none may enter a
            // mutator or return torn state.
            val concurrentStarted = CountDownLatch(3)
            val workerFuture = pool.submit(Callable {
                concurrentStarted.countDown()
                TestWorkerBuilder.from(context, ReconcileWorker::class.java, workerExecutor).build().doWork()
            })
            val bootFuture = pool.submit(Callable {
                concurrentStarted.countDown()
                bootAndWait()
            })
            val statusFuture = pool.submit(Callable {
                concurrentStarted.countDown()
                val status = coordinator.readStatus()
                if (status.policyHash.isEmpty()) {
                    assertEquals("", status.privateDns)
                    assertEquals(0, status.hiddenCount)
                } else {
                    assertEquals("family.adguard-dns.com", status.privateDns)
                    assertEquals(2, status.hiddenCount)
                }
                status
            })

            assertTrue(concurrentStarted.await(5, TimeUnit.SECONDS))
            Thread.sleep(50)
            assertEquals(1, activeMutators.get())
            assertEquals(1, maxConcurrentMutators.get())
            assertFalse(workerFuture.isDone)
            assertFalse(bootFuture.isDone)
            assertFalse(statusFuture.isDone)

            releaseMutator.countDown()

            val applyOutcome = applyFuture.get(5, TimeUnit.SECONDS)
            assertTrue(applyOutcome is ApplyOutcome.Applied)
            assertEquals(ListenableWorker.Result.success(), workerFuture.get(5, TimeUnit.SECONDS))
            bootFuture.get(5, TimeUnit.SECONDS)
            val status = statusFuture.get(5, TimeUnit.SECONDS)
            assertTrue(status.policyHash.isNotEmpty())
            assertEquals("family.adguard-dns.com", status.privateDns)
            assertEquals(2, status.hiddenCount)
            assertEquals(1, maxConcurrentMutators.get())
            assertEquals(0, activeMutators.get())
        } finally {
            releaseMutator.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun `unpaired device gets self-defense only via BootReceiver and ReconcileWorker even with policy file on disk`() {
        policyStore.saveCanonical(SyncTestFixtures.exampleConfigJson())

        bootAndWait()
        assertSelfDefenseOnly()

        gateway.mutatorCalls.clear()
        val result = TestWorkerBuilder.from(context, ReconcileWorker::class.java, workerExecutor).build().doWork()
        assertEquals(ListenableWorker.Result.success(), result)
        assertSelfDefenseOnly()
    }

    private fun assertSelfDefenseOnly() {
        assertTrue(gateway.isUninstallBlocked("com.outswitch"))
        assertTrue(gateway.isUninstallBlocked("com.android.chrome"))
        assertEquals(
            setOf("com.outswitch", "com.android.chrome"),
            gateway.getUserControlDisabledPackages().toSet(),
        )
        assertTrue(gateway.getAutoTimeEnabled())
        assertTrue(gateway.getAutoTimeZoneEnabled())
        assertTrue(gateway.getUserRestrictions().isEmpty())
        assertNull(gateway.getGlobalPrivateDnsHost())
        assertFalse(gateway.isApplicationHidden("com.zhiliaoapp.musically"))
        assertFalse(gateway.isApplicationHidden("org.mozilla.firefox"))
        assertNull(gateway.getApplicationRestrictions("com.android.chrome"))
    }

    @Test
    fun `reinstalled hidden package is hidden again on next periodic ReconcileWorker run`() {
        keyStore.pairBase64(SyncTestFixtures.keyAPubB64())

        // Case A: target not installed at apply time, then installed from Play Store later
        installedPackages.remove("com.zhiliaoapp.musically")
        val outcome = coordinator.applyPolicy(SyncTestFixtures.exampleConfigJson())
        assertTrue(outcome is ApplyOutcome.Applied)
        assertFalse(gateway.isApplicationHidden("com.zhiliaoapp.musically"))
        assertTrue(gateway.isApplicationHidden("org.mozilla.firefox"))
        assertEquals(1, coordinator.readStatus().hiddenCount)

        installedPackages.add("com.zhiliaoapp.musically")
        val workerAfterInstall = TestWorkerBuilder.from(context, ReconcileWorker::class.java, workerExecutor).build()
        assertEquals(ListenableWorker.Result.success(), workerAfterInstall.doWork())
        assertTrue(gateway.isApplicationHidden("com.zhiliaoapp.musically"))
        assertEquals(2, coordinator.readStatus().hiddenCount)

        // Case B: previously hidden target is reinstalled and Android clears hidden flag
        gateway.hiddenPackageSet.remove("com.zhiliaoapp.musically")
        assertFalse(gateway.isApplicationHidden("com.zhiliaoapp.musically"))
        assertEquals(1, coordinator.readStatus().hiddenCount)

        val workerAfterReinstall = TestWorkerBuilder.from(context, ReconcileWorker::class.java, workerExecutor).build()
        assertEquals(ListenableWorker.Result.success(), workerAfterReinstall.doWork())
        assertTrue(gateway.isApplicationHidden("com.zhiliaoapp.musically"))
        assertEquals(2, coordinator.readStatus().hiddenCount)
    }

    @Test
    fun `boot reconcile stays off the main thread, where setting Private DNS is not allowed`() {
        keyStore.pairBase64(SyncTestFixtures.keyAPubB64())
        policyStore.saveCanonical(SyncTestFixtures.exampleConfigJson())
        // Hold the periodic worker back, because the test WorkManager would run it on the main thread.
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(Executor { }).setTaskExecutor(SynchronousExecutor()).build(),
        )
        val onMainThread = AtomicInteger(0)
        gateway.onAnyMutator = { if (Looper.myLooper() == Looper.getMainLooper()) onMainThread.incrementAndGet() }

        bootAndWait()

        assertTrue(gateway.mutatorCalls.isNotEmpty())
        assertEquals(0, onMainThread.get())
    }

    @Test
    fun `a run that keeps failing returns to the 15-minute schedule instead of backing off for hours`() {
        keyStore.pairBase64(SyncTestFixtures.keyAPubB64())
        gateway.onAnyMutator = { throw IOException("storage offline") }
        fun attempt(count: Int) = TestWorkerBuilder.from(context, ReconcileWorker::class.java, workerExecutor)
            .setRunAttemptCount(count)
            .build()
            .doWork()

        assertEquals(ListenableWorker.Result.retry(), attempt(2))
        assertEquals(ListenableWorker.Result.failure(), attempt(3))
    }
}
