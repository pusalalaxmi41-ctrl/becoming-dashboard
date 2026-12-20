package com.becoming.dashboard

import android.app.Application
import androidx.room.Room
import com.becoming.dashboard.data.local.GuardianDatabase
import com.becoming.dashboard.data.local.GuardianPrivateDatabase
import com.becoming.dashboard.data.local.PlannerRepository
import com.becoming.dashboard.data.sync.SupabaseSyncClient
import com.becoming.dashboard.domain.MutableFakeClock
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CloudChangeReplayTest {
    @Test fun twoDeviceReplayPreservesPlannerHistoryAndLocalData() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val source = Room.inMemoryDatabaseBuilder(context, GuardianDatabase::class.java).build()
        val target = Room.inMemoryDatabaseBuilder(context, GuardianDatabase::class.java).build()
        val privateDb = Room.inMemoryDatabaseBuilder(context, GuardianPrivateDatabase::class.java).build()
        try {
            val clock = MutableFakeClock(1_790_000_000_000L)
            val sender = PlannerRepository(source, privateDb, clock) { false }
            val receiver = PlannerRepository(target, privateDb, clock) { false }
            val client = SupabaseSyncClient(context, receiver)
            val day = "2026-12-18"
            val habit = sender.saveHabit(title = "Run", unit = "km", targetValue = 4.5,
                minimumStep = "Walk", effectiveFromDayKey = day)
            sender.savePreset(null, "Deep work", 45, true)
            sender.logExplicitBedtime(nightKey = day, loggedEpochMs = clock.nowEpochMs())
            val changes = JSONArray()
            for (op in sender.dao.getPendingOutbox()) {
                changes.put(JSONObject().put("entity_type", op.entityType).put("op_type", op.opType)
                    .put("origin_device_id", "other").put("payload", JSONObject(op.payloadJson)))
            }
            changes.put(JSONObject().put("entity_type", "focus_session").put("origin_device_id", "other")
                .put("payload", JSONObject().put("sessionUuid", "finished").put("presetId", "preset-work")
                    .put("presetName", "Work").put("mode", "WORK").put("taskTitle", "Review")
                    .put("primaryDayKey", day).put("focusedDurationMs", 42_000)))
            changes.put(JSONObject().put("entity_type", "account_scope").put("entity_id", "all_synced_entities")
                .put("cursor_seq", 10).put("op_type", "DELETE_SYNCED_SCOPE").put("payload", JSONObject()))
            assertEquals(4, client.applyPulledChanges(changes))
            assertEquals(4.5, receiver.dao.getHabit(habit.habitUuid)?.targetValue)
            assertEquals("km", receiver.dao.getHabit(habit.habitUuid)?.unit)
            assertEquals("Deep work", receiver.dao.getActivePresets().single().name)
            assertEquals(clock.nowEpochMs(), receiver.dao.getBedtimeEntry(day)?.loggedBedtimeEpochMs)
            assertEquals(42_000L, receiver.dao.getAllFocusSessions().single().focusedDurationMs)
            assertEquals("account_scope", receiver.dao.observeUnresolvedConflicts().first().single().entityType)
        } finally {
            source.close()
            target.close()
            privateDb.close()
        }
    }
}
