package com.outswitch.sync

import com.outswitch.dpm.PairResult
import com.outswitch.dpm.PairedKeyStore
import kotlinx.coroutines.flow.StateFlow

class SyncUiController(
    private val keyStore: PairedKeyStore,
    private val syncStateHolder: SyncServiceStateHolder,
    private val onPaired: () -> Unit = {},
) {
    val syncState: StateFlow<SyncServiceState>
        get() = syncStateHolder.state

    fun isPaired(): Boolean = keyStore.isPaired()

    fun pairPastedKey(pubkeyB64: String): PairResult {
        val result = keyStore.pairBase64(pubkeyB64)
        if (result is PairResult.Accepted) {
            onPaired()
        }
        return result
    }
}
