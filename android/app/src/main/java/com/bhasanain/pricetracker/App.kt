package com.bhasanain.pricetracker

import android.app.Application
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifier.createChannels(this)
        schedule(this)
    }

    companion object {
        /** Hourly job; Checker itself decides what to do (once a day after the start hour, retries, deal follow-ups). */
        fun schedule(app: android.content.Context) {
            val req = PeriodicWorkRequestBuilder<CheckWorker>(1, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInputData(workDataOf("mode" to "scheduled"))
                .build()
            WorkManager.getInstance(app).enqueueUniquePeriodicWork("hourly", ExistingPeriodicWorkPolicy.UPDATE, req)
        }

        fun checkNow(app: android.content.Context) {
            val req = OneTimeWorkRequestBuilder<CheckWorker>()
                .setInputData(workDataOf("mode" to "manual"))
                .build()
            WorkManager.getInstance(app).enqueueUniqueWork("manual", ExistingWorkPolicy.KEEP, req)
        }

        fun testAlarm(app: android.content.Context) {
            val req = OneTimeWorkRequestBuilder<CheckWorker>()
                .setInitialDelay(10, TimeUnit.SECONDS)
                .setInputData(workDataOf("mode" to "test"))
                .build()
            WorkManager.getInstance(app).enqueue(req)
        }
    }
}
