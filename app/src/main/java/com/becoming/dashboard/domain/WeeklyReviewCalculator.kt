package com.becoming.dashboard.domain

enum class TaskDayStatus {
    PENDING,
    MINIMUM_DONE,
    COMPLETED,
    POSTPONED
}

data class SavedTaskDayRecord(
    val taskUuid: String,
    val taskTitle: String,
    val dayKey: String,
    val status: TaskDayStatus
)

data class SavedSessionSummaryRecord(
    val sessionUuid: String,
    val presetId: String,
    val presetName: String?,
    val legacyMode: String?,
    val taskUuid: String?,
    val taskTitle: String,
    val dayKey: String,
    val focusedMillis: Long
)

data class RoutineKeepUpItem(
    val habitUuid: String,
    val title: String,
    val completedDays: Int,
    val scheduledDays: Int,
    val totalNumericValue: Double?,
    val unit: String?
)

data class WeeklyReviewSummary(
    val weekStartDayKey: String,
    val weekEndDayKey: String,
    val finishedTasks: List<SavedTaskDayRecord>,
    val postponedTasks: List<SavedTaskDayRecord>,
    val routinesKeptUp: List<RoutineKeepUpItem>,
    val totalFocusMinutes: Int,
    val focusMinutesByPreset: Map<String, Int>,
    val savedNextWeekAdjustment: String?
)

object WeeklyReviewCalculator {
    fun buildWeekDays(weekStartDayKey: String): List<String> {
        return (0L..6L).map { offset -> DayCalendarEngine.addDays(weekStartDayKey, offset) }
    }

    fun compute(
        weekStartDayKey: String,
        habits: List<HabitDefinition>,
        checkIns: List<HabitCheckInRecord>,
        taskDayRecords: List<SavedTaskDayRecord>,
        sessionRecords: List<SavedSessionSummaryRecord>,
        savedNextWeekAdjustment: String? = null,
        countMinimumInNewRecords: Boolean = true
    ): WeeklyReviewSummary {
        val days = buildWeekDays(weekStartDayKey)
        val weekEndDayKey = days.last()
        val daySet = days.toSet()

        val weekTaskRecords = taskDayRecords.filter { daySet.contains(it.dayKey) }
        val finished = weekTaskRecords
            .filter { it.status == TaskDayStatus.COMPLETED || it.status == TaskDayStatus.MINIMUM_DONE }
            .distinctBy { "${it.taskUuid}|${it.dayKey}" }

        val postponed = weekTaskRecords
            .filter { it.status == TaskDayStatus.POSTPONED }
            .distinctBy { "${it.taskUuid}|${it.dayKey}" }

        val weekCheckIns = checkIns.filter { daySet.contains(it.dayKey) }
        val routines = habits.mapNotNull { habit ->
            val scheduledDays = days.count { day -> BecomingRulesEngine.isScheduledOn(habit, day) }
            val habitRecords = weekCheckIns.filter { it.habitUuid == habit.habitUuid }
            val completedDays = habitRecords.count {
                BecomingRulesEngine.countsAsCompleted(it, countMinimumInNewRecords)
            }
            if (scheduledDays == 0 && completedDays == 0) {
                null
            } else {
                val numericSum = if (!habit.unit.isNullOrBlank()) {
                    habitRecords
                        .filter { BecomingRulesEngine.countsAsCompleted(it, countMinimumInNewRecords) }
                        .mapNotNull { it.numericValue }
                        .takeIf { it.isNotEmpty() }
                        ?.sum()
                } else {
                    null
                }
                RoutineKeepUpItem(
                    habitUuid = habit.habitUuid,
                    title = habit.title,
                    completedDays = completedDays,
                    scheduledDays = scheduledDays,
                    totalNumericValue = numericSum,
                    unit = habit.unit
                )
            }
        }

        val weekSessions = sessionRecords.filter { daySet.contains(it.dayKey) }
        val totalFocusMs = weekSessions.sumOf { it.focusedMillis.coerceAtLeast(0L) }
        val byPreset = weekSessions
            .groupBy { FocusPreset.resolveDisplayLabel(it.presetName, it.legacyMode) }
            .mapValues { (_, list) -> (list.sumOf { it.focusedMillis.coerceAtLeast(0L) } / 60_000L).toInt() }

        return WeeklyReviewSummary(
            weekStartDayKey = weekStartDayKey,
            weekEndDayKey = weekEndDayKey,
            finishedTasks = finished,
            postponedTasks = postponed,
            routinesKeptUp = routines,
            totalFocusMinutes = (totalFocusMs / 60_000L).toInt(),
            focusMinutesByPreset = byPreset,
            savedNextWeekAdjustment = savedNextWeekAdjustment
        )
    }
}
