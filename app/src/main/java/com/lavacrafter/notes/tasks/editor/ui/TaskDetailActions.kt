// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.editor.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import com.lavacrafter.notes.ui.design.component.LavaMenu
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.tasks.*
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.editor.*
import com.lavacrafter.notes.tasks.ui.TaskMoveDialog
import com.lavacrafter.notes.tasks.ui.taskColumnTitle
import com.lavacrafter.notes.ui.design.component.LavaDialog

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TaskDetailActions(state: TaskEditorUiState, time: TaskTime, onAction: (TaskDetailAction) -> Unit, onEdit: (() -> Unit)? = null) {
    if (state.snapshot == null || state.session?.taskId == null) {
        if (!state.trashed) onEdit?.let { TaskEditButton(!state.loading && !state.busy, it) }
        return
    }
    val snapshot = state.snapshot
    val id = state.session.taskId
    var more by remember { mutableStateOf(false) }
    var boards by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var moveSource by remember { mutableStateOf<String?>(null) }
    var chooseSource by remember { mutableStateOf(false) }
    val memberships = snapshot.memberships.filter { it.taskId == id }.map { it.boardId }.toSet()
    val board = state.session.boardId?.takeIf { it in memberships } ?: snapshot.roles.globalBoardId
    val columns = TaskProjection(time).board(snapshot, board)
    val sources = columns.filter { col -> col.tasks.any { it.task.id == id } }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (state.trashed) {
            Button(enabled = !state.busy, onClick = { onAction(TaskDetailAction.Restore) }, modifier = Modifier.testTag("task-detail-restore")) { Text(stringResource(R.string.task_browser_restore)) }
            OutlinedButton(enabled = !state.busy, onClick = { confirmDelete = true }, modifier = Modifier.testTag("task-detail-permanent-delete")) { Text(stringResource(R.string.task_browser_permanent_delete)) }
        } else {
            onEdit?.let { TaskEditButton(!state.loading && !state.busy, it) }
            val completed = snapshot.isCompleted(id)
            OutlinedButton(enabled = !state.busy, onClick = { onAction(if (completed) TaskDetailAction.Reopen else TaskDetailAction.Complete) }, modifier = Modifier.testTag("task-detail-complete")) {
                Icon(if (completed) Icons.Default.Undo else Icons.Default.CheckCircle, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(if (completed) R.string.task_editor_reopen else R.string.task_editor_complete))
            }
            Box {
                OutlinedButton(enabled = !state.busy, onClick = { more = true }, modifier = Modifier.testTag("task-detail-more")) {
                    Icon(Icons.Default.MoreHoriz, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.common_more_actions))
                }
                LavaMenu(expanded = more, onDismissRequest = { more = false }, actions = listOf(
                    LavaContextAction("task-copy", stringResource(R.string.task_browser_copy), { onAction(TaskDetailAction.Copy) },
                        enabled = !state.busy, leadingIcon = { Icon(Icons.Default.ContentCopy, null) }),
                    LavaContextAction("task-move", stringResource(R.string.task_detail_move_column), {
                        if (sources.size == 1) moveSource = sources.single().key else chooseSource = true
                    }, enabled = !state.busy && sources.isNotEmpty(), leadingIcon = { Icon(Icons.Default.DriveFileMove, null) }),
                    LavaContextAction("task-boards", stringResource(R.string.task_detail_manage_boards), { boards = true },
                        enabled = !state.busy, leadingIcon = { Icon(Icons.Default.Dashboard, null) }),
                    LavaContextAction("task-delete", stringResource(R.string.task_browser_delete), { onAction(TaskDetailAction.Delete) },
                        enabled = !state.busy, destructive = true, leadingIcon = { Icon(Icons.Default.DeleteOutline, null) }),
                ))
            }
        }
    }
    if (confirmDelete) LavaDialog(title = stringResource(R.string.task_browser_confirm_title),
        text = stringResource(R.string.task_browser_confirm_delete), destructive = true,
        onDismissRequest = { confirmDelete = false }, onConfirm = { confirmDelete = false; onAction(TaskDetailAction.PermanentlyDelete) })
    if (chooseSource) LavaDialog(title = stringResource(R.string.task_editor_source_column),
        onDismissRequest = { chooseSource = false }, onConfirm = { chooseSource = false }, content = {
            Column { sources.forEach { col -> OutlinedButton(onClick = { chooseSource = false; moveSource = col.key }) { Text(taskColumnTitle(col)) } } }
        })
    moveSource?.let { source -> TaskMoveDialog(TaskBrowserState(snapshot = snapshot,
        session = TaskBrowserSession(boardId = board), columns = columns, loading = false, busy = state.busy), id, source, time,
        { onAction(TaskDetailAction.Move(it)) }, { moveSource = null }) }
    if (boards) com.lavacrafter.notes.tasks.ui.TaskMembershipDialog(snapshot, id, board, state.busy, state.error,
        { onAction(TaskDetailAction.Membership(it)) }, { onAction(TaskDetailAction.CreateBoard(it)) }, { boards = false })
}

@Composable
private fun TaskEditButton(enabled: Boolean, onEdit: () -> Unit) {
    Button(onClick = onEdit, enabled = enabled, modifier = Modifier.testTag("task-editor-edit")) {
        Icon(Icons.Default.Edit, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.task_editor_edit))
    }
}
