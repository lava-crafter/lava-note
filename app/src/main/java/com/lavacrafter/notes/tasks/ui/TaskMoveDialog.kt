// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.tasks.TaskBrowserState
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.ui.design.component.LavaDialog

@Composable
internal fun TaskMoveDialog(state: TaskBrowserState, taskId: String, source: String, time: TaskTime,
    onDrop: (TaskDrop) -> Unit, onDismiss: () -> Unit) {
    // Keep the captured configuration as the optimistic guard, just like a long-press drag.
    val baseline = remember(taskId, source) { state }
    val capturedTime = remember(taskId, source) { captureTaskTime(time) }
    var target by remember { mutableStateOf<String?>(null) }
    var before by remember { mutableStateOf<String?>(null) }
    val column = baseline.columns.firstOrNull { it.key == target }
    val command = target?.let { taskDropCommand(baseline, taskId, source, it, before, capturedTime) }
    LavaDialog(title = stringResource(R.string.task_drag_move), onDismissRequest = onDismiss,
        confirmLabel = stringResource(R.string.task_browser_set), dismissLabel = stringResource(R.string.task_browser_cancel),
        confirmEnabled = command != null && !state.busy, onConfirm = { command?.let(onDrop); onDismiss() }, content = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                baseline.columns.filter { it.key != source || baseline.board?.sort == TaskSort.MANUAL }.forEach { col ->
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        RadioButton(target == col.key, onClick = { target = col.key; before = null })
                        TextButton(onClick = { target = col.key; before = null }) { Text(taskColumnTitle(col)) }
                    }
                }
                if (column != null && baseline.board?.sort == TaskSort.MANUAL) {
                    TextButton(onClick = { before = null }) { Text((if (before == null) "✓ " else "") + stringResource(R.string.task_drag_end)) }
                    column.tasks.filter { it.task.id != taskId && (!baseline.highlighting ||
                        it.highlighted == destinationHighlighted(baseline, taskId, column, capturedTime)) }.forEach { item ->
                        TextButton(onClick = { before = item.task.id }) { Text((if (before == item.task.id) "✓ " else "") + stringResource(R.string.task_drag_before, item.task.title)) }
                    }
                }
            }
        })
}
