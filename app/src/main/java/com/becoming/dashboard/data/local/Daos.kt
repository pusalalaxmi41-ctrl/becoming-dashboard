package com.becoming.dashboard.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface PlannerDao {
    // Profile & Preferences
    @Query("SELECT * FROM profile_preferences WHERE id = 1")
    fun observePreferences(): Flow<ProfilePreferencesEntity?>

    @Query("SELECT * FROM profile_preferences WHERE id = 1")
    suspend fun getPreferences(): ProfilePreferencesEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPreferences(prefs: ProfilePreferencesEntity)

    // Focus Presets
    @Query("SELECT * FROM focus_presets WHERE archived = 0 ORDER BY sortOrder ASC, name ASC")
    fun observeActivePresets(): Flow<List<FocusPresetEntity>>

    @Query("SELECT * FROM focus_presets WHERE archived = 0 ORDER BY sortOrder ASC, name ASC")
    suspend fun getActivePresets(): List<FocusPresetEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPresets(presets: List<FocusPresetEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPreset(preset: FocusPresetEntity)

    // Tasks & Daily Entries
    @Query("SELECT * FROM tasks WHERE archivedAtEpochMs IS NULL ORDER BY isPriority DESC, updatedAtEpochMs DESC")
    fun observeActiveTasks(): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks WHERE archivedAtEpochMs IS NULL ORDER BY isPriority DESC, updatedAtEpochMs DESC")
    suspend fun getActiveTasks(): List<TaskEntity>

    @Query("SELECT * FROM tasks WHERE taskUuid = :uuid")
    suspend fun getTask(uuid: String): TaskEntity?

    @Query("UPDATE tasks SET isPriority = 0 WHERE isPriority = 1")
    suspend fun clearAllTaskPriorities()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTask(task: TaskEntity)

    @Query("SELECT * FROM task_day_entries WHERE dayKey = :dayKey")
    fun observeTaskDayEntries(dayKey: String): Flow<List<TaskDayEntryEntity>>

    @Query("SELECT * FROM task_day_entries WHERE dayKey BETWEEN :startDay AND :endDay")
    suspend fun getTaskDayEntriesInRange(startDay: String, endDay: String): List<TaskDayEntryEntity>

    @Query("SELECT * FROM task_day_entries WHERE taskUuid = :taskUuid AND dayKey = :dayKey")
    suspend fun getTaskDayEntry(taskUuid: String, dayKey: String): TaskDayEntryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTaskDayEntry(entry: TaskDayEntryEntity)

    // Habits, Schedules, Check-ins
    @Query("SELECT * FROM habits ORDER BY createdDayKey ASC, title ASC")
    fun observeAllHabits(): Flow<List<HabitEntity>>

    @Query("SELECT * FROM habits ORDER BY createdDayKey ASC, title ASC")
    suspend fun getAllHabits(): List<HabitEntity>

    @Query("SELECT * FROM habits WHERE habitUuid = :uuid")
    suspend fun getHabit(uuid: String): HabitEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHabit(habit: HabitEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHabits(habits: List<HabitEntity>)

    @Query("SELECT * FROM habit_schedules")
    fun observeAllHabitSchedules(): Flow<List<HabitScheduleEntity>>

    @Query("SELECT * FROM habit_schedules")
    suspend fun getAllHabitSchedules(): List<HabitScheduleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHabitSchedule(schedule: HabitScheduleEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHabitSchedules(schedules: List<HabitScheduleEntity>)

    @Query("SELECT * FROM habit_day_checkins WHERE dayKey = :dayKey")
    fun observeHabitCheckInsForDay(dayKey: String): Flow<List<HabitDayCheckInEntity>>

    @Query("SELECT * FROM habit_day_checkins")
    fun observeAllHabitCheckIns(): Flow<List<HabitDayCheckInEntity>>

    @Query("SELECT * FROM habit_day_checkins")
    suspend fun getAllHabitCheckIns(): List<HabitDayCheckInEntity>

    @Query("SELECT * FROM habit_day_checkins WHERE habitUuid = :habitUuid AND dayKey = :dayKey")
    suspend fun getHabitCheckIn(habitUuid: String, dayKey: String): HabitDayCheckInEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHabitCheckIn(checkIn: HabitDayCheckInEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHabitCheckIns(checkIns: List<HabitDayCheckInEntity>)

    // Quick Capture / Inbox
    @Query("SELECT * FROM quick_captures ORDER BY CASE WHEN status = 'OPEN' THEN 0 ELSE 1 END, createdAtEpochMs DESC")
    fun observeQuickCaptures(): Flow<List<QuickCaptureEntity>>

    @Query("SELECT * FROM quick_captures ORDER BY createdAtEpochMs DESC")
    suspend fun getAllQuickCaptures(): List<QuickCaptureEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertQuickCapture(item: QuickCaptureEntity)

    @Query("DELETE FROM quick_captures WHERE captureUuid = :uuid")
    suspend fun deleteQuickCapture(uuid: String)

    // Focus Sessions & Intervals
    @Query("SELECT * FROM focus_sessions WHERE endState IN ('COMPLETED', 'ENDED') ORDER BY startedAtEpochMs DESC")
    fun observeAllFocusSessions(): Flow<List<FocusSessionEntity>>

    @Query("SELECT * FROM focus_sessions WHERE endState IN ('COMPLETED', 'ENDED') ORDER BY startedAtEpochMs DESC")
    suspend fun getAllFocusSessions(): List<FocusSessionEntity>

    @Query("SELECT * FROM focus_sessions WHERE endState IN ('RUNNING', 'PAUSED') ORDER BY startedAtEpochMs DESC LIMIT 1")
    suspend fun getRecoverableActiveSession(): FocusSessionEntity?

    @Query("SELECT * FROM focus_intervals WHERE sessionUuid = :sessionUuid ORDER BY startEpochMs ASC")
    suspend fun getIntervalsForSession(sessionUuid: String): List<FocusIntervalEntity>

    @Query("SELECT * FROM focus_sessions WHERE primaryDayKey = :dayKey ORDER BY startedAtEpochMs DESC")
    suspend fun getFocusSessionsForDay(dayKey: String): List<FocusSessionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFocusSession(session: FocusSessionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFocusIntervals(intervals: List<FocusIntervalEntity>)

    @Query("SELECT * FROM focus_intervals WHERE kind = 'FOCUSED'")
    suspend fun getAllFocusedIntervals(): List<FocusIntervalEntity>

    // Bedtime Plans & Entries
    @Query("SELECT * FROM bedtime_plans WHERE id = 1")
    fun observeBedtimePlan(): Flow<BedtimePlanEntity?>

    @Query("SELECT * FROM bedtime_plans WHERE id = 1")
    suspend fun getBedtimePlan(): BedtimePlanEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBedtimePlan(plan: BedtimePlanEntity)

    @Query("SELECT * FROM bedtime_entries ORDER BY nightKey DESC")
    fun observeBedtimeEntries(): Flow<List<BedtimeEntryEntity>>

    @Query("SELECT * FROM bedtime_entries WHERE nightKey = :nightKey")
    suspend fun getBedtimeEntry(nightKey: String): BedtimeEntryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBedtimeEntry(entry: BedtimeEntryEntity)

    // Goals, Milestones, Weekly Targets, Weekly Adjustments
    @Query("SELECT * FROM goals WHERE archived = 0 ORDER BY startDayKey DESC")
    fun observeActiveGoals(): Flow<List<GoalEntity>>

    @Query("SELECT * FROM goals")
    suspend fun getAllGoals(): List<GoalEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGoals(goals: List<GoalEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGoal(goal: GoalEntity)

    @Query("SELECT * FROM goal_milestones ORDER BY sortOrder ASC")
    fun observeMilestones(): Flow<List<GoalMilestoneEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMilestones(milestones: List<GoalMilestoneEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWeeklyTargets(targets: List<WeeklyTargetEntity>)

    @Query("SELECT * FROM weekly_adjustments WHERE weekStartDayKey = :weekStartDayKey")
    suspend fun getWeeklyAdjustment(weekStartDayKey: String): WeeklyAdjustmentEntity?

    @Query("SELECT * FROM weekly_adjustments")
    fun observeWeeklyAdjustments(): Flow<List<WeeklyAdjustmentEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWeeklyAdjustment(adjustment: WeeklyAdjustmentEntity)

    // Outbox, Conflicts, & Migration Fingerprints
    @Query("SELECT * FROM sync_outbox WHERE status = 'PENDING' ORDER BY createdAtEpochMs ASC")
    suspend fun getPendingOutbox(): List<SyncOutboxEntity>

    @Query("SELECT COUNT(*) FROM sync_outbox WHERE status = 'PENDING'")
    fun observePendingOutboxCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertOutbox(entry: SyncOutboxEntity)

    @Query("DELETE FROM sync_outbox WHERE status = 'PENDING'")
    suspend fun clearPendingOutbox()

    @Query("SELECT * FROM sync_conflicts WHERE resolved = 0")
    fun observeUnresolvedConflicts(): Flow<List<SyncConflictEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConflict(conflict: SyncConflictEntity)

    @Query("SELECT * FROM migration_attempts WHERE fingerprintSha256 = :fp")
    suspend fun getMigrationAttempt(fp: String): MigrationAttemptEntity?

    @Query("SELECT * FROM migration_attempts ORDER BY importedAtEpochMs DESC")
    fun observeMigrationAttempts(): Flow<List<MigrationAttemptEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMigrationAttempt(attempt: MigrationAttemptEntity)

    @Query("DELETE FROM tasks")
    suspend fun deleteAllTasks()

    @Query("DELETE FROM task_day_entries")
    suspend fun deleteAllTaskDayEntries()

    @Query("DELETE FROM habits")
    suspend fun deleteAllHabits()

    @Query("DELETE FROM habit_schedules")
    suspend fun deleteAllHabitSchedules()

    @Query("DELETE FROM habit_day_checkins")
    suspend fun deleteAllHabitCheckIns()

    @Query("DELETE FROM quick_captures")
    suspend fun deleteAllQuickCaptures()

    @Query("DELETE FROM focus_sessions")
    suspend fun deleteAllFocusSessions()

    @Query("DELETE FROM focus_intervals")
    suspend fun deleteAllFocusIntervals()

    @Query("DELETE FROM bedtime_entries")
    suspend fun deleteAllBedtimeEntries()
}
