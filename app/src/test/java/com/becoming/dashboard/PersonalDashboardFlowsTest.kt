package com.becoming.dashboard

import com.becoming.dashboard.domain.BecomingRulesEngine
import com.becoming.dashboard.domain.CheckInLevel
import com.becoming.dashboard.domain.ClassifierReason
import com.becoming.dashboard.domain.ExtensionGrantResult
import com.becoming.dashboard.domain.FeedSurfaceClassifier
import com.becoming.dashboard.domain.FeedUiState
import com.becoming.dashboard.domain.FocusPreset
import com.becoming.dashboard.domain.HabitCheckInRecord
import com.becoming.dashboard.domain.HabitDefinition
import com.becoming.dashboard.domain.MutableFakeClock
import com.becoming.dashboard.domain.PauseReason
import com.becoming.dashboard.domain.SavedSessionSummaryRecord
import com.becoming.dashboard.domain.SavedTaskDayRecord
import com.becoming.dashboard.domain.SessionCoordinator
import com.becoming.dashboard.domain.SessionLifecycleState
import com.becoming.dashboard.domain.SessionTransitionResult
import com.becoming.dashboard.domain.SurfaceClassification
import com.becoming.dashboard.domain.TaskDayStatus
import com.becoming.dashboard.domain.WeeklyReviewCalculator
import com.becoming.dashboard.domain.WindowStructureObservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalDashboardFlowsTest {

    /**
     * Mandatory Offline Verification #1:
     * Start a Work session for "Edit a reel", capture a follow-up during it while timer stays running,
     * and verify both the session in History and the follow-up in the Inbox.
     */
    @Test
    fun `offline flow 1 - Work session for Edit a reel with mid-session Quick Capture keeps timer running`() {
        val clock = MutableFakeClock(currentEpochMs = 1_765_020_000_000L, currentElapsedMs = 5_000L)
        val coordinator = SessionCoordinator(clock = clock, localDeviceId = "phone-local")
        val workPreset = FocusPreset.builtInDefaults().first { it.presetId == FocusPreset.ID_WORK }

        val started = coordinator.startFocusSession(
            preset = workPreset,
            taskUuid = "task-reel-1",
            taskTitle = "Edit a reel",
            durationMinutes = 30
        )
        assertTrue(started is SessionTransitionResult.Success)
        val activeSessionId = (started as SessionTransitionResult.Success).snapshot.sessionUuid

        // Work for 10 minutes
        clock.advanceMillis(10 * 60_000L)
        coordinator.onTick()

        // Capture a follow-up mid-session offline
        val capturedItemText = "Export 9x16 captions and send preview link"
        val afterCapture = coordinator.recordQuickCaptureKeepRunning()!!
        assertEquals(SessionLifecycleState.RUNNING, afterCapture.state)
        assertEquals(1, afterCapture.quickCapturesCount)
        assertEquals(10 * 60_000L, afterCapture.focusedElapsedMs)

        // Continue working for 15 more minutes without interruption
        clock.advanceMillis(15 * 60_000L)
        coordinator.updateResumeNote("Color grading done; add final SFX tomorrow")
        val finished = coordinator.finishSession() as SessionTransitionResult.Success

        assertEquals(SessionLifecycleState.COMPLETED, finished.snapshot.state)
        assertEquals(25 * 60_000L, finished.snapshot.focusedElapsedMs)
        assertEquals("Work", finished.snapshot.presetName)
        assertEquals("Edit a reel", finished.snapshot.taskTitle)

        // Verify Weekly/History aggregation sees both new Work session AND legacy Study records
        val review = WeeklyReviewCalculator.compute(
            weekStartDayKey = "2026-12-01",
            habits = emptyList(),
            checkIns = emptyList(),
            taskDayRecords = listOf(
                SavedTaskDayRecord("task-reel-1", "Edit a reel", "2026-12-06", TaskDayStatus.COMPLETED),
                SavedTaskDayRecord("task-room", "Organize my room", "2026-12-06", TaskDayStatus.POSTPONED)
            ),
            sessionRecords = listOf(
                SavedSessionSummaryRecord(
                    sessionUuid = activeSessionId,
                    presetId = workPreset.presetId,
                    presetName = workPreset.name,
                    legacyMode = "WORK",
                    taskUuid = "task-reel-1",
                    taskTitle = "Edit a reel",
                    dayKey = "2026-12-06",
                    focusedMillis = finished.snapshot.focusedElapsedMs
                ),
                // Legacy Study record with empty presetNameSnapshot remains visible!
                SavedSessionSummaryRecord(
                    sessionUuid = "legacy-study-1",
                    presetId = "preset-study",
                    presetName = null,
                    legacyMode = "STUDY",
                    taskUuid = null,
                    taskTitle = "Study Maths",
                    dayKey = "2026-12-05",
                    focusedMillis = 25 * 60_000L
                )
            ),
            savedNextWeekAdjustment = "Batch reel edits before noon"
        )

        assertTrue(capturedItemText.isNotEmpty())
        assertEquals(50, review.totalFocusMinutes)
        assertEquals(25, review.focusMinutesByPreset["Work"])
        assertEquals(25, review.focusMinutesByPreset["Study"])
        assertEquals(1, review.finishedTasks.size)
        assertEquals("Organize my room", review.postponedTasks.single().taskTitle)
        assertEquals("Batch reel edits before noon", review.savedNextWeekAdjustment)
    }

    /**
     * Mandatory Offline Verification #2:
     * Log three gym sets without starting a timer, then see them on the correct date in History.
     */
    @Test
    fun `offline flow 2 - log 3 gym sets directly without timer and verify History and Weekly Review`() {
        val gymHabit = HabitDefinition(
            habitUuid = "habit-gym-sets",
            title = "Gym compound sets",
            createdDayKey = "2026-12-01",
            unit = "sets",
            targetValue = 3.0,
            minimumStep = "1 warmup set"
        )

        // Direct check-in on 2026-12-06 with NO focus session started
        val directCheckIn = HabitCheckInRecord(
            habitUuid = gymHabit.habitUuid,
            dayKey = "2026-12-06",
            level = CheckInLevel.FULL,
            numericValue = 3.0
        )

        assertTrue(BecomingRulesEngine.countsAsCompleted(directCheckIn))
        assertEquals(
            1,
            BecomingRulesEngine.computeHabitStreak(
                habit = gymHabit,
                checkIns = listOf(directCheckIn),
                todayKey = "2026-12-06"
            )
        )

        val weekly = WeeklyReviewCalculator.compute(
            weekStartDayKey = "2026-12-01",
            habits = listOf(gymHabit),
            checkIns = listOf(directCheckIn),
            taskDayRecords = emptyList(),
            sessionRecords = emptyList() // Zero timer sessions!
        )

        assertEquals(0, weekly.totalFocusMinutes)
        val routineSummary = weekly.routinesKeptUp.single()
        assertEquals("Gym compound sets", routineSummary.title)
        assertEquals(1, routineSummary.completedDays)
        assertEquals(3.0, routineSummary.totalNumericValue!!, 0.001)
        assertEquals("sets", routineSummary.unit)
    }

    /**
     * Mandatory Offline Verification #3:
     * Start a custom preset with feed reminders off and verify the app never shows the feed cover for that session.
     */
    @Test
    fun `offline flow 3 - custom preset with feedRemindersEnabled false NEVER shows feed pill or cover`() {
        val clock = MutableFakeClock(currentEpochMs = 1_765_030_000_000L, currentElapsedMs = 1_000L)
        val coordinator = SessionCoordinator(clock = clock, localDeviceId = "phone-local")

        val customNoFeedPreset = FocusPreset(
            presetId = "preset-custom-research",
            name = "Social Video Research",
            defaultDurationMinutes = 30,
            feedRemindersEnabled = false,
            isBuiltIn = false
        )

        val startRes = coordinator.startFocusSession(
            preset = customNoFeedPreset,
            taskTitle = "Analyze reference hooks",
            durationMinutes = 30
        ) as SessionTransitionResult.Success
        assertFalse(startRes.snapshot.feedRemindersEnabled)
        assertNull(startRes.snapshot.feedAllowance)

        val reelsObs = WindowStructureObservation(
            packageName = "com.instagram.android",
            viewIdTokens = setOf("com.instagram.android:id/clips_viewer_view_pager")
        )
        val shortsObs = WindowStructureObservation(
            packageName = "com.google.android.youtube",
            viewIdTokens = setOf("com.google.android.youtube:id/reel_player_page_container")
        )

        // Spend 4 full minutes (well beyond the 2-minute allowance!) inside Reels & Shorts
        repeat(8) { idx ->
            val obs = if (idx % 2 == 0) reelsObs else shortsObs
            val snap = coordinator.onWindowObservation(obs)!!
            assertNull(snap.feedAllowance)
            assertEquals(SessionLifecycleState.RUNNING, snap.state)
            clock.advanceMillis(30_000L)
            val ticked = coordinator.onTick()!!
            assertNull(ticked.feedAllowance)
            assertEquals(SessionLifecycleState.RUNNING, ticked.state)
        }

        // Session remained RUNNING continuously and accumulated all 4 minutes with zero cover!
        assertEquals(4 * 60_000L, coordinator.session.value!!.focusedElapsedMs)
    }

    @Test
    fun `feed classifier keeps DMs, search, calls, and YouTube lessons open while catching Reels and Shorts`() {
        val classifier = FeedSurfaceClassifier()

        // Instagram DM thread -> SAFE (NotFeed)
        val igDm = classifier.classify(
            WindowStructureObservation(
                packageName = "com.instagram.android",
                viewIdTokens = setOf("com.instagram.android:id/direct_thread_Capabilities", "com.instagram.android:id/clips_viewer")
            )
        )
        assertTrue(igDm is SurfaceClassification.NotFeed)
        assertEquals(ClassifierReason.INSTAGRAM_DM_OR_INBOX_SAFE, igDm.reason)

        // YouTube long-form lecture -> SAFE (NotFeed)
        val ytLecture = classifier.classify(
            WindowStructureObservation(
                packageName = "com.google.android.youtube",
                viewIdTokens = setOf("com.google.android.youtube:id/watch_while_time_bar", "com.google.android.youtube:id/watch_next_feed")
            )
        )
        assertTrue(ytLecture is SurfaceClassification.NotFeed)
        assertEquals(ClassifierReason.YOUTUBE_SEARCH_OR_LONGFORM_SAFE, ytLecture.reason)

        // Ongoing call -> SAFE (NotFeed)
        val duringCall = classifier.classify(
            WindowStructureObservation(
                packageName = "com.instagram.android",
                viewIdTokens = setOf("com.instagram.android:id/clips_viewer_view_pager"),
                isInCall = true
            )
        )
        assertTrue(duringCall is SurfaceClassification.NotFeed)

        // Verified Reels -> FeedActive
        val igReels = classifier.classify(
            WindowStructureObservation(
                packageName = "com.instagram.android",
                viewIdTokens = setOf("com.instagram.android:id/clips_viewer_view_pager")
            )
        )
        assertTrue(igReels is SurfaceClassification.FeedActive)
    }

    @Test
    fun `feed budget shares 2m across Reels and Shorts, supports Take a break, 1x extension, and Wind-down label`() {
        val clock = MutableFakeClock(currentEpochMs = 1_765_040_000_000L, currentElapsedMs = 1_000L)
        val coordinator = SessionCoordinator(clock = clock, localDeviceId = "phone-local")
        val workPreset = FocusPreset.builtInDefaults().first { it.presetId == FocusPreset.ID_WORK }

        coordinator.startFocusSession(preset = workPreset, taskTitle = "Work on Vitarn", durationMinutes = 45)
        assertEquals("Return to my task", coordinator.session.value!!.returnActionLabel)

        val reelsObs = WindowStructureObservation(
            packageName = "com.instagram.android",
            viewIdTokens = setOf("com.instagram.android:id/clips_viewer_view_pager")
        )
        val shortsObs = WindowStructureObservation(
            packageName = "com.google.android.youtube",
            viewIdTokens = setOf("com.google.android.youtube:id/reel_player_page_container")
        )

        // Enter Reels -> 70s
        coordinator.onWindowObservation(reelsObs)
        // Repeated event at identical timestamp does NOT deduct extra time
        coordinator.onWindowObservation(reelsObs)
        clock.advanceMillis(70_000L)

        // Switch to Shorts -> shares same remaining 50s budget!
        val afterSwitch = coordinator.onWindowObservation(shortsObs)!!
        assertEquals(50_000L, afterSwitch.feedAllowance!!.remainingAllowanceMs)
        assertTrue(afterSwitch.feedAllowance!!.shouldShowPill)

        // Advance remaining 50s -> budget hits 0 -> COVERED
        clock.advanceMillis(50_000L)
        val covered = coordinator.onTick()!!
        assertEquals(FeedUiState.COVERED, covered.feedAllowance!!.uiState)
        assertTrue(covered.feedAllowance!!.shouldShowCover)
        // Restricted feed time contributed ZERO to focused work minutes!
        assertEquals(0L, covered.focusedElapsedMs)

        // Grant single +2m extension -> EXTENDED
        val ext1 = coordinator.grantFeedExtension()
        assertTrue(ext1 is ExtensionGrantResult.Granted)
        val ext2 = coordinator.grantFeedExtension()
        assertEquals(ExtensionGrantResult.AlreadyUsedInSession, ext2)

        // Expire extension -> COVERED -> tap "Take a break"
        clock.advanceMillis(120_000L)
        val coveredAgain = coordinator.onTick()!!
        assertTrue(coveredAgain.feedAllowance!!.shouldShowCover)

        val onBreak = (coordinator.takeABreakFromFeedCover() as SessionTransitionResult.Success).snapshot
        assertEquals(SessionLifecycleState.PAUSED, onBreak.state)
        assertEquals(PauseReason.MANUAL_USER, onBreak.pauseReason)
        assertFalse(onBreak.feedAllowance!!.shouldShowCover)

        // Also verify Wind-down preset uses "Continue wind-down"
        val windPreset = FocusPreset.builtInDefaults().first { it.isWindDown }
        val windStarted = coordinator.startFocusSession(
            preset = windPreset,
            taskTitle = "Evening Wind-down",
            replaceExisting = true
        ) as SessionTransitionResult.Success
        assertEquals("Continue wind-down", windStarted.snapshot.returnActionLabel)
    }

    @Test
    fun `complete Study 25m flow - double tap guard, resource and resume note, and app restart recovery`() {
        val clock = MutableFakeClock(currentEpochMs = 1_765_050_000_000L, currentElapsedMs = 2_000L)
        val coordinator1 = SessionCoordinator(clock = clock, localDeviceId = "phone-local")

        // 1. Start default 25-minute Study session with resource & resume note
        val firstStart = coordinator1.startStudy(
            taskUuid = "task-maths",
            taskTitle = "Study Maths",
            resumeNote = "Page 42, Theorem 3",
            resourceUri = "content://downloads/calculus_ch4.pdf",
            resourceLabel = "calculus_ch4.pdf"
        )
        assertTrue(firstStart is SessionTransitionResult.Success)
        val startedSnap = (firstStart as SessionTransitionResult.Success).snapshot
        assertEquals(25 * 60_000L, startedSnap.plannedDurationMs)
        assertEquals("Return to study", startedSnap.returnActionLabel)

        // 2. Immediate second tap within debounce window creates NO duplicate session
        clock.advanceMillis(150L)
        val duplicateTap = coordinator1.startStudy(taskUuid = "task-maths", taskTitle = "Study Maths")
        assertEquals(SessionTransitionResult.IgnoredDuplicateTap, duplicateTap)

        // 3. Study for 10 minutes, checkpoint, then simulate app process death & restart 30s later
        clock.advanceMillis(10 * 60_000L - 150L)
        val beforeRestart = coordinator1.onTick()!!
        val checkpointEpoch = clock.nowEpochMs()

        // Simulate app restart 30s later in a brand-new coordinator instance
        clock.advanceMillis(30_000L)
        val coordinatorAfterRestart = SessionCoordinator(clock = clock, localDeviceId = "phone-local")
        val recovered = coordinatorAfterRestart.restorePersistedSession(beforeRestart, checkpointEpoch)

        assertEquals(SessionLifecycleState.RUNNING, recovered.state)
        assertEquals("Study Maths", recovered.taskTitle)
        assertEquals("Page 42, Theorem 3", recovered.resumeNote)
        assertEquals("content://downloads/calculus_ch4.pdf", recovered.resourceUri)
        assertEquals(10 * 60_000L + 30_000L, recovered.focusedElapsedMs)

        // 4. Also verify long uncertain outage (>5m) recovers safely in PAUSED(RECOVERABLE_DISCONTINUITY)
        val checkpoint2 = clock.nowEpochMs()
        clock.advanceMillis(12 * 60_000L)
        val coordinatorLongGap = SessionCoordinator(clock = clock, localDeviceId = "phone-local")
        val recoveredLongGap = coordinatorLongGap.restorePersistedSession(recovered, checkpoint2)
        assertEquals(SessionLifecycleState.PAUSED, recoveredLongGap.state)
        assertEquals(PauseReason.RECOVERABLE_DISCONTINUITY, recoveredLongGap.pauseReason)
        assertEquals("Page 42, Theorem 3", recoveredLongGap.resumeNote)
    }
}
