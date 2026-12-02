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
    onNew: () -> Unit,
    onExpand: (String, Boolean) -> Unit,
    onOpenTarget: (ObjectReference) -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier,
    onWebLink: (String) -> Unit = {},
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
                Button(onClick = onNew, enabled = state.noteId != null, modifier = Modifier.testTag("task-sidebar-new")) {
                    Text(stringResource(R.string.task_sidebar_new))
                }
                if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                state.error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = onDismissError) { Text(stringResource(R.string.task_editor_dismiss)) }
                }
                if (!state.loading && state.entries.isEmpty()) Text(stringResource(R.string.task_sidebar_empty))
            }
        }
        items(state.entries, key = { it.task.id }) { entry ->
            Card(Modifier.fillMaxWidth().testTag("task-sidebar-card:${entry.task.id}")) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(entry.task.title, style = MaterialTheme.typography.titleMedium)
                    if (entry.completed) Text(stringResource(R.string.task_browser_completed), style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        entry.tags.forEach { tag -> Text(tag.name + if (tag.enabled) "" else " (${stringResource(R.string.task_editor_disabled)})",
                            style = MaterialTheme.typography.labelMedium) }
                    }
                    entry.task.dueAtUtcMillis?.let { due ->
                        val local = Instant.ofEpochMilli(due).atZone(time.zone())
                        val date = if (entry.task.dueDateOnly) local.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
                            else local.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT))
                        Text("${stringResource(R.string.task_editor_due)}: $date", style = MaterialTheme.typography.bodySmall)
                    }
                    if (entry.roles.isNotEmpty()) Text(entry.roles.map { role ->
                        // Only the task-source adapter owns these roles; target kinds remain extensible.
                        roleLabel(role)
                    }.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.task_sidebar_boards, entry.boards.joinToString { it.name }), style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { onOpen(entry.task.id) }, modifier = Modifier.testTag("task-sidebar-open:${entry.task.id}")) {
                            Text(stringResource(R.string.task_browser_open))
                        }
                        TextButton(onClick = { if (entry.completed) onReopen(entry.task.id) else onComplete(entry.task.id) },
                            enabled = entry.task.id !in state.busy, modifier = Modifier.testTag("task-sidebar-toggle:${entry.task.id}")) {
                            Text(stringResource(if (entry.completed) R.string.task_actions_reopen else R.string.task_actions_complete))
                        }
                    }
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
