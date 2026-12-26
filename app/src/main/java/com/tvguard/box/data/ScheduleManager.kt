package com.tvguard.box.data

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.util.Calendar
import java.util.Locale

data class TimeWindow(
    val startMin: Int, // 0..1439
    val endMin: Int    // 1..1440 (if endMin < startMin, treated as invalid unless 1440)
) {
    fun contains(minuteOfDay: Int): Boolean = minuteOfDay in startMin until endMin

    fun format(): String = "${formatMin(startMin)}-${formatMin(endMin)}"

    companion object {
        fun formatMin(min: Int): String {
            val clamped = min.coerceIn(0, 1440)
            val h = clamped / 60
            val m = clamped % 60
            return String.format(Locale.US, "%02d:%02d", h, m)
        }
    }
}

data class DaySchedule(
    val mode: String = MODE_ALL, // "ALL", "OFF", "WINDOWS"
    val windows: List<TimeWindow> = emptyList()
) {
    companion object {
        const val MODE_ALL = "ALL"
        const val MODE_OFF = "OFF"
        const val MODE_WINDOWS = "WINDOWS"
    }
}

object ScheduleManager {
    private val gson = Gson()

    // Keys are Calendar.MONDAY (2) .. Calendar.SUNDAY (1)
    private val dayOrder = listOf(
        Calendar.MONDAY,
        Calendar.TUESDAY,
        Calendar.WEDNESDAY,
        Calendar.THURSDAY,
        Calendar.FRIDAY,
        Calendar.SATURDAY,
        Calendar.SUNDAY
    )

    private val dayLabelsVi = mapOf(
        Calendar.MONDAY to "Thứ 2 (mon)",
        Calendar.TUESDAY to "Thứ 3 (tue)",
        Calendar.WEDNESDAY to "Thứ 4 (wed)",
        Calendar.THURSDAY to "Thứ 5 (thu)",
        Calendar.FRIDAY to "Thứ 6 (fri)",
        Calendar.SATURDAY to "Thứ 7 (sat)",
        Calendar.SUNDAY to "Chủ nhật (sun)"
    )

    fun defaultSchedule(): MutableMap<Int, DaySchedule> {
        return dayOrder.associateWith { DaySchedule(DaySchedule.MODE_ALL, emptyList()) }.toMutableMap()
    }

    fun fromJson(json: String?): MutableMap<Int, DaySchedule> {
        if (json.isNullOrBlank()) return defaultSchedule()
        return try {
            val type = object : TypeToken<Map<Int, DaySchedule>>() {}.type
            val parsed: Map<Int, DaySchedule>? = gson.fromJson(json, type)
            val result = defaultSchedule()
            parsed?.forEach { (k, v) -> result[k] = v }
            result
        } catch (_: Exception) {
            defaultSchedule()
        }
    }

    fun toJson(schedule: Map<Int, DaySchedule>): String = gson.toJson(schedule)

    fun parseTargetDays(token: String): List<Int>? {
        return when (token.lowercase(Locale.US)) {
            "mon", "t2", "2" -> listOf(Calendar.MONDAY)
            "tue", "t3", "3" -> listOf(Calendar.TUESDAY)
            "wed", "t4", "4" -> listOf(Calendar.WEDNESDAY)
            "thu", "t5", "5" -> listOf(Calendar.THURSDAY)
            "fri", "t6", "6" -> listOf(Calendar.FRIDAY)
            "sat", "t7", "7" -> listOf(Calendar.SATURDAY)
            "sun", "cn", "8" -> listOf(Calendar.SUNDAY)
            "weekday", "weekdays", "t2-t6" -> listOf(
                Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY,
                Calendar.THURSDAY, Calendar.FRIDAY
            )
            "weekend", "t7-cn" -> listOf(Calendar.SATURDAY, Calendar.SUNDAY)
            "daily", "all", "every" -> dayOrder
            else -> null
        }
    }

    fun parseRule(ruleStr: String): DaySchedule? {
        val normalized = ruleStr.trim().lowercase(Locale.US)
        if (normalized == "all" || normalized == "on" || normalized == "24/7") {
            return DaySchedule(DaySchedule.MODE_ALL, emptyList())
        }
        if (normalized == "off" || normalized == "none" || normalized == "block") {
            return DaySchedule(DaySchedule.MODE_OFF, emptyList())
        }
        val parts = normalized.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        val windows = mutableListOf<TimeWindow>()
        for (part in parts) {
            val bounds = part.split("-")
            if (bounds.size != 2) return null
            val start = parseTimeToMinutes(bounds[0].trim()) ?: return null
            val end = parseTimeToMinutes(bounds[1].trim(), allow24 = true) ?: return null
            if (end <= start) return null
            windows.add(TimeWindow(start, end))
        }
        return DaySchedule(DaySchedule.MODE_WINDOWS, windows.sortedBy { it.startMin })
    }

    private fun parseTimeToMinutes(str: String, allow24: Boolean = false): Int? {
        val parts = str.split(":")
        if (parts.size != 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        if (allow24 && h == 24 && m == 0) return 1440
        if (h !in 0..23 || m !in 0..59) return null
        return h * 60 + m
    }

    data class EvalResult(
        val allowed: Boolean,
        val minutesLeftInWindow: Int?, // null if unrestricted
        val activeWindowText: String?,
        val nextAllowedText: String
    )

    fun evaluateNow(schedule: Map<Int, DaySchedule>, now: Calendar = Calendar.getInstance()): EvalResult {
        val dow = now.get(Calendar.DAY_OF_WEEK)
        val minuteOfDay = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val today = schedule[dow] ?: DaySchedule(DaySchedule.MODE_ALL)

        return when (today.mode) {
            DaySchedule.MODE_ALL -> EvalResult(
                allowed = true,
                minutesLeftInWindow = null,
                activeWindowText = "Cả ngày (không giới hạn khung giờ)",
                nextAllowedText = "Đang trong giờ cho phép"
            )
            DaySchedule.MODE_OFF -> EvalResult(
                allowed = false,
                minutesLeftInWindow = 0,
                activeWindowText = "Khoá cả ngày",
                nextAllowedText = findNextAllowed(schedule, now)
            )
            else -> {
                val active = today.windows.firstOrNull { it.contains(minuteOfDay) }
                if (active != null) {
                    EvalResult(
                        allowed = true,
                        minutesLeftInWindow = (active.endMin - minuteOfDay).coerceAtLeast(1),
                        activeWindowText = active.format(),
                        nextAllowedText = "Đang trong khung ${active.format()}"
                    )
                } else {
                    EvalResult(
                        allowed = false,
                        minutesLeftInWindow = 0,
                        activeWindowText = today.windows.joinToString(", ") { it.format() }.ifEmpty { "Khoá cả ngày" },
                        nextAllowedText = findNextAllowed(schedule, now)
                    )
                }
            }
        }
    }

    private fun findNextAllowed(schedule: Map<Int, DaySchedule>, now: Calendar): String {
        val currentDow = now.get(Calendar.DAY_OF_WEEK)
        val minuteOfDay = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)

        val today = schedule[currentDow]
        if (today != null && today.mode == DaySchedule.MODE_WINDOWS) {
            val upcoming = today.windows.firstOrNull { it.startMin > minuteOfDay }
            if (upcoming != null) {
                return "Hôm nay lúc ${TimeWindow.formatMin(upcoming.startMin)}"
            }
        }

        val probe = now.clone() as Calendar
        for (offset in 1..7) {
            probe.add(Calendar.DAY_OF_YEAR, 1)
            val dow = probe.get(Calendar.DAY_OF_WEEK)
            val ds = schedule[dow] ?: DaySchedule(DaySchedule.MODE_ALL)
            val dayName = if (offset == 1) "Ngày mai" else (dayLabelsVi[dow]?.substringBefore(" (") ?: "")
            when (ds.mode) {
                DaySchedule.MODE_ALL -> return "$dayName lúc 00:00"
                DaySchedule.MODE_WINDOWS -> {
                    val first = ds.windows.firstOrNull()
                    if (first != null) {
                        return "$dayName lúc ${TimeWindow.formatMin(first.startMin)}"
                    }
                }
            }
        }
        return "Chưa có khung giờ mở"
    }

    fun formatScheduleSummary(schedule: Map<Int, DaySchedule>): String {
        val sb = StringBuilder()
        for (dow in dayOrder) {
            val label = dayLabelsVi[dow] ?: continue
            val ds = schedule[dow] ?: DaySchedule(DaySchedule.MODE_ALL)
            val desc = when (ds.mode) {
                DaySchedule.MODE_ALL -> "Cả ngày"
                DaySchedule.MODE_OFF -> "Khoá cả ngày"
                else -> ds.windows.joinToString(", ") { it.format() }.ifEmpty { "Khoá cả ngày" }
            }
            sb.append("• ").append(label).append(": ").append(desc).append("\n")
        }
        return sb.toString().trimEnd()
    }
}
