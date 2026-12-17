package com.becoming.dashboard.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.MenuBook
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
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign

internal fun feedStatus(presetEnabled: Boolean, state: PlannerUiState): String = when {
    !presetEnabled -> "Off for this preset"
    state.preferences?.enabledFeedsCsv.isNullOrBlank() -> "Off · No feeds selected"
    !state.isFeedAccessibilityEnabled -> "Off · Accessibility access needed"
    state.preferences?.shadowFeedMode == true -> "Off · Observation only"
    state.preferences?.feedCoverFeatureFlagEnabled == true -> "On · Countdown and cover"
    else -> "On · Countdown only"
}

@Composable
internal fun SetupSheet(setup: Overlay.Setup, state: PlannerUiState, close: () -> Unit, pick: () -> Unit,
    file: String?, clear: () -> Unit, start: (TaskEntity?, String, Int) -> Unit) {
    val preset = setup.preset
    var task by remember { mutableStateOf(setup.task) }
    var routine by remember { mutableStateOf(setup.routine) }
    var title by rememberSaveable { mutableStateOf("") }
    var duration by rememberSaveable { mutableStateOf((routine?.durationMinutes ?: preset.defaultDurationMinutes).toString()) }
    var choosing by remember { mutableStateOf(false) }
    Sheet(preset.name, close) {
        val minutes = duration.toIntOrNull()
        val selected = task?.title ?: routine?.title
        Line(selected ?: "Choose task or routine", Icons.AutoMirrored.Outlined.List,
            if (routine != null) "Timer only · Log progress on Today" else task?.resumeNote?.takeIf { it.isNotBlank() }) {
            choosing = !choosing
        }
        if (choosing) {
            if (selected != null) TextButton({ task = null; routine = null; choosing = false }) { Text("Use a session title") }
            val tasks = state.activeTasks.filter { state.todayTaskEntries[it.taskUuid]?.status !in listOf("COMPLETED", "POSTPONED") }
            val habits = state.allHabits.filter { it.archivedDayKey == null || it.archivedDayKey > state.todayKey }
            if (tasks.isEmpty() && habits.isEmpty()) Hint("Add tasks and routines on Today, or type a session title below.")
            tasks.forEach { t ->
                Line(t.title, Icons.Outlined.CheckCircle, "Task") { task = t; routine = null; choosing = false }
            }
            habits.forEach { h ->
                Line(h.title, Icons.Outlined.Repeat, "Routine") { routine = h; task = null; choosing = false }
            }
        }
        if (selected == null) OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(),
            label = { Text("Session title (optional)") }, placeholder = { Text(preset.name) })
        OutlinedTextField(duration, { duration = it.filter(Char::isDigit).take(3) }, Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true,
            label = { Text("Duration in minutes") }, isError = minutes !in 1..480)
        if (minutes !in 1..480) Hint("Choose 1 to 480 minutes.")
        Text("Feed reminders", style = type.titleMedium)
        Hint(feedStatus(preset.feedRemindersEnabled, state))
        if (file != null) TextButton(clear) { Text("Remove $file") }
        else TextButton(pick) { Text(task?.resourceLabel ?: "Attach a file") }
        Primary("Start focus", minutes in 1..480 && state.activeSession == null, Icons.Outlined.PlayArrow) {
            start(task, selected ?: title.ifBlank { preset.name }, minutes!!)
        }
    }
}

@Composable
internal fun FocusScreen(state: PlannerUiState, vm: PlannerViewModel, show: (Overlay) -> Unit) {
    val active = state.activeSession
    var shield by remember { mutableStateOf(false) }
    val phase = when {
        active == null -> "choose"
        active.isActiveOnDevice -> "timer"
        else -> "summary"
    }
    Crossfade(phase, animationSpec = tween(180), label = "Session") { screen ->
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(gutters),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (screen == "choose") {
                PageTitle("Focus")
                Hint("Choose a preset to set up your session.")
                Panel {
                    state.presets.forEach { p ->
                        val icon = when (p.presetId) {
                            FocusPreset.ID_STUDY -> Icons.AutoMirrored.Outlined.MenuBook
                            FocusPreset.ID_WORK -> Icons.Outlined.WorkOutline
                            FocusPreset.ID_FITNESS -> Icons.Outlined.FitnessCenter
                            FocusPreset.ID_PERSONAL -> Icons.Outlined.PersonOutline
                            else -> if (p.isWindDown) Icons.Outlined.DarkMode else Icons.Outlined.Timelapse
                        }
                        Line(p.name, icon, "${p.defaultDurationMinutes} min") {
                            show(Overlay.Setup(p, state.priority?.takeIf { it.preferredPresetId == p.presetId }))
                        }
                    }
                    HorizontalDivider()
                    Line("Add preset", Icons.Outlined.Add) { show(Overlay.Preset()) }
                }
            } else if (active != null && screen == phase) {
                key(active.sessionUuid) {
                    if (screen == "summary") Summary(active, vm)
                    else Timer(active, vm, show)
                }
            }
            if (screen != "summary") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton({ shield = true }, Modifier.weight(1f)) {
                        Icon(Icons.Outlined.Shield, null)
                        Text("Shield", Modifier.padding(start = 6.dp))
                    }
                    TextButton({ show(Overlay.Reset) }, Modifier.weight(1f)) {
                        Icon(Icons.Outlined.Spa, null)
                        Text("Reset", Modifier.padding(start = 6.dp))
                    }
                }
            }
        }
    }
    if (shield) Sheet("Shield", { shield = false }) {
        Text("Feed reminders", style = type.titleMedium)
        Hint("Reels and Shorts share two minutes per session. Only selected feeds count.")
        active?.let { Hint(feedStatus(it.feedRemindersEnabled, state)) }
        FeedRules(state, vm)
        Hint("The older Shield blocker is unavailable in this Android version.")
    }
}

@Composable
private fun Timer(s: ActiveSessionSnapshot, vm: PlannerViewModel, show: (Overlay) -> Unit) {
    val paused = s.state == SessionLifecycleState.PAUSED
    var note by rememberSaveable { mutableStateOf(false) }
    var tools by remember { mutableStateOf(false) }
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(s.presetName, Modifier.weight(1f), color = colors.primary, style = type.titleMedium)
        IconButton({ tools = true }) { Icon(Icons.Outlined.MoreHoriz, "Session options") }
    }
    Text(s.taskTitle ?: s.presetName, Modifier.fillMaxWidth().semantics { heading() },
        textAlign = TextAlign.Center, style = type.headlineLarge)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
        val diameter = minOf(maxWidth, 260.dp)
        val time = timerText(s.remainingFocusMs + 999)
        val size = with(LocalDensity.current) { minOf(64.sp.toPx(), diameter.toPx() / (time.length * .68f)).toSp() }
        CircularProgressIndicator(progress = { (s.focusedElapsedMs.toFloat() / s.plannedDurationMs.coerceAtLeast(1L)).coerceIn(0f, 1f) },
            modifier = Modifier.size(diameter).clearAndSetSemantics { }, strokeWidth = 6.dp, trackColor = colors.primaryContainer)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(time, fontSize = size, lineHeight = size * 1.12f, fontWeight = FontWeight.Light,
                modifier = Modifier.clearAndSetSemantics {
                    contentDescription = "${time.substringBefore(':')} minutes ${time.substringAfter(':')} seconds left"
                })
            Hint(if (paused) "Paused" else "Remaining")
        }
    }
    if (s.isWindDown) Primary("Going to bed", icon = Icons.Outlined.DarkMode) { vm.logGoingToBedNow() }
    val pause = if (paused) "Resume" else "Pause"
    val change = if (paused) vm::resumeSession else vm::pauseSession
    if (!s.isWindDown) Primary(pause, icon = if (paused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause) { change() }
    else OutlinedButton(change, Modifier.fillMaxWidth()) { Text(pause) }
    OutlinedButton(vm::finishSessionToSummary, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Finish") }
    Line("Quick Capture", Icons.Outlined.PostAdd) { show(Overlay.Capture) }
    Line("Edit resume note", Icons.Outlined.Edit, s.resumeNote.takeIf { it.isNotBlank() }) { note = true }
    if (note) Sheet("Resume note", { note = false }) {
        var draft by rememberSaveable { mutableStateOf(s.resumeNote) }
        OutlinedTextField(draft, { draft = it }, Modifier.fillMaxWidth(), label = { Text("Where I left off") })
        Primary("Save") { vm.updateSessionResumeNote(draft); note = false }
    }
    if (tools) Sheet("Session options", { tools = false }) {
        var confirm by remember { mutableStateOf(false) }
        s.resourceUri?.let { uri ->
            Line(s.resourceLabel ?: "Open file", Icons.Outlined.Attachment) {
                tools = false
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                    .onFailure { vm.reportActionMessage("Couldn’t open this file.", true) }
            }
        }
        listOf(Triple("ChatGPT", "com.openai.chatgpt", "https://chatgpt.com"),
            Triple("Claude", "com.anthropic.claude", "https://claude.ai")).forEach { (label, pkg, url) ->
            Line(label, Icons.AutoMirrored.Outlined.OpenInNew) {
                tools = false
                if (!launchAppOrWeb(context, pkg, url)) vm.reportActionMessage("Couldn’t open $label.", true)
            }
        }
        TextButton({ if (confirm) vm.endSessionEarlyConfirmed() else confirm = true }) {
            Text(if (confirm) "Confirm end session" else "End session early", color = colors.error)
        }
    }
}

@Composable
private fun Summary(s: ActiveSessionSnapshot, vm: PlannerViewModel) {
    var note by rememberSaveable { mutableStateOf(s.resumeNote) }
    if (s.loggedBedtimeEpochMs != null || s.state == SessionLifecycleState.ENDED) {
        Hint("Saving…")
        return
    }
    PageTitle("Session complete")
    Panel {
        Text(s.taskTitle ?: s.presetName, style = type.titleLarge)
        Text(timerText(s.focusedElapsedMs), style = type.displayMedium, color = colors.primary)
        Hint("Actual focus time · ${timerText(s.pausedElapsedMs)} paused")
    }
    OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(), label = { Text("Where I left off") })
    if (s.taskUuid != null) Primary("Mark task done", icon = Icons.Outlined.Done) { vm.saveSummaryAndClose(true, note) }
    if (s.taskUuid == null) Primary("Save where I left off") { vm.saveSummaryAndClose(false, note) }
    else OutlinedButton({ vm.saveSummaryAndClose(false, note) }, Modifier.fillMaxWidth()) { Text("Save where I left off") }
    TextButton({ vm.saveSummaryAndClose(false, note, true) }) { Text("Continue for 10 minutes") }
}

private fun launchAppOrWeb(context: Context, packageName: String, fallbackHttpsUrl: String): Boolean {
    val pm = context.packageManager
    val launchIntent = pm.getLaunchIntentForPackage(packageName)
    if (launchIntent != null) {
        val ok = runCatching {
            context.startActivity(launchIntent)
            true
        }.getOrDefault(false)
        if (ok) return true
    }
    return runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(fallbackHttpsUrl)))
        true
    }.getOrDefault(false)
}
