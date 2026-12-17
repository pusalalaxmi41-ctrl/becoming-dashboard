package com.becoming.dashboard.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "profile_preferences")
data class ProfilePreferencesEntity(
    @PrimaryKey val id: Int = 1,
    val profileUuid: String,
    val displayName: String = "You",
    val journeyStartDayKey: String,
    val timeZoneId: String = "Asia/Kolkata",
    val onboardingCompleted: Boolean = false,
    val legacyDataReviewed: Boolean = false,
    val nativeTodayEnabled: Boolean = true,
    val countMinimumInStreaks: Boolean = true,
    val autoJoinSharedSessions: Boolean = false,
    val bedtimeDarkThemeEnabled: Boolean = true,
    val enabledFeedsCsv: String = "INSTAGRAM_REELS,YOUTUBE_SHORTS",
    val explicitAppWidePackagesJson: String = "{}",
    val shadowFeedMode: Boolean = false,
    val feedCoverFeatureFlagEnabled: Boolean = false,
    val pairedDeviceName: String? = null,
    val pairedDeviceId: String? = null,
    val lastSyncEpochMs: Long? = null
)

@Entity(tableName = "focus_presets")
data class FocusPresetEntity(
    @PrimaryKey val presetId: String,
    val name: String,
    val defaultDurationMinutes: Int,
    val feedRemindersEnabled: Boolean,
    val isWindDown: Boolean = false,
    val isBuiltIn: Boolean = false,
    val allowedAppsCsv: String = "",
    val sortOrder: Int = 0,
    val archived: Boolean = false
)

@Entity(
    tableName = "tasks",
    indices = [Index(value = ["isPriority", "archivedAtEpochMs"])]
)
data class TaskEntity(
    @PrimaryKey val taskUuid: String,
    val title: String,
    val minimumStep: String? = null,
    val resumeNote: String = "",
    val resourceUri: String? = null,
    val resourceLabel: String? = null,
    val preferredPresetId: String = "preset-work",
    val isPriority: Boolean = false,
    val createdDayKey: String,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val archivedAtEpochMs: Long? = null,
    val revision: Long = 1L
)

@Entity(
    tableName = "task_day_entries",
    primaryKeys = ["taskUuid", "dayKey"],
    indices = [Index(value = ["dayKey"])]
)
data class TaskDayEntryEntity(
    val taskUuid: String,
    val dayKey: String,
    val taskTitleSnapshot: String,
    val status: String, // PENDING, MINIMUM_DONE, COMPLETED, POSTPONED
    val previousStatus: String? = null,
    val updatedAtEpochMs: Long,
    val revision: Long = 1L
)

@Entity(tableName = "habits")
data class HabitEntity(
    @PrimaryKey val habitUuid: String,
    val title: String,
    val category: String = "Personal",
    val icon: String = "checkmark-circle-outline",
    val unit: String? = null,
    val targetValue: Double? = null,
    val durationMinutes: Int? = null,
    val minimumStep: String? = null,
    val defaultDaysCsv: String = "0,1,2,3,4,5,6",
    val reminderTimeHm: String? = null,
    val createdDayKey: String,
    val archivedDayKey: String? = null,
    val updatedAtEpochMs: Long,
    val revision: Long = 1L
)

@Entity(
    tableName = "habit_schedules",
    primaryKeys = ["habitUuid", "effectiveFromDayKey"]
)
data class HabitScheduleEntity(
    val habitUuid: String,
    val effectiveFromDayKey: String,
    val daysOfWeekCsv: String,
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "habit_day_checkins",
    primaryKeys = ["habitUuid", "dayKey"],
    indices = [Index(value = ["dayKey"])]
)
data class HabitDayCheckInEntity(
    val habitUuid: String,
    val dayKey: String,
    val level: String, // NONE, MINIMUM, FULL
    val numericValue: Double? = null,
    val previousLevel: String? = null,
    val previousNumericValue: Double? = null,
    val isLegacyImported: Boolean = false,
    val updatedAtEpochMs: Long,
    val revision: Long = 1L
)

@Entity(
    tableName = "quick_captures",
    indices = [Index(value = ["status", "createdAtEpochMs"])]
)
data class QuickCaptureEntity(
    @PrimaryKey val captureUuid: String,
    val text: String,
    val capturedDayKey: String,
    val sessionUuid: String? = null,
    val sessionTaskTitle: String? = null,
    val status: String = "OPEN", // OPEN, CONVERTED_TO_TASK, HANDLED
    val convertedTaskUuid: String? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "focus_sessions",
    indices = [Index(value = ["primaryDayKey"]), Index(value = ["startedAtEpochMs"])]
)
data class FocusSessionEntity(
    @PrimaryKey val sessionUuid: String,
    val parentSessionUuid: String? = null,
    val presetId: String,
    val presetNameSnapshot: String,
    val mode: String, // STUDY, WORK, FITNESS, PERSONAL, BEDTIME, CUSTOM
    val feedRemindersEnabled: Boolean,
    val taskUuid: String? = null,
    val taskTitleSnapshot: String,
    val resumeNoteSnapshot: String = "",
    val resourceUriSnapshot: String? = null,
    val resourceLabelSnapshot: String? = null,
    val originDeviceId: String,
    val plannedDurationMs: Long,
    val focusedDurationMs: Long,
    val pausedDurationMs: Long,
    val remainingFeedAllowanceMs: Long = 120_000L,
    val resetsLoggedCount: Int = 0,
    val extensionUsed: Boolean = false,
    val primaryDayKey: String,
    val startedAtEpochMs: Long,
    val endedAtEpochMs: Long,
    val endState: String, // RUNNING, PAUSED, COMPLETED, ENDED
    val revision: Long = 1L
)

@Entity(
    tableName = "focus_intervals",
    indices = [Index(value = ["sessionUuid"])]
)
data class FocusIntervalEntity(
    @PrimaryKey val intervalUuid: String,
    val sessionUuid: String,
    val deviceId: String,
    val kind: String, // FOCUSED, PAUSED, RESTRICTED_FEED
    val reason: String,
    val startEpochMs: Long,
    val endEpochMs: Long
)

@Entity(tableName = "bedtime_plans")
data class BedtimePlanEntity(
    @PrimaryKey val id: Int = 1,
    val plannedLocalTimeHm: String = "22:30",
    val daysOfWeekCsv: String = "0,1,2,3,4,5,6",
    val timeZoneId: String = "Asia/Kolkata",
    val reminderEnabled: Boolean = false,
    val lastReminderStatus: String = "Off",
    val updatedAtEpochMs: Long
)

@Entity(tableName = "bedtime_entries")
data class BedtimeEntryEntity(
    @PrimaryKey val nightKey: String,
    val plannedLocalTimeHm: String,
    val timeZoneId: String,
    val windDownStartedEpochMs: Long? = null,
    val loggedBedtimeEpochMs: Long? = null,
    val localOffsetMinutes: Int = 330,
    val editHistoryJson: String = "[]",
    val updatedAtEpochMs: Long,
    val revision: Long = 1L
)

@Entity(tableName = "goals")
data class GoalEntity(
    @PrimaryKey val goalUuid: String,
    val title: String,
    val description: String = "",
    val category: String = "Personal",
    val startDayKey: String,
    val targetDayKey: String,
    val targetDays: Int,
    val linkedHabitUuidsCsv: String,
    val archived: Boolean = false,
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "goal_milestones",
    indices = [Index(value = ["goalUuid"])]
)
data class GoalMilestoneEntity(
    @PrimaryKey val milestoneUuid: String,
    val goalUuid: String,
    val title: String,
    val targetDayKey: String? = null,
    val sortOrder: Int = 0,
    val completed: Boolean = false,
    val updatedAtEpochMs: Long
)

@Entity(tableName = "weekly_targets")
data class WeeklyTargetEntity(
    @PrimaryKey val targetUuid: String,
    val goalUuid: String,
    val milestoneUuid: String? = null,
    val title: String,
    val weekStartDayKey: String,
    val targetCount: Int,
    val linkedHabitUuidsCsv: String
)

@Entity(tableName = "weekly_adjustments")
data class WeeklyAdjustmentEntity(
    @PrimaryKey val weekStartDayKey: String,
    val adjustmentText: String,
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "sync_outbox",
    indices = [Index(value = ["status", "createdAtEpochMs"])]
)
data class SyncOutboxEntity(
    @PrimaryKey val opUuid: String,
    val entityType: String,
    val entityId: String,
    val expectedRevision: Long,
    val opType: String,
    val payloadJson: String,
    val status: String = "PENDING", // PENDING, APPLIED, CONFLICT, REJECTED
    val lastError: String? = null,
    val createdAtEpochMs: Long
)

@Entity(tableName = "sync_conflicts")
data class SyncConflictEntity(
    @PrimaryKey val conflictUuid: String,
    val entityType: String,
    val entityId: String,
    val localPayloadJson: String,
    val serverPayloadJson: String,
    val localUpdatedAtEpochMs: Long,
    val serverUpdatedAtEpochMs: Long,
    val resolved: Boolean = false
)

@Entity(tableName = "migration_attempts")
data class MigrationAttemptEntity(
    @PrimaryKey val fingerprintSha256: String,
    val sourceOrigin: String,
    val isPrototypeSeed: Boolean,
    val habitsCount: Int,
    val completionsCount: Int,
    val journalsCount: Int,
    val missingVoiceCount: Int,
    val status: String,
    val importedAtEpochMs: Long
)
