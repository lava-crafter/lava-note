// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.offset
import kotlin.math.roundToInt
import com.lavacrafter.notes.tasks.domain.TaskSnapshot
import kotlinx.coroutines.flow.Flow
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.canvas.tools.CanvasBrushController
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.workspace.PaneId
import com.lavacrafter.notes.workspace.SplitOrientation
import com.lavacrafter.notes.workspace.WorkspaceLayoutNode
import com.lavacrafter.notes.workspace.WorkspaceLayoutPath
import com.lavacrafter.notes.workspace.WorkspaceState
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import com.lavacrafter.notes.workspace.TabId
import com.lavacrafter.notes.canvas.ui.CanvasSidebarContent
import com.lavacrafter.notes.canvas.ui.CanvasHostedChromeContent
import com.lavacrafter.notes.canvas.ui.CanvasSidebarHostState
import com.lavacrafter.notes.ui.design.component.lavaFocusIndicator

@Composable
internal fun WorkspaceLayoutHost(
    node: WorkspaceLayoutNode,
    path: WorkspaceLayoutPath,
    state: WorkspaceState,
    workspaceVisible: Boolean,
    workspaceViewModel: WorkspaceViewModel,
    strokeManager: StrokeManager,
    contentRepository: DocumentSource,
    appPreferences: AppPreferences,
    brushController: CanvasBrushController,
    noteDao: NoteDao,
    folders: List<FolderEntity>,
    notes: List<NoteEntity>,
    selectedFolderId: Long?,
    onFolderSelected: (Long?) -> Unit,
    onPreviewPathUpdated: (Long, NotePreviewGenerationResult) -> Unit,
    onPaneBounds: (PaneId, Rect) -> Unit,
    onDragStart: (Long, String, Offset) -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    workspaceSidebarState: CanvasSidebarHostState,
    workspaceToolbarBounds: Rect?,
    workspaceTabsBounds: Rect?,
    onWorkspaceToolbarBoundsChanged: (Rect?) -> Unit,
    onWorkspaceChromeContent: (PaneId, CanvasHostedChromeContent?) -> Unit,
    onWorkspaceSidebarContent: (PaneId, CanvasSidebarContent?) -> Unit,
    readingTabId: TabId? = null,
    onReadingModeChanged: (TabId, Boolean) -> Unit = { _, _ -> },
    taskSidebarContent: (@Composable (PaneId, Long) -> Unit)? = null,
    noteExpansionState: com.lavacrafter.notes.library.ui.NoteBrowserExpansionState = com.lavacrafter.notes.library.ui.rememberNoteBrowserExpansionState(),
    taskSnapshots: Flow<TaskSnapshot>? = null,
) {
    when (node) {
        is WorkspaceLayoutNode.Pane -> WorkspacePaneHost(
            node.paneId, state, workspaceVisible, workspaceViewModel, strokeManager, contentRepository, appPreferences,
            brushController, noteDao, folders, notes, selectedFolderId, onFolderSelected, onPreviewPathUpdated,
            onPaneBounds, onDragStart, onDrag, onDragEnd, onDragCancel,
            workspaceSidebarState, workspaceToolbarBounds, workspaceTabsBounds, onWorkspaceToolbarBoundsChanged,
            onWorkspaceChromeContent, onWorkspaceSidebarContent, readingTabId, onReadingModeChanged, taskSidebarContent, noteExpansionState, taskSnapshots,
        )
        is WorkspaceLayoutNode.Split -> {
            val first: @Composable BoxScope.() -> Unit = {
                WorkspaceLayoutHost(
                    node.first, WorkspaceLayoutPath(path.childIndices + 0), state, workspaceVisible, workspaceViewModel,
                    strokeManager, contentRepository, appPreferences, brushController, noteDao, folders, notes, selectedFolderId,
                    onFolderSelected, onPreviewPathUpdated, onPaneBounds, onDragStart, onDrag, onDragEnd, onDragCancel,
                    workspaceSidebarState, workspaceToolbarBounds, workspaceTabsBounds, onWorkspaceToolbarBoundsChanged,
                    onWorkspaceChromeContent, onWorkspaceSidebarContent, readingTabId, onReadingModeChanged, taskSidebarContent, noteExpansionState, taskSnapshots,
                )
            }
            val second: @Composable BoxScope.() -> Unit = {
                WorkspaceLayoutHost(
                    node.second, WorkspaceLayoutPath(path.childIndices + 1), state, workspaceVisible, workspaceViewModel,
                    strokeManager, contentRepository, appPreferences, brushController, noteDao, folders, notes, selectedFolderId,
                    onFolderSelected, onPreviewPathUpdated, onPaneBounds, onDragStart, onDrag, onDragEnd, onDragCancel,
                    workspaceSidebarState, workspaceToolbarBounds, workspaceTabsBounds, onWorkspaceToolbarBoundsChanged,
                    onWorkspaceChromeContent, onWorkspaceSidebarContent, readingTabId, onReadingModeChanged, taskSidebarContent, noteExpansionState, taskSnapshots,
                )
            }
            WorkspaceSplitContainer(
                orientation = node.orientation,
                ratio = node.ratio,
                onDeltaPx = { deltaPx, extentPx ->
                    workspaceViewModel.updateSplitRatio(
                        path,
                        node.ratio + deltaPx / extentPx.coerceAtLeast(1f),
                    )
                },
                first = first,
                second = second,
            )
        }
    }
}

@Composable
internal fun WorkspaceSplitContainer(
    orientation: SplitOrientation,
    ratio: Float,
    onDeltaPx: (deltaPx: Float, extentPx: Float) -> Unit,
    first: @Composable BoxScope.() -> Unit,
    second: @Composable BoxScope.() -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val extentPx = with(density) {
            if (orientation == SplitOrientation.Horizontal) maxWidth.toPx() else maxHeight.toPx()
        }
        val geometry = resolveWorkspaceSplitGeometry(extentPx, ratio)
        val handleOffsetPx = (geometry.boundaryPx - with(density) { 24.dp.toPx() }).roundToInt()
        val horizontal = orientation == SplitOrientation.Horizontal
        Box(Modifier.fillMaxSize()) {
            if (horizontal) {
                Row(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(ratio).fillMaxHeight(), content = first)
                    Box(Modifier.weight(1f - ratio).fillMaxHeight(), content = second)
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(ratio).fillMaxWidth(), content = first)
                    Box(Modifier.weight(1f - ratio).fillMaxWidth(), content = second)
                }
            }

            WorkspaceSplitDivider(
                horizontal = horizontal,
                keyboardStepPx = geometry.keyboardStepPx,
                onDelta = { deltaPx -> onDeltaPx(deltaPx, extentPx) },
                modifier = Modifier.offset {
                    if (orientation == SplitOrientation.Horizontal) {
                        IntOffset(handleOffsetPx, 0)
                    } else {
                        IntOffset(0, handleOffsetPx)
                    }
                },
            )
        }
    }
}

internal fun isWorkspaceSplitResizePointer(pointerType: PointerType): Boolean =
    pointerType == PointerType.Touch || pointerType == PointerType.Mouse

@Composable
private fun WorkspaceSplitDivider(
    horizontal: Boolean,
    keyboardStepPx: Float,
    onDelta: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val dividerColor = MaterialTheme.colorScheme.outlineVariant
    val resizeDescription = stringResource(R.string.workspace_resize_split)
    val currentOnDelta by rememberUpdatedState(onDelta)
    Box(
        Modifier
            .then(
                if (horizontal) {
                    Modifier.fillMaxHeight().width(48.dp)
                } else {
                    Modifier.fillMaxWidth().height(48.dp)
                },
            )
            .then(modifier)
            // Do not move this listener to WorkspaceSplitContainer: its canvas children host
            // AndroidViews that must receive non-resize stylus streams directly.
            .pointerInput(horizontal) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!isWorkspaceSplitResizePointer(down.type)) {
                        return@awaitEachGesture
                    }

                    down.consume()
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.changedToUpIgnoreConsumed()) break
                        val delta = change.positionChange()
                        if (delta != Offset.Zero) {
                            change.consume()
                            currentOnDelta(if (horizontal) delta.x else delta.y)
                        }
                    }
                }
            }
            .drawBehind {
                if (horizontal) {
                    drawRect(
                        color = dividerColor,
                        topLeft = Offset(size.width / 2f - 0.5f, 0f),
                        size = androidx.compose.ui.geometry.Size(1f, size.height),
                    )
                } else {
                    drawRect(
                        color = dividerColor,
                        topLeft = Offset(0f, size.height / 2f - 0.5f),
                        size = androidx.compose.ui.geometry.Size(size.width, 1f),
                    )
                }
            }
            .focusable()
            .lavaFocusIndicator()
            .semantics {
                contentDescription = resizeDescription
            }
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) {
                    false
                } else {
                    val delta = when {
                        horizontal && event.key == Key.DirectionLeft -> -keyboardStepPx
                        horizontal && event.key == Key.DirectionRight -> keyboardStepPx
                        !horizontal && event.key == Key.DirectionUp -> -keyboardStepPx
                        !horizontal && event.key == Key.DirectionDown -> keyboardStepPx
                        else -> null
                    }
                    delta?.let {
                        onDelta(it)
                        true
                    } ?: false
                }
            }
    )
}
