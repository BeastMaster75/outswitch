package com.outswitch

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.outswitch.dpm.PairResult
import com.outswitch.dpm.PairedKeyStore
import com.outswitch.reconcile.ReconcileScheduler
import com.outswitch.sync.AppRuntime
import com.outswitch.sync.SyncService
import com.outswitch.sync.SyncServiceState
import com.outswitch.sync.SyncUiController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var isKeyPaired by mutableStateOf(false)
    @VisibleForTesting
    internal lateinit var uiController: SyncUiController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        uiController = SyncUiController(
            keyStore = PairedKeyStore.forFilesDir(filesDir),
            syncStateHolder = AppRuntime.syncStateHolder,
            onPaired = {
                // The key is already saved, so a failed reconcile must not report the pairing as failed.
                AppRuntime.recoverStoredPolicy(applicationContext)
                ReconcileScheduler.ensurePeriodicScheduled(applicationContext)
            },
        )
        refreshPairingState()
        lifecycleScope.launch(Dispatchers.IO) { AppRuntime.recoverStoredPolicy(applicationContext) }
        setContent {
            val syncState by uiController.syncState.collectAsState()
            MaterialTheme {
                SyncScreen(
                    isKeyPaired = isKeyPaired,
                    syncState = syncState,
                    onToggleSync = { enabled ->
                        if (enabled) {
                            ContextCompat.startForegroundService(this, SyncService.startIntent(this))
                        } else {
                            startService(SyncService.stopIntent(this))
                        }
                    },
                    onPairPastedKey = { raw ->
                        val result = uiController.pairPastedKey(raw)
                        refreshPairingState()
                        result
                    },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPairingState()
    }

    private fun refreshPairingState() {
        isKeyPaired = uiController.isPaired()
    }
}

@Composable
private fun SyncScreen(
    isKeyPaired: Boolean,
    syncState: SyncServiceState,
    onToggleSync: (Boolean) -> Unit,
    onPairPastedKey: (String) -> PairResult,
) {
    var pasteInput by remember { mutableStateOf("") }
    var pairingFeedback by remember { mutableStateOf<String?>(null) }
    val pairedSuccessText = stringResource(R.string.pairing_status_paired)

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.Start,
        ) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineMedium,
            )

            Spacer(modifier = Modifier.height(24.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.sync_toggle_label),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = if (syncState.isRunning) {
                            stringResource(R.string.sync_status_running, syncState.port)
                        } else {
                            stringResource(R.string.sync_status_stopped)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = syncState.isRunning,
                    onCheckedChange = onToggleSync,
                )
            }

            if (syncState.lastError != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = syncState.lastError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Spacer(modifier = Modifier.height(24.dp))

            Text(
                text = stringResource(
                    if (isKeyPaired) R.string.pairing_status_paired else R.string.pairing_status_unpaired,
                ),
                style = MaterialTheme.typography.titleMedium,
            )

            Spacer(modifier = Modifier.height(12.dp))

            OutlinedTextField(
                value = pasteInput,
                onValueChange = { pasteInput = it },
                enabled = !isKeyPaired,
                singleLine = true,
                label = { Text(stringResource(R.string.paste_key_label)) },
                supportingText = {
                    if (isKeyPaired) {
                        Text(stringResource(R.string.paste_key_locked_hint))
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(modifier = Modifier.height(12.dp))

            Button(
                onClick = {
                    val result = onPairPastedKey(pasteInput)
                    when (result) {
                        PairResult.Accepted -> {
                            pasteInput = ""
                            pairingFeedback = pairedSuccessText
                        }
                        is PairResult.Refused -> {
                            pairingFeedback = "refused: ${result.reason.message}"
                        }
                    }
                },
                enabled = !isKeyPaired,
            ) {
                Text(stringResource(R.string.pair_button_label))
            }

            if (pairingFeedback != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = pairingFeedback.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
