package com.outswitch.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Resets an inactivity countdown on each authenticated request and fires [onTimeout] once
 * when no activity occurs for [timeoutMs].
 */
class IdleWatchdog(
    private val timeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
    private val scope: CoroutineScope,
    private val onTimeout: () -> Unit,
) {
    private val lock = Any()
    private var running = false
    private var generation = 0L
    private var timerJob: Job? = null

    /** False once the timeout has fired, until [start] arms it again. */
    val isRunning: Boolean get() = synchronized(lock) { running }

    fun start() {
        synchronized(lock) {
            running = true
            rescheduleLocked()
        }
    }

    fun touch() {
        synchronized(lock) {
            if (running) {
                rescheduleLocked()
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            running = false
            generation++
            timerJob?.cancel()
            timerJob = null
        }
    }

    private fun rescheduleLocked() {
        val gen = ++generation
        timerJob?.cancel()
        timerJob = scope.launch {
            delay(timeoutMs)
            val shouldFire = synchronized(lock) {
                if (running && gen == generation) {
                    running = false
                    timerJob = null
                    true
                } else {
                    false
                }
            }
            if (shouldFire) {
                onTimeout()
            }
        }
    }

    companion object {
        const val DEFAULT_IDLE_TIMEOUT_MS = 10 * 60 * 1000L
    }
}
