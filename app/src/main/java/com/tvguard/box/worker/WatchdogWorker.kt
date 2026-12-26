package com.tvguard.box.worker

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.tvguard.box.data.GuardPrefs
import com.tvguard.box.service.GuardForegroundService

class WatchdogWorker(
    context: Context,
    params: WorkerParameters
) : Worker(context, params) {

    override fun doWork(): Result {
        val prefs = GuardPrefs(applicationContext)
        if (prefs.serviceEnabled && !GuardForegroundService.isRunning) {
            GuardForegroundService.start(applicationContext, fromBoot = false)
        }
        return Result.success()
    }
}
