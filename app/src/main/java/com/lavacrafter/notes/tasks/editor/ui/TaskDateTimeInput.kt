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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.tasks.domain.TaskTime
import com.lavacrafter.notes.tasks.editor.TaskEditValues
import com.lavacrafter.notes.ui.design.component.LavaDialog
import java.time.*

internal fun formatTaskDateEdit(previous: TextFieldValue, incoming: TextFieldValue): TextFieldValue {
    if (incoming.text.any { !it.isDigit() && it != '-' } || incoming.text.count(Char::isDigit) > 8) return incoming
    var text = incoming.text
    var selection = incoming.selection
    if (previous.selection.collapsed && selection.collapsed && previous.text.length == text.length + 1 &&
        previous.text.filter(Char::isDigit) == text.filter(Char::isDigit)) {
        val removed = previous.text.indices.firstOrNull { it >= text.length || previous.text[it] != text[it] }
        if (removed != null && previous.text[removed] == '-') {
            val backspace = previous.selection.start > selection.start
            val digit = if (backspace) removed - 1 else removed
            if (digit in text.indices && text[digit].isDigit()) {
                text = text.removeRange(digit, digit + 1)
                selection = TextRange((selection.start - if (digit < selection.start) 1 else 0).coerceAtLeast(0))
            }
        }
    }
    val digits = text.filter(Char::isDigit)
    val formatted = buildString {
        digits.forEachIndexed { i, char -> if (i == 4 || i == 6) append('-'); append(char) }
        if (text.endsWith('-') && digits.length in setOf(4, 6)) append('-')
    }
    fun offset(position: Int): Int {
        val before = text.take(position)
        val n = before.count(Char::isDigit)
        val mapped = n + (if (n > 4) 1 else 0) + (if (n > 6) 1 else 0)
        return (mapped + if (before.endsWith('-') && n in setOf(4, 6) && mapped < formatted.length) 1 else 0).coerceAtMost(formatted.length)
    }
    return TextFieldValue(formatted, TextRange(offset(selection.start), offset(selection.end)))
}

internal fun pickerDate(utcMillis: Long): LocalDate = Instant.ofEpochMilli(utcMillis).atZone(ZoneOffset.UTC).toLocalDate()
internal fun pickerMillis(date: LocalDate): Long = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun TaskDateTimeInput(value: TaskEditValues, time: TaskTime, enabled: Boolean,
    onEdit: ((TaskEditValues) -> TaskEditValues) -> Unit) {
    val dateText = value.dueDateInput ?: value.dueAtUtcMillis?.let { time.dateOf(it).toString() }.orEmpty()
    val clockText = value.dueTimeInput ?: value.dueAtUtcMillis?.takeUnless { value.dueDateOnly }
        ?.let { Instant.ofEpochMilli(it).atZone(time.zone()).toLocalTime().toString() }.orEmpty()
    var field by remember { mutableStateOf(TextFieldValue(dateText)) }
    SideEffect { if (field.text != dateText) field = TextFieldValue(dateText, TextRange(field.selection.start.coerceAtMost(dateText.length))) }
    val invalid = runCatching {
        if (dateText.isBlank()) require(clockText.isBlank())
        else { LocalDate.parse(dateText.trim()); if (clockText.isNotBlank()) LocalTime.parse(clockText.trim()) }
    }.isFailure
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var calendar by remember { mutableStateOf(false) }
    var clock by remember { mutableStateOf(false) }
    Text(stringResource(R.string.task_editor_due), style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(field, { incoming ->
        field = formatTaskDateEdit(field, incoming)
        val text = field.text
        onEdit { it.copy(dueDateInput = text, dueTimeInput = clockText) }
    }, Modifier.fillMaxWidth().testTag("task-editor-date"), label = { Text(stringResource(R.string.task_editor_date)) },
        singleLine = true, enabled = enabled, isError = invalid)
    OutlinedTextField(clockText, { text -> onEdit { it.copy(dueDateInput = dateText, dueTimeInput = text) } },
        Modifier.fillMaxWidth().testTag("task-editor-time"), label = { Text(stringResource(R.string.task_editor_time)) },
        singleLine = true, enabled = enabled, isError = invalid)
    if (invalid) Text(stringResource(R.string.task_editor_invalid_date), color = MaterialTheme.colorScheme.error)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = enabled, onClick = { focus.clearFocus(); keyboard?.hide(); calendar = true }, modifier = Modifier.testTag("task-editor-calendar")) { Text(stringResource(R.string.task_editor_calendar)) }
        OutlinedButton(enabled = enabled, onClick = { focus.clearFocus(); keyboard?.hide(); clock = true }, modifier = Modifier.testTag("task-editor-clock")) { Text(stringResource(R.string.task_editor_clock)) }
        OutlinedButton(enabled = enabled, onClick = { onEdit { it.copy(dueAtUtcMillis = null, dueDateOnly = false, dueDateInput = null, dueTimeInput = null) } }) { Text(stringResource(R.string.task_editor_clear)) }
    }
    if (calendar) {
        val date = runCatching { LocalDate.parse(dateText) }.getOrNull() ?: time.today()
        val picker = rememberDatePickerState(initialSelectedDateMillis = pickerMillis(date))
        DatePickerDialog(onDismissRequest = { calendar = false }, confirmButton = {
            Button(enabled = picker.selectedDateMillis != null, modifier = Modifier.testTag("task-date-confirm"), onClick = {
                picker.selectedDateMillis?.let { millis -> onEdit { it.copy(dueDateInput = pickerDate(millis).toString(), dueTimeInput = clockText) } }
                calendar = false
            }) { Text(stringResource(R.string.common_confirm)) }
        }, dismissButton = { OutlinedButton(onClick = { calendar = false }) { Text(stringResource(R.string.common_cancel)) } }) {
            DatePicker(picker, modifier = Modifier.testTag("task-date-picker"))
        }
    }
    if (clock) {
        val initial = runCatching { LocalTime.parse(clockText) }.getOrNull() ?: LocalTime.of(9, 0)
        val picker = rememberTimePickerState(initial.hour, initial.minute, is24Hour = true)
        LavaDialog(title = stringResource(R.string.task_editor_clock), onDismissRequest = { clock = false },
            onConfirm = {
                val date = runCatching { LocalDate.parse(dateText) }.getOrNull() ?: time.today()
                onEdit { it.copy(dueDateInput = date.toString(), dueTimeInput = LocalTime.of(picker.hour, picker.minute).toString()) }
                clock = false
            }, content = {
                Column(Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp * .65f).dp)
                    .verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                    TimePicker(picker, modifier = Modifier.testTag("task-time-picker"), layoutType = TimePickerLayoutType.Vertical)
                }
            })
    }
}
