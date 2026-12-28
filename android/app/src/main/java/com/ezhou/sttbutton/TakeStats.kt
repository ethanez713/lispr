package com.ezhou.sttbutton

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The figures over the takes list. The last three cover today and the six days before it. */
data class TakeStats(val today: Int, val words: Int, val averageMs: Long?, val notInserted: Int) {
    companion object {
        private const val DAYS = 7L

        fun of(takes: List<RecentTake>, now: Instant, zone: ZoneId): TakeStats {
            val today = now.atZone(zone).toLocalDate()
            val since = today.minusDays(DAYS - 1).atStartOfDay(zone).toInstant()
            val week = takes.filter { it.at >= since }
            val lengths = week.mapNotNull { it.audioMs }
            return TakeStats(
                today = week.count { it.at.atZone(zone).toLocalDate() == today },
                words = week.sumOf { it.words },
                averageMs = if (lengths.isEmpty()) null else lengths.sum() / lengths.size,
                notInserted = week.count { it.missedItsField },
            )
        }
    }
}
