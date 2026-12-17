package com.becoming.dashboard.domain

import java.time.DayOfWeek
import kotlin.math.roundToInt

enum class CheckInLevel {
    NONE,
    MINIMUM,
    FULL
}

data class HabitScheduleVersion(
    val effectiveFromDayKey: String,
    val daysOfWeekZeroSun: Set<Int>
)

data class HabitDefinition(
    val habitUuid: String,
    val title: String,
    val createdDayKey: String,
    val archivedDayKey: String? = null,
    val defaultDaysZeroSun: Set<Int> = setOf(0, 1, 2, 3, 4, 5, 6),
    val schedules: List<HabitScheduleVersion> = emptyList(),
    val unit: String? = null,
    val targetValue: Double? = null,
    val minimumStep: String? = null
)

data class HabitCheckInRecord(
    val habitUuid: String,
    val dayKey: String,
    val level: CheckInLevel,
    val numericValue: Double? = null,
    val isLegacyImported: Boolean = false
)

data class GoalDefinition(
    val goalUuid: String,
    val title: String,
    val startDayKey: String,
    val targetDayKey: String,
    val targetDays: Int,
    val linkedHabitUuids: Set<String>
)

data class MonthlyTreeStatus(
    val monthKey: String,
    val completedCount: Int,
    val possibleCount: Int,
    val growthPercent: Int,
    val treeStage: Int
)

/**
 * Pure domain implementation preserving exact Becoming streak, dated-schedule, goal,
 * and monthly high-water tree stage rules while exposing MINIMUM vs FULL states.
 */
object BecomingRulesEngine {

    fun dayOfWeekZeroSun(dayKey: String): Int {
        return when (DayCalendarEngine.parseDayKey(dayKey).dayOfWeek) {
            DayOfWeek.SUNDAY -> 0
            DayOfWeek.MONDAY -> 1
            DayOfWeek.TUESDAY -> 2
            DayOfWeek.WEDNESDAY -> 3
            DayOfWeek.THURSDAY -> 4
            DayOfWeek.FRIDAY -> 5
            DayOfWeek.SATURDAY -> 6
        }
    }

    fun isScheduledOn(habit: HabitDefinition, dayKey: String): Boolean {
        val createdDay = habit.createdDayKey.take(10)
        if (dayKey < createdDay) return false
        if (habit.archivedDayKey != null && dayKey >= habit.archivedDayKey.take(10)) return false

        val applicableSchedule = habit.schedules
            .filter { it.effectiveFromDayKey.take(10) <= dayKey }
            .maxByOrNull { it.effectiveFromDayKey.take(10) }

        val activeDays = applicableSchedule?.daysOfWeekZeroSun ?: habit.defaultDaysZeroSun
        return activeDays.contains(dayOfWeekZeroSun(dayKey))
    }

    fun scheduledHabitsOn(habits: List<HabitDefinition>, dayKey: String): List<HabitDefinition> {
        return habits.filter { isScheduledOn(it, dayKey) }
    }

    fun countsAsCompleted(
        record: HabitCheckInRecord?,
        countMinimumInNewRecords: Boolean = true
    ): Boolean {
        if (record == null) return false
        return when (record.level) {
            CheckInLevel.NONE -> false
            CheckInLevel.FULL -> true
            CheckInLevel.MINIMUM -> if (record.isLegacyImported) false else countMinimumInNewRecords
        }
    }

    /**
     * Consecutive scheduled days with at least one completed habit; unscheduled rest days are skipped.
     * An unfinished current day does not end yesterday's streak.
     */
    fun computeOverallStreak(
        habits: List<HabitDefinition>,
        checkIns: List<HabitCheckInRecord>,
        journeyStartDayKey: String,
        todayKey: String,
        countMinimumInNewRecords: Boolean = true
    ): Int {
        val byDay = checkIns.groupBy { it.dayKey }
        fun doneOn(day: String): Int {
            val scheduled = scheduledHabitsOn(habits, day)
            val records = byDay[day].orEmpty().associateBy { it.habitUuid }
            return scheduled.count { h -> countsAsCompleted(records[h.habitUuid], countMinimumInNewRecords) }
        }

        var cursor = todayKey
        if (doneOn(cursor) == 0) {
            cursor = DayCalendarEngine.addDays(cursor, -1)
        }
        val start = journeyStartDayKey.take(10)
        var streak = 0
        var guard = 0
        while (cursor >= start && guard < 4000) {
            guard++
            val scheduled = scheduledHabitsOn(habits, cursor)
            val done = doneOn(cursor)
            if (scheduled.isNotEmpty() && done == 0) break
            if (done > 0) streak++
            cursor = DayCalendarEngine.addDays(cursor, -1)
        }
        return streak
    }

    fun computeHabitStreak(
        habit: HabitDefinition,
        checkIns: List<HabitCheckInRecord>,
        todayKey: String,
        countMinimumInNewRecords: Boolean = true
    ): Int {
        val byDate = checkIns.filter { it.habitUuid == habit.habitUuid }.associateBy { it.dayKey }
        var cursor = todayKey
        if (!countsAsCompleted(byDate[cursor], countMinimumInNewRecords)) {
            cursor = DayCalendarEngine.addDays(cursor, -1)
        }
        val start = habit.createdDayKey.take(10)
        var streak = 0
        var guard = 0
        while (cursor >= start && guard < 4000) {
            guard++
            if (!isScheduledOn(habit, cursor)) {
                cursor = DayCalendarEngine.addDays(cursor, -1)
                continue
            }
            if (!countsAsCompleted(byDate[cursor], countMinimumInNewRecords)) break
            streak++
            cursor = DayCalendarEngine.addDays(cursor, -1)
        }
        return streak
    }

    fun computeGoalProgressDays(
        goal: GoalDefinition,
        checkIns: List<HabitCheckInRecord>,
        countMinimumInNewRecords: Boolean = true
    ): Int {
        return checkIns
            .filter {
                goal.linkedHabitUuids.contains(it.habitUuid) &&
                    it.dayKey >= goal.startDayKey &&
                    it.dayKey <= goal.targetDayKey &&
                    countsAsCompleted(it, countMinimumInNewRecords)
            }
            .map { it.dayKey }
            .toSet()
            .size
    }

    fun treeStageForPercent(percent: Int): Int = when {
        percent <= 0 -> 0
        percent <= 10 -> 1
        percent <= 25 -> 2
        percent <= 45 -> 3
        percent <= 65 -> 4
        percent <= 85 -> 5
        else -> 6
    }

    fun computeMonthlyTreeStatus(
        habits: List<HabitDefinition>,
        checkIns: List<HabitCheckInRecord>,
        monthKey: String,
        todayKey: String,
        persistedHighWaterPercent: Int = 0,
        countMinimumInNewRecords: Boolean = true
    ): MonthlyTreeStatus {
        val startDay = "$monthKey-01"
        val parsedStart = DayCalendarEngine.parseDayKey(startDay)
        val monthEndDay = parsedStart.withDayOfMonth(parsedStart.lengthOfMonth()).toString()
        val endDay = if (monthKey == todayKey.take(7) && todayKey < monthEndDay) todayKey else monthEndDay

        val byDay = checkIns.groupBy { it.dayKey }
        var completed = 0
        var possible = 0
        var cursor = startDay
        var guard = 0
        while (cursor <= endDay && guard < 40) {
            guard++
            val scheduled = scheduledHabitsOn(habits, cursor)
            val records = byDay[cursor].orEmpty().associateBy { it.habitUuid }
            possible += scheduled.size
            completed += scheduled.count { h -> countsAsCompleted(records[h.habitUuid], countMinimumInNewRecords) }
            cursor = DayCalendarEngine.addDays(cursor, 1)
        }

        val rawPercent = if (possible > 0) {
            ((completed.toDouble() / possible.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
        } else {
            0
        }
        val growthPercent = maxOf(rawPercent, persistedHighWaterPercent.coerceIn(0, 100))
        return MonthlyTreeStatus(
            monthKey = monthKey,
            completedCount = completed,
            possibleCount = possible,
            growthPercent = growthPercent,
            treeStage = treeStageForPercent(growthPercent)
        )
    }
}
