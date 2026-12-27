// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import android.util.Log
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.tasks.domain.TaskSnapshot
import kotlinx.coroutines.flow.Flow
import com.lavacrafter.notes.R
import com.lavacrafter.notes.CanvasScreen
import com.lavacrafter.notes.MathPageScreen
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.canvas.tools.CanvasBrushController
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.workspace.PaneDestination
import com.lavacrafter.notes.workspace.PaneDocumentKey
import com.lavacrafter.notes.workspace.PaneId
import com.lavacrafter.notes.workspace.WorkspaceState
import com.lavacrafter.notes.workspace.WorkspaceTabRef
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import com.lavacrafter.notes.workspace.WorkspaceTabAvailability
import com.lavacrafter.notes.workspace.TabId
import com.lavacrafter.notes.canvas.ui.CanvasSidebarContent
import com.lavacrafter.notes.canvas.ui.CanvasSidebarHostState
import com.lavacrafter.notes.canvas.ui.CanvasSidebarNote
import com.lavacrafter.notes.folderIconColor
import com.lavacrafter.notes.canvas.ui.SidebarCloseReason
import com.lavacrafter.notes.canvas.ui.CanvasHostedChromeContent
import com.lavacrafter.notes.canvas.render.CanvasRuntimeState
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG
import kotlinx.coroutines.launch
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag

@Composable
internal fun WorkspacePaneHost(
    paneId: PaneId,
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
    val pane = state.panes[paneId] ?: return
    val tabId = pane.activeTabId
    val activeTab = tabId?.let(state.tabs::get)
    val noteId = activeTab?.noteId
    val focused = state.focusedPaneId == paneId
    val paneDescription = stringResource(R.string.workspace_pane_description, paneId.value)
    val paneStateDescription = stringResource(
        if (focused) R.string.workspace_pane_focused else R.string.workspace_pane_not_focused,
    )
    val scope = rememberCoroutineScope()
    val recentNoteIds by appPreferences.recentOpenedNoteIds.collectAsState(initial = emptyList())
    val noteBrowserState = rememberSaveableStateHolder()
    val color = workspacePaneColor(pane.colorSlot)
    var currentPaneBounds by remember(paneId) { mutableStateOf<Rect?>(null) }
    var lastLoggedPaneTrace by remember(paneId) { mutableStateOf<String?>(null) }
    Box(
        Modifier
            .fillMaxSize()
            .automationTag(AutomationTags.workspacePane(paneId.value))
            .semantics {
                contentDescription = paneDescription
                stateDescription = paneStateDescription
            }
            .clipToBounds()
            .onGloballyPositioned {
                val bounds = it.boundsInRoot()
                currentPaneBounds = bounds
                onPaneBounds(paneId, bounds)
                val trace = "pane=${paneId.value} tab=${tabId?.value} note=$noteId focused=$focused bounds=$bounds"
                if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED && trace != lastLoggedPaneTrace) {
                    lastLoggedPaneTrace = trace
                    Log.d(LONG_NOTE_INK_EXPERIMENT_TAG, "workspaceInput: stage=paneBounds $trace")
                }
            }
            .drawBehind {
                drawRect(
                    color = color.copy(alpha = 0.35f),
                    size = androidx.compose.ui.geometry.Size(width = 1.dp.toPx(), height = size.height),
                )
            },
    ) {
        if (noteId != null) key(tabId) {
            val tabState = requireNotNull(activeTab)
            val viewState = tabState.persistedViewState
            val document = state.documents[noteId]
            if (document != null) {
                val retainedPane = workspaceViewModel.paneSession(PaneDocumentKey(paneId, tabId, noteId))
                if (tabState.availability == WorkspaceTabAvailability.InTrash) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(stringResource(R.string.workspace_note_in_trash))
                        Button(onClick = {
                            workspaceViewModel.close(WorkspaceTabRef(state.workspaceId, paneId, tabId, noteId))
                        }) { Text(stringResource(R.string.workspace_remove_from_workspace)) }
                    }
                } else {
                    val viewportGeneration = remember(state.workspaceId, paneId, tabId, noteId) {
                        workspaceViewModel.acquireCanvasViewportSession(
                            workspaceId = state.workspaceId,
                            paneId = paneId,
                            tabId = tabId,
                            noteId = noteId,
                        )
                    }
                    LaunchedEffect(paneId, noteId, viewState.branchInitialized) {
                    if (!viewState.branchInitialized) {
                        val branchId = contentRepository.loadNoteBranches(noteId)
                            .firstOrNull { it.isActive }
                            ?.branchId
                            ?: viewState.activeBranchId
                        workspaceViewModel.initializePaneBranch(paneId, noteId, branchId)
                    }
                    workspaceViewModel.restoreNoteCanvasViewportIfNeeded(
                        workspaceId = state.workspaceId,
                        tabId = tabId,
                        noteId = noteId,
                        retainedRuntimeHasViewport = { retainedPane.canvasUiState.initialViewportSet },
                        generation = viewportGeneration,
                    )
                }
                if (viewState.branchInitialized) {
                    val retainedDocument = workspaceViewModel.documentSession(noteId)
                    val canvasDestinationVisible = viewState.destination is PaneDestination.Canvas
                    val canvasRuntimeState = CanvasRuntimeState.resolve(
                        visible = workspaceVisible && canvasDestinationVisible,
                        focused = focused,
                    )
                    val onInteractionStart = {
                        workspaceViewModel.focusPane(paneId)
                        scope.launch {
                            try {
                                contentRepository.setActiveNoteBranch(noteId, viewState.activeBranchId)
                            } catch (failure: Exception) {
                                if (failure is kotlinx.coroutines.CancellationException) throw failure
                                // Uncaught it would end the process, and with it any strokes not saved yet.
                                Log.e("WorkspacePaneHost", "active branch not saved noteId=$noteId", failure)
                            }
                        }
                        Unit
                    }
                    CanvasScreen(
                        noteId = noteId,
                        strokeManager = strokeManager,
                        contentRepository = contentRepository,
                        appPreferences = appPreferences,
                        brushController = brushController,
                        noteDao = noteDao,
                        pendingMathEmbedInsert = viewState.pendingMathEmbedInsert,
                        onConsumePendingMathEmbedInsert = { workspaceViewModel.consumeMathEmbed(paneId, noteId) },
                        mathRefreshToken = viewState.mathRefreshToken,
                        onNavigateToMathPage = { workspaceViewModel.openMath(paneId, noteId, it) },
                        onNavigateBack = {
                            workspaceViewModel.closeAfterViewportFlush(
                                WorkspaceTabRef(state.workspaceId, paneId, tabId, noteId),
                                viewportGeneration,
                            )
                        },
                        onPreviewPathUpdated = { onPreviewPathUpdated(noteId, it) },
                        sidebarNote = remember(notes, folders, noteId) {
                            notes.firstOrNull { it.id == noteId }?.let { note ->
                                CanvasSidebarNote(
                                    title = note.title,
                                    folderColor = folders.firstOrNull { it.id == note.folderId }?.let { folderIconColor(it.iconColor) },
                                )
                            }
                        },
                        onRenameNote = { title -> workspaceViewModel.rename(noteId, title) },
                        onCopyNote = { title -> workspaceViewModel.copyNoteAs(noteId, title) },
                        handleSystemBack = false,
                        notesSidebarContent = if (viewState.destination is PaneDestination.Canvas) {
                            {
                                noteBrowserState.SaveableStateProvider("notes") {
                                    NotesSidebarContent(
                                        folders = folders,
                                        notes = notes,
                                        currentNoteId = noteId,
                                        openNoteIds = remember(state.panes, state.tabs) {
                                            state.panes.values.flatMap { it.tabIds }.mapNotNull { state.tabs[it] }.filter { it.availability == WorkspaceTabAvailability.Available }.mapTo(hashSetOf()) { it.noteId.toString() }
                                        },
                                        revealNoteId = state.panes[state.focusedPaneId]?.activeTabId?.let { state.tabs[it]?.noteId?.toString() },
                                        activationKey = state.panes[state.focusedPaneId]?.activeTabId?.value,
                                        expansionState = noteExpansionState,
                                        recentNoteIds = recentNoteIds,
                                        taskSnapshots = taskSnapshots,
                                        onNoteSelected = { selectedNoteId ->
                                            workspaceSidebarState.close(SidebarCloseReason.NoteOpened)
                                            scope.launch { workspaceViewModel.openNote(selectedNoteId) }
                                        },
                                        onNoteDragStart = { draggedNoteId, title, pointer ->
                                            onDragStart(draggedNoteId, title, pointer)
                                        },
                                        onNoteDrag = onDrag,
                                        onNoteDragEnd = {
                                            onDragEnd()
                                        },
                                        onNoteDragCancel = {
                                            onDragCancel()
                                        },
                                    )
                                }
                            }
                        } else null,
                        tasksSidebarContent = if (canvasDestinationVisible && taskSidebarContent != null) {
                            { taskSidebarContent(paneId, noteId) }
                        } else null,
                        retainedDocumentState = retainedDocument.branchDocumentState(viewState.activeBranchId),
                        retainedCanvasUiState = retainedPane.canvasUiState,
                        initialCanvasViewport = viewState.canvasViewport,
                        onCanvasViewportPersisted = { viewport ->
                            workspaceViewModel.persistCanvasViewport(
                                workspaceId = state.workspaceId,
                                tabId = tabId,
                                noteId = noteId,
                                viewport = viewport,
                                generation = viewportGeneration,
                            )
                        },
                        retainedLoadCoordinator = retainedDocument.loadCoordinator(viewState.activeBranchId),
                        retainedDocumentSession = retainedDocument.documentSession(
                            noteId,
                            viewState.activeBranchId,
                            contentRepository,
                        ),
                        documentDemandOwnerId = "${state.workspaceId.value}:${tabId.value}:${viewState.activeBranchId}",
                        measurementPaneId = paneId.value,
                        retainedWorkspaceDocumentState = retainedDocument,
                        branchDocumentSessionProvider = { branchId ->
                            retainedDocument.documentSession(noteId, branchId, contentRepository)
                        },
                        retainedHistoryStateProvider = { branchId ->
                            retainedDocument.historyState(branchId)
                        },
                        retainedHistoryCoordinator = retainedDocument.historyCoordinator,
                        branchDocumentStateProvider = retainedDocument::branchDocumentState,
                        onBranchActivated = { branchId -> workspaceViewModel.switchPaneBranch(paneId, noteId, branchId) },
                        onBranchDeleted = { deletedBranchId, fallbackBranchId ->
                            workspaceViewModel.handleBranchDeleted(noteId, deletedBranchId, fallbackBranchId)
                        },
                        onBranchMetadataChanged = retainedDocument::updateBranchMetadata,
                        runtimeState = canvasRuntimeState,
                        showWorkspaceChrome = focused && canvasDestinationVisible,
                        applySystemBarsInsets = false,
                        manageWindowExperience = false,
                        hostWorkspaceChrome = true,
                        onWorkspaceChromeContent = { onWorkspaceChromeContent(paneId, it) },
                        workspaceSidebarState = workspaceSidebarState,
                        onWorkspaceSidebarContent = { onWorkspaceSidebarContent(paneId, it) },
                        workspaceChromeIdentity = PaneDocumentKey(paneId, tabId, noteId),
                        workspaceToolbarBounds = workspaceToolbarBounds,
                        workspaceTabsBounds = workspaceTabsBounds,
                        workspacePaneBounds = currentPaneBounds,
                        onWorkspaceToolbarBoundsChanged = onWorkspaceToolbarBoundsChanged,
                        onDocumentInteractionStart = onInteractionStart,
                        initialReadingViewports = viewState.readingViewports,
                        readingModeActive = readingTabId == tabId,
                        onReadingViewportChanged = { viewport ->
                            workspaceViewModel.updateReadingViewport(tabId, viewport)
                        },
                        onReadingModeChanged = { enabled -> onReadingModeChanged(tabId, enabled) },
                        initialReadingEntryViewport = retainedPane.readingEntryViewport,
                        onReadingEntryViewportChanged = { retainedPane.readingEntryViewport = it },
                    )
                    val destination = viewState.destination
                    if (destination is PaneDestination.MathPage) {
                        val underTabBar = with(LocalDensity.current) { heightUnderTabBar(currentPaneBounds, workspaceTabsBounds).toDp() }
                        // A surface, so that a touch beside the bar does not go to the canvas behind.
                        Surface(Modifier.fillMaxSize().onPressWithin(onInteractionStart), color = MaterialTheme.colorScheme.surface) { Box(Modifier.padding(top = underTabBar)) {
                            MathPageScreen(
                                noteId = noteId,
                                workspaceId = destination.workspaceId,
                                workspacePageId = destination.workspacePageId,
                                contentRepository = contentRepository,
                                appPreferences = appPreferences,
                                returnTarget = destination.returnTarget,
                                onConfirmEmbedSelection = { workspaceViewModel.confirmMathEmbed(paneId, noteId, it) },
                                onNavigateBack = { workspaceViewModel.showCanvas(paneId, noteId) },
                                onPreviewPathUpdated = { onPreviewPathUpdated(noteId, it) },
                                pageSessionProvider = retainedDocument::mathWorkspaceSession,
                                viewportStateProvider = { workspaceId, pageId -> retainedPane.mathViewport(noteId, workspaceId, pageId) },
                                draftStateProvider = { workspaceId, pageId -> retainedPane.mathDraft(noteId, workspaceId, pageId) },
                                pageStateStore = workspaceViewModel.mathPageStateStore,
                                onPageSelected = { page, target ->
                                    workspaceViewModel.selectMathPage(paneId, noteId, page.workspaceId, page.workspacePageId, target)
                                },
                                focused = focused,
                                manageWindowExperience = false,
                            )
                        } }
                    }
                    }
                }
            }
        }
        // The only pane on the screen needs no sign: without a split, and in reading mode.
        if (focused && state.panes.size > 1 && readingTabId == null) PaneFocusFrame()
    }
}

/** Calls [onPress] at the start of every touch, pen or mouse press on what is inside, which still gets it. */
internal fun Modifier.onPressWithin(onPress: () -> Unit): Modifier = composed {
    val currentOnPress by rememberUpdatedState(onPress)
    pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            currentOnPress()
        }
    }
}

/** Marks the pane that the toolbar, the sidebar and Back belong to. It lies over the page and takes no touches. */
@Composable
internal fun BoxScope.PaneFocusFrame() {
    Box(Modifier.matchParentSize().border(2.dp, MaterialTheme.colorScheme.primary))
}
