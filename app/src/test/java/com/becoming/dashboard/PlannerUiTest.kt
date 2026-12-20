package com.becoming.dashboard

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.becoming.dashboard.platform.AppRuntimeGraph
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.RuntimeEnvironment
import androidx.test.espresso.Espresso.pressBack
import android.graphics.Bitmap
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlannerUiTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val graph get() = AppRuntimeGraph.get(rule.activity.application)
    private val day get() = graph.dayTracker.todayKey.value

    @org.junit.Before fun initializeJobs() {
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(rule.activity.application)
    }

    // Robolectric resets native SQLite pointers between methods but keeps Kotlin singletons.
    @org.junit.After fun releaseDatabases() {
        val app = graph
        rule.activity.application.getSharedPreferences("shield_local", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        rule.activityRule.scenario.close()
        app.appScope.cancel()
        androidx.work.testing.WorkManagerTestInitHelper.closeWorkDatabase()
        app.database.close()
        app.privateDatabase.close()
        listOf(AppRuntimeGraph::class.java, com.becoming.dashboard.data.local.GuardianDatabase::class.java,
            com.becoming.dashboard.data.local.GuardianPrivateDatabase::class.java).forEach {
            it.getDeclaredField("INSTANCE").apply { isAccessible = true }.set(null, null)
        }
    }

    private fun await(label: String): SemanticsNodeInteraction {
        val matcher = hasText(label) or hasContentDescription(label)
        try {
            rule.waitUntil(5000) { rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        } catch (failure: Throwable) {
            throw AssertionError("Missing $label " + rule.onAllNodes(isRoot()).printToString(), failure)
        }
        return rule.onAllNodes(matcher).onFirst()
    }

    private fun tap(label: String) {
        val node = await(label)
        if (!node.isDisplayed()) node.performScrollTo()
        node.performClick()
        rule.waitForIdle()
    }

    private fun snap(name: String) {
        rule.waitForIdle()
        val dir = File("build/reports/planner").apply { mkdirs() }
        rule.runOnIdle {
            val view = rule.activity.findViewById<android.view.View>(android.R.id.content)
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(bitmap))
            File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun seed() {
        val repo = graph.repository
        val today = day
        runBlocking {
            repo.ensureInitialized()
            repo.saveTask(title = "Edit a reel", makePriority = true, dayKey = today)
            repo.saveHabit(title = "Gym", category = "Fitness", unit = "sets", targetValue = 3.0, effectiveFromDayKey = today)
            val walk = repo.saveHabit(title = "Walk", unit = "min", targetValue = 20.0, effectiveFromDayKey = today)
            repo.logHabitCheckIn(walk.habitUuid, today, com.becoming.dashboard.domain.CheckInLevel.FULL, 12.0)
            repo.saveHabit(title = "Tidy room", effectiveFromDayKey = today)
        }
        await("Start focus")
        if (rule.onAllNodesWithText("12 of 20 min").fetchSemanticsNodes().isEmpty()) {
            rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("12 of 20 min"))
        }
    }

    @Test fun workCaptureAndHistory() {
        seed()
        snap("today")
        tap("Start focus")
        rule.onAllNodesWithText("Start focus").onLast().performClick()
        await("Pause")
        snap("work")
        tap("Quick Capture")
        rule.onNode(hasSetTextAction()).performTextInput("Check music rights")
        tap("Save")
        await("Saved to Inbox")
        tap("Pause")
        tap("Resume")
        tap("Finish")
        tap("Mark task done")
        await("Set a priority")
        tap("History")
        await("Completed tasks")
        await("Focus sessions")
        snap("history")
        tap("Previous day")
        await("Nothing logged yet")
        tap("Jump to today")
        await("Completed tasks")
        pressBack()
        tap("Inbox, 1 open")
        await("Check music rights")
        tap("Make a task")
        await("Your inbox is clear. Ideas you save with Quick Capture appear here.")
    }

    @Test fun protectedPanicRejectsRepositoryImportAndDeletion() {
        val task = runBlocking { graph.repository.saveTask(title = "Keep this task", dayKey = day) }
        graph.shield.update { it.copy(protectPanic = true) }
        graph.shield.startPanic(5)
        runBlocking {
            val repository = graph.repository
            val pendingBefore = repository.dao.getPendingOutbox()
            val backup = """{"tasks":[{"taskUuid":"blocked-import","title":"Injected"}]}"""
            val importFailure = runCatching { repository.importBackupJson(backup, day) }.exceptionOrNull()
            val deleteFailure = runCatching { repository.deleteScopedData(true, true) }.exceptionOrNull()
            org.junit.Assert.assertTrue(importFailure is IllegalStateException)
            org.junit.Assert.assertTrue(deleteFailure is IllegalStateException)
            org.junit.Assert.assertNull(repository.dao.getTask("blocked-import"))
            org.junit.Assert.assertNotNull(repository.dao.getTask(task.taskUuid))
            org.junit.Assert.assertEquals(pendingBefore, repository.dao.getPendingOutbox())
        }
    }

    @Test @Config(qualifiers = "w320dp-h568dp-night-mdpi")
    fun fitnessSmallDarkLargeType() {
        RuntimeEnvironment.setFontScale(1.6f)
        seed()
        snap("small-dark")
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        snap("small-header")
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("0 of 3 sets"))
        tap("0 of 3 sets")
        tap("Save sets")
        await("3 of 3 sets")
        tap("Undo")
        await("0 of 3 sets")
        tap("0 of 3 sets")
        tap("Save sets")
        tap("Focus")
        tap("Fitness")
        tap("Choose task or routine")
        tap("Gym")
        tap("Start focus")
        await("Pause")
        tap("Finish")
        await("Session complete")
        rule.mainClock.advanceTimeBy(500)
        tap("Save where I left off")
        try {
            rule.waitUntil(10000) { rule.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().isNotEmpty() }
        } catch (e: Throwable) {
            throw AssertionError("After fitness save: " + rule.onRoot().printToString(maxDepth = 20), e)
        }
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("3 of 3 sets"))
        await("3 of 3 sets")
        tap("History")
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("3 sets"))
        await("3 sets")
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Fitness · ", substring = true))
    }

    @Test fun studyBackAndSettings() {
        tap("Focus")
        snap("focus")
        tap("Study")
        pressBack()
        tap("Study")
        tap("Start focus")
        await("Pause")
        tap("Quick Capture")
        pressBack()
        await("Pause")
        pressBack()
        await("Resume session")
        tap("Resume session")
        tap("Finish")
        tap("Save where I left off")
        await("Set a priority")
        tap("Settings")
        snap("settings")
        tap("Paired devices")
        await("Pair a device").assertIsNotEnabled()
        pressBack()
        await("Feed rules")
    }

    @Test fun bedtimeGoesToCorrectableLog() {
        tap("Focus")
        tap("Wind-down")
        tap("Start focus")
        await("Going to bed")
        snap("wind-down")
        tap("Going to bed")
        await("Logged bedtime")
        await("Correct time")
    }

    @Test fun shieldPanicAndProtectPanicGuardsSettings() {
        tap("Shield")
        await("Guardian Shield & Auto-Panic")
        // Scroll to Hero Panic Card & start 15m Panic
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Start Panic · 15 min"))
        tap("Start Panic · 15 min")
        await("PANIC SHIELD ACTIVE")
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("End Panic early · 30s wait"))
        tap("End Panic early · 30s wait")
        await("Keep Panic on")
        // Verify Settings -> Privacy & data disables Import backup & Delete data while Protect Panic is active
        tap("Settings")
        tap("Privacy & data")
        await("Import backup").assertIsNotEnabled()
        await("Delete data").assertIsNotEnabled()
    }
}
