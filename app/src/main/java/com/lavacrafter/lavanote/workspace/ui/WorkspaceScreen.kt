package com.lavacrafter.notes.workspace.ui

import android.view.MotionEvent
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lavacrafter.notes.CanvasScreen
import com.lavacrafter.notes.MathPageScreen
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.WorkspaceBackAction
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.workspace.PaneDestination
import com.lavacrafter.notes.workspace.PaneDocumentKey
import com.lavacrafter.notes.workspace.PaneId
import com.lavacrafter.notes.workspace.SplitOrientation
import com.lavacrafter.notes.workspace.WorkspaceLayoutNode
import com.lavacrafter.notes.workspace.WorkspaceLayoutPath
import com.lavacrafter.notes.workspace.WorkspaceBackResult
import com.lavacrafter.notes.workspace.WorkspaceBackStateMachine
import com.lavacrafter.notes.workspace.WorkspaceRetainedDocumentState
import com.lavacrafter.notes.workspace.WorkspaceRetainedPaneState
import com.lavacrafter.notes.workspace.WorkspaceState
import com.lavacrafter.notes.workspace.WorkspaceTabRef
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import com.lavacrafter.notes.workspace.leafPaneIdsInVisualOrder
import com.lavacrafter.notes.workspace.library.WorkspaceLibraryViewModel
import com.lavacrafter.notes.ui.system.WindowExperienceController
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private data class WorkspaceNoteDrag(
    val noteId: Long,
    val title: String,
    val pointer: Offset,
)

private val paneColors = listOf(Color(0xFF4EA3FF), Color(0xFFFF8A4E), Color(0xFF70D68C))
private const val WORKSPACE_DRAG_LOG_TAG = "WorkspaceDrag"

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
    val rememberedBackAction by workspaceViewModel.rememberedBackAction.collectAsState()
    val folders by libraryViewModel.folders.collectAsState()
    val notes by libraryViewModel.notes.collectAsState()
    val selectedFolderId by libraryViewModel.selectedFolderId.collectAsState()
    val paneBounds = remember { mutableStateMapOf<PaneId, Rect>() }
    var workspaceBounds by remember { mutableStateOf(Rect.Zero) }
    var drag by remember { mutableStateOf<WorkspaceNoteDrag?>(null) }
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val activity = context as? ComponentActivity
    val cancelHeightPx = with(density) { 72.dp.toPx() }
    val focusedPane = state.panes[state.focusedPaneId]
    val focusedNoteId = focusedPane?.activeNoteId
    val focusedDestination = focusedNoteId?.let { state.viewStates[PaneDocumentKey(state.focusedPaneId, it)]?.destination }
    val backStateMachine = remember { WorkspaceBackStateMachine() }
    var showBackChoiceDialog by remember { mutableStateOf(false) }
    var rememberBackChoice by remember { mutableStateOf(false) }

    LaunchedEffect(state.panes.keys) {
        paneBounds.keys.retainAll(state.panes.keys)
    }

    DisposableEffect(activity) {
        if (activity == null) {
            onDispose { }
        } else {
            val immersiveSession = WindowExperienceController.enterImmersive(activity)
            val refreshSession = WindowExperienceController.enterHighestRefreshRate(activity)
            onDispose {
                refreshSession.restore()
                immersiveSession.restore()
            }
        }
    }

    fun executeBackAction(action: WorkspaceBackAction) {
        when (action) {
            WorkspaceBackAction.CloseFocusedTab -> focusedNoteId?.let {
                workspaceViewModel.close(WorkspaceTabRef(state.focusedPaneId, it))
            }
            WorkspaceBackAction.CloseWorkspace -> workspaceViewModel.closeWorkspace()
        }
    }

    BackHandler(enabled = focusedNoteId != null) {
        if (focusedDestination is PaneDestination.MathPage) {
            backStateMachine.reset()
            workspaceViewModel.showCanvas(state.focusedPaneId, requireNotNull(focusedNoteId))
        } else {
            when (val result = backStateMachine.onBack(SystemClock.uptimeMillis(), rememberedBackAction)) {
                WorkspaceBackResult.FirstBackArmed -> Toast.makeText(context, "再次返回以继续", Toast.LENGTH_SHORT).show()
                WorkspaceBackResult.ShowChoiceDialog -> showBackChoiceDialog = true
                is WorkspaceBackResult.Execute -> executeBackAction(result.action)
            }
        }
    }

    val dropHit = drag?.let { activeDrag ->
        resolveWorkspaceDropTarget(
            pointer = activeDrag.pointer,
            workspaceBounds = workspaceBounds,
            paneBounds = paneBounds,
            cancelAreaHeightPx = cancelHeightPx,
            allowedDirections = { paneId -> workspaceViewModel.allowedDropTargets(paneId, activeDrag.noteId) },
        )
    } ?: WorkspaceDropHit.None

    fun finishDrag(commit: Boolean) {
        val activeDrag = drag
        val finalHit = activeDrag?.let {
            resolveWorkspaceDropTarget(
                pointer = it.pointer,
                workspaceBounds = workspaceBounds,
                paneBounds = paneBounds,
                cancelAreaHeightPx = cancelHeightPx,
                allowedDirections = { paneId -> workspaceViewModel.allowedDropTargets(paneId, it.noteId) },
            )
        } ?: WorkspaceDropHit.None
        val splitPaneId = if (commit && activeDrag != null && finalHit is WorkspaceDropHit.Pane && finalHit.enabled) {
            workspaceViewModel.splitPaneWithNote(finalHit.paneId, finalHit.direction, activeDrag.noteId)
        } else {
            null
        }
        if (activeDrag != null) {
            val target = when (finalHit) {
                is WorkspaceDropHit.Pane -> "pane=${finalHit.paneId.value} direction=${finalHit.direction} enabled=${finalHit.enabled}"
                WorkspaceDropHit.Cancel -> "cancel"
                WorkspaceDropHit.None -> "none"
            }
            Log.d(
                WORKSPACE_DRAG_LOG_TAG,
                "finish note=${activeDrag.noteId} commit=$commit target=$target splitPane=${splitPaneId?.value}",
            )
        }
        drag = null
    }

    Box(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.systemBars)
            .onGloballyPositioned { workspaceBounds = it.boundsInRoot() },
    ) {
        WorkspaceLayoutHost(
            node = state.layout,
            path = WorkspaceLayoutPath(),
            state = state,
            workspaceViewModel = workspaceViewModel,
            strokeManager = strokeManager,
            contentRepository = contentRepository,
            folders = folders,
            notes = notes,
            selectedFolderId = selectedFolderId,
            onFolderSelected = libraryViewModel::selectFolder,
            onPreviewPathUpdated = onPreviewPathUpdated,
            onPaneBounds = { paneId, bounds -> paneBounds[paneId] = bounds },
            onDragStart = { noteId, title, pointer ->
                drag = WorkspaceNoteDrag(noteId, title, pointer)
                Log.d(WORKSPACE_DRAG_LOG_TAG, "start note=$noteId pointer=$pointer")
            },
            onDrag = { pointer -> drag = drag?.copy(pointer = pointer) },
            onDragEnd = { finishDrag(commit = true) },
            onDragCancel = { finishDrag(commit = false) },
        )

        GlobalPaneTabBar(
            state = state,
            collapsed = state.isTabBarCollapsed,
            onActivate = { tab ->
                workspaceViewModel.activate(tab)
                val branchId = state.viewStates[PaneDocumentKey(tab.paneId, tab.noteId)]?.activeBranchId
                if (branchId != null) scope.launch { contentRepository.setActiveNoteBranch(tab.noteId, branchId) }
            },
            onClose = workspaceViewModel::close,
            onCollapsedChange = workspaceViewModel::setTabBarCollapsed,
            modifier = Modifier.align(Alignment.TopCenter).zIndex(10f),
        )

        if (drag != null) {
            WorkspaceDragOverlay(
                drag = requireNotNull(drag),
                hit = dropHit,
                workspaceBounds = workspaceBounds,
                cancelHeightPx = cancelHeightPx,
                modifier = Modifier.fillMaxSize().zIndex(20f),
            )
        }
    }

    if (showBackChoiceDialog) {
        AlertDialog(
            onDismissRequest = {
                showBackChoiceDialog = false
                rememberBackChoice = false
                backStateMachine.reset()
            },
            title = { Text("关闭工作区") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = rememberBackChoice, onCheckedChange = { rememberBackChoice = it })
                    Text("不再询问")
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        if (rememberBackChoice) workspaceViewModel.rememberBackAction(WorkspaceBackAction.CloseFocusedTab)
                        showBackChoiceDialog = false
                        executeBackAction(WorkspaceBackAction.CloseFocusedTab)
                    }) { Text("关闭当前 tab") }
                    Button(onClick = {
                        if (rememberBackChoice) workspaceViewModel.rememberBackAction(WorkspaceBackAction.CloseWorkspace)
                        showBackChoiceDialog = false
                        executeBackAction(WorkspaceBackAction.CloseWorkspace)
                    }) { Text("关闭工作区") }
                }
            },
            dismissButton = {
                Button(onClick = {
                    showBackChoiceDialog = false
                    rememberBackChoice = false
                    backStateMachine.reset()
                }) { Text("取消") }
            },
        )
    }

    LaunchedEffect(state.panes.values.all { it.tabs.isEmpty() }) {
        if (state.panes.values.all { it.tabs.isEmpty() }) onWorkspaceEmpty()
    }
}

@Composable
private fun WorkspaceLayoutHost(
    node: WorkspaceLayoutNode,
    path: WorkspaceLayoutPath,
    state: WorkspaceState,
    workspaceViewModel: WorkspaceViewModel,
    strokeManager: StrokeManager,
    contentRepository: DocumentSource,
    folders: List<com.lavacrafter.notes.data.FolderEntity>,
    notes: List<com.lavacrafter.notes.data.NoteEntity>,
    selectedFolderId: Long?,
    onFolderSelected: (Long?) -> Unit,
    onPreviewPathUpdated: (Long, String?) -> Unit,
    onPaneBounds: (PaneId, Rect) -> Unit,
    onDragStart: (Long, String, Offset) -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
) {
    when (node) {
        is WorkspaceLayoutNode.Pane -> WorkspacePaneHost(
            paneId = node.paneId,
            state = state,
            workspaceViewModel = workspaceViewModel,
            strokeManager = strokeManager,
            contentRepository = contentRepository,
            folders = folders,
            notes = notes,
            selectedFolderId = selectedFolderId,
            onFolderSelected = onFolderSelected,
            onPreviewPathUpdated = onPreviewPathUpdated,
            onPaneBounds = onPaneBounds,
            onDragStart = onDragStart,
            onDrag = onDrag,
            onDragEnd = onDragEnd,
            onDragCancel = onDragCancel,
        )
        is WorkspaceLayoutNode.Split -> BoxWithConstraints(Modifier.fillMaxSize()) {
            val density = LocalDensity.current
            val extentPx = with(density) {
                if (node.orientation == SplitOrientation.Horizontal) maxWidth.toPx() else maxHeight.toPx()
            }
            val first: @Composable () -> Unit = {
                WorkspaceLayoutHost(
                    node.first, WorkspaceLayoutPath(path.childIndices + 0), state, workspaceViewModel,
                    strokeManager, contentRepository, folders, notes, selectedFolderId, onFolderSelected,
                    onPreviewPathUpdated, onPaneBounds, onDragStart, onDrag, onDragEnd, onDragCancel,
                )
            }
            val second: @Composable () -> Unit = {
                WorkspaceLayoutHost(
                    node.second, WorkspaceLayoutPath(path.childIndices + 1), state, workspaceViewModel,
                    strokeManager, contentRepository, folders, notes, selectedFolderId, onFolderSelected,
                    onPreviewPathUpdated, onPaneBounds, onDragStart, onDrag, onDragEnd, onDragCancel,
                )
            }
            if (node.orientation == SplitOrientation.Horizontal) {
                Row(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(node.ratio).fillMaxHeight()) { first() }
                    SplitDivider(horizontal = true) { delta ->
                        workspaceViewModel.updateSplitRatio(path, node.ratio + delta / extentPx.coerceAtLeast(1f))
                    }
                    Box(Modifier.weight(1f - node.ratio).fillMaxHeight()) { second() }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(node.ratio).fillMaxWidth()) { first() }
                    SplitDivider(horizontal = false) { delta ->
                        workspaceViewModel.updateSplitRatio(path, node.ratio + delta / extentPx.coerceAtLeast(1f))
                    }
                    Box(Modifier.weight(1f - node.ratio).fillMaxWidth()) { second() }
                }
            }
        }
    }
}

@Composable
private fun SplitDivider(horizontal: Boolean, onDelta: (Float) -> Unit) {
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

@Composable
private fun WorkspacePaneHost(
    paneId: PaneId,
    state: WorkspaceState,
    workspaceViewModel: WorkspaceViewModel,
    strokeManager: StrokeManager,
    contentRepository: DocumentSource,
    folders: List<com.lavacrafter.notes.data.FolderEntity>,
    notes: List<com.lavacrafter.notes.data.NoteEntity>,
    selectedFolderId: Long?,
    onFolderSelected: (Long?) -> Unit,
    onPreviewPathUpdated: (Long, String?) -> Unit,
    onPaneBounds: (PaneId, Rect) -> Unit,
    onDragStart: (Long, String, Offset) -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
) {
    val pane = state.panes[paneId] ?: return
    val noteId = pane.activeNoteId
    val focused = state.focusedPaneId == paneId
    val scope = rememberCoroutineScope()
    val color = paneColors[pane.colorSlot.mod(paneColors.size)]
    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { onPaneBounds(paneId, it.boundsInRoot()) }
            .border(if (focused) 3.dp else 1.dp, color.copy(alpha = if (focused) 0.95f else 0.35f))
            .pointerInteropFilter { event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        if (!focused) workspaceViewModel.focusPane(paneId)
                    }
                    MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                        if (!focused) workspaceViewModel.focusPane(paneId)
                    }
                }
                false
            },
    ) {
        if (noteId != null) key(paneId, noteId) {
            val viewState = state.viewStates[PaneDocumentKey(paneId, noteId)]
            val document = state.documents[noteId]
            if (viewState != null && document != null) {
            LaunchedEffect(paneId, noteId, viewState.branchInitialized) {
                if (!viewState.branchInitialized) {
                    val branchId = contentRepository.loadNoteBranches(noteId)
                        .firstOrNull { it.isActive }
                        ?.branchId
                        ?: viewState.activeBranchId
                    workspaceViewModel.initializePaneBranch(paneId, noteId, branchId)
                }
            }
            if (viewState.branchInitialized) {
            val retainedDocument = document.sessionIdentity as WorkspaceRetainedDocumentState
            val retainedPane = viewState.retainedPaneIdentity as WorkspaceRetainedPaneState
            CanvasScreen(
                noteId = noteId,
                strokeManager = strokeManager,
                contentRepository = contentRepository,
                pendingMathEmbedInsert = viewState.pendingMathEmbedInsert,
                onConsumePendingMathEmbedInsert = { workspaceViewModel.consumeMathEmbed(paneId, noteId) },
                mathRefreshToken = viewState.mathRefreshToken,
                onNavigateToMathPage = { workspaceViewModel.openMath(paneId, noteId, it) },
                onNavigateBack = { workspaceViewModel.close(WorkspaceTabRef(paneId, noteId)) },
                onPreviewPathUpdated = { onPreviewPathUpdated(noteId, it) },
                handleSystemBack = false,
                notesSidebarContent = if (focused && viewState.destination is PaneDestination.Canvas) {
                    {
                        NotesSidebarContent(
                            folders = folders,
                            notes = notes,
                            selectedFolderId = selectedFolderId,
                            onFolderSelected = onFolderSelected,
                            onNoteSelected = workspaceViewModel::openNote,
                            onNoteDragStart = { draggedNoteId, title, pointer ->
                                retainedPane.sidebarDragSourceRetained = true
                                retainedPane.canvasUiState.tool.sidebarVisible = false
                                onDragStart(draggedNoteId, title, pointer)
                            },
                            onNoteDrag = onDrag,
                            onNoteDragEnd = {
                                retainedPane.sidebarDragSourceRetained = false
                                onDragEnd()
                            },
                            onNoteDragCancel = {
                                retainedPane.sidebarDragSourceRetained = false
                                onDragCancel()
                            },
                        )
                    }
                } else null,
                retainedDocumentState = retainedDocument.branchDocumentState(viewState.activeBranchId),
                retainedCanvasUiState = retainedPane.canvasUiState,
                retainedLoadCoordinator = retainedDocument.loadCoordinator(viewState.activeBranchId),
                retainedHistoryStateProvider = { branchId ->
                    retainedPane.historyState(branchId, retainedDocument.historyCoordinator)
                },
                retainedHistoryCoordinator = retainedDocument.historyCoordinator,
                branchDocumentStateProvider = retainedDocument::branchDocumentState,
                onBranchActivated = { branchId -> workspaceViewModel.switchPaneBranch(paneId, noteId, branchId) },
                onBranchDeleted = { deletedBranchId, fallbackBranchId ->
                    workspaceViewModel.handleBranchDeleted(noteId, deletedBranchId, fallbackBranchId)
                },
                runtimeActive = viewState.destination is PaneDestination.Canvas,
                showWorkspaceChrome = focused && viewState.destination is PaneDestination.Canvas,
                applySystemBarsInsets = false,
                manageWindowExperience = false,
                keepSidebarComposed = retainedPane.sidebarDragSourceRetained,
                onDocumentInteractionStart = {
                    workspaceViewModel.focusPane(paneId)
                    scope.launch {
                        contentRepository.setActiveNoteBranch(noteId, viewState.activeBranchId)
                    }
                },
            )
            val destination = viewState.destination
            if (destination is PaneDestination.MathPage) {
                MathPageScreen(
                    noteId = noteId,
                    workspaceId = destination.workspaceId,
                    workspacePageId = destination.workspacePageId,
                    contentRepository = contentRepository,
                    returnTarget = destination.returnTarget,
                    onConfirmEmbedSelection = { workspaceViewModel.confirmMathEmbed(paneId, noteId, it) },
                    onNavigateBack = { workspaceViewModel.showCanvas(paneId, noteId) },
                    onPreviewPathUpdated = { onPreviewPathUpdated(noteId, it) },
                    sharedSession = retainedDocument.mathWorkspaceSession(destination.workspaceId, destination.workspacePageId),
                    retainedViewportState = retainedPane.mathViewport(noteId, destination.workspaceId, destination.workspacePageId),
                    manageWindowExperience = false,
                )
            }
            }
            }
        }
    }
}

@Composable
private fun GlobalPaneTabBar(
    state: WorkspaceState,
    collapsed: Boolean,
    onActivate: (WorkspaceTabRef) -> Unit,
    onClose: (WorkspaceTabRef) -> Unit,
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
    val tabs = state.layout.leafPaneIdsInVisualOrder().flatMap { paneId ->
        state.panes[paneId]?.tabs.orEmpty().map { WorkspaceTabRef(paneId, it) }
    }
    Surface(modifier = modifier.fillMaxWidth(), tonalElevation = 6.dp) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            tabs.forEach { tab ->
                val pane = state.panes.getValue(tab.paneId)
                val visible = pane.activeNoteId == tab.noteId
                val focused = visible && state.focusedPaneId == tab.paneId
                val color = paneColors[pane.colorSlot.mod(paneColors.size)]
                Row(
                    modifier = Modifier
                        .widthIn(min = 100.dp, max = 210.dp)
                        .background(
                            when {
                                focused -> color.copy(alpha = 0.35f)
                                visible -> color.copy(alpha = 0.18f)
                                else -> MaterialTheme.colorScheme.surfaceVariant
                            },
                            MaterialTheme.shapes.small,
                        )
                        .border(2.dp, color.copy(alpha = if (visible) 0.9f else 0.45f), MaterialTheme.shapes.small)
                        .clickable { onActivate(tab) }
                        .padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(state.documents[tab.noteId]?.title ?: "笔记 ${tab.noteId}", maxLines = 1, modifier = Modifier.weight(1f))
                    IconButton(onClick = { onClose(tab) }) {
                        Icon(Icons.Default.Close, contentDescription = "关闭标签")
                    }
                }
            }
            IconButton(onClick = { onCollapsedChange(true) }) {
                Icon(Icons.Default.KeyboardArrowUp, contentDescription = "折叠标签栏")
            }
        }
    }
}

@Composable
private fun BoxScope.WorkspaceDragOverlay(
    drag: WorkspaceNoteDrag,
    hit: WorkspaceDropHit,
    workspaceBounds: Rect,
    cancelHeightPx: Float,
    modifier: Modifier,
) {
    val density = LocalDensity.current
    val accent = when (hit) {
        is WorkspaceDropHit.Pane -> if (hit.enabled) Color(0x994EA3FF) else Color(0x99D84A4A)
        WorkspaceDropHit.Cancel -> Color(0x99D8953F)
        WorkspaceDropHit.None -> Color.Transparent
    }
    Canvas(modifier) {
        if (hit is WorkspaceDropHit.Pane) {
            val preview = Rect(
                hit.previewBounds.left - workspaceBounds.left,
                hit.previewBounds.top - workspaceBounds.top,
                hit.previewBounds.right - workspaceBounds.left,
                hit.previewBounds.bottom - workspaceBounds.top,
            )
            drawRect(accent, topLeft = preview.topLeft, size = preview.size)
        }
        val cancelTop = size.height - cancelHeightPx
        drawRect(
            color = if (hit == WorkspaceDropHit.Cancel) Color(0xCCD8953F) else Color(0x88444444),
            topLeft = Offset(0f, cancelTop),
            size = androidx.compose.ui.geometry.Size(size.width, cancelHeightPx),
        )
        drawCircle(Color(0xFF4EA3FF), radius = with(density) { 10.dp.toPx() }, center = drag.pointer - workspaceBounds.topLeft)
    }
    Surface(
        modifier = Modifier.offset {
            val local = drag.pointer - workspaceBounds.topLeft
            IntOffset(local.x.roundToInt() + 14, local.y.roundToInt() + 14)
        },
        tonalElevation = 8.dp,
        shape = MaterialTheme.shapes.small,
    ) {
        Text(drag.title, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
    }
    Text(
        text = "取消",
        color = Color.White,
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp),
    )
}
