// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.editor.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.tasks.domain.DueReminder
import com.lavacrafter.notes.tasks.domain.TaskReminder
import com.lavacrafter.notes.tasks.domain.TaskTime
import com.lavacrafter.notes.tasks.editor.EditorReminder
import com.lavacrafter.notes.tasks.editor.TaskEditValues
import com.lavacrafter.notes.tasks.editor.withReminder
import com.lavacrafter.notes.tasks.editor.withoutReminder
import com.lavacrafter.notes.ui.design.component.LavaDialog
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID

private val REMINDER_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

internal fun formatReminderTime(utcMillis: Long, time: TaskTime): String =
    Instant.ofEpochMilli(utcMillis).atZone(time.zone()).format(REMINDER_TIME)

/** A new reminder starts at the next full hour after the one now. */
internal fun defaultReminderTime(time: TaskTime): LocalDateTime =
    Instant.ofEpochMilli(time.now()).atZone(time.zone()).toLocalDateTime().truncatedTo(ChronoUnit.HOURS).plusHours(1)

/** Whether the form has a due date; the due reminder choice only shows then. */
internal fun TaskEditValues.hasDue(): Boolean =
    if (dueDateInput != null || dueTimeInput != null) !dueDateInput.isNullOrBlank() else dueAtUtcMillis != null

private fun TaskEditValues.dueIsDateOnly(): Boolean =
    if (dueDateInput != null || dueTimeInput != null) dueTimeInput.isNullOrBlank() else dueDateOnly

@Composable
internal fun dueReminderLeadLabel(minutes: Int): String = when {
    minutes == DueReminder.OFF -> stringResource(R.string.task_reminder_due_off)
    minutes == 0 -> stringResource(R.string.task_reminder_lead_at_due)
    minutes % (24 * 60) == 0 -> pluralStringResource(R.plurals.task_reminder_lead_days, minutes / (24 * 60), minutes / (24 * 60))
    minutes % 60 == 0 -> pluralStringResource(R.plurals.task_reminder_lead_hours, minutes / 60, minutes / 60)
    else -> pluralStringResource(R.plurals.task_reminder_lead_minutes, minutes, minutes)
}

/**
 * The task's own due reminder: follow the app setting, off, or one of the offered leads.
 * [appLeadMinutes] is the app setting ([DueReminder.OFF] when it is off), or null when unknown.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TaskDueReminderInput(value: TaskEditValues, enabled: Boolean, appLeadMinutes: Int?,
    onEdit: ((TaskEditValues) -> TaskEditValues) -> Unit) {
    Text(stringResource(R.string.task_reminder_due_title), style = MaterialTheme.typography.titleMedium)
    val current = value.dueReminderLeadMinutes
    // A lead this editor does not offer (from a backup or a later version) stays visible and selected.
    val leads = DueReminder.LEADS + listOfNotNull(current?.takeIf { it != DueReminder.OFF && it !in DueReminder.LEADS })
    @Composable fun choice(lead: Int?, label: String, tag: String) = FilterChip(
        selected = current == lead, onClick = { onEdit { it.copy(dueReminderLeadMinutes = lead) } }, enabled = enabled,
        label = { Text(label) }, modifier = Modifier.testTag("task-editor-due-reminder:$tag"),
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        choice(null, if (appLeadMinutes == null) stringResource(R.string.task_reminder_due_default)
            else stringResource(R.string.task_reminder_due_default_value, dueReminderLeadLabel(appLeadMinutes)), "default")
        choice(DueReminder.OFF, stringResource(R.string.task_reminder_due_off), "off")
        leads.forEach { choice(it, dueReminderLeadLabel(it), it.toString()) }
    }
    if (value.dueIsDateOnly()) Text(stringResource(R.string.task_reminder_date_only_hint),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The reminders the user set on the task, each with a time and an optional message. */
@Composable
internal fun TaskRemindersInput(value: TaskEditValues, time: TaskTime, enabled: Boolean,
    onEdit: ((TaskEditValues) -> TaskEditValues) -> Unit) {
    var editing by remember { mutableStateOf<EditorReminder?>(null) }
    var adding by remember { mutableStateOf(false) }
    Text(stringResource(R.string.task_reminders_title), style = MaterialTheme.typography.titleMedium)
    val now = time.now()
    value.reminders.forEach { reminder ->
        Row(Modifier.fillMaxWidth().testTag("task-editor-reminder:${reminder.id}"), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(formatReminderTime(reminder.atUtcMillis, time) +
                    if (reminder.atUtcMillis <= now) " · " + stringResource(R.string.task_reminder_passed) else "")
                Text(reminder.message.ifBlank { stringResource(R.string.task_reminder_shows_title) },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(enabled = enabled, onClick = { editing = reminder },
                modifier = Modifier.testTag("task-editor-reminder-edit:${reminder.id}")) { Text(stringResource(R.string.task_editor_edit)) }
            TextButton(enabled = enabled, onClick = { onEdit { it.withoutReminder(reminder.id) } },
                modifier = Modifier.testTag("task-editor-reminder-remove:${reminder.id}")) { Text(stringResource(R.string.task_editor_remove)) }
        }
    }
    OutlinedButton(enabled = enabled, onClick = { adding = true }, modifier = Modifier.testTag("task-editor-action-add-reminder")) {
        Text(stringResource(R.string.task_reminders_add))
    }
    if (adding || editing != null) {
        val initial = editing
        TaskReminderDialog(initial, value.title, time, onDismiss = { adding = false; editing = null }) { at, message ->
            onEdit { it.withReminder(EditorReminder(initial?.id ?: UUID.randomUUID().toString(), at, message)) }
            adding = false; editing = null
        }
    }
}

/** One line for the task summary: how many reminders and when the next one is. */
@Composable
internal fun TaskReminderSummary(reminders: List<EditorReminder>, time: TaskTime, modifier: Modifier = Modifier) {
    if (reminders.isEmpty()) return
    val next = reminders.filter { it.atUtcMillis > time.now() }.minByOrNull { it.atUtcMillis }
    Text(if (next != null) pluralStringResource(R.plurals.task_reminder_summary_next, reminders.size, reminders.size,
            formatReminderTime(next.atUtcMillis, time))
        else pluralStringResource(R.plurals.task_reminder_summary_passed, reminders.size, reminders.size),
        style = MaterialTheme.typography.bodyMedium, modifier = modifier)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TaskReminderDialog(initial: EditorReminder?, taskTitle: String, time: TaskTime, onDismiss: () -> Unit,
    onConfirm: (Long, String) -> Unit) {
    val zone = time.zone()
    val start = remember(initial) {
        initial?.let { Instant.ofEpochMilli(it.atUtcMillis).atZone(zone).toLocalDateTime() } ?: defaultReminderTime(time)
    }
    var date by remember(initial) { mutableStateOf(start.toLocalDate()) }
    var clock by remember(initial) { mutableStateOf(start.toLocalTime().truncatedTo(ChronoUnit.MINUTES)) }
    var message by remember(initial) { mutableStateOf(initial?.message.orEmpty()) }
    var pickDate by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }
    val at = date.atTime(clock).atZone(zone).toInstant().toEpochMilli()
    val length = message.trim().length
    val tooLong = length > TaskReminder.MAX_MESSAGE_LENGTH
    LavaDialog(
        title = stringResource(if (initial == null) R.string.task_reminder_dialog_add else R.string.task_reminder_dialog_edit),
        onDismissRequest = onDismiss, onConfirm = { onConfirm(at, message.trim()) }, confirmEnabled = !tooLong,
        modifier = Modifier.testTag("task-reminder-dialog"),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { pickDate = true }, modifier = Modifier.testTag("task-reminder-date")) { Text(date.toString()) }
                OutlinedButton(onClick = { pickTime = true }, modifier = Modifier.testTag("task-reminder-time")) {
                    Text(clock.format(DateTimeFormatter.ofPattern("HH:mm")))
                }
            }
            OutlinedTextField(message, { message = it }, Modifier.fillMaxWidth().testTag("task-reminder-message"),
                label = { Text(stringResource(R.string.task_reminder_message_label)) },
                placeholder = { Text(taskTitle.ifBlank { stringResource(R.string.task_reminder_shows_title) }) },
                supportingText = { Text("$length/${TaskReminder.MAX_MESSAGE_LENGTH}") }, isError = tooLong)
            if (at <= time.now()) Text(stringResource(R.string.task_reminder_past_warning), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("task-reminder-past"))
        }
    }
    if (pickDate) {
        val picker = rememberDatePickerState(initialSelectedDateMillis = pickerMillis(date))
        DatePickerDialog(onDismissRequest = { pickDate = false }, confirmButton = {
            Button(enabled = picker.selectedDateMillis != null, modifier = Modifier.testTag("task-reminder-date-confirm"), onClick = {
                picker.selectedDateMillis?.let { date = pickerDate(it) }
                pickDate = false
            }) { Text(stringResource(R.string.common_confirm)) }
        }, dismissButton = { OutlinedButton(onClick = { pickDate = false }) { Text(stringResource(R.string.common_cancel)) } }) {
            DatePicker(picker)
        }
    }
    if (pickTime) {
        val picker = rememberTimePickerState(clock.hour, clock.minute, is24Hour = true)
        LavaDialog(title = stringResource(R.string.task_editor_clock), onDismissRequest = { pickTime = false },
            onConfirm = { clock = LocalTime.of(picker.hour, picker.minute); pickTime = false }) {
            Column(Modifier.heightIn(max = with(LocalDensity.current) { (LocalWindowInfo.current.containerSize.height * .65f).toDp() })
                .verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                TimePicker(picker, layoutType = TimePickerLayoutType.Vertical)
            }
        }
    }
}
