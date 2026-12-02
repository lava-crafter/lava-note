// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import com.lavacrafter.notes.R
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.ui.design.component.*
import com.lavacrafter.notes.library.NaturalNameOrder

@Composable
internal fun TaskBoardMenu(snapshot: TaskSnapshot?, selected: String?, busy: Boolean,
    onSelect: (String) -> Unit, onCreate: () -> Unit, modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    // Wraps its label by default; the button fills only the width a caller assigns (e.g. a weight).
    Box(modifier.width(IntrinsicSize.Max)) {
        OutlinedButton(onClick = { expanded = true }, enabled = !busy, contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.fillMaxWidth().testTag("task-board-menu")) {
            Text(snapshot?.boards?.get(selected)?.name ?: stringResource(R.string.task_browser_title), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Default.ArrowDropDown, null, Modifier.size(18.dp))
        }
        LavaMenu(expanded, { expanded = false }, actions =
            snapshot?.boards?.values.orEmpty().sortedWith(compareBy<TaskBoard> { it.id != snapshot?.roles?.globalBoardId }.thenBy(NaturalNameOrder) { it.name }).map { board ->
                LavaContextAction(board.id, board.name, { onSelect(board.id) }, selectable = true, selected = board.id == selected)
            } + LavaContextAction("new-board", stringResource(R.string.task_board_create), onCreate))
    }
}

internal fun taskSortLabel(sort: TaskSort): Int = when (sort) {
    TaskSort.MANUAL -> R.string.task_browser_sort_manual
    TaskSort.DUE -> R.string.task_browser_sort_due
    TaskSort.CREATED -> R.string.task_browser_sort_created
    TaskSort.MODIFIED -> R.string.task_browser_sort_modified
    TaskSort.TITLE -> R.string.task_browser_sort_title
}

@Composable
internal fun TaskSortMenu(sort: TaskSort, busy: Boolean, onSelect: (TaskSort) -> Unit, modifier: Modifier = Modifier, compact: Boolean = false) {
    var expanded by remember { mutableStateOf(false) }
    val description = stringResource(R.string.task_sort_current, stringResource(taskSortLabel(sort)))
    Box(modifier.width(IntrinsicSize.Max)) {
        OutlinedButton(onClick = { expanded = true }, enabled = !busy, contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.fillMaxWidth().testTag("task-sort-menu").semantics { contentDescription = description }) {
            Text(if (compact) stringResource(taskSortLabel(sort)) else description, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        LavaMenu(expanded, { expanded = false }, actions = TaskSort.entries.map { value ->
            LavaContextAction(value.name, stringResource(taskSortLabel(value)), { onSelect(value) }, selectable = true, selected = sort == value,
                leadingIcon = { RadioButton(sort == value, onClick = null) })
        })
    }
}

@Composable
internal fun TaskCreateBoardDialog(snapshot: TaskSnapshot, busy: Boolean, error: String?,
    onCreate: (String) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    val initialIds = remember { snapshot.boards.keys.toSet() }
    LaunchedEffect(snapshot.boards.keys) { if ((snapshot.boards.keys - initialIds).isNotEmpty()) onDismiss() }
    LavaDialog(title = stringResource(R.string.task_board_create), modifier = Modifier.testTag("task-create-board-dialog"), onDismissRequest = { if (!busy) onDismiss() },
        onConfirm = { onCreate(name.trim()) }, confirmEnabled = !busy && name.isNotBlank(),
        confirmLabel = stringResource(R.string.task_board_create), content = {
            Column {
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.task_board_name)) },
                    enabled = !busy, singleLine = true, modifier = Modifier.testTag("task-board-name"))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        })
}

@Composable
internal fun TaskMembershipDialog(snapshot: TaskSnapshot, taskId: String, currentBoard: String?, busy: Boolean,
    error: String?, onApply: (TaskBatchOperation) -> Unit, onCreate: (String) -> Unit, onDismiss: () -> Unit) {
    val memberships = snapshot.memberships.filter { it.taskId == taskId }.map { it.boardId }.toSet()
    val sources = memberships - snapshot.roles.globalBoardId
    var adding by rememberSaveable { mutableStateOf(false) }
    var from by rememberSaveable { mutableStateOf(currentBoard?.takeIf { it in sources } ?: sources.singleOrNull()) }
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var knownIds by remember { mutableStateOf(snapshot.boards.keys.toSet()) }
    LaunchedEffect(snapshot.boards.keys) {
        (snapshot.boards.keys - knownIds).singleOrNull()?.let { target = it }
        knownIds = snapshot.boards.keys.toSet()
    }
    val operation = target?.let { to ->
        if (adding || sources.isEmpty()) TaskBatchOperation.AddToBoard(to)
        else from?.takeIf { it in sources && it != to }?.let { TaskBatchOperation.TransferBoard(it, to) }
    }
    LavaDialog(title = stringResource(R.string.task_editor_boards), onDismissRequest = { if (!busy) onDismiss() },
        onConfirm = { operation?.let(onApply) }, confirmEnabled = !busy && operation != null,
        confirmLabel = stringResource(if (adding || sources.isEmpty()) R.string.task_editor_add_board else R.string.task_editor_transfer_board), content = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row { RadioButton(!adding, { adding = false }, enabled = !busy); Text(stringResource(R.string.task_editor_transfer_board)) }
                Row { RadioButton(adding, { adding = true }, enabled = !busy, modifier = Modifier.testTag("membership-mode-add")); Text(stringResource(R.string.task_editor_add_board)) }
                if (!adding && sources.isEmpty()) Text(stringResource(R.string.task_board_move_as_add))
                if (!adding && sources.size > 1) {
                    Text(stringResource(R.string.task_actions_source))
                    sources.sorted().forEach { id ->
                        Row { RadioButton(from == id, { from = id; if (target == id) target = null }, enabled = !busy,
                            modifier = Modifier.testTag("membership-source-$id")); Text(snapshot.boards[id]?.name.orEmpty()) }
                    }
                }
                Text(stringResource(R.string.task_actions_destination))
                snapshot.boards.values.sortedWith(compareBy(NaturalNameOrder) { it.name }).filter { it.id != snapshot.roles.globalBoardId && (adding || it.id != from) }.forEach { board ->
                    Row { RadioButton(target == board.id, { target = board.id }, enabled = !busy,
                        modifier = Modifier.testTag("membership-target-${board.id}")); Text(board.name) }
                }
                OutlinedButton(onClick = { creating = true }, enabled = !busy) { Text(stringResource(R.string.task_board_create)) }
                if (operation != null) Text(stringResource(R.string.task_board_membership_preview,
                    if (operation is TaskBatchOperation.TransferBoard) snapshot.boards[from]?.name.orEmpty() else stringResource(R.string.task_board_keep_sources),
                    snapshot.boards[target]?.name.orEmpty()), modifier = Modifier.testTag("membership-preview"))
                sources.sorted().forEach { id -> OutlinedButton(onClick = { onApply(TaskBatchOperation.RemoveFromBoard(id)) }, enabled = !busy) {
                    Text(stringResource(R.string.task_board_remove_named, snapshot.boards[id]?.name.orEmpty()))
                } }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        })
    if (creating) TaskCreateBoardDialog(snapshot, busy, error, onCreate) { creating = false }
}
