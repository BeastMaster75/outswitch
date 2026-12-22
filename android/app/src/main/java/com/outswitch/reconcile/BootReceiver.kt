package com.outswitch.reconcile

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.outswitch.sync.AppRuntime
import kotlin.concurrent.thread

/**
 * Re-applies stored Device Owner policy on boot and guarantees the 15-minute WorkManager
 * backstop is scheduled.
 *
 * Uses [Intent.ACTION_BOOT_COMPLETED] rather than `LOCKED_BOOT_COMPLETED` (Direct Boot) because
 * `paired_pubkey.bin`, `active_policy.json`, `tracked_hidden_targets.json`, and WorkManager's
 * database live in credential-encrypted (CE) storage (`context.filesDir`) and are not readable
 * before the user's first unlock.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val appContext = context.applicationContext
        ReconcileScheduler.ensurePeriodicScheduled(appContext)
        // Setting Private DNS connects to the DNS host, which Android forbids on the main thread.
        val pending: PendingResult? = goAsync()
        thread(name = THREAD_NAME) {
            try {
                AppRuntime.recoverStoredPolicy(appContext)
            } finally {
                pending?.finish()
            }
        }
    }

    companion object {
        internal const val THREAD_NAME = "boot-reconcile"
    }
}
