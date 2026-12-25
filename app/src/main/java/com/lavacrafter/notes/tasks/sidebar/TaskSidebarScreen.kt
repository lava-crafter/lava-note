// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.sidebar

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.ui.design.component.LavaSplitButton
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import com.lavacrafter.notes.tasks.domain.TaskBoard
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.semantics.Role
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.clickable
import com.lavacrafter.notes.R
import com.lavacrafter.notes.references.*
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.markdown.*
import com.lavacrafter.notes.ui.design.component.LavaSegment
import com.lavacrafter.notes.ui.design.component.LavaSegmentedSelector
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** A source-specific view, not a complete relationship graph or another task board. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TaskSidebarScreen(
    state: TaskSidebarState,
    time: TaskTime,
    presentations: TargetPresentations,
    onMode: (TaskSidebarMode) -> Unit,
    onIncludeCompleted: (Boolean) -> Unit,
    onOpen: (String) -> Unit,
    onComplete: (String) -> Unit,
    onReopen: (String) -> Unit,
    /** Null is the global board, which every task is on. */
    onNew: (boardId: String?) -> Unit,
    onExpand: (String, Boolean) -> Unit,
    onOpenTarget: (ObjectReference) -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier,
    onWebLink: (String) -> Unit = {},
    boards: List<TaskBoard> = emptyList(),
) {
    LazyColumn(modifier.fillMaxSize().testTag("task-sidebar:${state.noteId}"),
        contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item("controls") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LavaSegmentedSelector(listOf(
                    LavaSegment(TaskSidebarMode.RELATED, stringResource(R.string.task_sidebar_related)),
                    LavaSegment(TaskSidebarMode.REMAINING, stringResource(R.string.task_sidebar_remaining)),
                ), state.mode, onMode)
                if (state.mode == TaskSidebarMode.RELATED) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(state.includeCompleted, onIncludeCompleted, Modifier.testTag("task-sidebar-include-completed"))
                    Text(stringResource(R.string.task_sidebar_include_completed))
                }
                var choosingBoard by remember { mutableStateOf(false) }
                LavaSplitButton(
                    label = stringResource(R.string.task_sidebar_new),
                    onClick = { onNew(null) },
                    menuDescription = stringResource(R.string.task_sidebar_board_choice),
                    menuExpanded = choosingBoard,
                    onMenuExpandedChange = { choosingBoard = it },
                    menuActions = boards.map { board -> LavaContextAction("board:${board.id}", board.name, { onNew(board.id) }) },
                    enabled = state.noteId != null,
                    buttonModifier = Modifier.testTag("task-sidebar-new"),
                    menuModifier = Modifier.testTag("task-sidebar-new-in"),
                )
                if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                state.error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = onDismissError) { Text(stringResource(R.string.task_editor_dismiss)) }
                }
                if (!state.loading && state.entries.isEmpty()) Text(stringResource(R.string.task_sidebar_empty))
            }
        }
        items(state.entries, key = { it.task.id }) { entry ->
            Surface(
                Modifier.fillMaxWidth().testTag("task-sidebar-card:${entry.task.id}"),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column {
                    Row(verticalAlignment = Alignment.Top) {
                        LavaIconButton(
                            onClick = { if (entry.completed) onReopen(entry.task.id) else onComplete(entry.task.id) },
                            enabled = entry.task.id !in state.busy,
                            contentDescription = stringResource(if (entry.completed) R.string.task_actions_reopen else R.string.task_actions_complete),
                            contentColor = if (entry.completed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("task-sidebar-toggle:${entry.task.id}"),
                        ) { Icon(if (entry.completed) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked, contentDescription = null) }
                        TaskSummary(
                            entry, time,
                            Modifier.weight(1f).testTag("task-sidebar-open:${entry.task.id}")
                                .clickable(onClickLabel = stringResource(R.string.task_browser_open), role = Role.Button) { onOpen(entry.task.id) }
                                .heightIn(min = 48.dp).padding(end = 12.dp, top = 12.dp, bottom = 10.dp),
                        )
                    }
                    Column(Modifier.padding(start = 36.dp, end = 12.dp)) {
                    if (entry.materialCount > 0 || entry.task.materials.isNotBlank()) {
                        val expanded = entry.task.id in state.expandedTaskIds
                        TextButton(onClick = { onExpand(entry.task.id, !expanded) }, modifier = Modifier.testTag("task-sidebar-materials:${entry.task.id}")) {
                            Text(stringResource(R.string.task_sidebar_other_materials) + if (entry.materialCount > 0) " (${entry.materialCount})" else "")
                        }
                        if (expanded && entry.task.materials.isNotBlank()) MaterialTextPreview(entry.task.materials, entry.task.materialsFormat, onWebLink)
                        if (expanded) entry.otherTargets.forEach { material ->
                            val p = presentations.present(material.target)
                            TextButton(onClick = { onOpenTarget(material.reference) }, enabled = p.availability == TargetAvailability.ACTIVE) {
                                Column {
                                    Text("${p.label} · ${p.kindLabel}")
                                    if (p.availability != TargetAvailability.ACTIVE) Text(availabilityLabel(p.availability))
                                }
                            }
                        }
                    }
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskSummary(entry: TaskSidebarEntry, time: TaskTime, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            entry.task.title,
            style = MaterialTheme.typography.titleSmall,
            color = if (entry.completed) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            textDecoration = if (entry.completed) TextDecoration.LineThrough else null,
        )
        val due = entry.task.dueAtUtcMillis?.let {
            val local = Instant.ofEpochMilli(it).atZone(time.zone())
            val date = if (entry.task.dueDateOnly) local.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
                else local.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT))
            "${stringResource(R.string.task_editor_due)}: $date"
        }
        val tags = entry.tags.map { tag -> tag.name + if (tag.enabled) "" else " (${stringResource(R.string.task_editor_disabled)})" }
        val details = listOfNotNull(due) + tags
        val style = MaterialTheme.typography.bodySmall
        val color = MaterialTheme.colorScheme.onSurfaceVariant
        if (details.isNotEmpty()) Text(details.joinToString(" · "), style = style, color = color)
        // Only the task-source adapter owns these roles; target kinds remain extensible.
        if (entry.roles.isNotEmpty()) Text(entry.roles.map { roleLabel(it) }.joinToString(" · "), style = style, color = color)
        if (entry.boards.isNotEmpty()) Text(stringResource(R.string.task_sidebar_boards, entry.boards.joinToString { it.name }), style = style, color = color)
    }
}

/** Only an expanded material section parses body text; cards never parse Markdown. */
@Composable
private fun MaterialTextPreview(text: String, format: TextFormat, onWebLink: (String) -> Unit) {
    var document by remember(text, format) { mutableStateOf<MarkdownDocument?>(null) }
    LaunchedEffect(text, format) { document = if (format == TextFormat.MARKDOWN) MarkdownEngine.parse(text) else null }
    if (format == TextFormat.MARKDOWN) document?.let { MarkdownContent(it, onWebLink, Modifier.fillMaxWidth()) }
    else PlainTextContent(text, onWebLink, Modifier.fillMaxWidth())
}

@Composable
private fun roleLabel(role: String): String = when (role) {
    TaskLinkRoles.DESCRIPTION -> stringResource(R.string.task_sidebar_role_description)
    TaskLinkRoles.MATERIAL -> stringResource(R.string.task_sidebar_role_materials)
    else -> role
}

@Composable
private fun availabilityLabel(availability: TargetAvailability): String = stringResource(when (availability) {
    TargetAvailability.ACTIVE -> R.string.task_editor_active
    TargetAvailability.IN_TRASH -> R.string.task_editor_in_trash
    TargetAvailability.MISSING -> R.string.task_editor_missing
    TargetAvailability.UNSUPPORTED -> R.string.task_editor_unsupported
})
