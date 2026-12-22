package com.outswitch.reconcile

import android.content.Context
import android.util.Log
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.outswitch.sync.AppRuntime

class ReconcileWorker(
    appContext: Context,
    params: WorkerParameters,
) : Worker(appContext, params) {
    override fun doWork(): Result =
        try {
            if (AppRuntime.policyCoordinator(applicationContext).reconcileCurrent()) {
                Result.success()
            } else {
                Log.w("ReconcileWorker", "Private DNS could not be set")
                retryOrFail()
            }
        } catch (e: IllegalArgumentException) {
            // Retrying cannot help; the periodic work stays scheduled for the next interval.
            Log.e("ReconcileWorker", "Reconcile failed", e)
            Result.failure()
        } catch (e: Exception) {
            Log.w("ReconcileWorker", "Reconcile failed", e)
            retryOrFail()
        }

    // Backoff doubles up to 5 hours, so give up early and wait for the next 15-minute run.
    private fun retryOrFail(): Result = if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.failure()

    private companion object {
        const val MAX_RETRIES = 3
    }
}
