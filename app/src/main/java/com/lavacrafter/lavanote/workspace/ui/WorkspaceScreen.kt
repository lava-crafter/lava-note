package com.lavacrafter.notes.workspace.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.zIndex
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lavacrafter.notes.CanvasScreen
import com.lavacrafter.notes.MathPageScreen
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.workspace.PaneDestination
import com.lavacrafter.notes.workspace.PaneDocumentKey
import com.lavacrafter.notes.workspace.ROOT_PANE_ID
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import com.lavacrafter.notes.workspace.WorkspaceRetainedDocumentState
import com.lavacrafter.notes.workspace.WorkspaceRetainedPaneState
import com.lavacrafter.notes.workspace.library.WorkspaceLibraryViewModel

@Composable
fun WorkspaceScreen(
    workspaceViewModel: WorkspaceViewModel,
    strokeManager: StrokeManager,
    contentRepository: DocumentSource,
    onPreviewPathUpdated: (Long, String?) -> Unit,
    onWorkspaceEmpty: () -> Unit,
    libraryViewModel: WorkspaceLibraryViewModel = viewModel(),
) {
    val state by workspaceViewModel.state.collectAsState()
    val folders by libraryViewModel.folders.collectAsState()
    val notes by libraryViewModel.notes.collectAsState()
    val selectedFolderId by libraryViewModel.selectedFolderId.collectAsState()
    val pane = state.panes.getValue(ROOT_PANE_ID)
    val activeNoteId = pane.activeNoteId

    BackHandler(enabled = activeNoteId != null) { workspaceViewModel.close(requireNotNull(activeNoteId)) }

    Box(Modifier.fillMaxSize()) {
        val renderedNoteIds = buildList {
            addAll(pane.tabs)
            state.recentlyClosed?.noteId?.takeIf { it !in pane.tabs }?.let(::add)
        }
        renderedNoteIds.forEach { noteId -> key(noteId) {
            val active = noteId == activeNoteId
            val viewState = state.viewStates[PaneDocumentKey(ROOT_PANE_ID, noteId)]
                ?: state.recentlyClosed?.takeIf { it.noteId == noteId }?.viewState
            val document = state.documents[noteId] ?: state.recentlyClosed?.document?.takeIf { it.noteId == noteId }
            if (viewState != null && document != null) {
            val retainedDocument = document.sessionIdentity as WorkspaceRetainedDocumentState
            val retainedPane = viewState.retainedPaneIdentity as WorkspaceRetainedPaneState
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(if (active) 1f else 0f)
                    .alpha(if (active) 1f else 0f),
            ) {
                CanvasScreen(
                    noteId = noteId,
                    strokeManager = strokeManager,
                    contentRepository = contentRepository,
                    pendingMathEmbedInsert = viewState.pendingMathEmbedInsert,
                    onConsumePendingMathEmbedInsert = { workspaceViewModel.consumeMathEmbed(noteId) },
                    mathRefreshToken = viewState.mathRefreshToken,
                    onNavigateToMathPage = { workspaceViewModel.openMath(noteId, it) },
                    onNavigateBack = { workspaceViewModel.close(noteId) },
                    onPreviewPathUpdated = { onPreviewPathUpdated(noteId, it) },
                    handleSystemBack = false,
                    notesSidebarContent = {
                        NotesSidebarContent(
                            folders = folders,
                            notes = notes,
                            selectedFolderId = selectedFolderId,
                            onFolderSelected = libraryViewModel::selectFolder,
                            onNoteSelected = workspaceViewModel::openNote,
                        )
                    },
                    retainedDocumentState = retainedDocument.canvasDocumentState,
                    retainedCanvasUiState = retainedPane.canvasUiState,
                    retainedLoadCoordinator = retainedDocument.loadCoordinator,
                    runtimeActive = active && viewState.destination is PaneDestination.Canvas,
                )
                val destination = viewState.destination
                if (destination is PaneDestination.MathPage) {
                    MathPageScreen(
                        noteId = noteId,
                        workspaceId = destination.workspaceId,
                        workspacePageId = destination.workspacePageId,
                        contentRepository = contentRepository,
                        returnTarget = destination.returnTarget,
                        onConfirmEmbedSelection = { workspaceViewModel.confirmMathEmbed(noteId, it) },
                        onNavigateBack = { workspaceViewModel.showCanvas(noteId) },
                        onPreviewPathUpdated = { onPreviewPathUpdated(noteId, it) },
                    )
                }
            }
            }
        } }

        PaneTabBar(
            collapsed = pane.isTabBarCollapsed,
            tabs = pane.tabs,
            activeNoteId = activeNoteId,
            title = { state.documents[it]?.title ?: state.recentlyClosed?.document?.takeIf { doc -> doc.noteId == it }?.title ?: "笔记 $it" },
            onActivate = workspaceViewModel::activate,
            onClose = workspaceViewModel::close,
            onCollapsedChange = workspaceViewModel::setTabBarCollapsed,
            modifier = Modifier.align(Alignment.TopCenter).zIndex(2f),
        )
    }

    LaunchedEffect(pane.tabs.isEmpty()) {
        if (pane.tabs.isEmpty()) onWorkspaceEmpty()
    }
}

@Composable
private fun PaneTabBar(
    collapsed: Boolean,
    tabs: List<Long>,
    activeNoteId: Long?,
    title: (Long) -> String,
    onActivate: (Long) -> Unit,
    onClose: (Long) -> Unit,
    onCollapsedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (collapsed) {
        Surface(modifier = modifier.padding(top = 6.dp), shape = MaterialTheme.shapes.large, tonalElevation = 6.dp) {
            IconButton(onClick = { onCollapsedChange(false) }) {
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = "展开标签栏")
            }
        }
        return
    }
    Surface(modifier = modifier.fillMaxWidth(), tonalElevation = 6.dp) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            tabs.forEach { noteId ->
                val selected = noteId == activeNoteId
                Row(
                    modifier = Modifier
                        .widthIn(min = 100.dp, max = 210.dp)
                        .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.small)
                        .pointerInput(noteId) {
                            detectTapGestures(onTap = { onActivate(noteId) }, onDoubleTap = { onClose(noteId) })
                        }
                        .padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(title(noteId), maxLines = 1, modifier = Modifier.weight(1f))
                    IconButton(onClick = { onClose(noteId) }) { Icon(Icons.Default.Close, contentDescription = "关闭 ${title(noteId)}") }
                }
            }
            IconButton(onClick = { onCollapsedChange(true) }) {
                Icon(Icons.Default.KeyboardArrowUp, contentDescription = "折叠标签栏")
            }
        }
    }
}
