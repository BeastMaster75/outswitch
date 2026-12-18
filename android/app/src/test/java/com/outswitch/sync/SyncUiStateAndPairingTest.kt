package com.outswitch.sync

import com.outswitch.dpm.PairResult
import com.outswitch.dpm.PairedKeyStore
import com.outswitch.dpm.RefusalReason
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors

class SyncUiStateAndPairingTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `paste pairing uses shared PairedKeyStore guard and refuses once paired`() {
        val keyFile = File(tempFolder.root, PairedKeyStore.KEY_FILE_NAME)
        val keyStore = PairedKeyStore(keyFile)
        val stateHolder = SyncServiceStateHolder()
        var reconciledOnPair = 0
        val controller = SyncUiController(
            keyStore = keyStore,
            syncStateHolder = stateHolder,
            onPaired = { reconciledOnPair++ },
        )

        assertFalse(controller.isPaired())

        // Invalid input refused without pairing
        val bad = controller.pairPastedKey("not-valid-b64")
        assertEquals(PairResult.Refused(RefusalReason.INVALID_BASE64), bad)
        assertFalse(controller.isPaired())
        assertEquals(0, reconciledOnPair)

        // Valid paste pairs and triggers callback
        val first = controller.pairPastedKey("  ${SyncTestFixtures.keyAPubB64()}  ")
        assertEquals(PairResult.Accepted, first)
        assertTrue(controller.isPaired())
        assertEquals(1, reconciledOnPair)

        // Second paste via UI is refused by shared guard
        val second = controller.pairPastedKey(SyncTestFixtures.keyBPubB64())
        assertEquals(PairResult.Refused(RefusalReason.ALREADY_PAIRED), second)
        assertEquals(1, reconciledOnPair)

        // ADB receiver store path also sees it as already paired and key_a remains stored
        val adbStore = PairedKeyStore(keyFile)
        assertEquals(PairResult.Refused(RefusalReason.ALREADY_PAIRED), adbStore.pairBase64(SyncTestFixtures.keyBPubB64()))
        assertArrayEquals(Base64.getDecoder().decode(SyncTestFixtures.keyAPubB64()), adbStore.readKey())
    }

    @Test
    fun `UI paste refuses when ADB already paired the key`() {
        val keyFile = File(tempFolder.root, PairedKeyStore.KEY_FILE_NAME)
        val adbStore = PairedKeyStore(keyFile)
        assertEquals(PairResult.Accepted, adbStore.pairBase64(SyncTestFixtures.keyAPubB64()))

        val uiController = SyncUiController(
            keyStore = PairedKeyStore(keyFile),
            syncStateHolder = SyncServiceStateHolder(),
        )
        assertTrue(uiController.isPaired())
        assertEquals(
            PairResult.Refused(RefusalReason.ALREADY_PAIRED),
            uiController.pairPastedKey(SyncTestFixtures.keyBPubB64()),
        )
    }

    @Test
    fun `concurrent ADB and UI pairing share synchronization and accept exactly one key`() {
        val keyFile = File(tempFolder.root, PairedKeyStore.KEY_FILE_NAME)
        val adbStore = PairedKeyStore(keyFile)
        val uiController = SyncUiController(
            keyStore = PairedKeyStore(keyFile),
            syncStateHolder = SyncServiceStateHolder(),
        )
        val keyA = SyncTestFixtures.keyAPubB64()
        val keyB = SyncTestFixtures.keyBPubB64()

        val threads = 8
        val barrier = CyclicBarrier(threads)
        val pool = Executors.newFixedThreadPool(threads)
        val results = (0 until threads).map { idx ->
            pool.submit(Callable {
                barrier.await()
                if (idx % 2 == 0) {
                    adbStore.pairBase64(keyA)
                } else {
                    uiController.pairPastedKey(keyB)
                }
            })
        }.map { it.get() }
        pool.shutdownNow()

        assertEquals(1, results.count { it is PairResult.Accepted })
        assertEquals(threads - 1, results.count { it == PairResult.Refused(RefusalReason.ALREADY_PAIRED) })
        val storedB64 = Base64.getEncoder().encodeToString(adbStore.readKey())
        assertTrue(storedB64 == keyA || storedB64 == keyB)
    }
}
