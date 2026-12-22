package com.outswitch.sync

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
class NonceCacheAndIdleTest {
    @Test
    fun `nonce cache blocks replay within 120s and evicts expired entries on insert`() {
        val nowMs = AtomicLong(10_000L)
        val cache = NonceCache(ttlMs = 120_000L, clockMs = { nowMs.get() })

        assertTrue(cache.checkAndInsert("n1"))
        assertFalse(cache.checkAndInsert("n1"))
        assertEquals(1, cache.size())

        // At exactly 120_000 ms later, not yet expired (> 120s)
        nowMs.set(130_000L)
        assertFalse(cache.checkAndInsert("n1"))

        // At 120_001 ms later, n1 is expired and evicted on insert
        nowMs.set(130_001L)
        assertTrue(cache.checkAndInsert("n2"))
        assertEquals(1, cache.size())
        assertTrue(cache.checkAndInsert("n1"))
    }

    @Test
    fun `default nonce lifetime outlasts a request stamped 60s ahead`() {
        // Stamped 60 s ahead at the start of a second, it passes the whole-second skew check for just under 121 s.
        val nowMs = AtomicLong(0L)
        val cache = NonceCache(clockMs = { nowMs.get() })
        assertTrue(cache.checkAndInsert("future"))

        nowMs.set(120_999L)
        assertFalse(cache.checkAndInsert("future"))
    }

    @Test
    fun `nonce cache checkAndInsert is atomic across concurrent threads`() {
        val cache = NonceCache(ttlMs = 120_000L, clockMs = { 50_000L })
        val threads = 32
        val barrier = CyclicBarrier(threads)
        val pool = Executors.newFixedThreadPool(threads)
        val results = (0 until threads).map {
            pool.submit(Callable {
                barrier.await()
                cache.checkAndInsert("same-nonce")
            })
        }.map { it.get() }
        pool.shutdownNow()

        assertEquals(1, results.count { it })
        assertEquals(threads - 1, results.count { !it })
    }

    @Test
    fun `idle watchdog fires after 10 minutes with no requests`() = runTest {
        val timeouts = AtomicInteger(0)
        val watchdog = IdleWatchdog(
            timeoutMs = IdleWatchdog.DEFAULT_IDLE_TIMEOUT_MS,
            scope = this,
            onTimeout = { timeouts.incrementAndGet() },
        )

        watchdog.start()
        advanceTimeBy(IdleWatchdog.DEFAULT_IDLE_TIMEOUT_MS - 1)
        runCurrent()
        assertEquals(0, timeouts.get())

        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, timeouts.get())
    }

    @Test
    fun `idle watchdog resets on activity and cancels cleanly on manual stop`() = runTest {
        val timeouts = AtomicInteger(0)
        val watchdog = IdleWatchdog(
            timeoutMs = IdleWatchdog.DEFAULT_IDLE_TIMEOUT_MS,
            scope = this,
            onTimeout = { timeouts.incrementAndGet() },
        )

        watchdog.start()
        advanceTimeBy(400_000L)
        runCurrent()
        watchdog.touch()

        // 599_999 ms after touch -> still alive
        advanceTimeBy(IdleWatchdog.DEFAULT_IDLE_TIMEOUT_MS - 1)
        runCurrent()
        assertEquals(0, timeouts.get())

        // 1 ms more -> fires once
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, timeouts.get())

        // Manual stop prevents future firing
        watchdog.start()
        advanceTimeBy(100_000L)
        runCurrent()
        watchdog.stop()
        advanceTimeBy(IdleWatchdog.DEFAULT_IDLE_TIMEOUT_MS * 2)
        runCurrent()
        assertEquals(1, timeouts.get())
    }

    @Test
    fun `sync service state holder reflects lifecycle and idle auto-stop for UI`() = runTest {
        val stateHolder = SyncServiceStateHolder()
        assertFalse(stateHolder.state.value.isRunning)

        val watchdog = IdleWatchdog(
            timeoutMs = IdleWatchdog.DEFAULT_IDLE_TIMEOUT_MS,
            scope = this,
            onTimeout = { stateHolder.markStopped() },
        )

        stateHolder.markRunning(OutswitchServer.DEFAULT_PORT)
        watchdog.start()
        assertTrue(stateHolder.state.value.isRunning)
        assertEquals(OutswitchServer.DEFAULT_PORT, stateHolder.state.value.port)

        advanceTimeBy(IdleWatchdog.DEFAULT_IDLE_TIMEOUT_MS)
        runCurrent()
        assertFalse("UI state must turn OFF when service auto-stops after idle", stateHolder.state.value.isRunning)
    }
}
