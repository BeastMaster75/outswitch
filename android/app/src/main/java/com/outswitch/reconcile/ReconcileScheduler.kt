package com.outswitch.reconcile

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

object ReconcileScheduler {
    const val UNIQUE_WORK_NAME = "outswitch_periodic_reconcile"
    const val INTERVAL_MINUTES = 15L

    /** No constraints: enforcement must run without network, charging or idle. */
    fun buildPeriodicRequest(): PeriodicWorkRequest =
        PeriodicWorkRequestBuilder<ReconcileWorker>(INTERVAL_MINUTES, TimeUnit.MINUTES)
            .build()

    fun ensurePeriodicScheduled(context: Context) {
        ensurePeriodicScheduled(WorkManager.getInstance(context.applicationContext))
    }

    fun ensurePeriodicScheduled(workManager: WorkManager) {
        workManager.enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            buildPeriodicRequest(),
        )
    }
}
