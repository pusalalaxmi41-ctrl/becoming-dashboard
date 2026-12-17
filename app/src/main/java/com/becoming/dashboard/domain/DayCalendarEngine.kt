package com.becoming.dashboard.domain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

object DayCalendarEngine {
    val DEFAULT_ZONE: ZoneId = ZoneId.of("Asia/Kolkata")
    private val DAY_FORMAT: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    fun parseZoneOrDefault(zoneIdStr: String?): ZoneId {
        if (zoneIdStr.isNullOrBlank()) return DEFAULT_ZONE
        return try {
            ZoneId.of(zoneIdStr.trim())
        } catch (_: Exception) {
            DEFAULT_ZONE
        }
    }

    fun dayKeyAt(epochMs: Long, zoneId: ZoneId): String {
        val localDate = Instant.ofEpochMilli(epochMs).atZone(zoneId).toLocalDate()
        return localDate.format(DAY_FORMAT)
    }

    fun parseDayKey(dayKey: String): LocalDate = LocalDate.parse(dayKey, DAY_FORMAT)

    fun addDays(dayKey: String, deltaDays: Long): String =
        parseDayKey(dayKey).plusDays(deltaDays).format(DAY_FORMAT)

    fun nextLocalMidnightEpochMs(epochMs: Long, zoneId: ZoneId): Long {
        val zdt = Instant.ofEpochMilli(epochMs).atZone(zoneId)
        val nextDayStart = zdt.toLocalDate().plusDays(1).atStartOfDay(zoneId)
        return nextDayStart.toInstant().toEpochMilli()
    }

    /**
     * Assigns an explicit night key (YYYY-MM-DD) for bedtime logging.
     * Bedtimes logged between 00:00 and 05:59 local time belong to the preceding evening's night key.
     */
    fun assignedBedtimeNightKey(
        epochMs: Long,
        zoneId: ZoneId,
        rolloverHourLocal: Int = 6
    ): String {
        val zdt = Instant.ofEpochMilli(epochMs).atZone(zoneId)
        val assignedDate = if (zdt.hour < rolloverHourLocal) {
            zdt.toLocalDate().minusDays(1)
        } else {
            zdt.toLocalDate()
        }
        return assignedDate.format(DAY_FORMAT)
    }

    fun localOffsetMinutesAt(epochMs: Long, zoneId: ZoneId): Int {
        return zoneId.rules.getOffset(Instant.ofEpochMilli(epochMs)).totalSeconds / 60
    }

    fun plannedBedtimeEpochMs(nightKey: String, localTimeHm: String, zoneId: ZoneId): Long {
        val parts = localTimeHm.split(":")
        val hour = parts.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 23) ?: 22
        val minute = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 59) ?: 30
        val baseDate = parseDayKey(nightKey)
        // If planned bedtime is after midnight (e.g. 00:30), attach to baseDate + 1 day under same nightKey
        val effectiveDate = if (hour < 6) baseDate.plusDays(1) else baseDate
        val zdt = ZonedDateTime.of(effectiveDate, LocalTime.of(hour, minute), zoneId)
        return zdt.toInstant().toEpochMilli()
    }

    /**
     * Splits a [startEpochMs, endEpochMs) interval across local midnight boundaries in [zoneId].
     * Returns map of YYYY-MM-DD -> durationMillis.
     */
    fun splitIntervalAcrossDays(
        startEpochMs: Long,
        endEpochMs: Long,
        zoneId: ZoneId
    ): Map<String, Long> {
        if (endEpochMs <= startEpochMs) return emptyMap()
        val result = linkedMapOf<String, Long>()
        var cursor = startEpochMs
        while (cursor < endEpochMs) {
            val dayKey = dayKeyAt(cursor, zoneId)
            val nextMidnight = nextLocalMidnightEpochMs(cursor, zoneId)
            val segmentEnd = minOf(endEpochMs, nextMidnight)
            val delta = (segmentEnd - cursor).coerceAtLeast(0L)
            if (delta > 0L) {
                result[dayKey] = (result[dayKey] ?: 0L) + delta
            }
            cursor = if (segmentEnd > cursor) segmentEnd else cursor + 1L
        }
        return result
    }
}

/**
 * Observable day controller for Today & History.
 * Refreshes Today prospectively on launch, resume, midnight boundary, and clock/zone changes,
 * while strictly preserving any manually selected History date.
 */
class ObservableDayTracker(
    private val clock: MonotonicClock,
    initialZone: ZoneId = DayCalendarEngine.DEFAULT_ZONE
) {
    private val _zone = MutableStateFlow(initialZone)
    val zone: StateFlow<ZoneId> = _zone.asStateFlow()

    private val _todayKey = MutableStateFlow(
        DayCalendarEngine.dayKeyAt(clock.nowEpochMs(), initialZone)
    )
    val todayKey: StateFlow<String> = _todayKey.asStateFlow()

    private val _selectedHistoryDayKey = MutableStateFlow<String?>(null)
    val selectedHistoryDayKey: StateFlow<String?> = _selectedHistoryDayKey.asStateFlow()

    fun refreshToday(): String {
        val updated = DayCalendarEngine.dayKeyAt(clock.nowEpochMs(), _zone.value)
        if (_todayKey.value != updated) {
            _todayKey.value = updated
        }
        return updated
    }

    fun updateZoneProspectively(newZone: ZoneId): String {
        _zone.value = newZone
        return refreshToday()
    }

    fun selectHistoryDate(dayKey: String?) {
        _selectedHistoryDayKey.value = dayKey
    }

    fun effectiveHistoryDate(): String {
        return _selectedHistoryDayKey.value ?: _todayKey.value
    }

    fun millisUntilNextMidnight(): Long {
        val now = clock.nowEpochMs()
        return (DayCalendarEngine.nextLocalMidnightEpochMs(now, _zone.value) - now)
            .coerceAtLeast(250L)
    }
}
