// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import com.lavacrafter.notes.ui.design.component.LavaContextActions
import com.lavacrafter.notes.ui.design.component.LavaMenuHeader
import com.lavacrafter.notes.workspace.PaneId
import com.lavacrafter.notes.workspace.SplitOrientation
import com.lavacrafter.notes.workspace.WorkspaceId
import com.lavacrafter.notes.workspace.WorkspaceLayoutNode
import com.lavacrafter.notes.workspace.WorkspaceMetadata
import com.lavacrafter.notes.workspace.WorkspaceState
import java.text.DateFormat
import java.util.Date

private const val MAX_NAME_LENGTH = 80

/** The workspaces that have tabs: pinned ones first, and each kind by when it was last saved, latest first. */
internal fun List<WorkspaceState>.inTileOrder(): List<WorkspaceState> = filter { it.tabs.isNotEmpty() }.sortedWith(
    compareByDescending<WorkspaceState> { it.metadata.isPinned }.thenByDescending { it.metadata.updatedAtUtcMillis },
)

/**
 * The name the user gave, or null. A workspace that was not named has a blank name; before, it had the time it was
 * made at, as [format] writes it. That time was read just before the one that is saved, so it can be a second earlier.
 */
internal fun WorkspaceMetadata.givenName(
    format: (Long) -> String = { DateFormat.getDateTimeInstance().format(Date(it)) },
): String? = name.takeIf { given ->
    given.isNotBlank() && listOf(0L, -1_000L).none { format(createdAtUtcMillis + it) == given }
}

/** The titles of the notes in the workspace in the order of its panes and their tabs, each once. */
internal fun WorkspaceState.noteTitles(): List<String> {
    fun panesOf(node: WorkspaceLayoutNode): List<PaneId> = when (node) {
        is WorkspaceLayoutNode.Pane -> listOf(node.paneId)
        is WorkspaceLayoutNode.Split -> panesOf(node.first) + panesOf(node.second)
    }
    val shown = panesOf(layout).flatMap { panes[it]?.tabIds.orEmpty() }.mapNotNull(tabs::get)
    return shown.ifEmpty { tabs.values.toList() }.distinctBy { it.noteId }.map { it.title }.filter(String::isNotBlank)
}

/** The panes of [layout] as parts of a square of size 1. */
internal fun paneRects(layout: WorkspaceLayoutNode, within: Rect = Rect(0f, 0f, 1f, 1f)): List<Rect> = when (layout) {
    is WorkspaceLayoutNode.Pane -> listOf(within)
    is WorkspaceLayoutNode.Split -> {
        val (first, second) = if (layout.orientation == SplitOrientation.Horizontal) {
            val middle = within.left + within.width * layout.ratio
            within.copy(right = middle) to within.copy(left = middle)
        } else {
            val middle = within.top + within.height * layout.ratio
            within.copy(bottom = middle) to within.copy(top = middle)
        }
        paneRects(layout.first, first) + paneRects(layout.second, second)
    }
}

/** One row of workspaces that scrolls sideways. [workspaces] come in the order they are shown in. */
@Composable
internal fun WorkspaceTiles(
    workspaces: List<WorkspaceState>,
    onOpen: (WorkspaceId) -> Unit,
    onSetPinned: (WorkspaceId, Boolean) -> Unit,
    onRename: (WorkspaceState) -> Unit,
    onDelete: (WorkspaceId) -> Unit,
) {
    val state = rememberLazyListState()
    // The row keeps its first tile in place when another comes before it; at its start it stays there instead.
    val first = workspaces.firstOrNull()?.workspaceId
    val shownFirst = remember { arrayOf(first) }
    SideEffect {
        if (shownFirst[0] != first && state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0) state.requestScrollToItem(0)
        shownFirst[0] = first
    }
    LazyRow(
        state = state,
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.testTag("workspace-tiles"),
    ) {
        items(workspaces, key = { it.workspaceId.value }) { workspace ->
            WorkspaceTile(workspace, onOpen, onSetPinned, onRename, onDelete)
        }
    }
}

@Composable
private fun WorkspaceTile(
    workspace: WorkspaceState,
    onOpen: (WorkspaceId) -> Unit,
    onSetPinned: (WorkspaceId, Boolean) -> Unit,
    onRename: (WorkspaceState) -> Unit,
    onDelete: (WorkspaceId) -> Unit,
) {
    val pinned = workspace.metadata.isPinned
    val separator = stringResource(R.string.home_workspace_notes_separator)
    val name = remember(workspace, separator) {
        // Titles have no limit, but a text can only be measured up to a width.
        (workspace.metadata.givenName() ?: workspace.noteTitles().joinToString(separator)).take(MAX_NAME_LENGTH)
    }.ifBlank { stringResource(R.string.workspace_default_name) }
    LavaContextActions(
        actions = listOf(
            LavaContextAction(
                "pin",
                stringResource(if (pinned) R.string.home_unpin else R.string.home_pin),
                { onSetPinned(workspace.workspaceId, !pinned) },
            ),
            LavaContextAction("rename", stringResource(R.string.home_rename), { onRename(workspace) }),
            LavaContextAction("delete", stringResource(R.string.home_delete), { onDelete(workspace.workspaceId) }, destructive = true),
        ),
        overflowContentDescription = stringResource(R.string.home_entry_actions_for, name),
        menuHeader = LavaMenuHeader(name) { PanePicture(workspace.layout) },
        onClick = { onOpen(workspace.workspaceId) },
        showOverflow = false,
        // As wide as its text, up to a limit, and only as high too: an empty library gives it the whole screen.
        modifier = Modifier
            .widthIn(max = 240.dp)
            .width(IntrinsicSize.Max)
            .wrapContentHeight(unbounded = true)
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .automationTag(AutomationTags.workspaceCard(workspace.workspaceId.value)),
    ) {
        Row(
            modifier = Modifier.heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val kind = stringResource(R.string.workspace_default_name)
            PanePicture(workspace.layout, Modifier.semantics { contentDescription = kind })
            Column(Modifier.padding(start = 10.dp).weight(1f, fill = false)) {
                Text(name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    pluralStringResource(R.plurals.home_workspace_tabs, workspace.tabs.size, workspace.tabs.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            if (pinned) Icon(
                Icons.Outlined.PushPin,
                contentDescription = stringResource(R.string.home_workspace_pinned),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 10.dp).size(16.dp),
            )
        }
    }
}

/** How the workspace is split. */
@Composable
private fun PanePicture(layout: WorkspaceLayoutNode, modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.primary
    val panes = remember(layout) { paneRects(layout) }
    Canvas(modifier.size(width = 32.dp, height = 24.dp)) {
        val gap = 1.dp.toPx()
        panes.forEach { pane ->
            drawRoundRect(
                color = color,
                topLeft = Offset(pane.left * size.width + gap, pane.top * size.height + gap),
                size = Size(
                    (pane.width * size.width - gap * 2).coerceAtLeast(0f),
                    (pane.height * size.height - gap * 2).coerceAtLeast(0f),
                ),
                cornerRadius = CornerRadius(2.dp.toPx()),
            )
        }
    }
}
