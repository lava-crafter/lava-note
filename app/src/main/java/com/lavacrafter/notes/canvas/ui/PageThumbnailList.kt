// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.R
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.data.PageBackgroundKind
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.model.PageSpec
import com.lavacrafter.notes.ui.design.component.LavaCard
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import com.lavacrafter.notes.ui.design.component.LavaDialog
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.LavaMenu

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
    onMovePageAfter: (sourcePageId: Long, sourcePageIndex: Int, targetPageId: Long, targetPageIndex: Int) -> Unit,
    onUpdatePageDefaults: (NotePageDefaults) -> Unit,
) {
    if (source == null) return

    val pageLayout = source.pageLayout
    val pageContentById = source.pageContents.associateBy { it.pageId }
    var deleteTargetId by remember { mutableStateOf<Long?>(null) }
    var editDefaults by remember { mutableStateOf(false) }
    var draggedPageId by remember { mutableStateOf<Long?>(null) }
    var dropTargetPageId by remember { mutableStateOf<Long?>(null) }
    val thumbnailBounds = remember { mutableStateMapOf<Long, Rect>() }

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
        PageThumbnailColumn(
            pageIds = pageLayout.pageSpecs.map { it.pageId }, currentPageId = currentPageId,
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
        ) { pageId ->
                val spec = specsById.getValue(pageId)
                PageThumbnailItem(
                    spec = spec,
                    source = source,
                    onPageSelected = onPageSelected,
                    pageContent = pageContentById[spec.pageId],
                    pageActionInFlight = pageActionInFlight,
                    isDragged = draggedPageId == spec.pageId,
                    isCurrent = currentPageId == spec.pageId,
                    isDropTarget = dropTargetPageId == spec.pageId && draggedPageId != spec.pageId,
                    onBoundsChanged = { thumbnailBounds[spec.pageId] = it },
                    onDragStart = { startY ->
                        draggedPageId = spec.pageId
                        dropTargetPageId = spec.pageId
                        thumbnailBounds[spec.pageId]?.let { bounds ->
                            dropTargetPageId = nearestPageIdForY(thumbnailBounds, bounds.top + startY)
                        }
                    },
                    onDrag = { startY, dragY ->
                        thumbnailBounds[spec.pageId]?.let { bounds ->
                            dropTargetPageId = nearestPageIdForY(thumbnailBounds, bounds.top + startY + dragY)
                        }
                    },
                    onDragEnd = {
                        val sourceId = draggedPageId
                        val targetId = dropTargetPageId
                        val targetSpec = pageLayout.pageSpecById(targetId ?: -1L)
                        if (sourceId != null && targetId != null && sourceId != targetId && targetSpec != null) {
                            onMovePageAfter(sourceId, spec.index, targetId, targetSpec.index)
                        }
                        draggedPageId = null
                        dropTargetPageId = null
                    },
                    onDragCancel = {
                        draggedPageId = null
                        dropTargetPageId = null
                    },
                    onInsertAfter = { onInsertPageAfter(spec.pageId, spec.index) },
                    onDuplicate = { onDuplicatePage(spec.pageId, spec.index) },
                    onDelete = { deleteTargetId = spec.pageId },
                )
        }
    }
}

@Composable
private fun PageThumbnailItem(
    spec: PageSpec,
    source: PageThumbnailSource,
    onPageSelected: (Int) -> Unit,
    pageContent: PageContentData?,
    pageActionInFlight: Boolean,
    isDragged: Boolean,
    isCurrent: Boolean,
    isDropTarget: Boolean,
    onBoundsChanged: (Rect) -> Unit,
    onDragStart: (Float) -> Unit,
    onDrag: (startY: Float, dragY: Float) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    onInsertAfter: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    val bitmap = rememberPageThumbnail(source, spec, widthPx = with(LocalDensity.current) { 120.dp.roundToPx() })

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("page-thumbnail:${spec.pageId}")
            .semantics { selected = isCurrent }
            .onGloballyPositioned { onBoundsChanged(it.boundsInParent()) }
            .pointerInput(spec.pageId, pageActionInFlight) {
                var startY = 0f
                var accumulatedDragY = 0f
                detectDragGesturesAfterLongPress(
                    onDragStart = { offset ->
                        if (!pageActionInFlight) {
                            startY = offset.y
                            accumulatedDragY = 0f
                            onDragStart(startY)
                        }
                    },
                    onDragEnd = onDragEnd,
                    onDragCancel = onDragCancel,
                    onDrag = { change, dragAmount ->
                        change.consume()
                        accumulatedDragY += dragAmount.y
                        onDrag(startY, accumulatedDragY)
                    },
                )
            }
            .clickable(enabled = !pageActionInFlight && !isDragged) { onPageSelected(spec.index) },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .width(120.dp)
                .height(120.dp * (spec.heightPx / spec.widthPx))
                .background(ComposeColor(0xFFF0F0F0), MaterialTheme.shapes.extraSmall)
                .border(
                    if (isDropTarget || isCurrent) 3.dp else 1.dp,
                    if (isDropTarget || isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    MaterialTheme.shapes.extraSmall,
                ),
            contentAlignment = Alignment.Center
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
            Box(modifier = Modifier.align(Alignment.BottomEnd)) {
                var menuExpanded by remember(spec.pageId) { mutableStateOf(false) }
                LavaIconButton(
                    onClick = { menuExpanded = true },
                    enabled = !pageActionInFlight && !isDragged,
                    modifier = Modifier.automationTag("page-thumbnail-actions:${spec.pageId}"),
                    contentDescription = stringResource(R.string.canvas_page_actions),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Icon(Icons.Default.MoreVert, contentDescription = null)
                }
                LavaMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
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
        }
        Text(
            text = stringResource(R.string.canvas_page_label, spec.index + 1),
            style = MaterialTheme.typography.labelSmall,
        )
        if (BuildConfig.DEBUG) {
            Text(
                text = buildString {
                    append("id=${spec.pageId} · ${pageContent?.pageKind} · ")
                    append("${pageContent?.pageSize?.width?.toInt()}×${pageContent?.pageSize?.height?.toInt()} · ")
                    append(pageContent?.background?.kind ?: PageBackgroundKind.BLANK)
                    pageContent?.background?.pdfSourcePageIndex?.let { append(" · pdfSource=$it") }
                },
                style = MaterialTheme.typography.labelSmall,
            )
        }
        if (isDropTarget) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
    }
}

private fun nearestPageIdForY(
    bounds: Map<Long, Rect>,
    y: Float,
): Long? {
    return bounds.minByOrNull { (_, rect) -> kotlin.math.abs(rect.center.y - y) }?.key
}
