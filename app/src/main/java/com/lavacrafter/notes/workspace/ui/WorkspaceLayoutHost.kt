package com.lavacrafter.notes.workspace.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.data.NoteEntity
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
    workspaceViewModel: WorkspaceViewModel,
    strokeManager: StrokeManager,
    contentRepository: DocumentSource,
    appPreferences: AppPreferences,
    noteDao: NoteDao,
    folders: List<FolderEntity>,
    notes: List<NoteEntity>,
    selectedFolderId: Long?,
    onFolderSelected: (Long?) -> Unit,
    onPreviewPathUpdated: (Long, String?) -> Unit,
    onPaneBounds: (PaneId, Rect) -> Unit,
    onDragStart: (Long, String, Offset) -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    workspaceSidebarState: CanvasSidebarHostState,
    workspaceToolbarBounds: Rect?,
    onWorkspaceToolbarBoundsChanged: (Rect?) -> Unit,
    onWorkspaceChromeContent: (PaneId, CanvasHostedChromeContent?) -> Unit,
    onWorkspaceSidebarContent: (PaneId, CanvasSidebarContent?) -> Unit,
    readingTabId: TabId? = null,
    onReadingModeChanged: (TabId, Boolean) -> Unit = { _, _ -> },
) {
    when (node) {
        is WorkspaceLayoutNode.Pane -> WorkspacePaneHost(
            node.paneId, state, workspaceViewModel, strokeManager, contentRepository, appPreferences,
            noteDao, folders, notes, selectedFolderId, onFolderSelected, onPreviewPathUpdated,
            onPaneBounds, onDragStart, onDrag, onDragEnd, onDragCancel,
            workspaceSidebarState, workspaceToolbarBounds, onWorkspaceToolbarBoundsChanged,
            onWorkspaceChromeContent, onWorkspaceSidebarContent, readingTabId, onReadingModeChanged,
        )
        is WorkspaceLayoutNode.Split -> BoxWithConstraints(Modifier.fillMaxSize()) {
            val extentPx = with(LocalDensity.current) {
                if (node.orientation == SplitOrientation.Horizontal) maxWidth.toPx() else maxHeight.toPx()
            }
            val first: @Composable () -> Unit = {
                WorkspaceLayoutHost(
                    node.first, WorkspaceLayoutPath(path.childIndices + 0), state, workspaceViewModel,
                    strokeManager, contentRepository, appPreferences, noteDao, folders, notes, selectedFolderId,
                    onFolderSelected, onPreviewPathUpdated, onPaneBounds, onDragStart, onDrag, onDragEnd, onDragCancel,
                    workspaceSidebarState, workspaceToolbarBounds, onWorkspaceToolbarBoundsChanged,
                    onWorkspaceChromeContent, onWorkspaceSidebarContent, readingTabId, onReadingModeChanged,
                )
            }
            val second: @Composable () -> Unit = {
                WorkspaceLayoutHost(
                    node.second, WorkspaceLayoutPath(path.childIndices + 1), state, workspaceViewModel,
                    strokeManager, contentRepository, appPreferences, noteDao, folders, notes, selectedFolderId,
                    onFolderSelected, onPreviewPathUpdated, onPaneBounds, onDragStart, onDrag, onDragEnd, onDragCancel,
                    workspaceSidebarState, workspaceToolbarBounds, onWorkspaceToolbarBoundsChanged,
                    onWorkspaceChromeContent, onWorkspaceSidebarContent, readingTabId, onReadingModeChanged,
                )
            }
            if (node.orientation == SplitOrientation.Horizontal) {
                Row(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(node.ratio).fillMaxHeight()) { first() }
                    WorkspaceSplitDivider(horizontal = true, keyboardStepPx = extentPx * 0.05f) { delta ->
                        workspaceViewModel.updateSplitRatio(path, node.ratio + delta / extentPx.coerceAtLeast(1f))
                    }
                    Box(Modifier.weight(1f - node.ratio).fillMaxHeight()) { second() }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(node.ratio).fillMaxWidth()) { first() }
                    WorkspaceSplitDivider(horizontal = false, keyboardStepPx = extentPx * 0.05f) { delta ->
                        workspaceViewModel.updateSplitRatio(path, node.ratio + delta / extentPx.coerceAtLeast(1f))
                    }
                    Box(Modifier.weight(1f - node.ratio).fillMaxWidth()) { second() }
                }
            }
        }
    }
}

@Composable
private fun WorkspaceSplitDivider(
    horizontal: Boolean,
    keyboardStepPx: Float,
    onDelta: (Float) -> Unit,
) {
    val dividerColor = MaterialTheme.colorScheme.outlineVariant
    val resizeDescription = stringResource(R.string.workspace_resize_split)
    Box(
        Modifier
            .then(
                if (horizontal) {
                    Modifier.fillMaxHeight().width(48.dp)
                } else {
                    Modifier.fillMaxWidth().height(48.dp)
                },
            )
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
            .pointerInput(horizontal) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    onDelta(if (horizontal) dragAmount.x else dragAmount.y)
                }
            },
    )
}
