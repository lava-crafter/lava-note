// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import com.lavacrafter.notes.app.AppViewModelFactory
import com.lavacrafter.notes.references.ObjectReference
import com.lavacrafter.notes.references.ResolvedTarget
import com.lavacrafter.notes.tasks.TaskEditorRequest
import com.lavacrafter.notes.tasks.sidebar.TaskSidebarRoute
import com.lavacrafter.notes.tasks.sidebar.WorkspaceTaskEditor
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.canvas.tools.CanvasBrushController
import com.lavacrafter.notes.canvas.tools.CanvasBrushSettingsEffect
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import com.lavacrafter.notes.data.WorkspaceBackAction
import com.lavacrafter.notes.R
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.canvas.ui.CanvasSidebarContent
import com.lavacrafter.notes.canvas.ui.rememberCanvasSidebarHostState
import com.lavacrafter.notes.canvas.ui.SidebarCloseReason
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG
import com.lavacrafter.notes.workspace.PaneDestination
import com.lavacrafter.notes.workspace.PaneDocumentKey
import com.lavacrafter.notes.workspace.PaneId
import com.lavacrafter.notes.workspace.WorkspaceLayoutPath
import com.lavacrafter.notes.workspace.WorkspaceLayoutNode
import com.lavacrafter.notes.workspace.TabId
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import com.lavacrafter.notes.workspace.library.WorkspaceLibraryViewModel
import com.lavacrafter.notes.ui.system.WindowExperienceController
import kotlinx.coroutines.launch
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.performance.CanvasPerformanceMetrics

private const val WORKSPACE_DRAG_LOG_TAG = "WorkspaceDrag"

@Composable
internal fun WorkspaceRoute(
    workspaceViewModel: WorkspaceViewModel,
    strokeManager: StrokeManager,
    contentRepository: DocumentSource,
    appPreferences: AppPreferences,
    brushController: CanvasBrushController,
    noteDao: NoteDao,
    onPreviewPathUpdated: (Long, NotePreviewGenerationResult) -> Unit,
    onWorkspaceEmpty: () -> Unit,
    libraryViewModel: WorkspaceLibraryViewModel,
    pendingPlacementNoteIds: Set<Long>,
    onPlaceExternalNote: (Long, Long?) -> Unit,
    onDismissExternalNote: (Long) -> Unit,
    windowClass: LavaWindowClass,
    taskFactory: AppViewModelFactory? = null,
    onOpenTaskTarget: suspend (ResolvedTarget) -> Unit = {},
    onOpenTaskReference: suspend (ObjectReference) -> Unit = {},
) {
    CanvasBrushSettingsEffect(brushController)
    DisposableEffect(Unit) {
        CanvasPerformanceMetrics.recordWorkspaceRouteEntry()
        onDispose { }
    }
    val state by workspaceViewModel.state.collectAsState()
    val managerState by workspaceViewModel.managerState.collectAsState()
    val tabBarCollapsed by workspaceViewModel.tabBarCollapsed.collectAsState()
    val rememberedBackAction by workspaceViewModel.rememberedBackAction.collectAsState()
    val folders by libraryViewModel.folders.collectAsState()
    val notes by libraryViewModel.notes.collectAsState()
    val selectedFolderId by libraryViewModel.selectedFolderId.collectAsState()
    val noteExpansionState = com.lavacrafter.notes.library.ui.rememberWorkspaceNoteBrowserExpansionState(state.workspaceId.value)
    val paneBounds = remember { mutableStateMapOf<PaneId, Rect>() }
    var workspaceBounds by remember { mutableStateOf(Rect.Zero) }
    var lastLoggedWorkspaceBounds by remember { mutableStateOf<Rect?>(null) }
    var drag by remember { mutableStateOf<WorkspaceNoteDrag?>(null) }
    val workspaceChromeContents = remember { mutableStateMapOf<PaneId, WorkspaceChromeContent>() }
    val workspaceSidebarContents = remember { mutableStateMapOf<PaneId, CanvasSidebarContent>() }
    val workspaceSidebarState = rememberCanvasSidebarHostState()
    val taskSnapshots = remember(taskFactory) { taskFactory?.taskSnapshots() }
    var taskEditorJson by rememberSaveable { mutableStateOf<String?>(null) }
    val taskEditor = taskEditorJson?.let { Json.decodeFromString<TaskEditorRequest>(it) }
    var workspaceToolbarBounds by remember { mutableStateOf<Rect?>(null) }
    var workspaceTabsBounds by remember { mutableStateOf<Rect?>(null) }
    var workspaceToolbarLocalBounds by remember { mutableStateOf<Rect?>(null) }
    var workspaceToolbarRegionBounds by remember { mutableStateOf<Rect?>(null) }
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val activity = context as? ComponentActivity
    val lifecycleOwner = LocalLifecycleOwner.current
    var workspaceVisible by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    val cancelHeightPx = with(density) { 72.dp.toPx() }
    val focusedPane = state.panes[state.focusedPaneId]
    val focusedTabId = focusedPane?.activeTabId
    val focusedTabState = focusedTabId?.let(state.tabs::get)
    val focusedNoteId = focusedTabState?.noteId
    val focusedTabRef = if (focusedTabId != null && focusedNoteId != null) {
        com.lavacrafter.notes.workspace.WorkspaceTabRef(state.workspaceId, state.focusedPaneId, focusedTabId, focusedNoteId)
    } else null
    val focusedDestination = focusedTabState?.persistedViewState?.destination
    var showBackChoiceDialog by remember { mutableStateOf(false) }
    var rememberBackChoice by remember { mutableStateOf(false) }
    var backResetSignal by remember { mutableStateOf(0) }
    var readingTabId by remember { mutableStateOf<TabId?>(null) }

    fun updateWorkspaceToolbarBounds() {
        val localBounds = workspaceToolbarLocalBounds
        val regionBounds = workspaceToolbarRegionBounds
        workspaceToolbarBounds = if (localBounds != null && regionBounds != null) {
            Rect(
                left = localBounds.left + regionBounds.left,
                top = localBounds.top + regionBounds.top,
                right = localBounds.right + regionBounds.left,
                bottom = localBounds.bottom + regionBounds.top,
            )
        } else {
            null
        }
    }

    LaunchedEffect(focusedTabId, state.tabs.keys) {
        if (readingTabId != null && (readingTabId != focusedTabId || readingTabId !in state.tabs)) {
            readingTabId = null
        }
    }

    DisposableEffect(lifecycleOwner, workspaceViewModel) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    workspaceVisible = true
                    workspaceViewModel.onForeground()
                }
                Lifecycle.Event.ON_STOP -> {
                    workspaceVisible = false
                    workspaceViewModel.flushForBackground()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            workspaceViewModel.flushForBackground()
        }
    }

    LaunchedEffect(state.panes.keys) {
        paneBounds.keys.retainAll(state.panes.keys)
        workspaceChromeContents.keys.retainAll(state.panes.keys)
        workspaceSidebarContents.keys.retainAll(state.panes.keys)
    }
    LaunchedEffect(focusedDestination) {
        if (focusedDestination !is PaneDestination.Canvas) {
            workspaceToolbarLocalBounds = null
            workspaceToolbarBounds = null
            // The sidebar belongs to a canvas and is not drawn here. Left open, it would come back with the canvas.
            workspaceSidebarState.close(SidebarCloseReason.PaperTouch)
        }
    }
    DisposableEffect(activity) {
        if (activity == null) {
            onDispose { }
        } else {
            val immersiveSession = WindowExperienceController.enterImmersive(activity)
            onDispose {
                immersiveSession.restore()
            }
        }
    }

    WorkspaceBackHandler(
        focusedPaneId = state.focusedPaneId,
        focusedTab = focusedTabRef,
        focusedDestination = focusedDestination,
        globalTabCount = managerState.globalTabCount,
        rememberedAction = rememberedBackAction,
        workspaceViewModel = workspaceViewModel,
        resetSignal = backResetSignal,
        onShowChoiceDialog = { showBackChoiceDialog = true },
        onCloseTab = workspaceViewModel::closeAfterViewportFlush,
        onCloseWorkspace = workspaceViewModel::closeWorkspaceAfterViewportFlush,
    )

    val dropHit = drag?.let { activeDrag ->
        resolveWorkspaceDropTarget(
            pointer = activeDrag.pointer,
            workspaceBounds = workspaceBounds,
            paneBounds = paneBounds,
            cancelAreaHeightPx = cancelHeightPx,
            tabBarBounds = workspaceTabsBounds,
            allowedDirections = { paneId ->
                activeDrag.tabRef?.let { workspaceViewModel.allowedTabMoveTargets(state.workspaceId, paneId, it) }
                    ?: workspaceViewModel.allowedDropTargets(paneId, activeDrag.noteId)
            },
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
                tabBarBounds = workspaceTabsBounds,
                allowedDirections = { paneId ->
                    it.tabRef?.let { tab -> workspaceViewModel.allowedTabMoveTargets(state.workspaceId, paneId, tab) }
                        ?: workspaceViewModel.allowedDropTargets(paneId, it.noteId)
                },
            )
        } ?: WorkspaceDropHit.None
        val targetWorkspaceId = state.workspaceId
        if (commit && activeDrag != null && finalHit is WorkspaceDropHit.Pane && finalHit.enabled) scope.launch {
            activeDrag.tabRef?.let { tab ->
                workspaceViewModel.moveStandaloneTabIntoWorkspace(tab, targetWorkspaceId, finalHit.paneId, finalHit.direction)
            } ?: workspaceViewModel.splitPaneWithNote(finalHit.paneId, finalHit.direction, activeDrag.noteId)
        }
        if (activeDrag != null) {
            val target = when (finalHit) {
                is WorkspaceDropHit.Pane -> "pane=${finalHit.paneId.value} direction=${finalHit.direction} enabled=${finalHit.enabled}"
                WorkspaceDropHit.Cancel -> "cancel"
                WorkspaceDropHit.None -> "none"
            }
            Log.d(
                WORKSPACE_DRAG_LOG_TAG,
                "finish note=${activeDrag.noteId} commit=$commit target=$target " +
                    "workspaceBounds=$workspaceBounds paneBounds=$paneBounds",
            )
        }
        drag = null
        workspaceSidebarState.keepComposed = false
    }

    Box(
        Modifier
            .fillMaxSize()
            .automationTag(AutomationTags.workspaceRoot)
            // Immersive mode hides the bars; padding by their animated insets would resize every
            // pane frame by frame while they hide on each return to the foreground.
            .then(if (activity == null) Modifier.windowInsetsPadding(WindowInsets.systemBars) else Modifier)
            .onGloballyPositioned {
                val bounds = it.boundsInRoot()
                workspaceBounds = bounds
                if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED && bounds != lastLoggedWorkspaceBounds) {
                    lastLoggedWorkspaceBounds = bounds
                    Log.d(LONG_NOTE_INK_EXPERIMENT_TAG, "workspaceInput: stage=workspaceBounds bounds=$bounds")
                }
            },
    ) {
        val focusedCanvasContentEnabled = readingTabId == null && focusedDestination is PaneDestination.Canvas
        val focusedChromeContent = if (focusedCanvasContentEnabled) {
            workspaceChromeContents[state.focusedPaneId]
        } else null
        // While another page has the focus, the canvas beside it keeps the place that a docked toolbar leaves it:
        // the pen that takes the focus back must not find the page moved.
        val canvasBeside = if (readingTabId != null || focusedCanvasContentEnabled) null else state.panes.values.firstNotNullOfOrNull { pane ->
            workspaceChromeContents[pane.paneId]?.takeIf {
                pane.activeTabId?.let(state.tabs::get)?.persistedViewState?.destination is PaneDestination.Canvas
            }
        }
        fun useBranchOf(tab: com.lavacrafter.notes.workspace.WorkspaceTabRef) {
            val branchId = managerState.workspaces[tab.workspaceId]?.tabs?.get(tab.tabId)?.persistedViewState?.activeBranchId ?: return
            scope.launch { contentRepository.setActiveNoteBranch(tab.noteId, branchId) }
        }
        val hasMultipleTabs = managerState.globalTabCount > 1
        WorkspaceChromeHost(
            sidebarContent = if (focusedCanvasContentEnabled) workspaceSidebarContents[state.focusedPaneId] else null,
            chromeContent = focusedChromeContent,
            sidebarState = workspaceSidebarState,
            canvasBeside = canvasBeside,
            canvasFocused = focusedCanvasContentEnabled,
            toolbarBounds = workspaceToolbarBounds,
            onWorkspaceTabsBoundsChanged = { workspaceTabsBounds = it },
            workspaceTabsContent = if (readingTabId != null || !hasMultipleTabs) null else ({ maxWidth ->
                WorkspaceTabBar(
                    state = state,
                    managerState = managerState,
                    collapsed = tabBarCollapsed,
                    onActivate = { tab ->
                        workspaceViewModel.showTab(tab)
                        useBranchOf(tab)
                    },
                    onStep = { tab ->
                        workspaceViewModel.activate(tab)
                        useBranchOf(tab)
                    },
                    onClose = workspaceViewModel::closeAfterViewportFlush,
                    onDuplicate = { workspaceViewModel.duplicate(it) },
                    onTabReorder = workspaceViewModel::reorder,
                    onTabDragStart = { tab, title, pointer ->
                        drag = WorkspaceNoteDrag(tab.noteId, title, pointer, tab)
                    },
                    onTabDrag = { pointer -> drag = drag?.copy(pointer = pointer) },
                    onTabDragEnd = { finishDrag(commit = true) },
                    onTabDragCancel = { finishDrag(commit = false) },
                    onCollapsedChange = workspaceViewModel::setTabBarCollapsed,
                    onSetPinned = workspaceViewModel::setWorkspacePinned,
                    maxWidth = maxWidth,
                )
            }),
            onToolbarRegionBoundsChanged = {
                workspaceToolbarRegionBounds = it
                updateWorkspaceToolbarBounds()
            },
            modifier = Modifier.fillMaxSize().zIndex(5f),
        ) {
        WorkspaceLayoutHost(
            noteExpansionState = noteExpansionState,
            taskSnapshots = taskSnapshots,
            node = if (readingTabId != null) WorkspaceLayoutNode.Pane(state.focusedPaneId) else state.layout,
            path = WorkspaceLayoutPath(),
            state = state,
            workspaceVisible = workspaceVisible,
            workspaceViewModel = workspaceViewModel,
            strokeManager = strokeManager,
            contentRepository = contentRepository,
            appPreferences = appPreferences,
            brushController = brushController,
            noteDao = noteDao,
            folders = folders,
            notes = notes,
            selectedFolderId = selectedFolderId,
            onFolderSelected = libraryViewModel::selectFolder,
            onPreviewPathUpdated = onPreviewPathUpdated,
            onPaneBounds = { paneId, bounds ->
                val previous = paneBounds[paneId]
                paneBounds[paneId] = bounds
                if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED && previous != bounds) {
                    Log.d(
                        LONG_NOTE_INK_EXPERIMENT_TAG,
                        "workspaceInput: stage=workspacePaneBounds pane=${paneId.value} bounds=$bounds " +
                            "workspace=$workspaceBounds focused=${state.focusedPaneId.value}",
                    )
                }
            },
            onDragStart = { noteId, title, pointer ->
                workspaceSidebarState.keepComposed = true
                workspaceSidebarState.close(SidebarCloseReason.DragOut)
                drag = WorkspaceNoteDrag(noteId, title, pointer)
                Log.d(
                    WORKSPACE_DRAG_LOG_TAG,
                    "start note=$noteId pointer=$pointer workspaceBounds=$workspaceBounds paneBounds=$paneBounds",
                )
            },
            onDrag = { pointer -> drag = drag?.copy(pointer = pointer) },
            onDragEnd = { finishDrag(commit = true) },
            onDragCancel = { finishDrag(commit = false) },
            workspaceSidebarState = workspaceSidebarState,
            workspaceToolbarBounds = workspaceToolbarBounds,
            workspaceTabsBounds = workspaceTabsBounds,
            onWorkspaceToolbarBoundsChanged = { localBounds ->
                workspaceToolbarLocalBounds = localBounds
                updateWorkspaceToolbarBounds()
            },
            onWorkspaceChromeContent = { paneId: PaneId, content: WorkspaceChromeContent? ->
                if (content == null) workspaceChromeContents.remove(paneId)
                else workspaceChromeContents[paneId] = content
            },
            onWorkspaceSidebarContent = { paneId, content ->
                if (content == null) workspaceSidebarContents.remove(paneId)
                else workspaceSidebarContents[paneId] = content
            },
            readingTabId = readingTabId,
            taskSidebarContent = taskFactory?.let { factory -> { paneId, noteId ->
                key(paneId, noteId) {
                    TaskSidebarRoute(noteId, factory,
                        onEditor = { taskEditorJson = Json.encodeToString(it) },
                        onOpenTarget = { reference ->
                            onOpenTaskReference(reference)
                            workspaceSidebarState.close(SidebarCloseReason.NoteOpened)
                        })
                }
            } },
            onReadingModeChanged = { tabId, enabled ->
                readingTabId = tabId.takeIf { enabled }
                if (enabled) {
                    workspaceSidebarState.close(SidebarCloseReason.ReadingMode)
                    workspaceToolbarLocalBounds = null
                    workspaceToolbarBounds = null
                }
            },
        )
        }
        if (drag != null) {
            WorkspaceDragLayer(
                drag = requireNotNull(drag), hit = dropHit, workspaceBounds = workspaceBounds,
                cancelHeightPx = cancelHeightPx, modifier = Modifier.fillMaxSize().zIndex(20f),
            )
        }
        ExternalPdfPlacementAction(
            pendingNoteId = focusedNoteId?.takeIf { it in pendingPlacementNoteIds },
            folders = folders,
            onFolderSelected = onPlaceExternalNote,
            onDismiss = onDismissExternalNote,
            onCreateFolder = { name, parentId -> libraryViewModel.createFolder(name, parentId) },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(24.dp)
                .zIndex(15f),
        )
    }

    if (taskEditor != null && taskFactory != null) {
        WorkspaceTaskEditor(taskEditor, taskFactory, windowClass,
            onClose = { taskEditorJson = null }, onOpenTarget = onOpenTaskTarget)
    }

    if (showBackChoiceDialog) {
        AlertDialog(
            modifier = Modifier.automationTag(AutomationTags.workspaceBackDialog),
            onDismissRequest = {
                showBackChoiceDialog = false
                rememberBackChoice = false
                backResetSignal += 1
            },
            title = { Text(stringResource(R.string.workspace_back_title)) },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = rememberBackChoice, onCheckedChange = { rememberBackChoice = it })
                    Text(stringResource(R.string.workspace_back_do_not_ask))
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            if (rememberBackChoice) workspaceViewModel.rememberBackAction(WorkspaceBackAction.CloseFocusedTab)
                            showBackChoiceDialog = false
                            executeWorkspaceBackAction(
                                WorkspaceBackAction.CloseFocusedTab,
                                focusedTabRef,
                                workspaceViewModel,
                                closeTab = workspaceViewModel::closeAfterViewportFlush,
                                closeWorkspace = workspaceViewModel::closeWorkspaceAfterViewportFlush,
                            )
                        },
                        modifier = Modifier.automationTag(AutomationTags.workspaceBackCloseTab),
                    ) { Text(stringResource(R.string.workspace_close_current_tab)) }
                    Button(
                        onClick = {
                            if (rememberBackChoice) workspaceViewModel.rememberBackAction(WorkspaceBackAction.CloseWorkspace)
                            showBackChoiceDialog = false
                            executeWorkspaceBackAction(
                                WorkspaceBackAction.CloseWorkspace,
                                focusedTabRef,
                                workspaceViewModel,
                                closeTab = workspaceViewModel::closeAfterViewportFlush,
                                closeWorkspace = workspaceViewModel::closeWorkspaceAfterViewportFlush,
                            )
                        },
                        modifier = Modifier.automationTag(AutomationTags.workspaceBackCloseWorkspace),
                    ) { Text(stringResource(R.string.workspace_close_workspace)) }
                }
            },
            dismissButton = {
                Button(
                    onClick = {
                        showBackChoiceDialog = false
                        rememberBackChoice = false
                        backResetSignal += 1
                    },
                    modifier = Modifier.automationTag(AutomationTags.workspaceBackCancel),
                ) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
    LaunchedEffect(state.tabs.isEmpty()) {
        if (state.tabs.isEmpty()) onWorkspaceEmpty()
    }
}
