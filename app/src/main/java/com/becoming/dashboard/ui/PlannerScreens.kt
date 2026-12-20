package com.becoming.dashboard.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.becoming.dashboard.data.local.*
import com.becoming.dashboard.domain.*
import com.becoming.dashboard.ui.theme.PlannerTheme

internal sealed interface Overlay {
    data object Capture : Overlay
    data object Inbox : Overlay
    data object Reset : Overlay
    data object Priority : Overlay
    data class Task(val item: TaskEntity? = null, val priority: Boolean = false) : Overlay
    data class Routine(val item: HabitEntity? = null) : Overlay
    data class Log(val habit: HabitEntity, val day: String) : Overlay
    data class Preset(val item: FocusPreset? = null) : Overlay
    data class Setup(val preset: FocusPreset, val task: TaskEntity? = null, val routine: HabitEntity? = null) : Overlay
}

internal val PlannerUiState.priority get() = activeTasks.find {
    it.isPriority && todayTaskEntries[it.taskUuid]?.status !in listOf("COMPLETED", "POSTPONED")
}

internal fun PlannerUiState.setupFor(task: TaskEntity) =
    Overlay.Setup(presets.find { it.presetId == task.preferredPresetId } ?: presets.first(), task)

@Composable
fun PersonalDashboardApp(
    viewModel: PlannerViewModel,
    onPickResourceFile: () -> Unit,
    pickedResourceUri: String?,
    pickedResourceLabel: String?,
    onClearPickedResource: () -> Unit,
    onExportBackup: () -> Unit,
    onImportBackup: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val tab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val snack = remember { SnackbarHostState() }
    val holder = rememberSaveableStateHolder()
    var overlay by remember { mutableStateOf<Overlay?>(null) }
    val show: (Overlay) -> Unit = { overlay = it }
    val close: () -> Unit = {
        if (overlay is Overlay.Setup) onClearPickedResource()
        overlay = null
    }
    BackHandler(tab != MainTab.TODAY && overlay == null) { viewModel.selectTab(MainTab.TODAY) }
    val message = state.message
    LaunchedEffect(message) {
        if (message != null) {
            val result = snack.showSnackbar(
                message.text,
                message.undoActionLabel,
                duration = if (message.onUndo != null) SnackbarDuration.Long else SnackbarDuration.Short
            )
            if (result == SnackbarResult.ActionPerformed) viewModel.triggerUndo() else viewModel.dismissMessage()
        }
    }
    val wind = (overlay as? Overlay.Setup)?.preset?.isWindDown == true || state.useBedtimeDarkTheme
    PlannerTheme(wind) {
        val window = (LocalContext.current as? android.app.Activity)?.window
        val bg = colors.background
        SideEffect {
            if (window != null) {
                window.statusBarColor = bg.toArgb()
                val bars = WindowCompat.getInsetsController(window, window.decorView)
                bars.isAppearanceLightStatusBars = bg.luminance() > .5f
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    window.navigationBarColor = bg.toArgb()
                    bars.isAppearanceLightNavigationBars = bg.luminance() > .5f
                }
            }
        }
        Box(Modifier.fillMaxSize()) {
            Scaffold(
                bottomBar = {
                    Column {
                        SnackbarHost(snack)
                        Surface(color = colors.surface) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .navigationBarsPadding()
                                    .selectableGroup()
                                    .padding(vertical = 6.dp)
                            ) {
                                MainTab.entries.forEach { dest ->
                                    val (title, icon) = when (dest) {
                                        MainTab.TODAY -> "Today" to Icons.Outlined.Today
                                        MainTab.FOCUS -> "Focus" to Icons.Outlined.Timelapse
                                        MainTab.SHIELD -> "Shield" to Icons.Outlined.Shield
                                        MainTab.HISTORY -> "History" to Icons.Outlined.History
                                        MainTab.SETTINGS -> "Settings" to Icons.Outlined.Settings
                                    }
                                    val selected = tab == dest
                                    Column(
                                        Modifier
                                            .weight(1f)
                                            .selectable(selected, role = Role.Tab) { viewModel.selectTab(dest) }
                                            .heightIn(min = 60.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        Box(
                                            Modifier
                                                .size(44.dp, 32.dp)
                                                .background(
                                                    if (selected) colors.primaryContainer else colors.surface,
                                                    CircleShape
                                                ),
                                            Alignment.Center
                                        ) {
                                            Icon(
                                                icon,
                                                if (wideText) title else null,
                                                tint = if (selected) colors.primary else colors.onSurfaceVariant
                                            )
                                        }
                                        if (!wideText) {
                                            Text(
                                                title,
                                                style = type.labelMedium,
                                                maxLines = 1,
                                                textAlign = TextAlign.Center,
                                                color = if (selected) colors.primary else colors.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding)) {
                    holder.SaveableStateProvider(tab.name) {
                        when (tab) {
                            MainTab.TODAY -> TodayScreen(state, viewModel, show)
                            MainTab.FOCUS -> FocusScreen(state, viewModel, show)
                            MainTab.SHIELD -> ShieldScreen(viewModel, state) { show(Overlay.Reset) }
                            MainTab.HISTORY -> HistoryScreen(state, viewModel, show)
                            MainTab.SETTINGS -> SettingsScreen(state, viewModel, show, onExportBackup, onImportBackup)
                        }
                    }
                }
            }

            FloatingShieldPetOverlay(
                store = viewModel.shield,
                modifier = Modifier.align(Alignment.BottomEnd)
            )
        }

        when (val dialog = overlay) {
            null -> Unit
            Overlay.Capture -> Sheet("Quick Capture", close) {
                var text by rememberSaveable { mutableStateOf("") }
                val field = remember { FocusRequester() }
                OutlinedTextField(
                    text,
                    { text = it },
                    Modifier.fillMaxWidth().focusRequester(field),
                    label = { Text("Idea or follow-up") },
                    maxLines = 4
                )
                Primary("Save", text.isNotBlank()) {
                    viewModel.saveQuickCapture(text)
                    close()
                    if (state.activeSession?.isActiveOnDevice == true) viewModel.selectTab(MainTab.FOCUS)
                }
                LaunchedEffect(Unit) { field.requestFocus() }
            }
            Overlay.Inbox -> Sheet("Inbox", close) {
                if (state.openInboxCount == 0) Hint("Your inbox is clear. Ideas you save with Quick Capture appear here.")
                state.quickCaptures.filter { it.status == "OPEN" }.forEach { capture ->
                    key(capture.captureUuid) {
                        Text(capture.text, style = type.titleMedium)
                        Hint(capture.sessionTaskTitle ?: dateLabel(capture.capturedDayKey))
                        @OptIn(ExperimentalLayoutApi::class)
                        FlowRow {
                            TextButton({ viewModel.convertCaptureToTask(capture) }) { Text("Make a task") }
                            TextButton({ viewModel.markCaptureHandled(capture) }) { Text("Mark handled") }
                            TextButton({ viewModel.deleteCapture(capture.captureUuid) }) { Text("Delete", color = colors.error) }
                        }
                        HorizontalDivider()
                    }
                }
            }
            Overlay.Reset -> VoluntaryResetDialog(
                state.priority.takeIf { state.activeSession == null },
                { show(state.setupFor(it)) },
                viewModel::recordDeliberateResetReturn,
                { if (overlay == Overlay.Reset) close() }
            )
            Overlay.Priority -> Sheet("Set a priority", close) {
                state.activeTasks
                    .filter { state.todayTaskEntries[it.taskUuid]?.status !in listOf("COMPLETED", "POSTPONED") }
                    .forEach { task ->
                        Line(task.title, Icons.Outlined.Flag) { viewModel.setPriorityTask(task.taskUuid); close() }
                    }
                Primary("New task", icon = Icons.Outlined.Add) { show(Overlay.Task(priority = true)) }
            }
            is Overlay.Task -> TaskEditorDialog(
                dialog.item,
                state.presets,
                dialog.priority,
                { id, title, step, note, preset, priority ->
                    viewModel.saveTask(id, title, step, note, dialog.item?.resourceUri, dialog.item?.resourceLabel, preset, priority)
                },
                viewModel::archiveTask,
                close
            )
            is Overlay.Routine -> HabitEditorDialog(
                dialog.item,
                { id, title, category, unit, target, step, days ->
                    viewModel.saveHabit(id, title, category, unit, target, dialog.item?.durationMinutes, step, days)
                },
                viewModel::archiveHabit,
                close
            )
            is Overlay.Log -> {
                val h = dialog.habit
                val existing = state.allCheckIns.find { it.habitUuid == h.habitUuid && it.dayKey == dialog.day }
                NumericRoutineLogDialog(
                    h,
                    existing?.numericValue,
                    { viewModel.logHabitDirect(h, dialog.day, CheckInLevel.FULL, it) },
                    if (h.minimumStep.isNullOrBlank()) null else ({ viewModel.logHabitDirect(h, dialog.day, CheckInLevel.MINIMUM) }),
                    { viewModel.logHabitDirect(h, dialog.day, CheckInLevel.NONE) },
                    close
                )
            }
            is Overlay.Preset -> PresetEditorDialog(dialog.item, viewModel::savePreset, close)
            is Overlay.Setup -> SetupSheet(
                dialog,
                state,
                close,
                onPickResourceFile,
                pickedResourceLabel,
                onClearPickedResource
            ) { task, title, minutes ->
                viewModel.startFocusSession(
                    dialog.preset,
                    task?.taskUuid,
                    title,
                    minutes,
                    task?.minimumStep,
                    task?.resumeNote.orEmpty(),
                    pickedResourceUri ?: task?.resourceUri,
                    pickedResourceLabel ?: task?.resourceLabel
                )
                close()
            }
        }
    }
}
