package com.pondok.pengawasan.santri

import java.util.Calendar
import java.util.TimeZone

/**
 * Satu jam terkunci (ngaji, sholat, tidur).
 * days: 1 = Senin ... 7 = Ahad, yaitu hari saat jadwal MULAI.
 * Kalau end lebih kecil dari start, jadwal melewati tengah malam.
 */
data class LockSchedule(
    val name: String,
    val start: String,
    val end: String,
    val days: List<Int>,
    /** false = disimpan tetapi tidak dipakai. */
    val enabled: Boolean = true,
) {
    fun isActive(day: Int, minute: Int): Boolean {
        val from = toMinutes(start) ?: return false
        val to = toMinutes(end) ?: return false
        if (from < to) return day in days && minute >= from && minute < to
        val yesterday = if (day == 1) 7 else day - 1
        return (day in days && minute >= from) || (yesterday in days && minute < to)
    }

    companion object {
        private val TIME = Regex("([01]\\d|2[0-3]):[0-5]\\d")

        fun toMinutes(text: String): Int? =
            if (TIME.matches(text)) text.take(2).toInt() * 60 + text.takeLast(2).toInt() else null

        /** Jadwal yang sedang berlaku, atau null. */
        fun activeAt(schedules: List<LockSchedule>, timeMs: Long, utcOffsetMinutes: Int?): LockSchedule? {
            val zone = if (utcOffsetMinutes == null) TimeZone.getDefault()
            else TimeZone.getTimeZone("UTC").apply { rawOffset = utcOffsetMinutes * 60_000 }
            val cal = Calendar.getInstance(zone).apply { timeInMillis = timeMs }
            // Calendar: Ahad = 1. Diubah jadi Senin = 1.
            val day = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7 + 1
            val minute = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
            return schedules.firstOrNull { it.enabled && it.isActive(day, minute) }
        }
    }
}
