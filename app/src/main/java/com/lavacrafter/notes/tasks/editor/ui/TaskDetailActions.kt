package com.lavacrafter.notes.tasks.editor.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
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
internal fun TaskDetailActions(state: TaskEditorUiState, time: TaskTime, onAction: (TaskDetailAction) -> Unit) {
    val snapshot = state.snapshot ?: return
    val id = state.session?.taskId ?: return
    var boards by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var moveSource by remember { mutableStateOf<String?>(null) }
    var chooseSource by remember { mutableStateOf(false) }
    val memberships = snapshot.memberships.filter { it.taskId == id }.map { it.boardId }.toSet()
    val board = state.session.boardId?.takeIf { it in memberships } ?: snapshot.roles.globalBoardId
    val columns = TaskProjection(time).board(snapshot, board)
    val sources = columns.filter { col -> col.tasks.any { it.task.id == id } }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.trashed) {
            Button(enabled = !state.busy, onClick = { onAction(TaskDetailAction.Restore) }, modifier = Modifier.testTag("task-detail-restore")) { Text(stringResource(R.string.task_browser_restore)) }
            OutlinedButton(enabled = !state.busy, onClick = { confirmDelete = true }, modifier = Modifier.testTag("task-detail-permanent-delete")) { Text(stringResource(R.string.task_browser_permanent_delete)) }
        } else {
            val completed = snapshot.isCompleted(id)
            Button(enabled = !state.busy, onClick = { onAction(if (completed) TaskDetailAction.Reopen else TaskDetailAction.Complete) }, modifier = Modifier.testTag("task-detail-complete")) { Text(stringResource(if (completed) R.string.task_editor_reopen else R.string.task_editor_complete)) }
            OutlinedButton(enabled = !state.busy, onClick = { onAction(TaskDetailAction.Copy) }, modifier = Modifier.testTag("task-detail-copy")) { Text(stringResource(R.string.task_browser_copy)) }
            OutlinedButton(enabled = !state.busy && sources.isNotEmpty(), onClick = {
                if (sources.size == 1) moveSource = sources.single().key else chooseSource = true
            }, modifier = Modifier.testTag("task-detail-move")) { Text(stringResource(R.string.task_drag_move)) }
            OutlinedButton(enabled = !state.busy, onClick = { boards = true }, modifier = Modifier.testTag("task-detail-boards")) { Text(stringResource(R.string.task_editor_boards)) }
            OutlinedButton(enabled = !state.busy, onClick = { onAction(TaskDetailAction.Delete) }, modifier = Modifier.testTag("task-detail-delete")) { Text(stringResource(R.string.task_browser_delete)) }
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
    if (boards) {
        var from by remember { mutableStateOf(memberships.firstOrNull { it != snapshot.roles.globalBoardId }) }
        LavaDialog(title = stringResource(R.string.task_editor_boards), onDismissRequest = { boards = false }, onConfirm = { boards = false },
            content = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.task_editor_move_source))
                    memberships.filter { it != snapshot.roles.globalBoardId }.forEach { source ->
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            RadioButton(from == source, { from = source }, enabled = !state.busy)
                            Text(snapshot.boards[source]?.name.orEmpty())
                        }
                    }
                    snapshot.boards.values.forEach { target ->
                        Text(target.name, style = MaterialTheme.typography.titleSmall)
                        if (target.id != snapshot.roles.globalBoardId) FlowRow {
                            if (target.id in memberships) OutlinedButton(enabled = !state.busy, onClick = {
                                onAction(TaskDetailAction.Membership(TaskBatchOperation.RemoveFromBoard(target.id)))
                            }) { Text(stringResource(R.string.task_editor_remove_board)) }
                            else {
                                OutlinedButton(enabled = !state.busy, onClick = { onAction(TaskDetailAction.Membership(TaskBatchOperation.AddToBoard(target.id))) }) { Text(stringResource(R.string.task_editor_add_board)) }
                                OutlinedButton(enabled = !state.busy && from in memberships, onClick = {
                                    from?.let { onAction(TaskDetailAction.Membership(TaskBatchOperation.TransferBoard(it, target.id))) }
                                }) { Text(stringResource(R.string.task_editor_transfer_board)) }
                            }
                        }
                    }
                }
            })
    }
}
