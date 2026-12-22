package com.outswitch.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SyncServerLifecycleTest {
    private val events = CopyOnWriteArrayList<String>()
    private val mutex = Mutex()

    private fun lifecycle() = SyncServerLifecycle<String>(
        mutex = mutex,
        dispatcher = Dispatchers.IO,
        stopServer = { events += "stop:$it" },
        onStopped = {},
    )

    @Test
    fun `server still starting when the service is destroyed gets stopped`() = runBlocking {
        val lifecycle = lifecycle()
        val creating = CountDownLatch(1)
        val finishCreate = CountDownLatch(1)
        val start = launch(Dispatchers.IO) {
            lifecycle.start {
                creating.countDown()
                finishCreate.await(5, TimeUnit.SECONDS)
                events += "start:a"
                "a"
            }
        }
        assertTrue(creating.await(5, TimeUnit.SECONDS))

        val close = lifecycle.close()
        start.cancel()
        finishCreate.countDown()
        start.join()
        close.join()

        assertEquals(listOf("start:a", "stop:a"), events.toList())
    }

    @Test
    fun `start after destruction begins is refused`() = runBlocking {
        val lifecycle = lifecycle()
        lifecycle.close().join()

        lifecycle.start { "late".also { events += "start:$it" } }

        assertEquals(emptyList<String>(), events.toList())
    }

    @Test
    fun `new service instance starts only after the old instance released the port`() = runBlocking {
        val old = lifecycle()
        val new = lifecycle()
        old.start { "old".also { events += "start:$it" } }

        val close = old.close()
        async(Dispatchers.IO) { new.start { "new".also { events += "start:$it" } } }.await()
        close.join()

        assertEquals(listOf("start:old", "stop:old", "start:new"), events.toList())
    }

    @Test
    fun `stop then start issued back to back run in that order`() = runBlocking {
        repeat(200) {
            events.clear()
            val lifecycle = lifecycle()
            lifecycle.start { "a" }
            val scope = CoroutineScope(Dispatchers.IO)

            val stop = scope.launch(start = CoroutineStart.UNDISPATCHED) { lifecycle.stop() }
            val start = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                lifecycle.start { "b".also { events += "start:$it" } }
            }
            stop.join()
            start.join()

            assertEquals(listOf("stop:a", "start:b"), events.toList())
        }
    }

    @Test
    fun `second start reuses the running server`() = runBlocking {
        val lifecycle = lifecycle()
        lifecycle.start { "a" }
        lifecycle.start(onAlreadyRunning = { events += "reuse:$it" }) { "b" }
        lifecycle.stop()

        assertEquals(listOf("reuse:a", "stop:a"), events.toList())
    }
}
