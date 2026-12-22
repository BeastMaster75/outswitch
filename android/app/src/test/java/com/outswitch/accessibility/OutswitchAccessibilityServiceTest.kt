package com.outswitch.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import androidx.test.core.app.ApplicationProvider
import com.outswitch.dpm.PairedKeyStore
import com.outswitch.policy.InstalledPackagesProvider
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class OutswitchAccessibilityServiceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val gateway = RecordingDevicePolicyGateway()
    private val reconcileRuns = Semaphore(0)
    private val keyStore = PairedKeyStore.forFilesDir(context.filesDir)
    private val policyStore = PolicyStore.forFilesDir(context.filesDir)
    private val policyFile = File(context.filesDir, PolicyStore.POLICY_FILE_NAME)
    private val heartbeats = FileHeartbeatStore.forFilesDir(context.filesDir)

    @Before
    fun setUp() {
        AppRuntime.setCoordinatorForTests(
            PolicyCoordinator(
                policyStore = policyStore,
                pairedKeyStore = keyStore,
                gateway = gateway,
                installedPackagesProvider = InstalledPackagesProvider { setOf("com.outswitch") },
                accessibilityLiveness = {
                    reconcileRuns.release()
                    true
                },
                accessibilityServiceShipped = { true },
                quarantineDetector = FakeQuarantineDetector(),
            ),
        )
        keyStore.pairBase64(SyncTestFixtures.keyAPubB64())
        policyStore.saveCanonical(SyncTestFixtures.exampleConfigJson())
    }

    @After
    fun tearDown() {
        AppRuntime.setCoordinatorForTests(null)
        context.filesDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    private fun service() = Robolectric.buildService(OutswitchAccessibilityService::class.java).create().get()

    /** The framework calls this protected callback once the service is bound. */
    private fun connect(service: OutswitchAccessibilityService) {
        OutswitchAccessibilityService::class.java.getDeclaredMethod("onServiceConnected")
            .apply { isAccessible = true }
            .invoke(service)
    }

    private fun openShorts(service: OutswitchAccessibilityService): List<Int> {
        service.hasViewId = { _, id -> id == "com.google.android.youtube:id/reel_recycler" }
        val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        event.packageName = AccessibilityModules.YOUTUBE_PACKAGE
        service.onAccessibilityEvent(event)
        return shadowOf(service).globalActionsPerformed
    }

    @Test
    fun `connecting writes a heartbeat and unbinding clears it`() {
        val service = service()
        connect(service)
        assertNotNull(heartbeats.read())

        service.onUnbind(null)
        assertNull(heartbeats.read())
    }

    @Test
    fun `opening Shorts goes back when the module is enabled`() {
        assertEquals(listOf(AccessibilityService.GLOBAL_ACTION_BACK), openShorts(service()))
    }

    @Test
    fun `Shorts is left alone while unpaired`() {
        File(context.filesDir, PairedKeyStore.KEY_FILE_NAME).delete()
        assertTrue(openShorts(service()).isEmpty())
    }

    @Test
    fun `blocking continues when the stored policy becomes unreadable`() {
        val service = service()
        service.onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED))

        policyFile.writeText("{")
        policyFile.setLastModified(policyFile.lastModified() + 5_000)

        assertEquals(listOf(AccessibilityService.GLOBAL_ACTION_BACK), openShorts(service))
    }

    @Test
    fun `an unreadable policy is read again once it recovers, even with the same file time`() {
        val good = policyFile.readText()
        val time = policyFile.lastModified()
        policyFile.writeText("{")
        policyFile.setLastModified(time)
        val service = service()
        assertTrue(openShorts(service).isEmpty())

        policyFile.writeText(good)
        policyFile.setLastModified(time)

        assertEquals(listOf(AccessibilityService.GLOBAL_ACTION_BACK), openShorts(service))
    }

    @Test
    fun `Shorts reopened within the debounce is blocked when the debounce ends`() {
        val service = service()
        openShorts(service)
        assertEquals(1, openShorts(service).size)

        shadowOf(Looper.getMainLooper()).idleFor(SurfaceBlockRules.MIN_BLOCK_INTERVAL_MS, TimeUnit.MILLISECONDS)

        assertEquals(2, shadowOf(service).globalActionsPerformed.size)
    }

    @Test
    fun `a failing reconcile does not crash the process`() {
        val reconcileRan = CountDownLatch(1)
        val crashed = CountDownLatch(1)
        gateway.onAnyMutator = {
            reconcileRan.countDown()
            throw IllegalStateException("binder busy")
        }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> crashed.countDown() }
        try {
            connect(service())
            assertTrue(reconcileRan.await(5, TimeUnit.SECONDS))
            assertFalse(crashed.await(500, TimeUnit.MILLISECONDS))
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous)
        }
    }

    @Test
    fun `a heartbeat that cannot be written does not crash the service`() {
        // A directory in the way of the temporary file makes the write fail.
        File(context.filesDir, "accessibility_heartbeat.tmp").mkdirs()
        connect(service())
        assertNull(heartbeats.read())
    }

    @Test
    fun `the first heartbeat after a failed one reconciles, to lift the suspension`() {
        val inTheWay = File(context.filesDir, "accessibility_heartbeat.tmp").apply { mkdirs() }
        connect(service())
        assertTrue(reconcileRuns.tryAcquire(5, TimeUnit.SECONDS))

        inTheWay.delete()
        shadowOf(Looper.getMainLooper()).idleFor(60, TimeUnit.SECONDS)

        assertNotNull(heartbeats.read())
        assertTrue(reconcileRuns.tryAcquire(5, TimeUnit.SECONDS))
    }

    @Test
    fun `Shorts already open when a policy enables the module is blocked without a new event`() {
        val policy = policyFile.readText()
        policyFile.delete()
        val service = service()
        connect(service)
        assertTrue(openShorts(service).isEmpty())

        policyStore.saveCanonical(policy)
        shadowOf(Looper.getMainLooper()).idleFor(60, TimeUnit.SECONDS)

        assertEquals(listOf(AccessibilityService.GLOBAL_ACTION_BACK), shadowOf(service).globalActionsPerformed)
    }
}
