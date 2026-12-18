package com.outswitch.reconcile

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

object ReconcileScheduler {
    const val UNIQUE_WORK_NAME = "outswitch_periodic_reconcile"
    const val INTERVAL_MINUTES = 15L

    fun buildPeriodicRequest(): PeriodicWorkRequest =
        PeriodicWorkRequestBuilder<ReconcileWorker>(INTERVAL_MINUTES, TimeUnit.MINUTES)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                    .setRequiresCharging(false)
                    .setRequiresBatteryNotLow(false)
                    .setRequiresDeviceIdle(false)
                    .setRequiresStorageNotLow(false)
                    .build(),
            )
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
