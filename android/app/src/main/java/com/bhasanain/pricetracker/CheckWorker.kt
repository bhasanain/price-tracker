package com.bhasanain.pricetracker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException

class CheckWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        try {
            when (inputData.getString("mode")) {
                "test" -> Notifier.ringTest(app)
                "manual" -> Checker.run(app, Mode.MANUAL)
                else -> Checker.run(app, Mode.SCHEDULED)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Store.setLastRun(app, "Check failed: ${e.javaClass.simpleName} ${e.message ?: ""}")
        }
        return Result.success()
    }
}
