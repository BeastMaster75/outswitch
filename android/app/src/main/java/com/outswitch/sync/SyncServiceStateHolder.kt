package com.outswitch.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class SyncServiceState(
    val isRunning: Boolean = false,
    val port: Int = OutswitchServer.DEFAULT_PORT,
    val lastError: String? = null,
)

class SyncServiceStateHolder {
    private val _state = MutableStateFlow(SyncServiceState())
    val state: StateFlow<SyncServiceState> = _state.asStateFlow()

    fun markRunning(port: Int = OutswitchServer.DEFAULT_PORT) {
        _state.value = SyncServiceState(isRunning = true, port = port, lastError = null)
    }

    fun markStopped(error: String? = null) {
        _state.value = SyncServiceState(isRunning = false, port = OutswitchServer.DEFAULT_PORT, lastError = error)
    }
}
