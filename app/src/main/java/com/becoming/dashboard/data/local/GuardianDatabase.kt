package com.becoming.dashboard.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ProfilePreferencesEntity::class,
        FocusPresetEntity::class,
        TaskEntity::class,
        TaskDayEntryEntity::class,
        HabitEntity::class,
        HabitScheduleEntity::class,
        HabitDayCheckInEntity::class,
        QuickCaptureEntity::class,
        FocusSessionEntity::class,
        FocusIntervalEntity::class,
        BedtimePlanEntity::class,
        BedtimeEntryEntity::class,
        GoalEntity::class,
        GoalMilestoneEntity::class,
        WeeklyTargetEntity::class,
        WeeklyAdjustmentEntity::class,
        SyncOutboxEntity::class,
        SyncConflictEntity::class,
        MigrationAttemptEntity::class
    ],
    version = 3,
    exportSchema = true
)
abstract class GuardianDatabase : RoomDatabase() {
    abstract fun plannerDao(): PlannerDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `focus_presets` (
                        `presetId` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `defaultDurationMinutes` INTEGER NOT NULL,
                        `feedRemindersEnabled` INTEGER NOT NULL,
                        `isWindDown` INTEGER NOT NULL,
                        `isBuiltIn` INTEGER NOT NULL,
                        `allowedAppsCsv` TEXT NOT NULL,
                        `sortOrder` INTEGER NOT NULL,
                        `archived` INTEGER NOT NULL,
                        PRIMARY KEY(`presetId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `quick_captures` (
                        `captureUuid` TEXT NOT NULL,
                        `text` TEXT NOT NULL,
                        `capturedDayKey` TEXT NOT NULL,
                        `sessionUuid` TEXT,
                        `sessionTaskTitle` TEXT,
                        `status` TEXT NOT NULL,
                        `convertedTaskUuid` TEXT,
                        `createdAtEpochMs` INTEGER NOT NULL,
                        `updatedAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`captureUuid`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_quick_captures_status_createdAtEpochMs` ON `quick_captures` (`status`, `createdAtEpochMs`)"
                )
            }
        }

        /**
         * Adds process-death session checkpoint columns and the feed-cover feature flag.
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `profile_preferences` ADD COLUMN `feedCoverFeatureFlagEnabled` INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE `focus_sessions` ADD COLUMN `resourceUriSnapshot` TEXT"
                )
                db.execSQL(
                    "ALTER TABLE `focus_sessions` ADD COLUMN `resourceLabelSnapshot` TEXT"
                )
                db.execSQL(
                    "ALTER TABLE `focus_sessions` ADD COLUMN `remainingFeedAllowanceMs` INTEGER NOT NULL DEFAULT 120000"
                )
            }
        }

        @Volatile
        private var INSTANCE: GuardianDatabase? = null

        fun getInstance(context: Context): GuardianDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    GuardianDatabase::class.java,
                    "guardian_planner.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
