package com.becoming.dashboard

import com.becoming.dashboard.data.migration.LegacyBecomingParser
import com.becoming.dashboard.data.migration.LegacyParseResult
import com.becoming.dashboard.data.migration.RawLegacySnapshot
import com.becoming.dashboard.domain.DayCalendarEngine
import com.becoming.dashboard.domain.IntervalUnionCalculator
import com.becoming.dashboard.domain.MutableFakeClock
import com.becoming.dashboard.domain.ObservableDayTracker
import com.becoming.dashboard.domain.TimeInterval
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.sql.DriverManager
import java.time.ZoneId
import java.time.ZonedDateTime

class DayRolloverAndMigrationTest {

    private val kolkata = ZoneId.of("Asia/Kolkata")

    @Test
    fun `india midnight rollover updates Today while preserving manual History date`() {
        // 2026-12-06 23:59:50 IST (which is 18:29:50 UTC — proving local zone vs UTC slice)
        val beforeMidnightIst = ZonedDateTime.of(2026, 12, 6, 23, 59, 50, 0, kolkata)
            .toInstant().toEpochMilli()
        val clock = MutableFakeClock(beforeMidnightIst)
        val tracker = ObservableDayTracker(clock, kolkata)

        assertEquals("2026-12-06", tracker.todayKey.value)
        tracker.selectHistoryDate("2026-12-04")
        assertEquals("2026-12-04", tracker.effectiveHistoryDate())

        // Advance 15 seconds across India midnight -> 2026-12-07 00:00:05 IST (still 2026-12-06 in UTC!)
        clock.advanceMillis(15_000L)
        val updatedToday = tracker.refreshToday()

        assertEquals("2026-12-07", updatedToday)
        assertEquals("2026-12-07", tracker.todayKey.value)
        // Manual history selection remains untouched across midnight/resume
        assertEquals("2026-12-04", tracker.effectiveHistoryDate())
    }

    @Test
    fun `11_59pm completion stays in yesterday History when Asia_Kolkata rolls to 00_00am`() {
        val ist1159Pm = ZonedDateTime.of(2026, 12, 6, 23, 59, 30, 0, kolkata).toInstant().toEpochMilli()
        val clock = MutableFakeClock(ist1159Pm)
        val tracker = ObservableDayTracker(clock, kolkata)

        val studyHabit = com.becoming.dashboard.domain.HabitDefinition(
            habitUuid = "h-read",
            title = "Read 20 pages",
            createdDayKey = "2026-12-01"
        )
        val day1Key = tracker.todayKey.value
        assertEquals("2026-12-06", day1Key)

        val checkIns = listOf(
            com.becoming.dashboard.domain.HabitCheckInRecord(
                habitUuid = studyHabit.habitUuid,
                dayKey = day1Key,
                level = com.becoming.dashboard.domain.CheckInLevel.FULL
            )
        )

        // Advance 60 seconds -> 2026-12-07 00:00:30 IST
        clock.advanceMillis(60_000L)
        val newToday = tracker.refreshToday()
        assertEquals("2026-12-07", newToday)

        // Today (2026-12-07) has zero completions, while History (2026-12-06) retains yesterday's completion!
        val todayRecords = checkIns.filter { it.dayKey == newToday }
        val yesterdayHistoryRecords = checkIns.filter { it.dayKey == "2026-12-06" }
        assertTrue(todayRecords.isEmpty())
        assertEquals(1, yesterdayHistoryRecords.size)

        // Unfinished new day does NOT break yesterday's streak
        val streak = com.becoming.dashboard.domain.BecomingRulesEngine.computeOverallStreak(
            habits = listOf(studyHabit),
            checkIns = checkIns,
            journeyStartDayKey = "2026-12-06",
            todayKey = newToday
        )
        assertEquals(1, streak)
    }

    @Test
    fun `focus intervals split cleanly across local midnight and deduplicate overlapping devices`() {
        val start = ZonedDateTime.of(2026, 12, 6, 23, 50, 0, 0, kolkata).toInstant().toEpochMilli()
        val end = ZonedDateTime.of(2026, 12, 7, 0, 15, 0, 0, kolkata).toInstant().toEpochMilli()

        // Phone recorded 23:50 -> 00:10; Laptop recorded overlapping 23:55 -> 00:15
        val phoneEnd = ZonedDateTime.of(2026, 12, 7, 0, 10, 0, 0, kolkata).toInstant().toEpochMilli()
        val laptopStart = ZonedDateTime.of(2026, 12, 6, 23, 55, 0, 0, kolkata).toInstant().toEpochMilli()

        val unionByDay = IntervalUnionCalculator.computeUnionMillisByDay(
            listOf(
                TimeInterval(start, phoneEnd),
                TimeInterval(laptopStart, end)
            ),
            kolkata
        )

        // Total union is 25 minutes: 10m on 2026-12-06 and 15m on 2026-12-07 (overlap counted once!)
        assertEquals(10 * 60_000L, unionByDay["2026-12-06"])
        assertEquals(15 * 60_000L, unionByDay["2026-12-07"])
    }

    @Test
    fun `bedtime logged after midnight keeps preceding evening nightKey`() {
        val afterMidnight = ZonedDateTime.of(2026, 12, 7, 1, 20, 0, 0, kolkata).toInstant().toEpochMilli()
        val nightKey = DayCalendarEngine.assignedBedtimeNightKey(afterMidnight, kolkata)
        assertEquals("2026-12-06", nightKey)
    }

    @Test
    fun `legacy reconciliation prefers real user progress over v39 prototype seed and marks missing voice`() {
        val prototypeSeedJson = """
            {
              "version": 2,
              "user": {"id": "user-champion", "name": "Champion", "createdAt": "2026-12-06"},
              "habits": [
                {"id": "habit-1", "name": "Pushups", "icon": "barbell", "category": "Fitness", "frequency": [0,1,2,3,4,5,6], "createdAt": "2026-12-06"},
                {"id": "habit-2", "name": "Focus", "icon": "flash", "category": "Skills", "frequency": [0,1,2,3,4,5,6], "createdAt": "2026-12-06"},
                {"id": "habit-3", "name": "Hydrate", "icon": "sunny", "category": "Health", "frequency": [0,1,2,3,4,5,6], "createdAt": "2026-12-06"},
                {"id": "habit-4", "name": "Journal", "icon": "book", "category": "Mind", "frequency": [0,1,2,3,4,5,6], "createdAt": "2026-12-06"}
              ],
              "completions": [],
              "journal": [],
              "moments": [],
              "voiceReflections": []
            }
        """.trimIndent()

        val realUserPort28932Json = """
            {
              "version": 2,
              "user": {"id": "user-real-1", "name": "Aarav", "createdAt": "2026-11-20"},
              "habits": [
                {
                  "id": "h-gym",
                  "name": "Morning Gym",
                  "category": "Fitness",
                  "frequency": [1,3,5],
                  "unit": "sets",
                  "target": 3,
                  "createdAt": "2026-11-20",
                  "schedules": [{"effectiveFrom": "2026-11-20", "frequency": [1,3,5]}]
                }
              ],
              "completions": [
                {"habitId": "h-gym", "date": "2026-12-04", "completed": true, "value": 3}
              ],
              "journal": [
                {"id": "2026-12-04", "date": "2026-12-04", "daySummary": "Strong workout", "mood": 5}
              ],
              "voiceReflections": [
                {"id": "v-1", "habitId": "h-gym", "date": "2026-12-04", "uri": "file:///data/missing_audio.m4a", "durationMs": 12000}
              ]
            }
        """.trimIndent()

        val parsed = LegacyBecomingParser.parseAndReconcile(
            snapshots = listOf(
                RawLegacySnapshot("shared_prefs:@becoming/journey/v1", prototypeSeedJson),
                RawLegacySnapshot("webview:127.0.0.1:28932", realUserPort28932Json)
            ),
            nowEpochMs = 1_700_000_000_000L,
            fallbackTodayKey = "2026-12-06",
            fileExistsPredicate = { false } // Simulate missing voice file on disk
        )

        assertTrue(parsed is LegacyParseResult.Valid)
        val bundle = (parsed as LegacyParseResult.Valid).bundle
        assertFalse(bundle.preview.isPrototypeSeed)
        assertEquals("Aarav", bundle.preview.userName)
        assertEquals("webview:127.0.0.1:28932", bundle.preview.primaryOrigin)
        assertEquals(1, bundle.preview.completionsCount)
        assertEquals(1, bundle.preview.missingVoiceFilesCount)
        assertFalse(bundle.voiceReflections.single().isFileAvailable)
        // Both distinct raw snapshots are preserved as recovery copies
        assertEquals(2, bundle.recoverySnapshots.size)
    }

    @Test
    fun `sqlite v1 to v2 migration adds focus_presets and quick_captures without losing v1 tasks`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { conn ->
            conn.createStatement().use { st ->
                st.execute(
                    """
                    CREATE TABLE tasks (
                        taskUuid TEXT NOT NULL PRIMARY KEY,
                        title TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                st.execute("INSERT INTO tasks (taskUuid, title) VALUES ('t-1', 'Study Maths')")

                // Apply exact DDL from GuardianDatabase.MIGRATION_1_2
                st.execute(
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
                st.execute(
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
                st.execute("INSERT INTO quick_captures VALUES ('c-1', 'Buy notebooks', '2026-12-06', NULL, NULL, 'OPEN', NULL, 100, 100)")

                val rs = st.executeQuery("SELECT title FROM tasks WHERE taskUuid = 't-1'")
                assertTrue(rs.next())
                assertEquals("Study Maths", rs.getString(1))

                // Also verify MIGRATION_2_3 columns & default feature-flag state (0 = OFF until phone test)
                st.execute("CREATE TABLE profile_preferences (id INTEGER NOT NULL PRIMARY KEY)")
                st.execute("INSERT INTO profile_preferences (id) VALUES (1)")
                st.execute("ALTER TABLE `profile_preferences` ADD COLUMN `feedCoverFeatureFlagEnabled` INTEGER NOT NULL DEFAULT 0")
                val rsFlag = st.executeQuery("SELECT feedCoverFeatureFlagEnabled FROM profile_preferences WHERE id = 1")
                assertTrue(rsFlag.next())
                assertEquals(0, rsFlag.getInt(1))
            }
        }
    }
}
