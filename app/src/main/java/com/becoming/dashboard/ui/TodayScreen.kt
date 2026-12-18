package com.becoming.dashboard.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.automirrored.outlined.Undo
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign

@Composable
internal fun TodayScreen(state: PlannerUiState, vm: PlannerViewModel, show: (Overlay) -> Unit) {
    val routines = state.allHabits.filter { it.habitUuid in state.scheduledTodayHabitUuids }
    val records = state.allCheckIns.filter { it.dayKey == state.todayKey }.associateBy { it.habitUuid }
    val priority = state.priority
    val session = state.activeSession
    var taskActions by remember { mutableStateOf<TaskEntity?>(null) }
    var habitActions by remember { mutableStateOf<HabitEntity?>(null) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = gutters, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Spa, null, Modifier.size(19.dp), tint = colors.primary)
                        Text("Becoming", Modifier.padding(start = 6.dp), style = type.labelLarge, color = colors.primary)
                    }
                    Text(dateLabel(state.todayKey, if (wideText) "EEE, d MMM" else "EEEE, d MMM"), Modifier.semantics { heading() }, style = type.headlineMedium)
                }
                TextButton({
                    vm.shield.startPanic(vm.shield.rules.value.panicMinutes)
                    vm.selectTab(MainTab.SHIELD)
                }) {
                    Text("⚡ Panic", fontWeight = FontWeight.Bold, color = colors.error)
                }
                IconButton({ show(Overlay.Inbox) }) {
                    BadgedBox(badge = { if (state.openInboxCount > 0) Badge(containerColor = colors.primary) {
                        Text(state.openInboxCount.toString(), color = colors.onPrimary)
                    } }) { Icon(Icons.Outlined.Inbox, "Inbox, ${state.openInboxCount} open") }
                }
            }
        }
        item {
            Surface(shape = RoundedCornerShape(26.dp), color = colors.primaryContainer, modifier = Modifier.fillMaxWidth()) {
                Box {
                    Horizon(Modifier.align(Alignment.TopEnd))
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(when {
                            session == null -> "TODAY’S PRIORITY"
                            !session.isActiveOnDevice -> "SESSION SUMMARY"
                            session.state == SessionLifecycleState.PAUSED -> "PAUSED"
                            else -> "IN FOCUS"
                        }, style = type.labelMedium, letterSpacing = 1.5.sp, color = colors.primary)
                        Text(session?.taskTitle ?: session?.presetName ?: priority?.title ?: "What matters most today?",
                            style = type.headlineLarge)
                        if (session != null) {
                            Hint("${session.presetName}  ·  ${timerText(session.focusedElapsedMs)} focused")
                        } else if (priority != null) {
                            val preset = state.setupFor(priority).preset
                            Hint("${preset.name}  ·  ${preset.defaultDurationMinutes} min")
                            priority.resumeNote.ifBlank { priority.minimumStep.orEmpty() }.takeIf { it.isNotBlank() }?.let { Text(it) }
                        }
                        Spacer(Modifier.height(2.dp))
                        when {
                            session != null -> Primary(if (session.isActiveOnDevice) "Resume session" else "Review session",
                                icon = Icons.Outlined.PlayArrow) {
                                if (session.state == SessionLifecycleState.PAUSED) vm.resumeSession()
                                vm.selectTab(MainTab.FOCUS)
                            }
                            priority != null -> Primary("Start focus", icon = Icons.Outlined.PlayArrow) { show(state.setupFor(priority)) }
                            else -> Primary("Set a priority", icon = Icons.Outlined.Add) {
                                show(if (state.activeTasks.isEmpty()) Overlay.Task(priority = true) else Overlay.Priority)
                            }
                        }
                    }
                }
            }
        }
        item {
            OutlinedButton({ show(Overlay.Capture) }, Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, colors.outlineVariant)) {
                Icon(Icons.Outlined.PostAdd, null)
                Text("Quick Capture", Modifier.padding(start = 8.dp))
            }
        }
        item { Section("Routines", "+ Add") { show(Overlay.Routine()) } }
        if (routines.isEmpty()) item {
            Panel { Line("Add a routine", Icons.Outlined.Repeat, "Track a checkmark, minutes or sets.") { show(Overlay.Routine()) } }
        }
        items(routines, key = { it.habitUuid }) { habit ->
            val record = records[habit.habitUuid]
            val done = record?.level == "FULL"
            val measured = !habit.unit.isNullOrBlank()
            Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).clickable(onClickLabel = "Routine options") { habitActions = habit }
                        .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (!wideText) Icon(when {
                            habit.unit?.startsWith("min") == true -> Icons.Outlined.Schedule
                            habit.category == "Fitness" -> Icons.Outlined.FitnessCenter
                            else -> Icons.Outlined.Repeat
                        }, null, Modifier.padding(horizontal = 8.dp).size(21.dp), tint = colors.primary)
                        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                            Text(habit.title, style = type.titleMedium)
                            if (record?.level == "MINIMUM") Hint("Minimum logged")
                        }
                    }
                    if (measured) {
                        val amount = record?.numericValue?.amount() ?: "0"
                        val target = habit.targetValue?.let { " of ${it.amount()}" }.orEmpty()
                        TextButton({ show(Overlay.Log(habit, state.todayKey)) }, Modifier.widthIn(max = 136.dp)
                            .semantics { onClick("Edit ${habit.title} value", null) }) {
                            Text("$amount$target ${habit.unit}", textAlign = TextAlign.Center)
                        }
                    } else {
                        Checkbox(done, {
                            vm.logHabitDirect(habit, state.todayKey, if (it) CheckInLevel.FULL else CheckInLevel.NONE)
                        }, Modifier.semantics { contentDescription = habit.title })
                    }
                }
            }
        }
        item { Section("Tasks", "+ Add") { show(Overlay.Task()) } }
        if (state.activeTasks.isEmpty()) item { Hint("Add a task or turn an Inbox idea into one.") }
        items(state.activeTasks, key = { it.taskUuid }) { task ->
            val status = state.todayTaskEntries[task.taskUuid]?.status
            Line(task.title, if (status == "COMPLETED") Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                when (status) {
                    "COMPLETED" -> "Done"
                    "MINIMUM_DONE" -> "Minimum logged"
                    "POSTPONED" -> "Postponed"
                    else -> if (task == priority) "Priority" else task.minimumStep
                }) { taskActions = task }
        }
        item {
            HorizontalDivider()
            Line("Weekly review", Icons.Outlined.DateRange, "${state.overallStreakDays} day streak") {
                vm.jumpHistoryToToday()
                vm.selectTab(MainTab.HISTORY)
                vm.selectHistorySection("Week")
            }
        }
        if (state.preferences?.onboardingCompleted == false) item {
            Panel {
                Text("Welcome to Becoming", style = type.titleMedium)
                Hint("Your planner works offline. You can enable feed reminders in Settings.")
                TextButton(vm::completeFirstOpenOnboarding) { Text("Got it") }
            }
        }
    }
    taskActions?.let { task ->
        Sheet(task.title, { taskActions = null }) {
            fun status(value: TaskDayStatus) { vm.setTaskStatus(task.taskUuid, value); taskActions = null }
            if (state.todayTaskEntries[task.taskUuid]?.status in listOf("COMPLETED", "POSTPONED")) {
                Line("Reopen", Icons.AutoMirrored.Outlined.Undo) { status(TaskDayStatus.PENDING) }
            } else {
                if (session == null) Line("Start focus", Icons.Outlined.PlayArrow) { taskActions = null; show(state.setupFor(task)) }
                Line("Mark done", Icons.Outlined.Done) { status(TaskDayStatus.COMPLETED) }
                if (!task.minimumStep.isNullOrBlank()) Line("Log minimum", Icons.Outlined.Check, task.minimumStep) { status(TaskDayStatus.MINIMUM_DONE) }
                if (!task.isPriority) Line("Set as priority", Icons.Outlined.Flag) { vm.setPriorityTask(task.taskUuid); taskActions = null }
                Line("Postpone", Icons.Outlined.Schedule) { status(TaskDayStatus.POSTPONED) }
            }
            Line("Edit task", Icons.Outlined.Edit) { taskActions = null; show(Overlay.Task(task)) }
        }
    }
    habitActions?.let { h ->
        Sheet(h.title, { habitActions = null }) {
            if (session == null) Line("Start focus", Icons.Outlined.PlayArrow) {
                val preset = state.presets.find { it.name.equals(h.category, true) }
                    ?: state.presets.firstOrNull { it.presetId == FocusPreset.ID_PERSONAL } ?: state.presets.first()
                habitActions = null
                show(Overlay.Setup(preset, routine = h))
            }
            if (!h.minimumStep.isNullOrBlank()) Line("Log minimum", Icons.Outlined.Check, h.minimumStep) {
                vm.logHabitDirect(h, state.todayKey, CheckInLevel.MINIMUM)
                habitActions = null
            }
            Line("Edit routine", Icons.Outlined.Edit) { habitActions = null; show(Overlay.Routine(h)) }
        }
    }
}

@Composable
private fun Horizon(modifier: Modifier) {
    val ink = colors.primary.copy(alpha = .14f)
    Canvas(modifier.size(150.dp, 94.dp)) {
        val w = size.width
        val h = size.height
        drawCircle(ink, w * .105f, Offset(.70f * w, .30f * h))
        repeat(6) { i ->
            val y = (.47f + i * .074f) * h
            val path = Path().apply {
                moveTo(0f, y)
                cubicTo(w * .34f, y - h * .39f, w * .45f, y + h * .47f, w, y - h * .21f)
            }
            drawPath(path, ink.copy(alpha = .10f - .011f * i), style = Stroke(1.dp.toPx()))
        }
    }
}
