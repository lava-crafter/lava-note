package com.lavacrafter.notes.canvas

/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

import android.widget.OverScroller
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.CoroutineScope
import com.lavacrafter.notes.NotePdfExporter
import com.lavacrafter.notes.SelectionController
import com.lavacrafter.notes.StrokeSelectionState
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.CanvasLoadController
import com.lavacrafter.notes.canvas.history.CoalescingHistoryRedrawScheduler
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.CanvasHistoryCoordinator
import com.lavacrafter.notes.canvas.history.CanvasHistoryState
import com.lavacrafter.notes.canvas.history.CanvasHistoryRedrawBridge
import com.lavacrafter.notes.canvas.image.CanvasImageImportController
import com.lavacrafter.notes.canvas.input.CanvasInputRouter
import com.lavacrafter.notes.canvas.input.AndroidxInkCompletionTracker
import com.lavacrafter.notes.canvas.math.CanvasMathController
import com.lavacrafter.notes.canvas.math.rememberCanvasMathState
import com.lavacrafter.notes.canvas.page.CanvasPageController
import com.lavacrafter.notes.canvas.branch.NoteBranchController
import com.lavacrafter.notes.canvas.pdf.CanvasPdfExportController
import com.lavacrafter.notes.canvas.pdf.CanvasPdfExportSnapshot
import com.lavacrafter.notes.canvas.pdf.CanvasPdfImportController
import com.lavacrafter.notes.canvas.selection.ImageSelectionController
import com.lavacrafter.notes.canvas.selection.SelectionSessionController
import com.lavacrafter.notes.canvas.tools.CanvasBrushController
import com.lavacrafter.notes.canvas.tools.CanvasBrushState
import com.lavacrafter.notes.canvas.tools.rememberCanvasBrushState
import com.lavacrafter.notes.canvas.viewport.AndroidViewportFlingScroller
import com.lavacrafter.notes.canvas.viewport.CanvasViewportController
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.DocumentSession
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.data.NoteBranchMeta
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.canvas.scene.CanvasSceneCoordinator
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.MathEditorOperation
import com.lavacrafter.notes.math.MathRenderConfig
import com.lavacrafter.notes.math.defaultMathEditorRequest
import com.lavacrafter.notes.model.CanvasConfig

@Composable
internal fun rememberCanvasSession(
    noteId: Long,
    contentRepository: DocumentSource,
    appPreferences: AppPreferences,
    strokeManager: StrokeManager,
    canvasConfig: CanvasConfig,
    canvasUiState: CanvasUiState,
    noteDao: NoteDao,
    viewportScroller: OverScroller,
    notePdfExporter: NotePdfExporter,
    canvasPageGapPx: Float,
    noteContentFileStore: NoteContentFileStore?,
    mathRenderConfigProvider: () -> MathRenderConfig,
    historyCanvasViewProvider: () -> com.lavacrafter.notes.HistoryCanvasView?,
    completionTracker: AndroidxInkCompletionTracker,
    onPreviewPathUpdated: (NotePreviewGenerationResult) -> Unit,
    scope: CoroutineScope,
    persistenceScope: CoroutineScope,
    historyRuntimeId: Any,
    retainedDocumentState: CanvasDocumentState? = null,
    retainedHistoryStateProvider: ((String) -> CanvasHistoryState)? = null,
    retainedHistoryCoordinator: CanvasHistoryCoordinator? = null,
    branchDocumentStateProvider: ((String) -> CanvasDocumentState)? = null,
    onBranchActivated: (String) -> Unit = {},
    onBranchDeleted: (String, String) -> Unit = { _, _ -> },
    onBranchMetadataChanged: (List<NoteBranchMeta>) -> Unit = {},
    onViewportSettled: () -> Unit = {},
    onViewportMotionStopped: (String) -> Unit = {},
    onViewportMotionStarted: (com.lavacrafter.notes.canvas.render.CanvasMotionSource, com.lavacrafter.notes.canvas.render.CanvasMotionPhase) -> Unit = { _, _ -> },
    onHistoryContentInvalidated: () -> Unit = {},
    documentSession: DocumentSession? = null,
    documentDemandOwnerId: String = historyRuntimeId.toString(),
    branchDocumentSessionProvider: ((String) -> DocumentSession?)? = null,
): CanvasSession {
    val rememberedDocumentState = rememberCanvasDocumentState(noteId)
    val documentState = retainedDocumentState ?: rememberedDocumentState
    val sceneCoordinator = remember(noteId, documentState) { CanvasSceneCoordinator() }
    val brushState = rememberCanvasBrushState(noteId)
    val selectionController = remember(noteId) { SelectionController() }
    val strokeSelectionState = remember(noteId) { StrokeSelectionState() }
    val localHistoryStates = remember(noteId) { mutableMapOf<String, CanvasHistoryState>() }
    val historyCoordinator = retainedHistoryCoordinator ?: remember(noteId) { CanvasHistoryCoordinator() }
    val historyStateProvider: (String) -> CanvasHistoryState = retainedHistoryStateProvider ?: { branchId ->
        localHistoryStates.getOrPut(branchId) {
            historyCoordinator.register(branchId, CanvasHistoryState())
        }
    }
    val historyController = remember(
        noteId,
        documentState.drawingData,
        documentState.imageObjects,
        documentState.mathWidgets,
        historyStateProvider,
        historyCoordinator,
        historyRuntimeId,
    ) {
        CanvasHistoryController(
            drawingData = documentState.drawingData,
            imageObjects = documentState.imageObjects,
            mathWidgets = documentState.mathWidgets,
            historyStateProvider = { historyStateProvider(documentState.activeNoteBranchId) },
            currentBranchId = { documentState.activeNoteBranchId },
            coordinator = historyCoordinator,
            sourceRuntimeId = historyRuntimeId,
        )
    }
    val historyRedrawBridge = remember(noteId, historyCanvasViewProvider, sceneCoordinator) {
        CanvasHistoryRedrawBridge(
            historyCanvasViewProvider = historyCanvasViewProvider,
            onContentInvalidated = {
                sceneCoordinator.invalidateContent()
                onHistoryContentInvalidated()
            },
        )
    }
    val historyRedrawScheduler = remember(noteId, historyRedrawBridge) {
        CoalescingHistoryRedrawScheduler(historyRedrawBridge)
    }
    DisposableEffect(historyRedrawBridge) {
        onDispose { historyRedrawBridge.close() }
    }
    val brushController = remember(noteId, appPreferences, brushState) {
        CanvasBrushController(state = brushState, appPreferences = appPreferences)
    }
    val dialogState = rememberCanvasDialogState(noteId)
    val mathState = rememberCanvasMathState(
        noteId = noteId,
        initialMathEditorRequest = defaultMathEditorRequest(
            operation = MathEditorOperation.FUNCTION,
            workspaceOrigin = Offset.Zero,
            selectedWidgetIndex = null,
            widgets = documentState.currentMathPageWidgets(0),
        ),
    )
    val imageSelectionController = remember(noteId, documentState.imageObjects) {
        ImageSelectionController(imageObjects = documentState.imageObjects)
    }
    val selectionSessionController = remember(
        noteId,
        documentState.drawingData,
        documentState.imageObjects,
        documentState.mathWidgets,
        selectionController,
        strokeSelectionState,
        historyController,
    ) {
        SelectionSessionController(
            drawingData = documentState.drawingData,
            imageObjects = documentState.imageObjects,
            mathWidgets = documentState.mathWidgets,
            selectionController = selectionController,
            strokeSelectionState = strokeSelectionState,
            historyController = historyController,
        )
    }
    val persistenceController = remember(noteId, documentState, persistenceScope, contentRepository, completionTracker, onPreviewPathUpdated) {
        CanvasPersistenceController(
            noteId = noteId,
            persistenceScope = persistenceScope,
            contentRepository = contentRepository,
            onPreviewPathUpdated = onPreviewPathUpdated,
            currentBranchId = { documentState.activeNoteBranchId },
            currentActiveStrokeId = { canvasUiState.inProgressStrokeId },
            snapshotCurrentStrokes = documentState::snapshotCurrentStrokes,
            completionTracker = completionTracker,
        )
    }
    DisposableEffect(persistenceController) {
        onDispose { persistenceController.retire() }
    }

    val pdfImportController = remember(noteId, contentRepository, persistenceController, scope) {
        CanvasPdfImportController(
            noteId = noteId,
            contentRepository = contentRepository,
            currentBranchId = { documentState.activeNoteBranchId },
            flushPersistence = { persistenceController.flushForBranchMutation() },
            refreshPreview = persistenceController::refreshPreviewForCurrentBranch,
            scope = scope,
        )
    }
    val loadController = remember(noteId, noteDao, contentRepository, documentState, historyController, selectionController, strokeSelectionState, persistenceController, documentSession, documentDemandOwnerId) {
        CanvasLoadController(
            noteId = noteId,
            noteDao = noteDao,
            contentRepository = contentRepository,
            documentState = documentState,
            historyController = historyController,
            historyRedrawScheduler = historyRedrawScheduler,
            selectionController = selectionController,
            strokeSelectionState = strokeSelectionState,
            persistenceController = persistenceController,
            currentBranchId = { documentState.activeNoteBranchId },
            historyCanvasViewProvider = historyCanvasViewProvider,
            documentSession = documentSession,
            documentDemandOwnerId = documentDemandOwnerId,
        )
    }
    val viewportController = remember(noteId, canvasUiState, scope, viewportScroller, noteDao, canvasConfig, canvasPageGapPx, historyCanvasViewProvider, persistenceController) {
        CanvasViewportController(
            noteId = noteId,
            state = canvasUiState,
            scope = scope,
            viewportScroller = AndroidViewportFlingScroller(viewportScroller),
            defaultCanvasConfigProvider = { canvasConfig },
            canvasPageGapPxProvider = { canvasPageGapPx },
            pageContentsProvider = { documentState.pageContents },
            imageObjectsProvider = { documentState.imageObjects },
            mathWidgetsProvider = { documentState.mathWidgets },
            layoutRevisionProvider = { documentState.layoutRevision },
            strokePageCountProvider = {
                documentState.drawingData.maxPageIndex() + 1
            },
            noteDao = noteDao,
            persistChanges = persistenceController::persistChanges,
            historyCanvasViewProvider = historyCanvasViewProvider,
            historyRedrawScheduler = historyRedrawScheduler,
            onViewportFlingFinished = {
                onViewportMotionStopped("fling_finished")
                historyCanvasViewProvider()?.requestImmediateViewportCatchUp()
                historyRedrawScheduler.requestRedraw(
                    reason = "viewport-fling-finished",
                    invalidationScope = HistoryInvalidationScope.None,
                )
                onViewportSettled()
            },
            onViewportSpringBackFinished = {
                onViewportMotionStopped("rebound_finished")
                onViewportSettled()
            },
            onViewportMotionStarted = onViewportMotionStarted,
            onViewportMotionCancelled = { onViewportMotionStopped("motion_cancelled") },
        )
    }
    val pageController = remember(noteId, documentState, viewportController, contentRepository, persistenceController) {
        CanvasPageController(
            noteId = noteId,
            documentState = documentState,
            viewportController = viewportController,
            contentRepository = contentRepository,
            currentBranchId = { documentState.activeNoteBranchId },
            persistChanges = persistenceController::persistChangesAfterAndroidxInkCompletion,
            refreshPreview = persistenceController::refreshPreviewForCurrentBranch,
        )
    }
    val noteBranchController = remember(noteId, contentRepository, documentState, historyController, historyRedrawScheduler, selectionController, strokeSelectionState, persistenceController, historyCanvasViewProvider, branchDocumentSessionProvider, documentDemandOwnerId) {
        NoteBranchController(
            noteId = noteId,
            contentRepository = contentRepository,
            documentState = documentState,
            historyController = historyController,
            historyRedrawScheduler = historyRedrawScheduler,
            selectionController = selectionController,
            strokeSelectionState = strokeSelectionState,
            persistenceController = persistenceController,
            historyCanvasViewProvider = historyCanvasViewProvider,
            branchDocumentStateProvider = branchDocumentStateProvider ?: { documentState },
            branchDocumentSessionProvider = branchDocumentSessionProvider ?: { null },
            documentDemandOwnerId = documentDemandOwnerId,
            onBranchActivated = onBranchActivated,
            onBranchDeleted = onBranchDeleted,
            onBranchMetadataChanged = onBranchMetadataChanged,
            refreshPreview = persistenceController::refreshPreviewForBranch,
        )
    }
    val imageImportController = remember(noteId, contentRepository, documentState, historyController, historyCanvasViewProvider, historyRedrawScheduler, persistenceController, scope) {
        CanvasImageImportController(
            noteId = noteId,
            contentRepository = contentRepository,
            documentState = documentState,
            historyController = historyController,
            historyCanvasViewProvider = historyCanvasViewProvider,
            historyRedrawScheduler = historyRedrawScheduler,
            currentBranchIdProvider = { documentState.activeNoteBranchId },
            flushPersistence = { persistenceController.flushForBranchMutation() },
            scope = scope,
        )
    }
    val mathController = remember(noteId, mathState, documentState, contentRepository, persistenceController) {
        CanvasMathController(
            noteId = noteId,
            state = mathState,
            documentState = documentState,
            contentRepository = contentRepository,
            currentBranchId = { documentState.activeNoteBranchId },
            persistChanges = persistenceController::persistChanges,
            scope = scope,
        )
    }
    val canvasInputRouter = remember(noteId, canvasUiState, selectionSessionController) {
        CanvasInputRouter(selectionSessionController)
    }
    val pdfExportController = remember(noteId, scope, noteDao, notePdfExporter, viewportController, canvasConfig, noteContentFileStore, persistenceController, documentSession) {
        CanvasPdfExportController(
            noteId = noteId,
            scope = scope,
            noteDao = noteDao,
            notePdfExporter = notePdfExporter,
            compactNow = { persistenceController.compactNow()?.join() },
            getExportSnapshot = {
                val exportPageLayout = viewportController.currentPageLayout()
                if (exportPageLayout == null) {
                    null
                } else {
                    CanvasPdfExportSnapshot(
                        drawingData = documentState.drawingData,
                        mathWidgets = documentState.mathWidgets.toList(),
                        pageLayout = exportPageLayout,
                        canvasConfig = canvasConfig,
                        pageContents = documentState.pageContents.toList(),
                        imageObjects = documentState.imageObjects.toList(),
                        noteContentFileStore = noteContentFileStore,
                        mathRenderConfig = mathRenderConfigProvider(),
                        pageSnapshotLoader = documentSession?.let {
                            val livePages = documentState.materializedPagesForExport()
                            val exportBranchId = documentState.activeNoteBranchId
                            { pageSpec ->
                                livePages[pageSpec.pageId]
                                    ?: contentRepository.loadPage(noteId, exportBranchId, pageSpec.index)
                            }
                        },
                    )
                }
            },
        )
    }

    return CanvasSession(
        documentState = documentState,
        sceneCoordinator = sceneCoordinator,
        brushState = brushState,
        mathState = mathState,
        selectionController = selectionController,
        strokeSelectionState = strokeSelectionState,
        historyController = historyController,
        imageSelectionController = imageSelectionController,
        selectionSessionController = selectionSessionController,
        brushController = brushController,
        historyRedrawScheduler = historyRedrawScheduler,
        pdfImportController = pdfImportController,
        dialogState = dialogState,
        persistenceController = persistenceController,
        loadController = loadController,
        viewportController = viewportController,
        pageController = pageController,
        noteBranchController = noteBranchController,
        imageImportController = imageImportController,
        mathController = mathController,
        pdfExportController = pdfExportController,
        canvasInputRouter = canvasInputRouter,
    )
}
