package com.lexora.app.service

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.lexora.app.data.LexoraPrefs
import java.util.concurrent.TimeUnit

class HealthWatchdogWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : Worker(appContext, workerParams) {

    override fun doWork(): Result {
        val prefs = LexoraPrefs(applicationContext)
        if (prefs.masterSwitch) {
            ImmortalKeepAliveService.start(applicationContext)
            ImmortalKeepAliveService.ensureListenerBound(applicationContext)
            ImmortalKeepAliveService.scheduleHeartbeat(applicationContext, 5 * 60 * 1000L)
        }
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "lexora_nahim_watchdog"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<HealthWatchdogWorker>(15, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
