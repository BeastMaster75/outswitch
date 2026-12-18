package com.outswitch.dpm

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import com.outswitch.reconcile.ReconcileScheduler
import com.outswitch.sync.AppRuntime

class PairReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Guarded in the manifest via android:permission="android.permission.DUMP" rather than
        // requiring getSentFromUid() == SHELL_UID, because `adb shell am broadcast` does not opt
        // into shareIdentityEnabled and reports INVALID_UID on API 34+. Still reject non-shell
        // callers if a sender did share its UID.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val senderUid = sentFromUid
            if (senderUid != Process.INVALID_UID &&
                senderUid != Process.SHELL_UID &&
                senderUid != Process.ROOT_UID
            ) {
                deliverResult(Activity.RESULT_FIRST_USER, "refused: unauthorized sender")
                return
            }
        }

        val pubkeyB64 = intent.getStringExtra(EXTRA_PUBKEY)
        val result = PairedKeyStore.forFilesDir(context.filesDir).pairBase64(pubkeyB64)
        when (result) {
            PairResult.Accepted -> {
                val appContext = context.applicationContext
                try {
                    AppRuntime.policyCoordinator(appContext).reconcileCurrent()
                } catch (_: Exception) {
                    // Key is already persisted; keep receiver alive so the periodic backstop schedules and retries.
                }
                ReconcileScheduler.ensurePeriodicScheduled(appContext)
                deliverResult(Activity.RESULT_OK, "accepted")
            }
            is PairResult.Refused -> deliverResult(Activity.RESULT_FIRST_USER, "refused: ${result.reason.message}")
        }
    }

    private fun deliverResult(code: Int, data: String) {
        if (isOrderedBroadcast) {
            setResultCode(code)
            setResultData(data)
        }
    }

    companion object {
        const val EXTRA_PUBKEY = "pubkey"
    }
}
