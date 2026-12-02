// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.tasks.TaskBrowserState
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.ui.design.component.LavaDialog
import java.time.LocalDate
import java.time.LocalTime
import com.lavacrafter.notes.library.NaturalNameOrder

private enum class BatchAction { GROUP, ADD_TAG, REMOVE_TAG, ADD_BOARD, REMOVE_BOARD, TRANSFER, SET_DUE, CLEAR_DUE, COMPLETE, REOPEN, DELETE }

@Composable
fun TaskBatchDialog(
    state: TaskBrowserState,
    taskIds: Set<String>,
    onApply: (List<TaskBatchOperation>) -> Unit,
    onDismiss: () -> Unit,
    time: TaskTime = TaskTime(),
) {
    val snapshot = state.snapshot ?: return
    val ids = taskIds.toSet()
    val groups = snapshot.groups.values.sortedWith(compareBy(NaturalNameOrder) { it.name })
    val tags = snapshot.tags.values.sortedWith(compareBy(NaturalNameOrder) { it.name })
    val boards = snapshot.boards.values.sortedWith(compareBy(NaturalNameOrder) { it.name })
    var action by remember { mutableStateOf<BatchAction?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var groupId by remember { mutableStateOf("") }
    var groupTags by remember { mutableStateOf(setOf<String>()) }
    var tagIds by remember { mutableStateOf(setOf<String>()) }
    var boardId by remember { mutableStateOf("") }
    var fromBoard by remember { mutableStateOf("") }
    var toBoard by remember { mutableStateOf("") }
    var date by remember { mutableStateOf("") }
    var clock by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    var submitted by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val busy = state.busy
    fun submit() {
        if (busy || ids.isEmpty()) return
        val op: TaskBatchOperation? = when (action) {
            BatchAction.GROUP -> if (groupId.isBlank()) null else TaskBatchOperation.SetGroupTags(groupId, groupTags)
            BatchAction.ADD_TAG -> tagIds.takeIf { it.isNotEmpty() }?.let(TaskBatchOperation::AddTags)
            BatchAction.REMOVE_TAG -> tagIds.takeIf { it.isNotEmpty() }?.let(TaskBatchOperation::RemoveTags)
            BatchAction.ADD_BOARD -> boardId.takeIf { it.isNotBlank() }?.let(TaskBatchOperation::AddToBoard)
            BatchAction.REMOVE_BOARD -> boardId.takeIf { it.isNotBlank() && it != snapshot.roles.globalBoardId }?.let(TaskBatchOperation::RemoveFromBoard)
            BatchAction.TRANSFER -> if (fromBoard.isNotBlank() && toBoard.isNotBlank() && fromBoard != toBoard && fromBoard != snapshot.roles.globalBoardId) TaskBatchOperation.TransferBoard(fromBoard, toBoard) else null
            BatchAction.SET_DUE -> try { val d = LocalDate.parse(date.trim()); val t = clock.trim().takeIf(String::isNotBlank)?.let(LocalTime::parse); TaskBatchOperation.SetDue(time.input(d, t), t == null) } catch (_: Exception) { null }
            BatchAction.CLEAR_DUE -> TaskBatchOperation.SetDue(null)
            BatchAction.COMPLETE -> TaskBatchOperation.Complete
            BatchAction.REOPEN -> TaskBatchOperation.Reopen
            BatchAction.DELETE -> { confirmDelete = true; return }
            null -> null
        }
        if (op == null) error = true else { submitted = true; onApply(listOf(op)) }
    }
    fun label(a: BatchAction): Int = when (a) {
        BatchAction.GROUP -> R.string.task_actions_set_group; BatchAction.ADD_TAG -> R.string.task_actions_add_tag
        BatchAction.REMOVE_TAG -> R.string.task_actions_remove_tag; BatchAction.ADD_BOARD -> R.string.task_actions_add_board
        BatchAction.REMOVE_BOARD -> R.string.task_actions_remove_board; BatchAction.TRANSFER -> R.string.task_actions_transfer
        BatchAction.SET_DUE -> R.string.task_actions_set_due; BatchAction.CLEAR_DUE -> R.string.task_actions_clear_due
        BatchAction.COMPLETE -> R.string.task_actions_complete; BatchAction.REOPEN -> R.string.task_actions_reopen
        BatchAction.DELETE -> R.string.task_actions_delete
    }
    if (confirmDelete) {
        LavaDialog(title = stringResource(R.string.task_actions_delete_title, ids.size),
            text = stringResource(R.string.task_actions_delete_message, ids.size) + if (submitted && state.error != null) "\n${state.error}" else "",
            onDismissRequest = { if (!busy) confirmDelete = false },
            onConfirm = { if (!busy && ids.isNotEmpty()) { submitted = true; onApply(listOf(TaskBatchOperation.Delete)) } },
            confirmLabel = stringResource(R.string.task_actions_delete), dismissLabel = stringResource(R.string.task_actions_cancel),
            destructive = true, confirmEnabled = !busy && ids.isNotEmpty())
        return
    }
    LavaDialog(title = stringResource(R.string.task_actions_title, ids.size),
        onDismissRequest = { if (!busy) onDismiss() }, onConfirm = ::submit,
        confirmLabel = stringResource(R.string.task_actions_apply), dismissLabel = stringResource(R.string.task_actions_cancel),
        confirmEnabled = !busy && action != null && ids.isNotEmpty(), content = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box {
                    OutlinedButton(onClick = { menuOpen = true }, enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("batch-action")) {
                        Text(action?.let { stringResource(label(it)) } ?: stringResource(R.string.task_actions_choose))
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) { BatchAction.values().forEach { a -> DropdownMenuItem(text = { Text(stringResource(label(a))) }, onClick = { action = a; error = false; menuOpen = false }) } }
                }
                Text(stringResource(R.string.task_batch_preview, ids.size, action?.let { stringResource(label(it)) } ?: stringResource(R.string.task_actions_choose)), modifier = Modifier.testTag("batch-preview"))
                if (submitted && state.error != null) Text(state.error, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("batch-failure"))
                when (action) {
                    BatchAction.GROUP -> {
                        groups.forEach { group -> Row { RadioButton(groupId == group.id, enabled = !busy, onClick = { groupId = group.id; groupTags = emptySet() }); TextButton(enabled = !busy, onClick = { groupId = group.id; groupTags = emptySet() }) { Text(group.name) } } }
                        groups.firstOrNull { it.id == groupId }?.let { group ->
                            if (group.selection == TagSelection.SINGLE) TextButton(enabled = !busy, onClick = { groupTags = emptySet() }, modifier = Modifier.testTag("batch-clear-group")) { Text(stringResource(R.string.task_actions_clear_selection)) }
                            tags.filter { it.groupId == groupId && it.enabled }.forEach { tag ->
                                val selected = tag.id in groupTags
                                Row {
                                    val modifier = Modifier.testTag("group-tag-${tag.id}").semantics { contentDescription = tag.name }
                                    if (group.selection == TagSelection.SINGLE) RadioButton(selected, { groupTags = setOf(tag.id) }, enabled = !busy, modifier = modifier)
                                    else Checkbox(selected, { checked -> groupTags = if (checked) groupTags + tag.id else groupTags - tag.id }, enabled = !busy, modifier = modifier)
                                    Text(tag.name)
                                }
                            }
                        }
                    }
                    BatchAction.ADD_TAG, BatchAction.REMOVE_TAG -> tags.filter { action == BatchAction.REMOVE_TAG || it.enabled }.forEach { tag ->
                        val tagLabel = "${snapshot.groups[tag.groupId]?.name.orEmpty()} / ${tag.name}"
                        Row { Checkbox(tag.id in tagIds, enabled = !busy, onCheckedChange = { checked ->
                            tagIds = if (!checked) tagIds - tag.id else {
                                val retained = if (action == BatchAction.ADD_TAG && snapshot.groups[tag.groupId]?.selection == TagSelection.SINGLE)
                                    tagIds.filterNot { snapshot.tags[it]?.groupId == tag.groupId }.toSet() else tagIds
                                retained + tag.id
                            }
                        }, modifier = Modifier.testTag("batch-tag-${tag.id}").semantics { contentDescription = tagLabel }); Text(tagLabel + if (!tag.enabled) " · ${stringResource(R.string.task_actions_disabled)}" else "") }
                    }
                    BatchAction.ADD_BOARD, BatchAction.REMOVE_BOARD -> boards.filter { action == BatchAction.ADD_BOARD || it.id != snapshot.roles.globalBoardId }.forEach { board ->
                        Row { RadioButton(boardId == board.id, enabled = !busy, onClick = { boardId = board.id }); TextButton(enabled = !busy, onClick = { boardId = board.id }) { Text(board.name) } }
                    }
                    BatchAction.TRANSFER -> {
                        Text(stringResource(R.string.task_actions_source)); boards.filter { it.id != snapshot.roles.globalBoardId }.forEach { b -> Row { RadioButton(fromBoard == b.id, enabled = !busy, onClick = { fromBoard = b.id }); TextButton(enabled = !busy, onClick = { fromBoard = b.id }) { Text(b.name) } } }
                        Text(stringResource(R.string.task_actions_destination)); boards.filter { it.id != fromBoard }.forEach { b -> Row { RadioButton(toBoard == b.id, enabled = !busy, onClick = { toBoard = b.id }); TextButton(enabled = !busy, onClick = { toBoard = b.id }) { Text(b.name) } } }
                    }
                    BatchAction.SET_DUE -> { OutlinedTextField(date, { date = it; error = false }, label = { Text(stringResource(R.string.task_actions_date)) }, enabled = !busy); OutlinedTextField(clock, { clock = it; error = false }, label = { Text(stringResource(R.string.task_actions_time)) }, enabled = !busy) }
                    else -> Unit
                }
                if (error) Text(stringResource(R.string.task_actions_validation), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("batch-error"))
            }
        })
}
