package com.becoming.dashboard.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import com.becoming.dashboard.data.local.*
import com.becoming.dashboard.domain.*
import android.app.TimePickerDialog
import android.content.Intent
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.becoming.dashboard.ui.legacy.LegacyBecomingActivity
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import androidx.compose.ui.text.style.TextAlign

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HistoryScreen(state: PlannerUiState, vm: PlannerViewModel, show: (Overlay) -> Unit) {
    val section by vm.historySection.collectAsStateWithLifecycle()
    val day = state.selectedHistoryDayKey
    val week = section == "Week"
    val step = if (week) 7L else 1L
    val monday = LocalDate.parse(day).with(java.time.DayOfWeek.MONDAY)
    val range = if (week) dateLabel(monday.toString(), "d MMM") + " – " +
        dateLabel(monday.plusDays(6).toString(), "d MMM yyyy") else dateLabel(day, "EEE, d MMM yyyy")
    val context = LocalContext.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = gutters, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { PageTitle("History") }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Day", "Week", "Journal").forEach { label ->
                    FilterChip(section == label, { vm.selectHistorySection(label) }, { Text(label) },
                        modifier = Modifier.heightIn(min = 48.dp))
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ vm.stepHistoryDate(-step) }) { Icon(Icons.Outlined.ChevronLeft, if (week) "Previous week" else "Previous day") }
                Text(range, Modifier.weight(1f), textAlign = TextAlign.Center, style = type.titleMedium)
                IconButton({ vm.stepHistoryDate(step) }, enabled = if (week) monday.plusDays(7).toString() <= state.todayKey else day < state.todayKey) {
                    Icon(Icons.Outlined.ChevronRight, if (week) "Next week" else "Next day")
                }
            }
            if (day != state.todayKey) TextButton(vm::jumpHistoryToToday) { Text("Jump to today") }
        }
        when (section) {
            "Day" -> {
                val tasks = state.historyTasks.filter { it.status == "COMPLETED" || it.status == "MINIMUM_DONE" }
                val logs = state.allCheckIns.filter { it.dayKey == day && it.level != "NONE" }
                val sessions = state.focusSessions.filter { it.primaryDayKey == day && it.endState in listOf("COMPLETED", "ENDED") }
                val bed = state.bedtimeEntries.find { it.nightKey == day }
                val logged = bed?.loggedBedtimeEpochMs
                if (logged != null) item {
                    val time = Instant.ofEpochMilli(logged).atZone(DayCalendarEngine.parseZoneOrDefault(bed.timeZoneId))
                    Panel {
                        Text("Logged bedtime", style = type.titleLarge)
                        Text(time.format(DateTimeFormatter.ofPattern("HH:mm · d MMM")), style = type.headlineMedium)
                        TextButton({
                            TimePickerDialog(context, { _, h, m -> vm.correctLoggedBedtime(day, h, m) },
                                time.hour, time.minute, true).show()
                        }) { Text("Correct time") }
                    }
                }
                if (tasks.isEmpty() && logs.isEmpty() && sessions.isEmpty() && logged == null) item {
                    Panel {
                        Text("Nothing logged yet", style = type.titleLarge)
                        Hint("Finished tasks, routine logs, focus sessions and bedtimes will appear here.")
                    }
                }
                if (tasks.isNotEmpty()) item {
                    Panel {
                        Text("Completed tasks", style = type.titleLarge)
                        tasks.forEach { Text(it.taskTitleSnapshot + if (it.status == "MINIMUM_DONE") " · Minimum" else "") }
                    }
                }
                if (sessions.isNotEmpty()) item { Section("Focus sessions") }
                items(sessions, key = { it.sessionUuid }) { s ->
                    Panel {
                        Text(s.taskTitleSnapshot, style = type.titleMedium)
                        Hint("${FocusPreset.resolveDisplayLabel(s.presetNameSnapshot, s.mode)} · ${timerText(s.focusedDurationMs)} focused")
                        if (s.resumeNoteSnapshot.isNotBlank()) Text(s.resumeNoteSnapshot)
                    }
                }
                if (logs.isNotEmpty()) item {
                    Panel {
                        Text("Routine logs", style = type.titleLarge)
                        logs.forEach { rec ->
                            val habit = state.allHabits.find { it.habitUuid == rec.habitUuid }
                            val value = rec.numericValue?.let { "${it.amount()} ${habit?.unit.orEmpty()}" }
                                ?: if (rec.level == "MINIMUM") "Minimum" else "Done"
                            if (habit == null) Text("Archived routine · $value")
                            else Line(habit.title, Icons.Outlined.Done, value) {
                                if (habit.unit.isNullOrBlank()) vm.logHabitDirect(habit, day, CheckInLevel.NONE)
                                else show(Overlay.Log(habit, day))
                            }
                        }
                    }
                }
                item {
                    var expand by remember(day) { mutableStateOf(false) }
                    val missing = state.allHabits.filter { it.createdDayKey <= day &&
                        (it.archivedDayKey == null || it.archivedDayKey > day) && logs.none { log -> log.habitUuid == it.habitUuid } }
                    if (missing.isNotEmpty()) TextButton({ expand = !expand }) { Text(if (expand) "Close" else "Add a missed log") }
                    if (expand) missing.forEach { h ->
                        Line(h.title, Icons.Outlined.Add) {
                            if (h.unit.isNullOrBlank()) vm.logHabitDirect(h, day, CheckInLevel.FULL)
                            else show(Overlay.Log(h, day))
                        }
                    }
                }
            }
            "Week" -> item {
                val review = state.weeklyReview
                if (review == null || review.weekStartDayKey != monday.toString()) Hint("Loading this week…")
                else WeekReview(review, vm)
            }
            else -> item { Journal(day, state, vm) }
        }
    }
}

@Composable
private fun WeekReview(review: WeeklyReviewSummary, vm: PlannerViewModel) {
    var adjustment by rememberSaveable(review.weekStartDayKey, review.savedNextWeekAdjustment) {
        mutableStateOf(review.savedNextWeekAdjustment.orEmpty())
    }
    Panel {
        Text("${review.totalFocusMinutes} min focused", style = type.headlineMedium)
        review.focusMinutesByPreset.forEach { (name, minutes) -> Hint("$name · $minutes min") }
        Section("Tasks finished")
        if (review.finishedTasks.isEmpty()) Hint("No tasks finished this week.")
        review.finishedTasks.forEach { Text("${it.taskTitle} · ${dateLabel(it.dayKey, "EEE")}") }
        Section("Routines")
        if (review.routinesKeptUp.isEmpty()) Hint("No routines scheduled this week.")
        review.routinesKeptUp.forEach { r ->
            Text("${r.title} · ${r.completedDays} of ${r.scheduledDays} days" +
                (r.totalNumericValue?.let { " · ${it.amount()} ${r.unit.orEmpty()}" } ?: ""))
        }
        if (review.postponedTasks.isNotEmpty()) Section("Postponed")
        review.postponedTasks.forEach { Text(it.taskTitle) }
        OutlinedTextField(adjustment, { adjustment = it }, Modifier.fillMaxWidth(), label = { Text("One change for next week") })
        Primary("Save adjustment") { vm.saveWeeklyNextAdjustment(review.weekStartDayKey, adjustment) }
    }
}

@Composable
private fun Journal(day: String, state: PlannerUiState, vm: PlannerViewModel) {
    val saved = state.journals.find { it.dayKey == day }
    val context = LocalContext.current
    key(day, saved) {
        var summary by rememberSaveable { mutableStateOf(saved?.daySummary.orEmpty()) }
        var well by rememberSaveable { mutableStateOf(saved?.wentWell.orEmpty()) }
        var next by rememberSaveable { mutableStateOf(saved?.tomorrowImprovement.orEmpty()) }
        Panel {
            Text("Private reflection", style = type.titleLarge)
            Hint("Stored only on this device.")
            OutlinedTextField(summary, { summary = it }, Modifier.fillMaxWidth(), label = { Text("How did today go?") })
            OutlinedTextField(well, { well = it }, Modifier.fillMaxWidth(), label = { Text("What went well?") })
            OutlinedTextField(next, { next = it }, Modifier.fillMaxWidth(), label = { Text("One step for tomorrow") })
            Primary("Save reflection") { vm.saveJournal(day, summary, well, next, saved?.mood ?: 3) }
            if (saved != null) TextButton({ vm.deleteJournal(day) }) { Text("Delete reflection", color = colors.error) }
            state.voiceReflections.filter { it.dayKey == day }.forEach { Hint(it.note.ifBlank { "Voice note" } + " · Playback unavailable") }
            Line("Becoming archive", Icons.Outlined.Inventory2, "Read-only") {
                context.startActivity(Intent(context, LegacyBecomingActivity::class.java))
            }
        }
    }
}
