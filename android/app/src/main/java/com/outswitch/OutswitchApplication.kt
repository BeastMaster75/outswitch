package com.outswitch

import android.app.Application
import androidx.work.Configuration
import com.outswitch.reconcile.ReconcileScheduler

class OutswitchApplication : Application(), Configuration.Provider {
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().build()

    override fun onCreate() {
        super.onCreate()
        ReconcileScheduler.ensurePeriodicScheduled(this)
    }
}
