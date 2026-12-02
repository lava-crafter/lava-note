// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.lavacrafter.notes.R
import com.lavacrafter.notes.tasks.TaskBrowserState
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.ui.design.component.LavaDialog
import java.time.LocalDate

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskManagementDialog(state: TaskBrowserState, onExecute: (suspend TaskRepository.() -> Unit) -> Unit, onDismiss: () -> Unit) {
    val data = state.snapshot ?: return
    var selectedBoard by rememberSaveable { mutableStateOf(state.session.boardId ?: data.roles.globalBoardId) }
    var selectedGroup by rememberSaveable { mutableStateOf(data.roles.statusGroupId) }
    var section by rememberSaveable { mutableIntStateOf(0) }
    var confirmedAction by remember { mutableStateOf<(suspend TaskRepository.() -> Unit)?>(null) }
    val enabled = !state.busy
    LaunchedEffect(data.boards.keys, data.groups.keys) {
        if (selectedBoard !in data.boards) selectedBoard = data.roles.globalBoardId
        if (selectedGroup !in data.groups) selectedGroup = data.roles.statusGroupId
    }
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), tonalElevation = 0.dp) {
            Column(Modifier.fillMaxWidth().imePadding().heightIn(max = (LocalConfiguration.current.screenHeightDp * .8f).dp)
                .verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.task_management_title), style = MaterialTheme.typography.headlineSmall)
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                FlowRow {
                    listOf(R.string.task_management_boards, R.string.task_management_groups, R.string.task_management_roles).forEachIndexed { index, label ->
                        FilterChip(section == index, { section = index }, label = { Text(stringResource(label)) })
                    }
                }
                when (section) {
                    0 -> {
                        ManagementChoice(data.boards.values.map { it.id to it.name }, selectedBoard, enabled) { selectedBoard = it }
                        data.boards[selectedBoard]?.let { board -> key(board.id) {
                            var name by rememberSaveable(board.name) { mutableStateOf(board.name) }
                            OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.task_management_name)) }, enabled = enabled, modifier = Modifier.fillMaxWidth())
                            FlowRow {
                                OutlinedButton(enabled = enabled && name.isNotBlank(), onClick = { onExecute { renameBoard(board.id, name) } }) { Text(stringResource(R.string.task_management_rename)) }
                                if (board.id != data.roles.globalBoardId) OutlinedButton(enabled = enabled, onClick = { confirmedAction = { deleteBoard(board.id) } }) { Text(stringResource(R.string.task_management_delete)) }
                            }
                            val scopes = listOf(TaskScopes.DATES to stringResource(R.string.task_management_dates)) + data.groups.values.map { TaskScopes.tags(it.id) to it.name }
                            ManagementChoice(scopes, board.activeScope, enabled) { scope -> onExecute { classifyBoard(board.id, scope) } }
                            BoardColumns(data, board, enabled, onExecute)
                        } }
                        HorizontalDivider()
                        var name by rememberSaveable { mutableStateOf("") }
                        var scope by rememberSaveable { mutableStateOf(TaskScopes.DATES) }
                        OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.task_management_new_board)) }, enabled = enabled, modifier = Modifier.fillMaxWidth())
                        ManagementChoice(listOf(TaskScopes.DATES to stringResource(R.string.task_management_dates)) + data.groups.values.map { TaskScopes.tags(it.id) to it.name }, scope, enabled) { scope = it }
                        Button(enabled = enabled && name.isNotBlank(), onClick = { onExecute { createBoard(name, scope) } }) { Text(stringResource(R.string.task_management_create)) }
                    }
                    1 -> {
                        ManagementChoice(data.groups.values.map { it.id to it.name }, selectedGroup, enabled) { selectedGroup = it }
                        data.groups[selectedGroup]?.let { group -> key(group.id) {
                            Text(stringResource(if (group.selection == TagSelection.MULTIPLE) R.string.task_management_multiple else R.string.task_management_single))
                            var name by rememberSaveable(group.name) { mutableStateOf(group.name) }
                            OutlinedTextField(name, { name = it }, enabled = enabled, modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.task_management_name)) })
                            FlowRow {
                                OutlinedButton(enabled = enabled && name.isNotBlank(), onClick = { onExecute { renameGroup(group.id, name) } }) { Text(stringResource(R.string.task_management_rename)) }
                                if (group.id != data.roles.statusGroupId) OutlinedButton(enabled = enabled, onClick = { confirmedAction = { deleteGroup(group.id) } }) { Text(stringResource(R.string.task_management_delete)) }
                            }
                            data.tags.values.filter { it.groupId == group.id }.forEach { tag -> key(tag.id) {
                                var tagName by rememberSaveable(tag.name) { mutableStateOf(tag.name) }
                                var color by rememberSaveable(tag.color) { mutableStateOf(tag.color.orEmpty()) }
                                OutlinedTextField(tagName, { tagName = it }, enabled = enabled, modifier = Modifier.fillMaxWidth(), label = { Text(tag.name) })
                                OutlinedTextField(color, { color = it }, enabled = enabled, modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.task_management_color_optional)) })
                                val protected = tag.id == data.roles.completedTagId || tag.id == data.roles.defaultTagId
                                FlowRow {
                                    Button(enabled = enabled && tagName.isNotBlank(), onClick = { onExecute { updateTag(tag.id, tagName, tag.enabled, color.ifBlank { null }) } }) { Text(stringResource(R.string.task_management_save)) }
                                    OutlinedButton(enabled = enabled && !protected, onClick = { onExecute { updateTag(tag.id, tag.name, !tag.enabled, tag.color) } }) { Text(stringResource(if (tag.enabled) R.string.task_management_disable else R.string.task_management_enable)) }
                                    OutlinedButton(enabled = enabled && !protected, onClick = { confirmedAction = { deleteTag(tag.id) } }) { Text(stringResource(R.string.task_management_delete)) }
                                }
                                if (protected) Text(stringResource(R.string.task_management_protected_role), style = MaterialTheme.typography.labelMedium)
                            } }
                            var newTag by rememberSaveable { mutableStateOf("") }
                            OutlinedTextField(newTag, { newTag = it }, enabled = enabled, modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.task_management_new_tag)) })
                            Button(enabled = enabled && newTag.isNotBlank(), onClick = { onExecute { createTag(group.id, newTag) } }) { Text(stringResource(R.string.task_management_create)) }
                        } }
                        HorizontalDivider()
                        var groupName by rememberSaveable { mutableStateOf("") }
                        var multiple by rememberSaveable { mutableStateOf(false) }
                        OutlinedTextField(groupName, { groupName = it }, enabled = enabled, modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.task_management_new_group)) })
                        Row { Checkbox(multiple, { multiple = it }, enabled = enabled); Text(stringResource(R.string.task_management_multiple)) }
                        Button(enabled = enabled && groupName.isNotBlank(), onClick = { onExecute { createGroup(groupName, if (multiple) TagSelection.MULTIPLE else TagSelection.SINGLE) } }) { Text(stringResource(R.string.task_management_create)) }
                    }
                    2 -> {
                        Text(stringResource(R.string.task_management_fixed_roles))
                        val statuses = data.tags.values.filter { it.groupId == data.roles.statusGroupId && it.enabled }.map { it.id to it.name }
                        var completed by rememberSaveable(data.roles.completedTagId) { mutableStateOf(data.roles.completedTagId) }
                        var defaultTag by rememberSaveable(data.roles.defaultTagId) { mutableStateOf(data.roles.defaultTagId) }
                        Text(stringResource(R.string.task_management_completed))
                        ManagementChoice(statuses, completed, enabled) { completed = it }
                        Text(stringResource(R.string.task_management_default_status))
                        ManagementChoice(statuses, defaultTag, enabled) { defaultTag = it }
                        val oldRoles = setOf(data.roles.completedTagId, data.roles.defaultTagId) - setOf(completed, defaultTag)
                        var fates by remember(oldRoles) { mutableStateOf(emptyMap<String, String>()) }
                        oldRoles.forEach { id ->
                            Text(data.tags[id]?.name.orEmpty())
                            ManagementChoice(listOf("keep" to stringResource(R.string.task_management_keep), "disable" to stringResource(R.string.task_management_disable), "delete" to stringResource(R.string.task_management_delete)), fates[id] ?: "keep", enabled) { fates = fates + (id to it) }
                        }
                        OutlinedButton(enabled = enabled, onClick = {
                            val deletion = oldRoles.filterTo(mutableSetOf()) { fates[it] == "delete" }
                            val disable = oldRoles.filterTo(mutableSetOf()) { fates[it] == "disable" }
                            val operation: suspend TaskRepository.() -> Unit = { replaceRoles(completed, defaultTag, deletion, disable) }
                            if (deletion.isEmpty()) onExecute(operation) else confirmedAction = operation
                        }) { Text(stringResource(R.string.task_management_save)) }
                    }
                }
                OutlinedButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
            }
        }
    }
    confirmedAction?.let { action -> LavaDialog(
        title = stringResource(R.string.task_management_delete), text = stringResource(R.string.task_management_delete_message),
        confirmLabel = stringResource(R.string.task_management_delete), destructive = true, confirmEnabled = enabled,
        onDismissRequest = { confirmedAction = null }, onConfirm = { confirmedAction = null; onExecute(action) }) }
}

@Composable
private fun ManagementChoice(options: List<Pair<String, String>>, selected: String, enabled: Boolean, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(enabled = enabled, onClick = { expanded = true }) { Text(options.firstOrNull { it.first == selected }?.second ?: selected) }
        DropdownMenu(expanded, { expanded = false }) { options.forEach { (id, label) -> DropdownMenuItem(text = { Text(label) }, onClick = { expanded = false; onSelect(id) }) } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BoardColumns(data: TaskSnapshot, board: TaskBoard, enabled: Boolean, onExecute: (suspend TaskRepository.() -> Unit) -> Unit) {
    val group = TaskScopes.group(board.activeScope)
    val configuration = data.configurations.firstOrNull { it.boardId == board.id && it.scope == board.activeScope }
    val columns = data.columns.filter { it.boardId == board.id && it.groupId == group }.sortedBy { it.position }
    val none = stringResource(R.string.task_management_none)
    val fallback = stringResource(R.string.task_management_fallback)
    fun save(values: List<Pair<String, String?>>) {
        val validDefault = configuration?.defaultColumnKey?.takeIf { it == TaskScopes.FALLBACK || values.any { value -> TaskScopes.tag(value.first) == it } }
        onExecute { configureColumns(board.id, requireNotNull(group), values, validDefault) }
    }
    if (group != null) {
        Text(stringResource(R.string.task_management_columns))
        columns.forEachIndexed { index, column -> key(column.tagId) {
            val tag = data.tags.getValue(column.tagId)
            var label by rememberSaveable(column.displayName) { mutableStateOf(column.displayName.orEmpty()) }
            OutlinedTextField(label, { label = it }, enabled = enabled, modifier = Modifier.fillMaxWidth(), label = { Text(tag.name) })
            FlowRow {
                Button(enabled = enabled, onClick = { save(columns.map { it.tagId to if (it.tagId == column.tagId) label.ifBlank { null } else it.displayName }) }) { Text(stringResource(R.string.task_management_save_column)) }
                OutlinedButton(enabled = enabled, onClick = { save(columns.filterNot { it.tagId == column.tagId }.map { it.tagId to it.displayName }) }) { Text(stringResource(R.string.task_management_hide_column)) }
                OutlinedButton(enabled = enabled && index > 0, onClick = { val reordered = columns.toMutableList(); reordered[index] = columns[index - 1]; reordered[index - 1] = column; save(reordered.map { it.tagId to it.displayName }) }, modifier = Modifier.testTag("column-up-${column.tagId}")) { Text(stringResource(R.string.task_management_up)) }
                OutlinedButton(enabled = enabled && index < columns.lastIndex, onClick = { val reordered = columns.toMutableList(); reordered[index] = columns[index + 1]; reordered[index + 1] = column; save(reordered.map { it.tagId to it.displayName }) }) { Text(stringResource(R.string.task_management_down)) }
            }
        } }
        data.tags.values.filter { it.groupId == group && it.enabled && columns.none { column -> column.tagId == it.id } }.forEach { tag ->
            OutlinedButton(enabled = enabled, onClick = { save(columns.map { it.tagId to it.displayName } + (tag.id to null)) }) { Text(stringResource(R.string.task_management_show_column, tag.name)) }
        }
        Text(fallback)
    }
    Text(stringResource(R.string.task_management_default_label))
    val options = listOf("" to none) + if (group != null) {
        columns.map { TaskScopes.tag(it.tagId) to (it.displayName ?: data.tags[it.tagId]?.name.orEmpty()) } + (TaskScopes.FALLBACK to fallback)
    } else listOf(TaskScopes.UNDATED to stringResource(R.string.task_management_undated))
    ManagementChoice(options, configuration?.defaultColumnKey.orEmpty(), enabled) { key -> onExecute { setDefaultColumn(board.id, board.activeScope, key.ifEmpty { null }) } }
    if (group == null) {
        var date by rememberSaveable { mutableStateOf("") }
        val parsed = runCatching { LocalDate.parse(date) }.getOrNull()
        OutlinedTextField(date, { date = it }, enabled = enabled, modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.task_management_date_input)) }, isError = date.isNotBlank() && parsed == null)
        OutlinedButton(enabled = enabled && parsed != null, onClick = { onExecute { setDefaultColumn(board.id, board.activeScope, TaskScopes.date(requireNotNull(parsed))) } }) { Text(stringResource(R.string.task_management_apply)) }
    }
}
