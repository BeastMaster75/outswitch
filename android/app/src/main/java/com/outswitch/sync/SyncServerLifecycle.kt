package com.outswitch.sync

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Orders every start and stop of one service instance's server under [mutex]. The mutex is fair and
 * shared by all service instances, so a new instance binds the port only after the old one released it.
 */
class SyncServerLifecycle<S : Any>(
    private val mutex: Mutex,
    private val stopServer: (S) -> Unit,
    private val onStopped: () -> Unit,
) {
    private var server: S? = null

    @Volatile
    private var closed = false

    /** Runs [create], or [onAlreadyRunning] when a server is up. Does nothing once [close] was called. */
    suspend fun start(onAlreadyRunning: (S) -> Unit = {}, create: () -> S?) {
        mutex.withLock {
            if (closed) return
            val current = server
            if (current != null) onAlreadyRunning(current) else server = create()
        }
    }

    suspend fun stop() {
        mutex.withLock { stopLocked() }
    }

    /** Stops the server for good. Takes its place in the lock queue before returning, without blocking. */
    fun close(dispatcher: CoroutineDispatcher): Job {
        closed = true
        return CoroutineScope(dispatcher).launch(start = CoroutineStart.UNDISPATCHED) {
            mutex.withLock {
                withContext(dispatcher) { stopLocked() }
            }
        }
    }

    private fun stopLocked() {
        val current = server ?: return
        server = null
        stopServer(current)
        onStopped()
    }
}
