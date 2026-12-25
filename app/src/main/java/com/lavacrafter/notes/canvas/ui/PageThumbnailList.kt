// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Description
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.model.PageSpec
import com.lavacrafter.notes.ui.design.component.LavaCard
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import com.lavacrafter.notes.ui.design.component.LavaDialog
import com.lavacrafter.notes.ui.design.component.LavaMenu
import com.lavacrafter.notes.ui.design.component.lavaFocusIndicator
import com.lavacrafter.notes.ui.design.component.opensContextMenu

/** The note's pages in the sidebar. [onMovePage] takes the index the page will have, and returns whether the move began. */
@Composable
internal fun PageThumbnailList(
    source: PageThumbnailSource?,
    currentPageId: Long?,
    onPageSelected: (Int) -> Unit,
    pageDefaults: NotePageDefaults,
    pageActionInFlight: Boolean,
    onInsertPageAfter: (pageId: Long, pageIndex: Int) -> Unit,
    onDuplicatePage: (pageId: Long, pageIndex: Int) -> Unit,
    onDeletePage: (pageId: Long) -> Unit,
    onMovePage: (pageId: Long, index: Int) -> Boolean,
    onUpdatePageDefaults: (NotePageDefaults) -> Unit,
) {
    if (source == null) return

    val pageLayout = source.pageLayout
    val pageContentById = source.pageContents.associateBy { it.pageId }
    var deleteTargetId by remember { mutableStateOf<Long?>(null) }
    var editDefaults by remember { mutableStateOf(false) }
    var menuPageId by remember { mutableStateOf<Long?>(null) }

    val deleteTarget = deleteTargetId?.let(pageContentById::get)

    if (deleteTarget != null) {
        LavaDialog(
            onDismissRequest = { if (!pageActionInFlight) deleteTargetId = null },
            title = stringResource(R.string.canvas_delete_page_title),
            text = stringResource(
                if (pageLayout.pageCount == 1) {
                    R.string.canvas_delete_only_page_message
                } else {
                    R.string.canvas_delete_page_message
                },
            ),
            confirmLabel = stringResource(R.string.canvas_delete),
            confirmEnabled = !pageActionInFlight,
            dismissLabel = stringResource(R.string.canvas_cancel),
            destructive = true,
            onConfirm = {
                onDeletePage(deleteTarget.pageId)
                deleteTargetId = null
            },
        )
    }

    PageDefaultsDialog(
        visible = editDefaults,
        defaults = pageDefaults,
        enabled = !pageActionInFlight,
        onConfirm = {
            onUpdatePageDefaults(it)
            editDefaults = false
        },
        onDismiss = { editDefaults = false },
    )

    val specsById = pageLayout.pageSpecs.associateBy { it.pageId }
    key(source.noteId, source.branchId) {
        PageThumbnailGrid(
            pageIds = pageLayout.pageSpecs.map { it.pageId },
            currentPageId = currentPageId,
            modifier = Modifier.padding(start = 12.dp),
            actionsEnabled = !pageActionInFlight,
            moveInFlight = pageActionInFlight,
            onPageMenu = { menuPageId = it },
            onMovePage = onMovePage,
            header = {
                LavaCard(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { editDefaults = true },
                    enabled = !pageActionInFlight,
                    contentDescription = stringResource(R.string.canvas_new_page_defaults),
                ) {
                    Text(
                        text = stringResource(R.string.canvas_new_page_defaults),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            },
            footer = pageLayout.pageSpecs.lastOrNull()?.let { last ->
                { cellWidth ->
                    AddPageTile(
                        width = cellWidth,
                        pageRatio = last.heightPx / last.widthPx,
                        enabled = !pageActionInFlight,
                        onClick = { onInsertPageAfter(last.pageId, last.index) },
                    )
                }
            },
            draggedPage = { pageId, cellWidth ->
                specsById[pageId]?.let { spec ->
                    PagePicture(source, spec, cellWidth, isCurrent = currentPageId == pageId, elevation = 8.dp)
                }
            },
        ) { pageId, index, cellWidth ->
            // A page that was just deleted is still laid out until the grid has the new list.
            val spec = specsById[pageId] ?: return@PageThumbnailGrid
            PageThumbnailItem(
                spec = spec,
                shownIndex = index,
                pageCount = pageLayout.pageCount,
                source = source,
                cellWidth = cellWidth,
                enabled = !pageActionInFlight,
                isCurrent = currentPageId == pageId,
                menuExpanded = menuPageId == pageId,
                onMenuExpandedChange = { menuPageId = if (it) pageId else null },
                onPageSelected = onPageSelected,
                onMoveTo = { onMovePage(pageId, it) },
                onInsertAfter = { onInsertPageAfter(pageId, spec.index) },
                onDuplicate = { onDuplicatePage(pageId, spec.index) },
                onDelete = { deleteTargetId = pageId },
            )
        }
    }
}

@Composable
private fun PageThumbnailItem(
    spec: PageSpec,
    shownIndex: Int,
    pageCount: Int,
    source: PageThumbnailSource,
    cellWidth: Dp,
    enabled: Boolean,
    isCurrent: Boolean,
    menuExpanded: Boolean,
    onMenuExpandedChange: (Boolean) -> Unit,
    onPageSelected: (Int) -> Unit,
    onMoveTo: (Int) -> Boolean,
    onInsertAfter: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    val actionsLabel = stringResource(R.string.canvas_page_actions)
    val moveEarlier = stringResource(R.string.canvas_page_move_earlier)
    val moveLater = stringResource(R.string.canvas_page_move_later)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("page-thumbnail:${spec.pageId}")
            .lavaFocusIndicator()
            .opensContextMenu { if (enabled) onMenuExpandedChange(true) }
            .semantics {
                selected = isCurrent
                // The long press and the drag themselves are the grid's.
                if (enabled) {
                    onLongClick(actionsLabel) { onMenuExpandedChange(true); true }
                    customActions = buildList {
                        if (spec.index > 0) add(CustomAccessibilityAction(moveEarlier) { onMoveTo(spec.index - 1) })
                        if (spec.index < pageCount - 1) add(CustomAccessibilityAction(moveLater) { onMoveTo(spec.index + 1) })
                    }
                }
            }
            .clickable(enabled = enabled) { onPageSelected(spec.index) },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box {
            PagePicture(source, spec, cellWidth, isCurrent, elevation = 1.dp)
            LavaMenu(
                expanded = menuExpanded,
                onDismissRequest = { onMenuExpandedChange(false) },
                actions = listOf(
                    LavaContextAction("insert-after", stringResource(R.string.canvas_insert_page_after), onInsertAfter),
                    LavaContextAction("duplicate", stringResource(R.string.canvas_duplicate), onDuplicate),
                    LavaContextAction(
                        id = "delete",
                        label = stringResource(R.string.canvas_delete),
                        onClick = onDelete,
                        destructive = true,
                        confirmation = null,
                    ),
                ),
            )
        }
        PageNumber(shownIndex + 1, isCurrent)
    }
}

@Composable
private fun PageNumber(number: Int, isCurrent: Boolean) {
    val label = stringResource(R.string.canvas_page_label, number)
    Text(
        text = number.toString(),
        style = MaterialTheme.typography.labelMedium,
        color = if (isCurrent) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .background(if (isCurrent) MaterialTheme.colorScheme.primary else ComposeColor.Transparent, MaterialTheme.shapes.small)
            .padding(horizontal = 10.dp, vertical = 2.dp)
            .semantics { contentDescription = label },
    )
}

/** The page as a sheet of paper in its own proportions. */
@Composable
private fun PagePicture(source: PageThumbnailSource, spec: PageSpec, width: Dp, isCurrent: Boolean, elevation: Dp) {
    val bitmap = rememberPageThumbnail(source, spec, widthPx = with(LocalDensity.current) { width.roundToPx() })
    val shape = MaterialTheme.shapes.extraSmall
    Box(
        modifier = Modifier
            .width(width)
            .height(width * (spec.heightPx / spec.widthPx))
            .shadow(elevation, shape)
            .background(ComposeColor(0xFFF0F0F0), shape)
            .border(
                if (isCurrent) 3.dp else 1.dp,
                if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                shape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = stringResource(R.string.canvas_page_thumbnail_description, spec.index + 1),
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                Icons.Default.Description,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(40.dp),
            )
        }
    }
}

/** Adds a page after the last one, whose proportions a new page takes. */
@Composable
private fun AddPageTile(width: Dp, pageRatio: Float, enabled: Boolean, onClick: () -> Unit) {
    val label = stringResource(R.string.canvas_tool_add_page)
    val shape = MaterialTheme.shapes.extraSmall
    Box(
        modifier = Modifier
            .width(width)
            // A very long page would make a tile that is mostly out of sight.
            .height(width * pageRatio.coerceIn(0.5f, 1.5f))
            .testTag("pages-action-add-page")
            .lavaFocusIndicator()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Default.Add, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
