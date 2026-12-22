// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import com.lavacrafter.notes.R
import com.lavacrafter.notes.app.AppSettingsButton
import com.lavacrafter.notes.tasks.*
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.ui.design.component.*

@Composable
internal fun TaskBrowserToolbar(state: TaskBrowserState, onBack: () -> Unit, onBoard: (String) -> Unit,
    onCreateBoard: () -> Unit, onView: (TaskViewMode, String?) -> Unit, onSort: (TaskSort) -> Unit,
    onFilters: () -> Unit, onSelectMode: () -> Unit, onManage: () -> Unit, onOpenSettings: (() -> Unit)? = null) {
    var more by remember { mutableStateOf(false) }
    val session = state.session
    // Highlight only dims tasks and has its own on-screen chip, so it isn't counted as a filter.
    val activeFilters = (if (session.search.isNotBlank()) 1 else 0) + session.requiredTagIds.size +
        (if (session.completed != null) 1 else 0)
    Column(Modifier.fillMaxWidth().testTag("task-toolbar"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("task-back")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.task_browser_back))
            }
            TaskBoardMenu(state.snapshot, session.boardId, state.busy, onBoard, onCreateBoard, Modifier.weight(1f))
            Box {
                IconButton(onClick = { more = true }, modifier = Modifier.testTag("task-more-menu")) {
                    Icon(Icons.Default.MoreVert, stringResource(R.string.task_browser_more))
                }
                LavaMenu(more, { more = false }, actions = buildList {
                    if (state.view.mode != TaskViewMode.TRASH) add(LavaContextAction("select-tasks",
                        stringResource(R.string.task_selection_start), onSelectMode, enabled = !state.busy))
                    add(LavaContextAction("manage", stringResource(R.string.task_browser_manage), onManage, enabled = !state.busy))
                })
            }
            onOpenSettings?.let { AppSettingsButton(onClick = it) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TaskViewMenu(state, onView, Modifier.weight(1f))
            TaskSortMenu(state.board?.sort ?: TaskSort.MANUAL, state.busy, onSort, Modifier.weight(1f), compact = true)
            BadgedBox(badge = { if (activeFilters > 0) Badge { Text(activeFilters.toString()) } }) {
                IconButton(onClick = onFilters, modifier = Modifier.testTag("task-filters")) {
                    Icon(Icons.Default.FilterList, stringResource(R.string.task_browser_filters))
                }
            }
        }
    }
}

@Composable
private fun TaskViewMenu(state: TaskBrowserState, onView: (TaskViewMode, String?) -> Unit, modifier: Modifier) {
    var expanded by remember { mutableStateOf(false) }
    fun label(mode: TaskViewMode) = when (mode) {
        TaskViewMode.BOARD -> R.string.task_browser_board
        TaskViewMode.GROUPED -> R.string.task_browser_grouped
        TaskViewMode.TRASH -> R.string.task_browser_trash
    }
    Box(modifier) {
        OutlinedButton(onClick = { expanded = true }, enabled = !state.busy,
            contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.fillMaxWidth().testTag("task-view-menu")) {
            Text(stringResource(label(state.view.mode)), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        LavaMenu(expanded, { expanded = false }, actions = TaskViewMode.entries.map { mode ->
            val current = state.view.mode == mode
            if (mode != TaskViewMode.GROUPED) LavaContextAction(mode.name, stringResource(label(mode)), { onView(mode, null) },
                selectable = true, selected = current)
            else {
                val groups = state.snapshot?.groups?.values.orEmpty()
                // A submenu parent can't render the selectable style, so mark the current mode explicitly.
                // Grouping needs a group: without any, the entry is disabled rather than opening an empty view.
                LavaContextAction(mode.name, stringResource(label(mode)), {}, enabled = groups.isNotEmpty(),
                    leadingIcon = if (current) { { Icon(Icons.Default.Check, null) } } else null,
                    modifier = Modifier.semantics { selected = current },
                    children = groups.map { group ->
                        LavaContextAction("group:${group.id}", group.name, { onView(mode, group.id) }, selectable = true,
                            selected = current && state.view.groupId == group.id)
                    })
            }
        })
    }
}

@Composable
internal fun TaskSelectionToolbar(selected: Int, total: Int, busy: Boolean, onExit: () -> Unit,
    onAll: () -> Unit, onClear: () -> Unit, onApply: () -> Unit) {
    val allDescription = stringResource(R.string.task_selection_all)
    val countDescription = stringResource(R.string.task_selection_count, selected, total)
    Column(Modifier.fillMaxWidth().testTag("task-toolbar"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onExit, modifier = Modifier.testTag("task-select-mode")) {
                Icon(Icons.Default.Close, stringResource(R.string.task_selection_end))
            }
            Text(stringResource(R.string.task_selection_count_short, selected, total), Modifier.weight(1f).testTag("task-selection-count").semantics { contentDescription = countDescription },
                maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            IconButton(onClick = onClear, enabled = selected > 0 && !busy, modifier = Modifier.testTag("task-selection-clear")) {
                Icon(Icons.Default.Deselect, stringResource(R.string.task_selection_clear))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onAll, enabled = !busy, modifier = Modifier.weight(1f).testTag("task-select-all").semantics { contentDescription = allDescription },
                contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text(stringResource(R.string.task_selection_all_short), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Button(onClick = onApply, enabled = selected > 0 && !busy, modifier = Modifier.weight(1f).testTag("task-batch-actions"),
                contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text(stringResource(R.string.task_selection_actions), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun TaskFiltersSheet(state: TaskBrowserState, time: TaskTime, date: String, dateError: Boolean,
    onDate: (String) -> Unit, onSetDate: () -> Unit, onSearch: (String) -> Unit, onTags: (Set<String>) -> Unit,
    onCompleted: (Boolean?) -> Unit, onHighlight: (DateHighlight) -> Unit, onDismissError: () -> Unit, onDismiss: () -> Unit) {
    val session = state.session
    val snapshot = state.snapshot
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().heightIn(max = 600.dp).imePadding().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.task_browser_filters), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = onDismiss, modifier = Modifier.testTag("task-filters-done")) { Text(stringResource(R.string.task_filters_done)) }
            }
            // The screen's Snackbar would sit behind this sheet's scrim.
            state.error?.let { error ->
                Row(Modifier.fillMaxWidth().testTag("task-filters-error"), verticalAlignment = Alignment.CenterVertically) {
                    Text(error, Modifier.weight(1f), color = MaterialTheme.colorScheme.error, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = onDismissError) { Text(stringResource(R.string.task_browser_dismiss)) }
                }
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(session.search, onSearch, Modifier.fillMaxWidth().testTag("task-filter-search"),
                    label = { Text(stringResource(R.string.task_browser_search)) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focus.clearFocus(); keyboard?.hide() }))
                Text(stringResource(R.string.task_filters_completion), style = MaterialTheme.typography.titleSmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(session.completed == null, { onCompleted(null) }, label = { Text(stringResource(R.string.task_browser_all)) })
                    FilterChip(session.completed == false, { onCompleted(false) }, label = { Text(stringResource(R.string.task_browser_open)) })
                    FilterChip(session.completed == true, { onCompleted(true) }, label = { Text(stringResource(R.string.task_browser_completed)) })
                }
                HorizontalDivider()
                Text(stringResource(R.string.task_filters_highlight), style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onHighlight(DateHighlight.Today) }) { Text(stringResource(R.string.task_browser_today)) }
                    OutlinedButton(onClick = { onHighlight(DateHighlight.None) }) { Text(stringResource(R.string.task_browser_clear)) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(date, onDate, Modifier.weight(1f).testTag("task-filter-date"),
                        label = { Text(stringResource(R.string.task_browser_date)) }, singleLine = true, isError = dateError)
                    Button(onClick = onSetDate) { Text(stringResource(R.string.task_browser_set)) }
                }
                if (dateError) Text(stringResource(R.string.task_browser_invalid_date), color = MaterialTheme.colorScheme.error)
                session.highlight?.let { Text(stringResource(R.string.task_browser_highlight_label,
                    if (it == "today") time.today().toString() else it), style = MaterialTheme.typography.bodySmall) }
                HorizontalDivider()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.task_filters_tags), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    // Persisted ids may outlive their tag, leaving no chip to untoggle; this always clears them.
                    if (session.requiredTagIds.isNotEmpty()) TextButton(onClick = { onTags(emptySet()) },
                        modifier = Modifier.testTag("task-filter-tags-clear")) { Text(stringResource(R.string.task_filters_clear_tags)) }
                }
                val tags = snapshot?.tags?.values.orEmpty()
                val groups = snapshot?.groups.orEmpty()
                // Tags whose group is missing still get a chip, under no heading; empty groups get no heading.
                (groups.values.map { it.name to it.id } + (null to null)).forEach { (name, groupId) ->
                    val grouped = tags.filter { if (groupId == null) it.groupId !in groups else it.groupId == groupId }
                    if (grouped.isEmpty()) return@forEach
                    name?.let { Text(it, style = MaterialTheme.typography.labelLarge) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        grouped.forEach { tag ->
                            FilterChip(tag.id in session.requiredTagIds, { onTags(if (tag.id in session.requiredTagIds) session.requiredTagIds - tag.id else session.requiredTagIds + tag.id) },
                                label = { TaskTagLabel(tag) },
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = taskTagColor(tag).copy(alpha = .1f),
                                    selectedContainerColor = taskTagColor(tag).copy(alpha = .25f),
                                    labelColor = MaterialTheme.colorScheme.onSurface,
                                    selectedLabelColor = MaterialTheme.colorScheme.onSurface,
                                ))
                        }
                    }
                }
            }
        }
    }
}
