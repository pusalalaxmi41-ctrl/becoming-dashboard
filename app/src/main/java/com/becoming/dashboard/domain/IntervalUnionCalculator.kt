package com.becoming.dashboard.domain

import java.time.ZoneId

data class TimeInterval(
    val startEpochMs: Long,
    val endEpochMs: Long
) {
    val durationMs: Long get() = (endEpochMs - startEpochMs).coerceAtLeast(0L)
}

object IntervalUnionCalculator {
    /**
     * Merges overlapping or contiguous intervals so shared sessions across devices
     * never count overlapping focus minutes twice.
     */
    fun mergeIntervals(intervals: List<TimeInterval>): List<TimeInterval> {
        val valid = intervals
            .filter { it.endEpochMs > it.startEpochMs }
            .sortedBy { it.startEpochMs }
        if (valid.isEmpty()) return emptyList()

        val merged = mutableListOf<TimeInterval>()
        var current = valid.first()
        for (i in 1 until valid.size) {
            val next = valid[i]
            if (next.startEpochMs <= current.endEpochMs) {
                current = current.copy(endEpochMs = maxOf(current.endEpochMs, next.endEpochMs))
            } else {
                merged.add(current)
                current = next
            }
        }
        merged.add(current)
        return merged
    }

    fun computeUnionMillis(intervals: List<TimeInterval>): Long {
        return mergeIntervals(intervals).sumOf { it.durationMs }
    }

    fun computeUnionMillisByDay(
        intervals: List<TimeInterval>,
        zoneId: ZoneId
    ): Map<String, Long> {
        val merged = mergeIntervals(intervals)
        val totals = linkedMapOf<String, Long>()
        for (interval in merged) {
            val byDay = DayCalendarEngine.splitIntervalAcrossDays(
                interval.startEpochMs,
                interval.endEpochMs,
                zoneId
            )
            for ((day, ms) in byDay) {
                totals[day] = (totals[day] ?: 0L) + ms
            }
        }
        return totals
    }
}
