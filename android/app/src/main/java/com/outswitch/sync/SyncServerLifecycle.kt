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
    private val dispatcher: CoroutineDispatcher,
    private val stopServer: (S) -> Unit,
    private val onStopped: () -> Unit,
) {
    private var server: S? = null

    @Volatile
    private var closed = false

    /** Runs [create], or [onAlreadyRunning] when a server is up. Does nothing once [close] was called. */
    suspend fun start(onAlreadyRunning: (S) -> Unit = {}, create: () -> S?) = inOrder {
        if (!closed) {
            val current = server
            if (current != null) onAlreadyRunning(current) else server = create()
        }
    }

    /** Stops the running server if [onlyIf] still holds once the lock is ours. Returns the stopped server. */
    suspend fun stop(onlyIf: (S) -> Boolean = { true }): S? = inOrder {
        server?.takeIf(onlyIf)?.also {
            server = null
            stopServer(it)
            onStopped()
        }
    }

    /** Stops the server for good, without blocking. Survives cancellation of the service's own scope. */
    fun close(): Job {
        closed = true
        return CoroutineScope(dispatcher).launch(start = CoroutineStart.UNDISPATCHED) { stop() }
    }

    /**
     * Queues for the lock on the caller's thread and moves to [dispatcher] only once it is held, so
     * callers that launch with [CoroutineStart.UNDISPATCHED] run in exactly the order they called.
     */
    private suspend fun <T> inOrder(block: () -> T): T = mutex.withLock { withContext(dispatcher) { block() } }
}
