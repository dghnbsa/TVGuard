package com.tvguard.box

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.tvguard.box.worker.WatchdogWorker
import java.util.concurrent.TimeUnit

class TVGuardApp : Application() {

    companion object {
        const val CHANNEL_ID = "tvguard_monitor_channel"
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        scheduleWatchdog()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "TVGuard Giám sát & Bảo vệ",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Dịch vụ chạy nền giám sát thời gian xem TV và nhận lệnh từ Telegram"
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    fun scheduleWatchdog() {
        val request = PeriodicWorkRequestBuilder<WatchdogWorker>(15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "tvguard_watchdog",
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }
}
