package com.becoming.dashboard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.becoming.dashboard.data.local.HabitEntity
import com.becoming.dashboard.data.local.PlannerRepository
import com.becoming.dashboard.data.local.QuickCaptureEntity
import com.becoming.dashboard.data.local.TaskEntity
import com.becoming.dashboard.domain.CheckInLevel
import com.becoming.dashboard.domain.FocusPreset
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoluntaryResetDialog(
    priorityTask: TaskEntity?,
    onStartMinimumTask: (TaskEntity) -> Unit,
    onReturnConfirmed: (String?) -> Unit,
    onDismiss: () -> Unit
) {
    var breathingSecLeft by remember { mutableIntStateOf(0) }
    var completedBreath by remember { mutableStateOf(false) }
    var selectedReason by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(breathingSecLeft) {
        if (breathingSecLeft > 0) {
            delay(1000L)
            breathingSecLeft -= 1
            if (breathingSecLeft == 0) completedBreath = true
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Voluntary Reset") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (breathingSecLeft > 0) {
                    Text(
                        "Breathe slowly... ${breathingSecLeft}s remaining",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                } else {
                    Text("Pause, take a calm breath, and choose what you want to do next.")
                }

                Button(
                    onClick = { breathingSecLeft = 60 },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Text(if (breathingSecLeft > 0) "Restart 1-min breath" else "Breathe 1 minute")
                }

                if (priorityTask != null) {
                    val minLabel = priorityTask.minimumStep?.let { "Do minimum: $it" }
                        ?: "Open task: ${priorityTask.title}"
                    OutlinedButton(
                        onClick = {
                            onReturnConfirmed(selectedReason)
                            onStartMinimumTask(priorityTask)
                            onDismiss()
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) {
                        Text(minLabel)
                    }
                }

                if (completedBreath || breathingSecLeft == 0) {
                    Text("Optional note (stays local):", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("Tired", "Stuck on step", "Habitual check", "Break").forEach { chip ->
                            FilterChip(
                                selected = selectedReason == chip,
                                onClick = { selectedReason = if (selectedReason == chip) null else chip },
                                label = { Text(chip) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onReturnConfirmed(selectedReason)
                    onDismiss()
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("Continue plan")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Close")
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskEditorDialog(
    initial: TaskEntity?,
    presets: List<FocusPreset>,
    defaultPriority: Boolean,
    onSave: (
        uuid: String?,
        title: String,
        minStep: String?,
        resumeNote: String,
        preferredPresetId: String,
        makePriority: Boolean
    ) -> Unit,
    onArchive: ((String) -> Unit)?,
    onDismiss: () -> Unit
) {
    var title by remember { mutableStateOf(initial?.title ?: "") }
    var minStep by remember { mutableStateOf(initial?.minimumStep ?: "") }
    var resumeNote by remember { mutableStateOf(initial?.resumeNote ?: "") }
    var presetId by remember { mutableStateOf(initial?.preferredPresetId ?: FocusPreset.ID_WORK) }
    var makePriority by remember { mutableStateOf(initial?.isPriority ?: defaultPriority) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "New Task" else "Edit Task") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Task title") },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = minStep,
                    onValueChange = { minStep = it },
                    label = { Text("Small first step (optional)") },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = resumeNote,
                    onValueChange = { resumeNote = it },
                    label = { Text("Resume note") },
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Focus preset", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    presets.forEach { p ->
                        FilterChip(
                            selected = presetId == p.presetId,
                            onClick = { presetId = p.presetId },
                            label = { Text(p.name) }
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = makePriority, onCheckedChange = { makePriority = it })
                    Text("Make today’s priority")
                }
                if (initial != null && onArchive != null) {
                    TextButton(
                        onClick = {
                            onArchive(initial.taskUuid)
                            onDismiss()
                        }
                    ) {
                        Text("Archive task (preserve history)", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = title.isNotBlank(),
                onClick = {
                    if (title.isNotBlank()) {
                        onSave(initial?.taskUuid, title, minStep, resumeNote, presetId, makePriority)
                        onDismiss()
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("Save task")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Cancel")
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HabitEditorDialog(
    initial: HabitEntity?,
    onSave: (
        uuid: String?,
        title: String,
        category: String,
        unit: String?,
        target: Double?,
        minStep: String?,
        days: Set<Int>
    ) -> Unit,
    onArchive: ((String) -> Unit)?,
    onDismiss: () -> Unit
) {
    var title by remember { mutableStateOf(initial?.title ?: "") }
    var category by remember { mutableStateOf(initial?.category ?: "Personal") }
    var unit by remember { mutableStateOf(initial?.unit ?: "") }
    var targetText by remember { mutableStateOf(initial?.targetValue?.let { if (it % 1.0 == 0.0) it.toInt().toString() else it.toString() } ?: "") }
    var minStep by remember { mutableStateOf(initial?.minimumStep ?: "") }
    var selectedDays by remember {
        mutableStateOf(
            initial?.defaultDaysCsv?.let { PlannerRepository.parseDaysCsv(it) }
                ?: setOf(0, 1, 2, 3, 4, 5, 6)
        )
    }

    val dayLabels = listOf(0 to "Sun", 1 to "Mon", 2 to "Tue", 3 to "Wed", 4 to "Thu", 5 to "Fri", 6 to "Sat")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "New Routine" else "Edit Routine") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Routine name") },
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Fitness", "Personal", "Study", "Work").forEach { label ->
                        FilterChip(category == label, { category = label }, { Text(label) })
                    }
                }
                Text("For measured routines, add a unit such as sets or min.", style = type.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = targetText,
                        onValueChange = { targetText = it },
                        label = { Text("Target") },
                        isError = targetText.isNotBlank() && (targetText.toDoubleOrNull() ?: 0.0) <= 0,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = unit,
                        onValueChange = { unit = it },
                        label = { Text("Unit") },
                        isError = targetText.isNotBlank() && unit.isBlank(),
                        modifier = Modifier.weight(1f)
                    )
                }
                OutlinedTextField(
                    value = minStep,
                    onValueChange = { minStep = it },
                    label = { Text("Busy-day minimum (optional)") },
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Scheduled days:", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    dayLabels.forEach { (idx, label) ->
                        FilterChip(
                            selected = selectedDays.contains(idx),
                            onClick = {
                                selectedDays = if (selectedDays.contains(idx) && selectedDays.size > 1) {
                                    selectedDays - idx
                                } else {
                                    selectedDays + idx
                                }
                            },
                            label = { Text(label) }
                        )
                    }
                }
                if (initial != null && onArchive != null) {
                    TextButton(
                        onClick = {
                            onArchive(initial.habitUuid)
                            onDismiss()
                        }
                    ) {
                        Text("Archive routine (preserve history)", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = title.isNotBlank() && (targetText.isBlank() ||
                    (unit.isNotBlank() && targetText.toDoubleOrNull()?.let { it.isFinite() && it > 0 } == true)),
                onClick = {
                    if (title.isNotBlank()) {
                        onSave(
                            initial?.habitUuid,
                            title,
                            category,
                            unit.takeIf { it.isNotBlank() },
                            targetText.toDoubleOrNull(),
                            minStep.takeIf { it.isNotBlank() },
                            selectedDays
                        )
                        onDismiss()
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("Save routine")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Cancel")
            }
        }
    )
}

@Composable
fun NumericRoutineLogDialog(
    habit: HabitEntity,
    currentValue: Double?,
    onLogFull: (Double) -> Unit,
    onLogMinimum: (() -> Unit)?,
    onClear: () -> Unit,
    onDismiss: () -> Unit
) {
    val defaultVal = currentValue ?: habit.targetValue ?: 1.0
    var textVal by remember {
        mutableStateOf(if (defaultVal % 1.0 == 0.0) defaultVal.toInt().toString() else defaultVal.toString())
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Log ${habit.title}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = textVal,
                    onValueChange = { textVal = it },
                    label = { Text("Amount (${habit.unit ?: "units"})") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
                if (onLogMinimum != null && !habit.minimumStep.isNullOrBlank()) {
                    OutlinedButton(
                        onClick = {
                            onLogMinimum()
                            onDismiss()
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) {
                        Text("Log busy-day minimum (${habit.minimumStep})")
                    }
                }
                if (currentValue != null) {
                    TextButton(
                        onClick = {
                            onClear()
                            onDismiss()
                        }
                    ) {
                        Text("Clear entry")
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = textVal.toDoubleOrNull()?.let { it.isFinite() && it > 0 } == true,
                onClick = {
                    val parsed = textVal.toDoubleOrNull()
                    if (parsed != null && parsed.isFinite() && parsed > 0.0) {
                        onLogFull(parsed)
                        onDismiss()
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("Save ${habit.unit ?: "entry"}")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Cancel")
            }
        }
    )
}

@Composable
fun PresetEditorDialog(
    initial: FocusPreset?,
    onSave: (presetId: String?, name: String, durationMins: Int, feedRemindersOn: Boolean, isWindDown: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var durationText by remember { mutableStateOf((initial?.defaultDurationMinutes ?: 25).toString()) }
    var feedRemindersOn by remember { mutableStateOf(initial?.feedRemindersEnabled ?: true) }
    var isWindDown by remember { mutableStateOf(initial?.isWindDown ?: false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Create Custom Preset" else "Customize Preset") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Preset name (e.g. Deep Edit, Reading)") },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = durationText,
                    onValueChange = { durationText = it },
                    label = { Text("Duration (1–360 min)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                Toggle("Feed reminders", feedRemindersOn) { feedRemindersOn = it }
                if (initial == null) Toggle("Wind-down style", isWindDown) { isWindDown = it }
            }
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank() && durationText.toIntOrNull() in 1..360,
                onClick = {
                    val mins = durationText.toIntOrNull()?.coerceIn(1, 360) ?: 25
                    if (name.isNotBlank()) {
                        onSave(initial?.presetId, name, mins, feedRemindersOn, isWindDown)
                        onDismiss()
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("Save preset")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Cancel")
            }
        }
    )
}
