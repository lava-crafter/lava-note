package com.lavacrafter.notes.workspace.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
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
import com.lavacrafter.notes.canvas.ui.CanvasSidebarHostState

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
    onWorkspaceChromeContent: (PaneId, WorkspaceChromeContent?) -> Unit,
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
                    WorkspaceSplitDivider(horizontal = true) { delta ->
                        workspaceViewModel.updateSplitRatio(path, node.ratio + delta / extentPx.coerceAtLeast(1f))
                    }
                    Box(Modifier.weight(1f - node.ratio).fillMaxHeight()) { second() }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(node.ratio).fillMaxWidth()) { first() }
                    WorkspaceSplitDivider(horizontal = false) { delta ->
                        workspaceViewModel.updateSplitRatio(path, node.ratio + delta / extentPx.coerceAtLeast(1f))
                    }
                    Box(Modifier.weight(1f - node.ratio).fillMaxWidth()) { second() }
                }
            }
        }
    }
}

@Composable
private fun WorkspaceSplitDivider(horizontal: Boolean, onDelta: (Float) -> Unit) {
    Box(
        Modifier
            .then(if (horizontal) Modifier.fillMaxHeight().size(width = 8.dp, height = 1.dp) else Modifier.fillMaxWidth().size(width = 1.dp, height = 8.dp))
            .background(MaterialTheme.colorScheme.outlineVariant)
            .pointerInput(horizontal) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    onDelta(if (horizontal) dragAmount.x else dragAmount.y)
                }
            },
    )
}
