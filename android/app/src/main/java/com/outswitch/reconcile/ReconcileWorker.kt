package com.outswitch.reconcile

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.outswitch.sync.AppRuntime

class ReconcileWorker(
    appContext: Context,
    params: WorkerParameters,
) : Worker(appContext, params) {
    override fun doWork(): Result =
        try {
            AppRuntime.policyCoordinator(applicationContext).reconcileCurrent()
            Result.success()
        } catch (_: IllegalArgumentException) {
            // Non-transient invariant error; stop retrying this run while periodic work stays scheduled for the next interval.
            Result.failure()
        } catch (_: Exception) {
            Result.retry()
        }
}
