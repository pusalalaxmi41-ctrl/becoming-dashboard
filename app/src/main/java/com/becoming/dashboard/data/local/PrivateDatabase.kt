package com.becoming.dashboard.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "private_journals")
data class PrivateJournalEntity(
    @PrimaryKey val dayKey: String,
    val journalUuid: String,
    val daySummary: String,
    val wentWell: String = "",
    val difficulty: String = "",
    val gratitude: String = "",
    val tomorrowImprovement: String = "",
    val mood: Int = 3,
    val updatedAtEpochMs: Long
)

@Entity(tableName = "voice_reflections")
data class VoiceReflectionEntity(
    @PrimaryKey val voiceUuid: String,
    val habitUuid: String,
    val dayKey: String,
    val localUri: String,
    val durationMs: Long,
    val note: String = "",
    val isFileAvailable: Boolean = true,
    val createdAtEpochMs: Long
)

@Entity(tableName = "legacy_extras")
data class LegacyExtraEntity(
    @PrimaryKey val extraKey: String, // e.g., affirmation:<id>, moment:<id>, growth:<YYYY-MM>
    val category: String, // AFFIRMATION, MOMENT, GROWTH
    val payloadJson: String,
    val updatedAtEpochMs: Long
)

@Entity(tableName = "recovery_snapshots")
data class RecoverySnapshotEntity(
    @PrimaryKey val snapshotUuid: String,
    val sourceOrigin: String,
    val fingerprintSha256: String,
    val rawPayloadJson: String,
    val note: String,
    val createdAtEpochMs: Long
)

@Dao
interface PrivateDataDao {
    @Query("SELECT * FROM private_journals ORDER BY dayKey DESC")
    fun observeJournals(): Flow<List<PrivateJournalEntity>>

    @Query("SELECT * FROM private_journals WHERE dayKey = :dayKey")
    suspend fun getJournalForDay(dayKey: String): PrivateJournalEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertJournal(entry: PrivateJournalEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertJournals(entries: List<PrivateJournalEntity>)

    @Query("DELETE FROM private_journals WHERE dayKey = :dayKey")
    suspend fun deleteJournal(dayKey: String)

    @Query("SELECT * FROM voice_reflections ORDER BY createdAtEpochMs DESC")
    fun observeVoiceReflections(): Flow<List<VoiceReflectionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertVoiceReflection(item: VoiceReflectionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertVoiceReflections(items: List<VoiceReflectionEntity>)

    @Query("DELETE FROM voice_reflections WHERE voiceUuid = :uuid")
    suspend fun deleteVoiceReflection(uuid: String)

    @Query("SELECT * FROM legacy_extras ORDER BY extraKey ASC")
    fun observeLegacyExtras(): Flow<List<LegacyExtraEntity>>

    @Query("SELECT * FROM legacy_extras")
    suspend fun getAllLegacyExtras(): List<LegacyExtraEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLegacyExtras(items: List<LegacyExtraEntity>)

    @Query("SELECT * FROM recovery_snapshots ORDER BY createdAtEpochMs DESC")
    fun observeRecoverySnapshots(): Flow<List<RecoverySnapshotEntity>>

    @Query("SELECT * FROM recovery_snapshots ORDER BY createdAtEpochMs DESC")
    suspend fun getRecoverySnapshots(): List<RecoverySnapshotEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRecoverySnapshot(snapshot: RecoverySnapshotEntity)

    @Query("DELETE FROM private_journals")
    suspend fun deleteAllJournals()

    @Query("DELETE FROM voice_reflections")
    suspend fun deleteAllVoiceReflections()
}

@Database(
    entities = [
        PrivateJournalEntity::class,
        VoiceReflectionEntity::class,
        LegacyExtraEntity::class,
        RecoverySnapshotEntity::class
    ],
    version = 1,
    exportSchema = true
)
abstract class GuardianPrivateDatabase : RoomDatabase() {
    abstract fun privateDao(): PrivateDataDao

    companion object {
        @Volatile
        private var INSTANCE: GuardianPrivateDatabase? = null

        fun getInstance(context: Context): GuardianPrivateDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    GuardianPrivateDatabase::class.java,
                    "guardian_private.db"
                )
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
