package com.tvguard.box.data

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class GuardPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()

    companion object {
        private const val PREFS_NAME = "tvguard_prefs"
        private const val KEY_BOT_TOKEN = "bot_token"
        private const val KEY_ADMIN_IDS = "admin_chat_ids"
        private const val KEY_BOX_NAME = "box_name"
        private const val KEY_PARENT_PIN = "parent_pin"
        private const val KEY_DAILY_LIMIT_MIN = "daily_limit_min"
        private const val KEY_MANUAL_LOCK = "manual_lock"
        private const val KEY_LOCK_MESSAGE = "lock_message"
        private const val KEY_OVERRIDE_UNTIL = "override_until_ms"
        private const val KEY_PROTECTION_ENABLED = "protection_enabled"
        private const val KEY_SCHEDULE_JSON = "schedule_json"
        private const val KEY_TG_OFFSET = "tg_update_offset"
        private const val KEY_USAGE_DATE = "usage_date"
        private const val KEY_USED_SECONDS_TODAY = "used_seconds_today"
        private const val KEY_BONUS_MINUTES_TODAY = "bonus_minutes_today"
        private const val KEY_APP_USAGE_JSON = "app_usage_json"
        private const val KEY_WARNED_10M = "warned_10m"
        private const val KEY_WARNED_5M = "warned_5m"
        private const val KEY_PARENT_UNLOCKED_UNTIL = "parent_unlocked_until_ms"
        private const val KEY_SERVICE_ENABLED = "service_enabled"
        private const val KEY_BLOCKED_PACKAGES = "blocked_packages_json"
        private const val KEY_APP_REMAINING_SEC = "app_remaining_sec_json"
        private const val KEY_TIMER_REMAINING_SEC = "timer_remaining_sec"
        private const val KEY_TIMER_WARNED_5M = "timer_warned_5m"
        private const val KEY_BOT_PLATFORM = "bot_platform"
        private const val KEY_ZALO_BOT_TOKEN = "zalo_bot_token"
        private const val KEY_ZALO_ADMIN_IDS = "zalo_admin_ids"
    }

    // "telegram" (default), "zalo", or "both"
    var botPlatform: String
        get() = prefs.getString(KEY_BOT_PLATFORM, "telegram") ?: "telegram"
        set(value) {
            val v = value.lowercase(Locale.US)
            val valid = if (v in setOf("telegram", "zalo", "both")) v else "telegram"
            prefs.edit().putString(KEY_BOT_PLATFORM, valid).apply()
        }

    fun isTelegramEnabled(): Boolean = botPlatform == "telegram" || botPlatform == "both"
    fun isZaloEnabled(): Boolean = botPlatform == "zalo" || botPlatform == "both"

    var zaloBotToken: String
        get() = prefs.getString(KEY_ZALO_BOT_TOKEN, "")?.trim() ?: ""
        set(value) = prefs.edit().putString(KEY_ZALO_BOT_TOKEN, value.trim()).apply()

    var zaloAdminIdsRaw: String
        get() = prefs.getString(KEY_ZALO_ADMIN_IDS, "")?.trim() ?: ""
        set(value) = prefs.edit().putString(KEY_ZALO_ADMIN_IDS, value.trim()).apply()

    fun getZaloAdminIds(): Set<String> {
        return zaloAdminIdsRaw
            .split(",", ";", " ", "\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    fun addZaloAdminId(chatId: String) {
        val clean = chatId.trim()
        if (clean.isEmpty()) return
        val current = getZaloAdminIds().toMutableSet()
        current.add(clean)
        zaloAdminIdsRaw = current.joinToString(",")
    }

    var botToken: String
        get() = prefs.getString(KEY_BOT_TOKEN, "")?.trim() ?: ""
        set(value) = prefs.edit().putString(KEY_BOT_TOKEN, value.trim()).apply()

    var adminChatIdsRaw: String
        get() = prefs.getString(KEY_ADMIN_IDS, "")?.trim() ?: ""
        set(value) = prefs.edit().putString(KEY_ADMIN_IDS, value.trim()).apply()

    fun getAdminChatIds(): Set<Long> {
        return adminChatIdsRaw
            .split(",", ";", " ", "\n")
            .mapNotNull { it.trim().toLongOrNull() }
            .toSet()
    }

    fun addAdminChatId(chatId: Long) {
        val current = getAdminChatIds().toMutableSet()
        current.add(chatId)
        adminChatIdsRaw = current.joinToString(",")
    }

    var boxName: String
        get() = prefs.getString(KEY_BOX_NAME, "Android TV Box") ?: "Android TV Box"
        set(value) = prefs.edit().putString(KEY_BOX_NAME, value.trim().ifEmpty { "Android TV Box" }).apply()

    var parentPin: String
        get() = prefs.getString(KEY_PARENT_PIN, "1234") ?: "1234"
        set(value) = prefs.edit().putString(KEY_PARENT_PIN, value.trim()).apply()

    // 0 = unlimited
    var dailyLimitMinutes: Int
        get() = prefs.getInt(KEY_DAILY_LIMIT_MIN, 120)
        set(value) = prefs.edit().putInt(KEY_DAILY_LIMIT_MIN, value.coerceAtLeast(0)).apply()

    var manualLock: Boolean
        get() = prefs.getBoolean(KEY_MANUAL_LOCK, false)
        set(value) = prefs.edit().putBoolean(KEY_MANUAL_LOCK, value).apply()

    var customLockMessage: String
        get() = prefs.getString(KEY_LOCK_MESSAGE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LOCK_MESSAGE, value.trim()).apply()

    var overrideUntilMs: Long
        get() = prefs.getLong(KEY_OVERRIDE_UNTIL, 0L)
        set(value) = prefs.edit().putLong(KEY_OVERRIDE_UNTIL, value).apply()

    // -1L = no active timer; >0L = remaining active screen-on seconds before auto-lock
    var timerRemainingSec: Long
        get() = prefs.getLong(KEY_TIMER_REMAINING_SEC, -1L)
        set(value) = prefs.edit().putLong(KEY_TIMER_REMAINING_SEC, value).apply()

    var timerWarned5m: Boolean
        get() = prefs.getBoolean(KEY_TIMER_WARNED_5M, false)
        set(value) = prefs.edit().putBoolean(KEY_TIMER_WARNED_5M, value).apply()

    var protectionEnabled: Boolean
        get() = prefs.getBoolean(KEY_PROTECTION_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_PROTECTION_ENABLED, value).apply()

    var serviceEnabled: Boolean
        get() = prefs.getBoolean(KEY_SERVICE_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_SERVICE_ENABLED, value).apply()

    var telegramOffset: Long
        get() = prefs.getLong(KEY_TG_OFFSET, 0L)
        set(value) = prefs.edit().putLong(KEY_TG_OFFSET, value).apply()

    // Temporary window where parent unlocked MainActivity/Settings with PIN
    var parentSessionUnlockedUntilMs: Long
        get() = prefs.getLong(KEY_PARENT_UNLOCKED_UNTIL, 0L)
        set(value) = prefs.edit().putLong(KEY_PARENT_UNLOCKED_UNTIL, value).apply()

    fun isParentSessionActive(): Boolean = System.currentTimeMillis() < parentSessionUnlockedUntilMs

    fun getSchedule(): MutableMap<Int, DaySchedule> {
        return ScheduleManager.fromJson(prefs.getString(KEY_SCHEDULE_JSON, null))
    }

    fun saveSchedule(schedule: Map<Int, DaySchedule>) {
        prefs.edit().putString(KEY_SCHEDULE_JSON, ScheduleManager.toJson(schedule)).apply()
    }

    fun todayKey(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    @Synchronized
    fun ensureTodayRollover() {
        val today = todayKey()
        val stored = prefs.getString(KEY_USAGE_DATE, "")
        if (stored != today) {
            prefs.edit()
                .putString(KEY_USAGE_DATE, today)
                .putLong(KEY_USED_SECONDS_TODAY, 0L)
                .putInt(KEY_BONUS_MINUTES_TODAY, 0)
                .putString(KEY_APP_USAGE_JSON, "{}")
                .putBoolean(KEY_WARNED_10M, false)
                .putBoolean(KEY_WARNED_5M, false)
                .apply()
        }
    }

    @Synchronized
    fun getUsedSecondsToday(): Long {
        ensureTodayRollover()
        return prefs.getLong(KEY_USED_SECONDS_TODAY, 0L)
    }

    @Synchronized
    fun getBonusMinutesToday(): Int {
        ensureTodayRollover()
        return prefs.getInt(KEY_BONUS_MINUTES_TODAY, 0)
    }

    @Synchronized
    fun addBonusMinutesToday(deltaMinutes: Int) {
        ensureTodayRollover()
        val updated = (getBonusMinutesToday() + deltaMinutes).coerceAtLeast(-dailyLimitMinutes)
        prefs.edit()
            .putInt(KEY_BONUS_MINUTES_TODAY, updated)
            .putBoolean(KEY_WARNED_10M, false)
            .putBoolean(KEY_WARNED_5M, false)
            .apply()
    }

    @Synchronized
    fun resetTodayUsage() {
        prefs.edit()
            .putString(KEY_USAGE_DATE, todayKey())
            .putLong(KEY_USED_SECONDS_TODAY, 0L)
            .putInt(KEY_BONUS_MINUTES_TODAY, 0)
            .putString(KEY_APP_USAGE_JSON, "{}")
            .putBoolean(KEY_WARNED_10M, false)
            .putBoolean(KEY_WARNED_5M, false)
            .apply()
    }

    @Synchronized
    fun addUsageTick(deltaSeconds: Long, packageName: String?) {
        ensureTodayRollover()
        val total = prefs.getLong(KEY_USED_SECONDS_TODAY, 0L) + deltaSeconds
        val editor = prefs.edit().putLong(KEY_USED_SECONDS_TODAY, total)
        if (!packageName.isNullOrBlank()) {
            val map = getAppUsageSecondsMapInternal()
            map[packageName] = (map[packageName] ?: 0L) + deltaSeconds
            editor.putString(KEY_APP_USAGE_JSON, gson.toJson(map))
        }
        editor.apply()
    }

    @Synchronized
    fun getAppUsageSecondsToday(): Map<String, Long> {
        ensureTodayRollover()
        return getAppUsageSecondsMapInternal()
    }

    private fun getAppUsageSecondsMapInternal(): MutableMap<String, Long> {
        val raw = prefs.getString(KEY_APP_USAGE_JSON, "{}") ?: "{}"
        return try {
            val type = object : TypeToken<MutableMap<String, Long>>() {}.type
            gson.fromJson(raw, type) ?: mutableMapOf()
        } catch (_: Exception) {
            mutableMapOf()
        }
    }

    fun getEffectiveDailyLimitSeconds(): Long {
        if (dailyLimitMinutes <= 0) return 0L // unlimited
        val totalMin = (dailyLimitMinutes + getBonusMinutesToday()).coerceAtLeast(0)
        return totalMin * 60L
    }

    var warned10m: Boolean
        get() {
            ensureTodayRollover()
            return prefs.getBoolean(KEY_WARNED_10M, false)
        }
        set(value) = prefs.edit().putBoolean(KEY_WARNED_10M, value).apply()

    var warned5m: Boolean
        get() {
            ensureTodayRollover()
            return prefs.getBoolean(KEY_WARNED_5M, false)
        }
        set(value) = prefs.edit().putBoolean(KEY_WARNED_5M, value).apply()

    @Synchronized
    fun getBlockedPackages(): Set<String> {
        return getBlockedPackagesRaw()
    }

    private fun getBlockedPackagesRaw(): MutableSet<String> {
        val raw = prefs.getString(KEY_BLOCKED_PACKAGES, "[]") ?: "[]"
        return try {
            val type = object : TypeToken<MutableSet<String>>() {}.type
            gson.fromJson<MutableSet<String>>(raw, type)?.filter { it.isNotBlank() }?.toMutableSet() ?: mutableSetOf()
        } catch (_: Exception) {
            mutableSetOf()
        }
    }

    @Synchronized
    fun getAppRemainingSecMap(): Map<String, Long> {
        return getAppRemainingSecMapRaw()
    }

    private fun getAppRemainingSecMapRaw(): MutableMap<String, Long> {
        val raw = prefs.getString(KEY_APP_REMAINING_SEC, "{}") ?: "{}"
        return try {
            val type = object : TypeToken<MutableMap<String, Long>>() {}.type
            gson.fromJson<MutableMap<String, Long>>(raw, type) ?: mutableMapOf()
        } catch (_: Exception) {
            mutableMapOf()
        }
    }

    /**
     * Decrements active watch time for [pkg] by [deltaSeconds] ONLY while it is open on screen.
     * Returns:
     *  - null if [pkg] has no active countdown
     *  - 0L if [pkg] just hit 0 and was moved into blockedPackages
     *  - >0L remaining seconds otherwise
     */
    @Synchronized
    fun tickAppRemainingSeconds(pkg: String, deltaSeconds: Long): Long? {
        val map = getAppRemainingSecMapRaw()
        val current = map[pkg] ?: return null
        val updated = (current - deltaSeconds).coerceAtLeast(0L)
        return if (updated <= 0L) {
            map.remove(pkg)
            val blocked = getBlockedPackagesRaw()
            blocked.add(pkg)
            prefs.edit()
                .putString(KEY_BLOCKED_PACKAGES, gson.toJson(blocked))
                .putString(KEY_APP_REMAINING_SEC, gson.toJson(map))
                .apply()
            0L
        } else {
            map[pkg] = updated
            prefs.edit().putString(KEY_APP_REMAINING_SEC, gson.toJson(map)).apply()
            updated
        }
    }

    /**
     * Grants [durationMinutes] of ACTIVE watch time for the given apps.
     * Time only counts down while the TV is ON and the app is open; pauses when TV is OFF or app closed.
     */
    @Synchronized
    fun scheduleAppActiveQuota(packages: Collection<String>, durationMinutes: Int): Long {
        val blocked = getBlockedPackagesRaw()
        val map = getAppRemainingSecMapRaw()
        val seconds = durationMinutes.coerceAtLeast(1) * 60L
        for (rawPkg in packages) {
            val pkg = rawPkg.trim()
            if (pkg.isBlank()) continue
            blocked.remove(pkg)
            map[pkg] = seconds
        }
        prefs.edit()
            .putString(KEY_BLOCKED_PACKAGES, gson.toJson(blocked))
            .putString(KEY_APP_REMAINING_SEC, gson.toJson(map))
            .apply()
        return seconds
    }

    @Synchronized
    fun addBlockedPackages(packages: Collection<String>) {
        val blocked = getBlockedPackagesRaw()
        val map = getAppRemainingSecMapRaw()
        for (rawPkg in packages) {
            val pkg = rawPkg.trim()
            if (pkg.isBlank()) continue
            blocked.add(pkg)
            map.remove(pkg)
        }
        prefs.edit()
            .putString(KEY_BLOCKED_PACKAGES, gson.toJson(blocked))
            .putString(KEY_APP_REMAINING_SEC, gson.toJson(map))
            .apply()
    }

    @Synchronized
    fun removeBlockedPackages(packages: Collection<String>) {
        val blocked = getBlockedPackagesRaw()
        val map = getAppRemainingSecMapRaw()
        val toRemove = packages.map { it.trim() }.toSet()
        blocked.removeAll(toRemove)
        toRemove.forEach { map.remove(it) }
        prefs.edit()
            .putString(KEY_BLOCKED_PACKAGES, gson.toJson(blocked))
            .putString(KEY_APP_REMAINING_SEC, gson.toJson(map))
            .apply()
    }

    @Synchronized
    fun clearBlockedPackages() {
        prefs.edit()
            .putString(KEY_BLOCKED_PACKAGES, "[]")
            .putString(KEY_APP_REMAINING_SEC, "{}")
            .apply()
    }
}
