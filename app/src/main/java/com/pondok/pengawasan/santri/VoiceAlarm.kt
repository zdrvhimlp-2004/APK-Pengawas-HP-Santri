package com.pondok.pengawasan.santri

import java.util.TimeZone

/**
 * Alarm yang membacakan pesan. days: 1 = Senin ... 7 = Ahad.
 * repeat: berapa kali dibacakan, 0 = berulang sampai dimatikan.
 */
data class VoiceAlarm(
    val text: String,
    val time: String,
    val days: List<Int>,
    val repeat: Int,
    val enabled: Boolean = true,
) {
    /** Waktu berbunyi pertama SETELAH afterMs, atau null kalau tidak pernah. */
    fun next(afterMs: Long, utcOffsetMinutes: Int?): Long? {
        val minute = LockSchedule.toMinutes(time) ?: return null
        if (!enabled) return null
        val offset = (utcOffsetMinutes?.times(60_000L)) ?: TimeZone.getDefault().getOffset(afterMs).toLong()
        val today = Math.floorDiv(afterMs + offset, DAY_MS)
        for (day in today..today + 7) {
            // 1 Januari 1970 (hari ke-0) adalah Kamis = 4.
            val weekday = Math.floorMod(day + 3, 7L).toInt() + 1
            val at = day * DAY_MS + minute * 60_000L - offset
            if (weekday in days && at > afterMs) return at
        }
        return null
    }

    companion object {
        private const val DAY_MS = 24 * 60 * 60_000L

        /** Alarm terdekat dari semuanya. */
        fun nextOf(alarms: List<VoiceAlarm>, afterMs: Long, utcOffsetMinutes: Int?): Long? =
            alarms.mapNotNull { it.next(afterMs, utcOffsetMinutes) }.minOrNull()

        /** Alarm yang berbunyi tepat pada waktu itu. Yang berulang terus ditaruh paling akhir. */
        fun dueAt(alarms: List<VoiceAlarm>, atMs: Long, utcOffsetMinutes: Int?): List<VoiceAlarm> =
            alarms.filter { it.next(atMs - 1, utcOffsetMinutes) == atMs }.sortedBy { it.repeat == 0 }
    }
}
