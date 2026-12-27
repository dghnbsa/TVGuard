package com.tvguard.box.monitor

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.view.Display
import com.tvguard.box.data.GuardPrefs
import com.tvguard.box.service.GuardAccessibilityService
import java.util.Calendar
import java.util.Locale

data class AppUsageItem(
    val packageName: String,
    val appName: String,
    val seconds: Long
)

class UsageMonitor(private val context: Context, private val prefs: GuardPrefs) {

    fun isScreenActive(): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val interactive = pm?.isInteractive ?: true
        if (!interactive) return false

        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val displays = dm?.displays ?: return true
        if (displays.isEmpty()) return true
        return displays.any { it.state == Display.STATE_ON || it.state == Display.STATE_UNKNOWN }
    }

    fun hasUsageStatsPermission(): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun getCurrentForegroundPackage(): String? {
        // Primary: live active window query from AccessibilityService
        val accPkg = GuardAccessibilityService.getActiveForegroundPackage()
        if (!accPkg.isNullOrBlank()) {
            return accPkg
        }
        // Fallback: UsageStatsManager recent events (6-hour lookback so long videos like YouTube are never missed)
        if (!hasUsageStatsPermission()) return null
        return try {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
            val end = System.currentTimeMillis()
            val start = end - 6L * 60L * 60L * 1000L
            val events = usm.queryEvents(start, end)
            val event = UsageEvents.Event()
            var latestPkg: String? = null
            var latestTime = 0L
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val isForeground = event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                        event.eventType == UsageEvents.Event.ACTIVITY_RESUMED)
                if (isForeground && event.timeStamp >= latestTime) {
                    latestTime = event.timeStamp
                    latestPkg = event.packageName
                }
            }
            latestPkg
        } catch (_: Exception) {
            null
        }
    }

    fun getAppLabel(packageName: String?): String {
        if (packageName.isNullOrBlank()) return "Không xác định"
        return try {
            val pm = context.packageManager
            val info = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(info).toString().ifBlank { packageName }
        } catch (_: PackageManager.NameNotFoundException) {
            packageName
        } catch (_: Exception) {
            packageName
        }
    }

    fun getTodayAppUsageList(limit: Int = 10): List<AppUsageItem> {
        val merged = mutableMapOf<String, Long>()

        // 1. Our own live-tracked per-app seconds (most accurate while service is running)
        prefs.getAppUsageSecondsToday().forEach { (pkg, sec) ->
            if (sec > 0) merged[pkg] = sec
        }

        // 2. Supplement with Android UsageStatsManager if granted (covers time before service started)
        if (hasUsageStatsPermission()) {
            try {
                val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                if (usm != null) {
                    val cal = Calendar.getInstance().apply {
                        set(Calendar.HOUR_OF_DAY, 0)
                        set(Calendar.MINUTE, 0)
                        set(Calendar.SECOND, 0)
                        set(Calendar.MILLISECOND, 0)
                    }
                    val startOfDay = cal.timeInMillis
                    val now = System.currentTimeMillis()
                    val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, startOfDay, now)
                    stats?.forEach { stat ->
                        val sec = stat.totalTimeInForeground / 1000L
                        if (sec >= 10) {
                            val existing = merged[stat.packageName] ?: 0L
                            if (sec > existing) {
                                merged[stat.packageName] = sec
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        val ignorePkgs = setOf(
            context.packageName,
            "com.android.systemui"
        )

        return merged
            .filterKeys { it !in ignorePkgs }
            .filterValues { it >= 5 }
            .entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { (pkg, sec) ->
                AppUsageItem(
                    packageName = pkg,
                    appName = getAppLabel(pkg),
                    seconds = sec
                )
            }
    }

    companion object {
        fun formatDuration(totalSeconds: Long): String {
            val safe = totalSeconds.coerceAtLeast(0L)
            val hours = safe / 3600
            val minutes = (safe % 3600) / 60
            val seconds = safe % 60
            return when {
                hours > 0 -> String.format(Locale.US, "%dg %02dp", hours, minutes)
                minutes > 0 -> String.format(Locale.US, "%d phút %02ds", minutes, seconds)
                else -> String.format(Locale.US, "%d giây", seconds)
            }
        }
    }
}
