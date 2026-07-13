package com.lavacrafter.notes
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


import android.view.GestureDetector
import android.view.MotionEvent
import android.net.Uri
import android.util.Log
import android.widget.OverScroller
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.atomic.AtomicReference
import androidx.ink.authoring.InProgressStrokesView
import com.lavacrafter.notes.*
import com.lavacrafter.notes.canvas.logCanvasDebug
import com.lavacrafter.notes.canvas.CanvasLifecyclePersistenceBridge
import com.lavacrafter.notes.canvas.CanvasLoadUiResetController
import com.lavacrafter.notes.canvas.CanvasLoadResult
import com.lavacrafter.notes.canvas.session.CanvasDocumentLoadCoordinator
import com.lavacrafter.notes.canvas.rememberCanvasController
import com.lavacrafter.notes.canvas.CanvasImportExportUiState
import com.lavacrafter.notes.canvas.rememberCanvasImportExportLaunchActions
import com.lavacrafter.notes.canvas.rememberCanvasToolChangeActions
import com.lavacrafter.notes.canvas.input.CanvasInputRouter
import com.lavacrafter.notes.canvas.input.CanvasRouteInputEnvironmentFactory
import com.lavacrafter.notes.canvas.input.handleViewportGestures
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED
import com.lavacrafter.notes.canvas.input.currentStrokeUnitLengthCm
import com.lavacrafter.notes.canvas.input.CanvasStrokeSession
import com.lavacrafter.notes.canvas.input.rememberCanvasStrokeSession
import com.lavacrafter.notes.canvas.input.TouchNavigationController
import com.lavacrafter.notes.canvas.input.rememberStrokeInputState
import com.lavacrafter.notes.canvas.rememberCanvasToolbarActions
import com.lavacrafter.notes.canvas.rememberCanvasImportExportActions
import com.lavacrafter.notes.canvas.math.CanvasMathOverlayBridge
import com.lavacrafter.notes.canvas.rememberCanvasMathActions
import com.lavacrafter.notes.canvas.rememberCanvasDialogActions
import com.lavacrafter.notes.canvas.rememberCanvasUiState
import com.lavacrafter.notes.canvas.rememberCanvasViewRefs
import com.lavacrafter.notes.canvas.selection.CanvasSelectionOverlayTouchInput
import com.lavacrafter.notes.canvas.selection.rememberCanvasSelectionSession
import com.lavacrafter.notes.canvas.ui.CanvasChromeLayer
import com.lavacrafter.notes.canvas.ui.CanvasSurfaceCallbacks
import com.lavacrafter.notes.canvas.ui.CanvasSurfaceContentState
import com.lavacrafter.notes.canvas.ui.CanvasOverlayLayer
import com.lavacrafter.notes.canvas.ui.CanvasOverlayUiState
import com.lavacrafter.notes.canvas.ui.CanvasSurfaceMathState
import com.lavacrafter.notes.canvas.ui.CanvasSurfaceRenderState
import com.lavacrafter.notes.canvas.ui.CanvasSurfaceLayer
import com.lavacrafter.notes.canvas.ui.isFastScrollGutterHit
import com.lavacrafter.notes.canvas.ui.CanvasInputRouteState
import com.lavacrafter.notes.canvas.ui.CanvasRouteMetrics
import com.lavacrafter.notes.canvas.ui.CanvasRouteViewportState
import com.lavacrafter.notes.canvas.ui.CanvasToolbarRouteBindings
import com.lavacrafter.notes.canvas.ui.CanvasToolbarUiState
import com.lavacrafter.notes.canvas.rememberCanvasSession
import com.lavacrafter.notes.canvas.history.CanvasHistoryActions
import com.lavacrafter.notes.canvas.geometry.StrokeSpaceHelper
import com.lavacrafter.notes.canvas.viewport.rememberCanvasFastScrollState
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.ink.*
import com.lavacrafter.notes.ink.pdf.PdfRenderCoordinator
import com.lavacrafter.notes.manager.*
import com.lavacrafter.notes.math.*
import com.lavacrafter.notes.canvas.eraseStrokesAt
import com.lavacrafter.notes.canvas.resolveDisplayRefreshRate
import com.lavacrafter.notes.model.*
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.lavacrafter.notes.ui.system.WindowExperienceController
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlin.math.roundToInt

@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun CanvasScreen(
    noteId: Long,
    strokeManager: StrokeManager,
    contentRepository: DocumentSource,
    onPreviewPathUpdated: (String?) -> Unit,
    pendingMathEmbedInsert: MathEmbedInsertPayload? = null,
    onConsumePendingMathEmbedInsert: () -> Unit = {},
    mathRefreshToken: Long = 0L,
    onNavigateToMathPage: (MathEmbedReturnTarget) -> Unit = {},
    onNavigateBack: () -> Unit = {},
    handleSystemBack: Boolean = true,
    notesSidebarContent: (@Composable () -> Unit)? = null,
    retainedDocumentState: com.lavacrafter.notes.canvas.CanvasDocumentState? = null,
    retainedCanvasUiState: com.lavacrafter.notes.canvas.CanvasUiState? = null,
    retainedLoadCoordinator: com.lavacrafter.notes.canvas.session.CanvasDocumentLoadCoordinator? = null,
    retainedHistoryStateProvider: ((String) -> com.lavacrafter.notes.canvas.history.CanvasHistoryState)? = null,
    retainedHistoryCoordinator: com.lavacrafter.notes.canvas.history.CanvasHistoryCoordinator? = null,
    runtimeActive: Boolean = true,
    showWorkspaceChrome: Boolean = true,
    branchDocumentStateProvider: ((String) -> com.lavacrafter.notes.canvas.CanvasDocumentState)? = null,
    onBranchActivated: (String) -> Unit = {},
    onBranchDeleted: (String, String) -> Unit = { _, _ -> },
    applySystemBarsInsets: Boolean = true,
    manageWindowExperience: Boolean = true,
    keepSidebarComposed: Boolean = false,
    onDocumentInteractionStart: () -> Unit = {},
) {
    // --- State Management ---
    // drawingData holds the current set of strokes and history (undo/redo) for the active note.
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val activity = context as? ComponentActivity
    // Use lifecycleScope for operations that should be cancelled when the screen is destroyed.
    val persistenceScope = (context as? ComponentActivity)?.lifecycleScope ?: scope
    
    val viewRefs = rememberCanvasViewRefs()
    val selectionOverlayViewRef = viewRefs.selectionOverlayViewRef
    val inProgressViewRef = viewRefs.inProgressViewRef
    val lowLatencyHostRef = viewRefs.lowLatencyHostRef
    val pageBackgroundCanvasViewRef = viewRefs.pageBackgroundCanvasViewRef
    val historyCanvasViewRef = viewRefs.historyCanvasViewRef
    val finishedStrokeHandoffOverlayRef = viewRefs.finishedStrokeHandoffOverlayRef
    val mathOverlayViewRef = viewRefs.mathOverlayViewRef
    val strokeSessionRef = remember { AtomicReference<CanvasStrokeSession?>(null) }

    val lifecycleOwner = LocalLifecycleOwner.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val appPreferences = remember(context.applicationContext) { AppPreferences(context.applicationContext) }
    val defaultCanvasConfig by appPreferences.defaultCanvasConfig.collectAsState(
        initial = CanvasConfig(CanvasFormat.A4, CanvasOrientation.PORTRAIT),
    )
    val toolbarConfig by appPreferences.toolbarConfig.collectAsState(initial = ToolbarLayoutConfig())
    val isStylusOnlyFlow by appPreferences.isStylusOnly.collectAsState(initial = true)
    val rememberedCanvasUiState = rememberCanvasUiState(
        noteId = noteId,
        initialSavedCanvasPageHeight = defaultCanvasConfig.dimensions?.height?.toFloat()
    )
    val canvasUiState = retainedCanvasUiState ?: rememberedCanvasUiState
    val noteDao = remember(context.applicationContext) { com.lavacrafter.notes.data.AppDatabase.getDatabase(context.applicationContext).noteDao() }
    val viewportScroller = remember(context.applicationContext) { OverScroller(context.applicationContext) }
    val notePdfExporter = remember(context.applicationContext) { NotePdfExporter(context.applicationContext) }
    val noteContentFileStore = remember(contentRepository) { contentRepository.noteContentFileStore() }
    val canvasConfig = defaultCanvasConfig
    val canvasPageGapPx = with(density) { 18.dp.toPx() }
    val session = rememberCanvasSession(
        noteId = noteId,
        contentRepository = contentRepository,
        appPreferences = appPreferences,
        strokeManager = strokeManager,
        canvasConfig = canvasConfig,
        canvasUiState = canvasUiState,
        noteDao = noteDao,
        viewportScroller = viewportScroller,
        notePdfExporter = notePdfExporter,
        canvasPageGapPx = canvasPageGapPx,
        noteContentFileStore = noteContentFileStore,
        historyCanvasViewProvider = { historyCanvasViewRef.value },
        finishActiveStrokeForCompaction = { strokeSessionRef.get()?.finishActiveStrokeForCompaction() },
        onPreviewPathUpdated = onPreviewPathUpdated,
        scope = scope,
        retainedDocumentState = retainedDocumentState,
        retainedHistoryStateProvider = retainedHistoryStateProvider,
        retainedHistoryCoordinator = retainedHistoryCoordinator,
        branchDocumentStateProvider = branchDocumentStateProvider,
        onBranchActivated = onBranchActivated,
        onBranchDeleted = onBranchDeleted,
    )
    DisposableEffect(retainedHistoryCoordinator, session.documentState.activeNoteBranchId, session.historyRedrawScheduler) {
        val coordinator = retainedHistoryCoordinator
        if (coordinator == null) {
            onDispose { }
        } else {
            val branchId = session.documentState.activeNoteBranchId
            val runtimeId = Any()
            coordinator.registerRuntime(branchId, runtimeId) {
                session.historyRedrawScheduler.requestRedraw(
                    reason = "shared-branch-mutation",
                    invalidationScope = com.lavacrafter.notes.ink.HistoryInvalidationScope.Full,
                )
            }
            onDispose { coordinator.unregisterRuntime(branchId, runtimeId) }
        }
    }
    val documentState = session.documentState
    val drawingData = documentState.drawingData
    val mathWidgets = documentState.mathWidgets
    val pageContents = documentState.pageContents
    val imageObjects = documentState.imageObjects
    val selectionController = session.selectionController
    val strokeSelectionState = session.strokeSelectionState
    val historyController = session.historyController
    val imageSelectionController = session.imageSelectionController
    val selectionSessionController = session.selectionSessionController
    val brushState = session.brushState
    val brushController = session.brushController
    val viewportState = canvasUiState.viewport
    val toolState = canvasUiState.tool
    val selectionState = canvasUiState.selection
    val inputState = canvasUiState.input
    val transientState = canvasUiState.transient
    val routeViewportState = CanvasRouteViewportState.from(viewportState, transientState)
    val inputRouteState = CanvasInputRouteState.from(inputState, transientState)

    // Versioning to trigger redraws when content is loaded from disk.
    var loadVersion by routeViewportState::loadVersion
    var appliedLoadVersion by routeViewportState::appliedLoadVersion

    var selectionMenuVisible by selectionState::selectionMenuVisible
    var selectionMenuAnchor by selectionState::selectionMenuAnchor

    // Viewport transformation: scale and offset for panning and zooming.
    var scale by routeViewportState::scale
    var offsetX by routeViewportState::offsetX
    var offsetY by routeViewportState::offsetY
    var preciseScreenOriginDocumentX by routeViewportState::preciseScreenOriginDocumentX
    var preciseScreenOriginDocumentY by routeViewportState::preciseScreenOriginDocumentY
    var isTransforming by routeViewportState::isTransforming

    val toolbarRouteBindings = CanvasToolbarRouteBindings.from(toolState, brushState)
    var shapesModeEnabled by toolbarRouteBindings::shapesModeEnabled

    val useAndroidxInkBackend = true
    val inkBackend = remember(noteId) { InkBackendFactory.createInputBackend(strokeManager) }
    var activeLassoPageIndex by selectionState::activeLassoPageIndex
    val strokeInputState = rememberStrokeInputState(noteId, canvasUiState)
    val touchNavigationController = remember(noteId, strokeInputState) { TouchNavigationController(strokeInputState) }
    val mathState = session.mathState
    var selectedImageObjectId by selectionState::selectedImageObjectId
    var imageTransformStartObject by selectionState::imageTransformStartObject
    var savedCanvasPageHeight by routeViewportState::savedCanvasPageHeight
    var viewportFlingJob by routeViewportState::viewportFlingJob
    val historyPrefetchJobRef = remember(noteId) { AtomicReference<Job?>(null) }
    var historyZoomPresentationActive by remember(noteId) { mutableStateOf(false) }
    var historyPrefetchAfterZoomWanted by remember(noteId) { mutableStateOf(false) }
    val toolbarHeightDp = 45.dp
    val toolbarHeightPx = with(density) { toolbarHeightDp.toPx() }
    val canvasTopGapPx = with(density) { 12.dp.toPx() }
    val selectionHandleTouchRadiusPx = with(density) { 48.dp.toPx() }
    var mathModeEnabled by mathState::mathModeEnabled
    var mathMenuVisible by routeViewportState::mathMenuVisible
    var showMathEditor by mathState::showMathEditor
    var stylusPointPreviewPinned by mathState::stylusPointPreviewPinned
    var mathEditorOperation by mathState::mathEditorOperation
    var mathSelectionPreviewWidgetIndex by mathState::mathSelectionPreviewWidgetIndex
    val dialogState = session.dialogState
    val pdfImport = dialogState.pdfImport
    val imageImport = dialogState.imageImport
    val pdfExport = dialogState.pdfExport
    var noteLoading by remember(noteId) { mutableStateOf(true) }
    val documentMutationBlocked = noteLoading || pdfImport.inFlight
    val documentMutationBlockedMessage = when {
        noteLoading -> "笔记还没加载好，请稍候。"
        pdfImport.inFlight -> "PDF 正在导入，请稍候。"
        else -> "当前操作尚未完成，请稍候。"
    }
    val modalUiVisible =
        documentMutationBlocked ||
        pdfExport.showExportScreen ||
            pdfImport.showDialog ||
            pdfImport.errorMessage != null ||
            imageImport.errorMessage != null ||
            pdfExport.errorMessage != null ||
            showMathEditor
    var pendingPdfExportOptions by routeViewportState::pendingPdfExportOptions
    var toolbarBoundsPx by routeViewportState::toolbarBoundsPx
    var statusBarHeightPx by routeViewportState::statusBarHeightPx

    var savedCanvasWidth by routeViewportState::savedCanvasWidth
    var savedCanvasHeight by routeViewportState::savedCanvasHeight

    var selectedToolType by toolbarRouteBindings::selectedToolType
    var selectedShapeMode by toolbarRouteBindings::selectedShapeMode
    var brushSettingsLoaded by toolState::brushSettingsLoaded

    var initialViewportSet by routeViewportState::initialViewportSet
    var lastViewportSize by routeViewportState::lastViewportSize

    val pdfImportController = session.pdfImportController

    fun refreshInProgressOverlayVisibility() {
        lowLatencyHostRef.value?.let { host ->
            host.visibility = android.view.View.VISIBLE
            host.alpha = if (inputRouteState.inProgressOverlayVisible && !isTransforming) 1f else 0f
            host.inProgressView.visibility = android.view.View.VISIBLE
        }
    }

    val mathOverlayBridge = remember(mathOverlayViewRef) {
        CanvasMathOverlayBridge { mathOverlayViewRef.value }
    }

    val loadUiResetController = remember(canvasUiState, selectionOverlayViewRef, mathOverlayViewRef) {
        CanvasLoadUiResetController(
            viewportState = viewportState,
            selectionState = selectionState,
            mathState = mathState,
            transientState = transientState,
            selectionOverlayViewProvider = { selectionOverlayViewRef.value },
            onMathOverlayInvalidated = mathOverlayBridge::syncMathOverlay,
        )
    }

    fun cancelHistoryPrefetch() {
        val existingJob = historyPrefetchJobRef.getAndSet(null)
        if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
            Log.d("CanvasScreen", "historyPrefetch: cancel hadJob=${existingJob != null} zoomWanted=$historyPrefetchAfterZoomWanted")
        }
        existingJob?.cancel()
    }

    fun markHistoryZoomObserved() {
        historyZoomPresentationActive = true
        historyPrefetchAfterZoomWanted = true
        if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
            Log.d(
                "CanvasScreen",
                "historyPrefetch: zoomObserved presentationActive=$historyZoomPresentationActive zoomWanted=$historyPrefetchAfterZoomWanted isTransforming=$isTransforming"
            )
        }
    }
    
    fun scheduleHistoryPrefetch() {
        historyZoomPresentationActive = false
        if (!historyPrefetchAfterZoomWanted) {
            if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
                Log.d("CanvasScreen", "historyPrefetch: skip schedule reason=zoom_not_observed isTransforming=$isTransforming")
            }
            return
        }
        historyPrefetchAfterZoomWanted = false
        if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
            Log.d("CanvasScreen", "historyPrefetch: schedule stable-gated initialDelayMs=180 presentationActive=$historyZoomPresentationActive")
        }
        cancelHistoryPrefetch()
        val job = scope.launch {
            delay(180L)
            repeat(8) { attempt ->
                val view = historyCanvasViewRef.value
                if (view == null) {
                    if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
                        Log.d("CanvasScreen", "historyPrefetch: abort reason=no_history_view attempt=$attempt")
                    }
                    return@launch
                }
                val snapshotState = view.snapshotRenderState()
                if (snapshotState == null) {
                    if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
                        Log.d("CanvasScreen", "historyPrefetch: abort reason=no_snapshot_state attempt=$attempt")
                    }
                    return@launch
                }
                val unstable = snapshotState.isInteracting ||
                    snapshotState.pdfZoomingOutActive ||
                    snapshotState.viewportScaleUnsettled ||
                    isTransforming
                if (!unstable) {
                    val targetScale = snapshotState.viewportTransform.safeScale
                    if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
                        Log.d(
                            "CanvasScreen",
                            "historyPrefetch: execute targetScale=$targetScale renderScaleBucket=${snapshotState.renderScaleBucket} historyRenderScaleBucket=${snapshotState.historyRenderScaleBucket} viewportRect=${snapshotState.viewportRect} interacting=${snapshotState.isInteracting} zoomOut=${snapshotState.pdfZoomingOutActive} scaleUnsettled=${snapshotState.viewportScaleUnsettled} viewportGeneration=${snapshotState.viewportGeneration} attempt=$attempt"
                        )
                    }
                    view.prefetchHistoryCache(listOf(targetScale))
                    session.historyRedrawScheduler.requestRedraw("history-zoom-prefetch")
                    return@launch
                }
                if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
                    Log.d(
                        "CanvasScreen",
                        "historyPrefetch: wait reason=unstable attempt=$attempt renderScaleBucket=${snapshotState.renderScaleBucket} historyRenderScaleBucket=${snapshotState.historyRenderScaleBucket} interacting=${snapshotState.isInteracting} zoomOut=${snapshotState.pdfZoomingOutActive} scaleUnsettled=${snapshotState.viewportScaleUnsettled} routeTransforming=$isTransforming viewportGeneration=${snapshotState.viewportGeneration}"
                    )
                }
                delay(80L)
            }
            if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
                Log.d("CanvasScreen", "historyPrefetch: abort reason=stable_wait_timeout")
            }
        }
        historyPrefetchJobRef.set(job)
    }

    fun setHistoryCanvasInteracting(interacting: Boolean) {
        if (interacting) {
            PdfRenderCoordinator.shared(context)?.cancelViewportHighQualityWork(noteId)
        }
        pageBackgroundCanvasViewRef.value?.setInteracting(interacting)
        historyCanvasViewRef.value?.setInteracting(interacting)
        if (!interacting) {
            pageBackgroundCanvasViewRef.value?.postInvalidateOnAnimation()
            historyCanvasViewRef.value?.postInvalidateOnAnimation()
        }
    }

    fun beginViewportTouchInteraction() {
        isTransforming = true
        setHistoryCanvasInteracting(true)
        cancelHistoryPrefetch()
    }

    fun endViewportTouchInteraction() {
        isTransforming = false
        setHistoryCanvasInteracting(false)
        scheduleHistoryPrefetch()
    }

    fun markRealtimeInputActive() {
        historyCanvasViewRef.value?.markRealtimeInputActive()
    }

    fun notifyIfDocumentMutationBlocked(): Boolean {
        if (!documentMutationBlocked) {
            return false
        }
        Toast.makeText(context, documentMutationBlockedMessage, Toast.LENGTH_SHORT).show()
        return true
    }

    fun replaceImageObject(updated: ImageObjectData) {
        imageSelectionController.replaceImageObject(updated)
    }


    fun clearFinishedStrokeHandoffOverlay() {
        strokeSessionRef.get()?.clearHandoffState()
        finishedStrokeHandoffOverlayRef.value?.clearStrokes()
    }

    fun onHistoryStrokeIdsRendered(renderedStrokeIds: Set<Int>) {
        strokeSessionRef.get()?.onHistoryStrokeIdsRendered(inProgressViewRef.value, renderedStrokeIds)
    }

    fun onHandoffOverlayStrokeIdsRendered(renderedStrokeIds: Set<Int>) {
        strokeSessionRef.get()?.onHandoffOverlayStrokeIdsRendered(inProgressViewRef.value, renderedStrokeIds)
    }

    fun drainFinishedInkCleanupQueue(inkView: InProgressStrokesView) {
        strokeSessionRef.get()?.commitAndDrainFinishedSdkStrokes(inkView, null)
    }

    val persistenceController = session.persistenceController
    val loadController = session.loadController
    val exitNavigationInProgress = persistenceController.exitNavigationInProgress

    fun persistChanges(label: String, block: suspend () -> Unit): Job {
        return persistenceController.persistChanges(label, block)
    }

    fun compactNow(): Job? {
        return persistenceController.compactNow()
    }

    val strokeSession = rememberCanvasStrokeSession(
        noteId = noteId,
        canvasUiState = canvasUiState,
        strokeInputState = strokeInputState,
        historyController = historyController,
        persistenceController = persistenceController,
        drawingData = drawingData,
        historyRedrawScheduler = session.historyRedrawScheduler,
        currentBrushProvider = { brushController.currentBrush(selectedToolType) },
        eraserSizeProvider = { brushState.eraserSize },
        currentStrokeUnitLengthCmProvider = { currentStrokeUnitLengthCm(context, session.viewportController.currentCanvasScale()) },
        currentBranchIdProvider = { documentState.activeNoteBranchId },
        strokeManager = strokeManager,
        noteContentFileStore = noteContentFileStore,
        pageLayoutProvider = { session.viewportController.currentPageLayout() },
        selectedShapeMode = selectedShapeMode,
        onRefreshInProgressOverlayVisibility = ::refreshInProgressOverlayVisibility,
        displayRefreshRateProvider = { resolveDisplayRefreshRate(context) },
        isSamsungSpenLike = ::isSamsungSpenLike,
        viewportProvider = {
            CanvasViewportTransform(
                scale = session.viewportController.currentCanvasScale(),
                offsetX = offsetX,
                offsetY = offsetY,
                screenOriginDocumentX = preciseScreenOriginDocumentX,
                screenOriginDocumentY = preciseScreenOriginDocumentY,
            )
        },
        onLowLatencyHostRender = { lowLatencyHostRef.value?.render() },
        onHandoffStrokeAdded = { stroke ->
            finishedStrokeHandoffOverlayRef.value?.addStroke(stroke) != null
        },
        onHandoffStrokeRemoveRequested = { strokeIds ->
            finishedStrokeHandoffOverlayRef.value?.removeStrokes(strokeIds)
        },
        scheduleAfterNextFrame = { block ->
            val scheduler = finishedStrokeHandoffOverlayRef.value ?: lowLatencyHostRef.value
            if (scheduler != null) {
                scheduler.postOnAnimation { block() }
            } else {
                android.os.Handler(android.os.Looper.getMainLooper()).post(block)
            }
        },
        inkBackend = inkBackend,
        touchNavigationController = touchNavigationController,
        shapeRecognitionScope = scope,
    )
    DisposableEffect(strokeSession) {
        strokeSessionRef.set(strokeSession)
        onDispose {
            if (strokeSessionRef.get() === strokeSession) {
                strokeSessionRef.set(null)
            }
        }
    }

    val mathController = session.mathController
    var activeMathPageIndex by mathState::activeMathPageIndex
    var selectedMathWidgetIndex by mathState::selectedMathWidgetIndex

    val viewportController = session.viewportController

    val pageController = session.pageController
    var pageDefaults by remember(noteId) { mutableStateOf(NotePageDefaults()) }
    LaunchedEffect(noteId) {
        pageDefaults = contentRepository.loadPageDefaults(noteId)
    }

    fun persistMathWidgets() {
        mathController.persistMathWidgets()
    }

    fun persistImageObjects() {
        val branchId = documentState.activeNoteBranchId
        val snapshot = imageObjects.toList()
        persistChanges("saveImageObjects noteId=$noteId") {
            contentRepository.saveImageObjects(noteId, branchId, snapshot)
        }
    }

    fun canvasTopInsetPx(): Float {
        return viewportController.canvasTopInsetPx(
            toolbarHeightPx = toolbarHeightPx,
            canvasTopGapPx = canvasTopGapPx,
        )
    }

    val statusBarHeight = with(density) { WindowInsets.systemBars.asPaddingValues().calculateTopPadding().toPx() }
    LaunchedEffect(statusBarHeight) {
        statusBarHeightPx = statusBarHeight
    }
    
    DisposableEffect(activity, manageWindowExperience) {
        if (activity == null || !manageWindowExperience) {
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
    LaunchedEffect(noteId, pdfImport.refreshToken) {
        val refreshToken = pdfImport.refreshToken
        val loadCoordinator = retainedLoadCoordinator
        noteLoading = true
        try {
            fun resetAfterLoad(loadResult: CanvasLoadResult) {
                clearFinishedStrokeHandoffOverlay()
                loadUiResetController.resetAfterLoad(
                    loadResult = loadResult,
                    defaultCanvasPageHeight = defaultCanvasConfig.dimensions?.height?.toFloat(),
                )
            }

            var loadComplete = false
            while (!loadComplete) {
                when (val lease = loadCoordinator?.acquire(refreshToken)) {
                    is CanvasDocumentLoadCoordinator.Lease.Follower -> {
                        Log.d("CanvasLoad", "note=$noteId token=$refreshToken lease=follower")
                        when (val result = loadCoordinator.await(lease)) {
                            is CanvasDocumentLoadCoordinator.AwaitResult.Completed -> {
                                resetAfterLoad(result.loadResult)
                                Log.d("CanvasLoad", "note=$noteId token=$refreshToken shared-load-complete")
                                loadComplete = true
                            }
                            CanvasDocumentLoadCoordinator.AwaitResult.Retry -> Unit
                            is CanvasDocumentLoadCoordinator.AwaitResult.Failed -> throw result.cause
                        }
                    }
                    is CanvasDocumentLoadCoordinator.Lease.Loaded -> {
                        Log.d("CanvasLoad", "note=$noteId token=$refreshToken lease=loaded")
                        resetAfterLoad(lease.loadResult)
                        loadComplete = true
                    }
                    is CanvasDocumentLoadCoordinator.Lease.Owner -> {
                        Log.d("CanvasLoad", "note=$noteId token=$refreshToken lease=owner")
                        try {
                            val loadResult = loadController.loadNote()
                            resetAfterLoad(loadResult)
                            loadCoordinator.complete(lease, loadResult)
                            Log.d("CanvasLoad", "note=$noteId token=$refreshToken owner-load-complete")
                            loadComplete = true
                        } catch (t: Throwable) {
                            loadCoordinator.fail(lease, t)
                            Log.w("CanvasLoad", "note=$noteId token=$refreshToken owner-load-failed", t)
                            throw t
                        }
                    }
                    null -> {
                        val loadResult = loadController.loadNote()
                        resetAfterLoad(loadResult)
                        loadComplete = true
                    }
                }
            }
        } finally {
            noteLoading = false
        }
    }
    LaunchedEffect(noteId, mathRefreshToken, noteLoading, pendingMathEmbedInsert) {
        if (mathRefreshToken == 0L || noteLoading || pendingMathEmbedInsert != null) {
            return@LaunchedEffect
        }
        val selectedWidgetIdBeforeRefresh = selectedMathWidgetIndex
            ?.let { index -> mathController.currentMainNoteWidgets().getOrNull(index) }
            ?.id
        val refreshedMathWidgets = try {
            contentRepository.loadMathWidgets(noteId, documentState.activeNoteBranchId)
        } catch (t: Throwable) {
            if (t is java.util.concurrent.CancellationException) {
                throw t
            }
            android.util.Log.e("CanvasScreen", "loadMathWidgets failed noteId=$noteId", t)
            null
        }
        if (refreshedMathWidgets != null) {
            documentState.replaceMathWidgets(refreshedMathWidgets)
            selectedMathWidgetIndex = selectedWidgetIdBeforeRefresh
                ?.let { widgetId ->
                    mathController.currentMainNoteWidgets()
                        .indexOfFirst { it.id == widgetId }
                        .takeIf { it >= 0 }
                }
            pageBackgroundCanvasViewRef.value?.invalidate()
            mathOverlayBridge.onWidgetsChanged()
        }
    }

    var palmRejectionEnabled by remember(isStylusOnlyFlow) { mutableStateOf(isStylusOnlyFlow) }
    var branchActionInFlight by remember(noteId) { mutableStateOf(false) }
    var pageActionInFlight by remember(noteId) { mutableStateOf(false) }

    val displayRefreshRate = remember(context) { resolveDisplayRefreshRate(context) }
    val canvasInputRouter = remember(noteId, selectionSessionController) { CanvasInputRouter(canvasUiState, selectionSessionController) }

    fun openMathEditor(operation: MathEditorOperation) {
        mathController.openMathEditor(operation)
    }

    LaunchedEffect(noteId) {
        brushController.load()
        brushSettingsLoaded = true
    }

    LaunchedEffect(
        brushSettingsLoaded,
        brushState.selectedPenPresetId,
        brushState.selectedHighlighterPresetId,
        brushState.penPreset1.color,
        brushState.penPreset1.size,
        brushState.penPreset1.alpha,
        brushState.penPreset2.color,
        brushState.penPreset2.size,
        brushState.penPreset2.alpha,
        brushState.pencilPreset.color,
        brushState.pencilPreset.size,
        brushState.pencilPreset.alpha,
        brushState.highlighterPreset1.color,
        brushState.highlighterPreset1.size,
        brushState.highlighterPreset1.alpha,
        brushState.highlighterPreset2.color,
        brushState.highlighterPreset2.size,
        brushState.highlighterPreset2.alpha,
        brushState.eraserSize,
    ) {
        if (!brushSettingsLoaded) {
            return@LaunchedEffect
        }
        delay(250)
        brushController.saveDebounced()
    }

    val currentBrush = brushController.currentBrush(selectedToolType)
    val selectedToolTypeState = rememberUpdatedState(selectedToolType)
    val palmRejectionEnabledState = rememberUpdatedState(palmRejectionEnabled)
    val touchNavigationActiveState = rememberUpdatedState(inputRouteState.touchNavigationActive)
    val currentBrushState = rememberUpdatedState(currentBrush)

    fun resetLassoState() {
        inputRouteState.activePointerId = -1
        activeLassoPageIndex = null
        selectionOverlayViewRef.value?.parent?.requestDisallowInterceptTouchEvent(false)
    }

    LaunchedEffect(mathState.mathModeEnabled, selectedToolType) {
        if (!mathState.mathModeEnabled) {
            mathMenuVisible = false
            mathController.onMathEditorDismissed()
            return@LaunchedEffect
        }
        if (selectedToolType == ToolType.LASSO) {
            selectedToolType = ToolType.PEN
        }
    }

    fun currentCanvasScale(): Float {
        return viewportController.currentCanvasScale()
    }

    val viewportScale = currentCanvasScale()
    val viewportTransform = remember(viewportScale, offsetX, offsetY, preciseScreenOriginDocumentX, preciseScreenOriginDocumentY) {
        CanvasViewportTransform(
            scale = viewportScale,
            offsetX = offsetX,
            offsetY = offsetY,
            screenOriginDocumentX = preciseScreenOriginDocumentX,
            screenOriginDocumentY = preciseScreenOriginDocumentY,
        )
    }
    val viewportTransformState = rememberUpdatedState(viewportTransform)
    val selectionPageRectForIndex: (Int) -> android.graphics.RectF? = { pageIndex ->
        StrokeSpaceHelper.resolvePageRect(
            pageIndex = pageIndex,
            pageLayout = viewportController.currentPageLayout(),
            canvasDimensions = canvasConfig.dimensions,
            canvasConfig = canvasConfig,
        )
    }

    val selectionSession = rememberCanvasSelectionSession(
        noteId = noteId,
        selectionController = selectionController,
        strokeSelectionState = strokeSelectionState,
        historyCanvasViewProvider = { historyCanvasViewRef.value },
        selectionOverlayViewProvider = { selectionOverlayViewRef.value },
        selectedImageObjectIdSetter = { selectedImageObjectId = it },
        imageTransformStartObjectSetter = { imageTransformStartObject = it },
        selectionMenuVisibleSetter = { selectionMenuVisible = it },
        selectionMenuVisibleProvider = { selectionMenuVisible },
        selectionMenuAnchorSetter = { selectionMenuAnchor = it },
        activeLassoPageIndexSetter = { activeLassoPageIndex = it },
        activeLassoPageIndexProvider = { activeLassoPageIndex },
        currentPageLayoutProvider = { viewportController.currentPageLayout() },
        viewportTransformProvider = { viewportTransform },
        selectedToolTypeProvider = { selectedToolType },
        selectionSessionController = selectionSessionController,
        strokeIntersectsLasso = { stroke, lassoPoints ->
            strokeIntersectsLasso(
                stroke = stroke,
                lassoPoints = lassoPoints,
                pageRect = selectionPageRectForIndex(stroke.pageIndex),
            )
        },
        selectionBoundsFromStrokeDataProvider = ::selectionBoundsFromStrokeData,
        selectionBoundsFromStrokesProvider = { strokes ->
            selectionBoundsFromStrokes(strokes) { stroke -> selectionPageRectForIndex(stroke.pageIndex) }
        },
        selectedStrokesProvider = {
            synchronized(drawingData.lock) {
                drawingData.strokes.filter { it.id in strokeSelectionState.selectedStrokeIds.toSet() }
            }
        },
        imageSelectionController = imageSelectionController,
        historyController = historyController,
        persistImageObjects = ::persistImageObjects,
        persistSelectionMutation = { removedIds, addedStrokes ->
            persistenceController.persistSelectionMutation(removedIds = removedIds, addedStrokes = addedStrokes)
        },
        currentCanvasScaleProvider = ::currentCanvasScale,
        currentDocumentHeightProvider = { viewportController.currentDocumentHeightPx() },
        canvasConfigProvider = { canvasConfig },
        imageObjectsProvider = { imageObjects.toList() },
        selectedImageObjectIdProvider = { selectedImageObjectId },
        selectedImageObjectProvider = { imageSelectionController.selectedImageObject(selectedImageObjectId) },
        imageTransformStartObjectProvider = { imageTransformStartObject },
        replaceImageObject = ::replaceImageObject,
        historyRedrawScheduler = session.historyRedrawScheduler,
        transformStroke = { stroke, matrix ->
            transformStroke(
                stroke = stroke,
                matrix = matrix,
                strokeManager = strokeManager,
                pageRect = selectionPageRectForIndex(stroke.pageIndex),
            )
        },
        buildStrokeFromData = { strokeData, translationX, translationY ->
            inkBackend.buildStrokeFromData(
                strokeData = strokeData,
                strokeId = inkBackend.allocateStrokeId(),
                translationX = translationX,
                translationY = translationY,
            )
        },
    )
    val selectionUiController = selectionSession.uiController
    val selectionOverlayController = selectionSession.overlayController
    val toolChangeActions = rememberCanvasToolChangeActions(
        strokeSession = strokeSession,
        selectionUiController = selectionUiController,
        setShapesModeEnabled = { shapesModeEnabled = it },
        resetLassoState = ::resetLassoState,
    )

    LaunchedEffect(selectedToolType) {
        toolChangeActions.onToolChanged(selectedToolType)
    }

    val imageImportController = session.imageImportController
    val pdfExportController = session.pdfExportController
    val importExportLaunchActions = rememberCanvasImportExportLaunchActions(
        pdfImport = pdfImport,
        imageImport = imageImport,
        pdfExport = pdfExport,
        pdfImportController = pdfImportController,
        imageImportController = imageImportController,
        pdfExportController = pdfExportController,
        resolvePdfImportInsertAtPageIndex = ::resolvePdfImportInsertAtPageIndex,
        onImageImported = { imageObject ->
            selectionUiController.selectImageObject(imageObject, showMenu = true)
        },
        showToast = { message -> Toast.makeText(context, message, Toast.LENGTH_SHORT).show() },
        pendingPdfExportOptionsProvider = { pendingPdfExportOptions },
        setPendingPdfExportOptions = { pendingPdfExportOptions = it },
    )

    val pdfImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        importExportLaunchActions.onPdfImportResult(uri)
    }

    val imageImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        importExportLaunchActions.onImageImportResult(uri)
    }

    fun rebuildSelectionFromCurrentStrokes(showMenu: Boolean = false) {
        selectionUiController.rebuildSelectionFromCurrentStrokes(
            selectedStrokesSnapshot = {
                synchronized(drawingData.lock) {
                    drawingData.strokes.filter { it.id in strokeSelectionState.selectedStrokeIds.toSet() }
                }
            },
            selectionBoundsFromStrokes = ::selectionBoundsFromStrokes,
            showMenu = showMenu,
        )
    }

    val historyActions = remember(noteId, historyController, historyCanvasViewRef, persistenceController) {
        CanvasHistoryActions(
            historyController = historyController,
            historyRedrawScheduler = strokeSession.historyRedrawScheduler,
            flushPendingShapeStrokes = { reason -> strokeSession.flushPendingShapeStrokes(reason) },
            setSelectedImageObjectId = { selectedImageObjectId = it },
            persistSelectionMutation = { removedIds, addedStrokes ->
                persistenceController.persistSelectionMutation(removedIds = removedIds, addedStrokes = addedStrokes)
            },
            persistImageObjects = ::persistImageObjects,
            setSelectionMenuVisible = { selectionMenuVisible = it },
            rebuildSelectionFromCurrentStrokes = { rebuildSelectionFromCurrentStrokes(showMenu = false) },
            clearFinishedStrokeHandoffOverlay = ::clearFinishedStrokeHandoffOverlay,
        )
    }

    fun clearPageMutationUi() {
        selectionUiController.clearSelectionUi()
        resetLassoState()
        selectionMenuVisible = false
        selectionMenuAnchor = null
        selectedImageObjectId = null
        clearFinishedStrokeHandoffOverlay()
    }

    fun runPageOperation(operation: () -> Job) {
        if (pageActionInFlight || notifyIfDocumentMutationBlocked()) {
            return
        }
        scope.launch {
            pageActionInFlight = true
            try {
                operation().join()
            } finally {
                pageActionInFlight = false
            }
        }
    }

    CanvasLifecyclePersistenceBridge(
        lifecycleOwner = lifecycleOwner,
        noteId = noteId,
        exitNavigationInProgress = exitNavigationInProgress,
        persistenceScope = persistenceScope,
        compactNow = ::compactNow,
        flushPendingShapeStrokes = { reason -> strokeSession.flushPendingShapeStrokes(reason) },
        onNavigateBack = onNavigateBack,
        backHandlerEnabled = handleSystemBack,
    )

    val pageLayout = viewportController.currentPageLayout()
    val canvasDimensions = pageLayout?.let {
        android.util.Size(it.documentWidthPx.roundToInt(), it.documentHeightPx.roundToInt())
    } ?: if (savedCanvasWidth != null && savedCanvasHeight != null) {
        android.util.Size(savedCanvasWidth!!.toInt(), savedCanvasHeight!!.toInt())
    } else {
        canvasConfig.dimensions
    }

    val pdfExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf"),
    ) { uri: Uri? ->
        importExportLaunchActions.onPdfExportResult(uri)
    }

    LaunchedEffect(pageLayout?.renderSignature) {
        clearFinishedStrokeHandoffOverlay()
        viewportController.persistCanvasMetrics()
    }

    val drawingSurfaceModifier = Modifier.fillMaxSize()
    val historySurfaceModifier = drawingSurfaceModifier

    CanvasRoute(modifier = Modifier.fillMaxSize().background(ComposeColor(0xFFE8E8EA))) {
        val routeMetrics = CanvasRouteMetrics.from(
            viewportWidth = constraints.maxWidth.toFloat(),
            viewportHeight = constraints.maxHeight.toFloat(),
            pageLayout = pageLayout,
            screenOriginDocumentX = preciseScreenOriginDocumentX,
            screenOriginDocumentY = preciseScreenOriginDocumentY,
            viewportScale = scale,
            currentCanvasScale = currentCanvasScale(),
            topAnchorY = canvasTopInsetPx(),
        )
        val maxWidth = routeMetrics.viewportWidth
        val maxHeight = routeMetrics.viewportHeight
        val topAnchorY = routeMetrics.topAnchorY
        val minCanvasScale = routeMetrics.minCanvasScale
        val pageCount = routeMetrics.pageCount
        val currentPageIndex = routeMetrics.currentPageIndex

        val fastScrollState = rememberCanvasFastScrollState()
        val fastScrollDraggingState = rememberUpdatedState(fastScrollState.dragging)
        val currentScale = routeMetrics.currentScale
        val scrollProgress = fastScrollState.scrollProgress(
            viewportTopDocument = preciseScreenOriginDocumentY,
            documentHeightPx = viewportController.currentDocumentHeightPx(),
            currentScale = currentScale,
            viewportHeight = maxHeight,
            topAnchorY = viewportController.canvasTopInsetPx(
                toolbarHeightPx = toolbarHeightPx,
                canvasTopGapPx = canvasTopGapPx,
            ),
        )

        LaunchedEffect(offsetY, isTransforming, viewportFlingJob != null) {
            fastScrollState.updateVisibility(
                offsetY = offsetY,
                isTransforming = isTransforming,
                flingActive = viewportFlingJob != null,
            )
        }

        LaunchedEffect(inputRouteState.touchNavigationActive, inputState.touchNavigationPointerCount) {
            if (inputRouteState.touchNavigationActive && inputState.touchNavigationPointerCount >= 2) {
                markHistoryZoomObserved()
            }
        }

        LaunchedEffect(currentPageIndex) {
            mathController.onCurrentPageChanged(currentPageIndex)
            mathOverlayBridge.onCurrentPageChanged()
        }

        fun addNextPage() {
            if (notifyIfDocumentMutationBlocked()) {
                return
            }
            pageController.addNextPageAndScrollToIt(
                currentOffsetX = offsetX,
                viewportWidth = maxWidth,
                viewportHeight = maxHeight,
                currentScale = currentCanvasScale(),
                topAnchorY = topAnchorY,
                toolbarHeightPx = toolbarHeightPx,
                canvasTopGapPx = canvasTopGapPx,
                setOffsets = { newOffsetX, newOffsetY ->
                    offsetX = newOffsetX
                    offsetY = newOffsetY
                },
                clearSelectionUi = {
                    selectionMenuVisible = false
                    selectionMenuAnchor = null
                },
            )
        }
    
    LaunchedEffect(canvasDimensions, maxWidth, maxHeight, toolbarBoundsPx, statusBarHeightPx, savedCanvasWidth, savedCanvasHeight, savedCanvasPageHeight) {
            viewportController.handleViewportSizeChanged(
                canvasDimensions = canvasDimensions,
                viewportWidth = maxWidth,
                viewportHeight = maxHeight,
                minCanvasScale = minCanvasScale,
                toolbarHeightPx = toolbarHeightPx,
                canvasTopGapPx = canvasTopGapPx,
            )
            if (toolbarBoundsPx != null && initialViewportSet && canvasDimensions != null) {
                val normalizedPosition = viewportController.normalizedViewportPosition(
                    proposedScreenOriginDocumentX = preciseScreenOriginDocumentX,
                    proposedScreenOriginDocumentY = preciseScreenOriginDocumentY,
                    currentScale = currentCanvasScale(),
                    viewportWidth = maxWidth,
                    viewportHeight = maxHeight,
                    toolbarHeightPx = toolbarHeightPx,
                    canvasTopGapPx = canvasTopGapPx,
                )
                if (
                    normalizedPosition.screenOriginDocumentX != preciseScreenOriginDocumentX ||
                        normalizedPosition.screenOriginDocumentY != preciseScreenOriginDocumentY
                ) {
                    canvasUiState.updateViewport(normalizedPosition)
                }
            }
        }
        
        val viewportRect = routeMetrics.viewportRect
        val currentMathPageWidgets = mathController.currentMainNoteWidgets()
        val selectedMathEmbedWidget = selectedMathWidgetIndex
            ?.let { index -> currentMathPageWidgets.getOrNull(index) }
            ?.takeIf { widget -> widget.isEmbedWidget() }

        fun openMathWorkspaceFromCanvas(editingEmbedId: Long? = null) {
            val targetEmbedWidget = editingEmbedId
                ?.let { widgetId -> currentMathPageWidgets.firstOrNull { it.id == widgetId && it.isEmbedWidget() } }
            onNavigateToMathPage(
                MathEmbedReturnTarget(
                    noteId = noteId,
                    branchId = documentState.activeNoteBranchId,
                    notePageId = pageLayout?.pageIdForIndex(currentPageIndex) ?: 0L,
                    workspaceId = targetEmbedWidget?.workspaceId ?: DEFAULT_MATH_WORKSPACE_ID,
                    workspacePageId = targetEmbedWidget?.workspacePageId ?: DEFAULT_MATH_WORKSPACE_PAGE_ID,
                    notePageIndex = currentPageIndex,
                    viewportCenterDocumentX = viewportRect.centerX(),
                    viewportCenterDocumentY = viewportRect.centerY(),
                    editingEmbedId = editingEmbedId,
                    targetContentViewportLeft = targetEmbedWidget?.contentViewport?.left,
                    targetContentViewportTop = targetEmbedWidget?.contentViewport?.top,
                    targetContentViewportRight = targetEmbedWidget?.contentViewport?.right,
                    targetContentViewportBottom = targetEmbedWidget?.contentViewport?.bottom,
                ),
            )
        }

        LaunchedEffect(pendingMathEmbedInsert, pageLayout, noteLoading) {
            val payload = pendingMathEmbedInsert ?: return@LaunchedEffect
            if (payload.returnTarget.noteId != noteId || noteLoading) {
                return@LaunchedEffect
            }
            val layout = pageLayout ?: return@LaunchedEffect
            val targetPageIndex = payload.returnTarget.notePageId
                .takeIf { it > 0L }
                ?.let(layout::pageIndexForId)
                ?: payload.returnTarget.notePageIndex
            val notePageRect = layout.pageRect(targetPageIndex) ?: return@LaunchedEffect
            try {
                val branchId = documentState.activeNoteBranchId
                val latestWidgets = contentRepository.loadMathWidgets(noteId, branchId)
                val upsertResult = upsertMathEmbedWidget(
                    widgets = latestWidgets,
                    payload = payload,
                    notePageRect = notePageRect,
                    visibleDocumentRect = viewportRect,
                )
                val previewPath = contentRepository.saveMathWidgets(noteId, branchId, upsertResult.widgets)
                onPreviewPathUpdated(previewPath)
                documentState.replaceMathWidgets(upsertResult.widgets)
                val insertedWidgets = mathController.currentMainNoteWidgets()
                selectedMathWidgetIndex = insertedWidgets
                    .indexOfFirst { it.id == upsertResult.selectedWidgetId }
                    .takeIf { it >= 0 }
                pageBackgroundCanvasViewRef.value?.invalidate()
                mathOverlayBridge.onWidgetsChanged()
            } catch (t: Throwable) {
                if (t is java.util.concurrent.CancellationException) {
                    throw t
                }
                android.util.Log.e("CanvasScreen", "upsert math embed failed noteId=$noteId", t)
            } finally {
                onConsumePendingMathEmbedInsert()
            }
        }

        fun setMathSelectionPreview(previewWidgetIndex: Int?) {
            if (mathSelectionPreviewWidgetIndex == previewWidgetIndex) {
                return
            }
            mathSelectionPreviewWidgetIndex = previewWidgetIndex
            mathOverlayViewRef.value?.previewWidgetIndex = previewWidgetIndex
        }

        val mathEmbedHitRadiusPx = with(density) { 40.dp.toPx() }
        val canvasEmbedTouchRouter = remember(noteId, mathEmbedHitRadiusPx) {
            MathTouchRouter(
                widgetsProvider = {
                    mathController.currentMainNoteWidgets().filter { widget -> widget.isEmbedWidget() }
                },
                updateWidget = { embedIndex, updater ->
                    val embedWidget = mathController.currentMainNoteWidgets()
                        .filter { widget -> widget.isEmbedWidget() }
                        .getOrNull(embedIndex)
                    if (embedWidget != null) {
                        mathController.updateMathWidgetById(embedWidget.id) { widget ->
                            updater(widget).copy(
                                interactionMode = MathWidgetInteractionMode.EMBED,
                                storageRole = MathWidgetStorageRole.EMBED,
                            )
                        }
                    }
                },
                screenToDocument = { x, y -> viewportTransformState.value.screenToDocument(Offset(x, y)) },
                hitRadiusPx = mathEmbedHitRadiusPx,
                displayScaleProvider = { viewportTransformState.value.safeScale },
                onWidgetsChanged = { changedWidgetIds ->
                    changedWidgetIds.firstOrNull()?.let { changedWidgetId ->
                        selectedMathWidgetIndex = mathController.currentMainNoteWidgets()
                            .indexOfFirst { it.id == changedWidgetId }
                            .takeIf { it >= 0 }
                    }
                    mathOverlayBridge.onWidgetsChanged()
                },
                onDragFinished = { widget ->
                    selectedMathWidgetIndex = mathController.currentMainNoteWidgets()
                        .indexOfFirst { it.id == widget.id }
                        .takeIf { it >= 0 }
                    mathOverlayBridge.onWidgetsChanged()
                    persistMathWidgets()
                },
                onFocusedWidgetChanged = { embedIndex ->
                    val selectedId = mathController.currentMainNoteWidgets()
                        .filter { widget -> widget.isEmbedWidget() }
                        .getOrNull(embedIndex ?: -1)
                        ?.id
                    selectedMathWidgetIndex = selectedId
                        ?.let { widgetId -> mathController.currentMainNoteWidgets().indexOfFirst { it.id == widgetId }.takeIf { it >= 0 } }
                },
                onWidgetTapped = { embedIndex, _ ->
                    val selectedId = mathController.currentMainNoteWidgets()
                        .filter { widget -> widget.isEmbedWidget() }
                        .getOrNull(embedIndex)
                        ?.id
                    selectedMathWidgetIndex = selectedId
                        ?.let { widgetId -> mathController.currentMainNoteWidgets().indexOfFirst { it.id == widgetId }.takeIf { it >= 0 } }
                },
            ).also { router ->
                router.allowStylusDirectInteraction = false
                router.allowRotationHandleInteraction = false
            }
        }
        val canvasEmbedLongPressDetector = remember(noteId, context) {
            GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
                private fun openEmbedSourceAt(screenX: Float, screenY: Float): Boolean {
                    val documentPoint = viewportTransformState.value.screenToDocument(Offset(screenX, screenY))
                    val widgetId = when (val target = canvasEmbedTouchRouter.pickTargetAt(documentPoint)) {
                        is MathWidgetPickTarget.Widget -> target.widgetId
                        is MathWidgetPickTarget.Anchor -> target.anchorHit.widgetId
                        is MathWidgetPickTarget.PointOnLine -> target.widgetId
                        null -> null
                    } ?: return false
                    val selectedIndex = mathController.currentMainNoteWidgets()
                        .indexOfFirst { it.id == widgetId }
                        .takeIf { it >= 0 }
                    selectedMathWidgetIndex = selectedIndex
                    openMathWorkspaceFromCanvas(editingEmbedId = widgetId)
                    return true
                }

                override fun onDown(e: MotionEvent): Boolean {
                    val documentPoint = viewportTransformState.value.screenToDocument(Offset(e.x, e.y))
                    return canvasEmbedTouchRouter.pickTargetAt(documentPoint) != null
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    return openEmbedSourceAt(e.x, e.y)
                }

                override fun onLongPress(e: MotionEvent) {
                    openEmbedSourceAt(e.x, e.y)
                }
            })
        }
        fun handleCanvasEmbedTouchEvent(event: MotionEvent): Boolean {
            canvasEmbedLongPressDetector.onTouchEvent(event)
            val consumed = canvasEmbedTouchRouter.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                val cancelEvent = MotionEvent.obtain(event)
                cancelEvent.action = MotionEvent.ACTION_CANCEL
                canvasEmbedLongPressDetector.onTouchEvent(cancelEvent)
                cancelEvent.recycle()
            }
            return consumed
        }

        val inputEnvironment = CanvasRouteInputEnvironmentFactory.create(
            viewportTransformProvider = { viewportTransformState.value },
            currentCanvasScaleProvider = ::currentCanvasScale,
            currentPageLayoutProvider = { pageLayout },
            currentDocumentHeightPxProvider = { pageLayout?.documentHeightPx ?: viewportController.currentDocumentHeightPx() },
            currentViewportWidthPxProvider = { maxWidth },
            currentViewportHeightPxProvider = { maxHeight },
            canvasConfigProvider = { canvasConfig },
            displayRefreshRateProvider = { displayRefreshRate },
            currentBrushProvider = { currentBrushState.value },
            currentStrokeUnitLengthCmProvider = { currentStrokeUnitLengthCm(context, currentCanvasScale()) },
            selectedToolTypeProvider = { selectedToolTypeState.value },
            palmRejectionEnabledProvider = { palmRejectionEnabledState.value },
        )

        val lowLatencyTouchDispatcher = strokeSession.createLowLatencyTouchDispatcher(
            environment = inputEnvironment,
            isStylusLikeToolType = canvasInputRouter::isStylusLikeToolType,
            isSamsungSpenLike = ::isSamsungSpenLike,
            onApplyTouchNavigationGesture = { event ->
                canvasInputRouter.applyTouchNavigationGesture(
                    event = event,
                    currentViewportPosition = viewportController.currentPreciseViewportPosition(),
                    minCanvasScale = minCanvasScale,
                    viewportWidth = maxWidth,
                    viewportHeight = maxHeight,
                    normalizeViewportOffsets = { proposedOffsetX, proposedOffsetY, currentScale, viewportWidth, viewportHeight ->
                        viewportController.normalizedViewportOffsets(
                            proposedOffsetX = proposedOffsetX,
                            proposedOffsetY = proposedOffsetY,
                            currentScale = currentScale,
                            viewportWidth = viewportWidth,
                            viewportHeight = viewportHeight,
                            toolbarHeightPx = toolbarHeightPx,
                            canvasTopGapPx = canvasTopGapPx,
                        )
                    },
                    normalizeViewportPosition = { proposedDocumentX, proposedDocumentY, currentScale, viewportWidth, viewportHeight ->
                        viewportController.normalizedViewportPosition(
                            proposedScreenOriginDocumentX = proposedDocumentX,
                            proposedScreenOriginDocumentY = proposedDocumentY,
                            currentScale = currentScale,
                            viewportWidth = viewportWidth,
                            viewportHeight = viewportHeight,
                            toolbarHeightPx = toolbarHeightPx,
                            canvasTopGapPx = canvasTopGapPx,
                        )
                    },
                    applyViewportPosition = { position ->
                        canvasUiState.updateViewport(position)
                    },
                )
            },
            cancelViewportFling = viewportController::cancelFling,
            onTouchNavigationInteractionStart = ::beginViewportTouchInteraction,
            onTouchNavigationInteractionEnd = ::endViewportTouchInteraction,
            canStartViewportFling = { canvasDimensions != null && pageLayout != null },
            startViewportFling = { velocityX, velocityY ->
                viewportController.startFling(
                    velocityX = velocityX,
                    velocityY = velocityY,
                    viewportWidth = maxWidth,
                    viewportHeight = maxHeight,
                    toolbarHeightPx = toolbarHeightPx,
                    canvasTopGapPx = canvasTopGapPx,
                )
            },
            onRealtimeInkInputActivity = ::markRealtimeInputActive,
        )

    CanvasRouteSlots(
        modifier = Modifier
            .fillMaxSize()
            .then(if (applySystemBarsInsets) Modifier.windowInsetsPadding(WindowInsets.systemBars) else Modifier)
            .pointerInput(palmRejectionEnabled, selectedToolType, modalUiVisible) {
                handleViewportGestures(
                    state = canvasUiState,
                    touchNavigationActive = { touchNavigationActiveState.value },
                    palmRejectionEnabled = { palmRejectionEnabledState.value },
                    fastScrollDragging = { fastScrollDraggingState.value },
                    gesturesEnabled = { !modalUiVisible },
                    currentCanvasScale = ::currentCanvasScale,
                    currentPreciseViewportPosition = viewportController::currentPreciseViewportPosition,
                    minCanvasScale = { minCanvasScale },
                    viewportWidth = { maxWidth },
                    viewportHeight = { maxHeight },
                    cancelViewportFling = viewportController::cancelFling,
                    normalizedViewportOffsets = { proposedOffsetX, proposedOffsetY, currentScale, viewportWidth, viewportHeight ->
                        viewportController.normalizedViewportOffsets(
                            proposedOffsetX = proposedOffsetX,
                            proposedOffsetY = proposedOffsetY,
                            currentScale = currentScale,
                            viewportWidth = viewportWidth,
                            viewportHeight = viewportHeight,
                            toolbarHeightPx = toolbarHeightPx,
                            canvasTopGapPx = canvasTopGapPx,
                        )
                    },
                    normalizedViewportPosition = { proposedDocumentX, proposedDocumentY, currentScale, viewportWidth, viewportHeight ->
                        viewportController.normalizedViewportPosition(
                            proposedScreenOriginDocumentX = proposedDocumentX,
                            proposedScreenOriginDocumentY = proposedDocumentY,
                            currentScale = currentScale,
                            viewportWidth = viewportWidth,
                            viewportHeight = viewportHeight,
                            toolbarHeightPx = toolbarHeightPx,
                            canvasTopGapPx = canvasTopGapPx,
                        )
                    },
                    applyPreciseViewportPosition = { position -> canvasUiState.updateViewport(position) },
                    startViewportFling = { velocityX, velocityY, viewportWidth, viewportHeight ->
                        viewportController.startFling(
                            velocityX = velocityX,
                            velocityY = velocityY,
                            viewportWidth = viewportWidth,
                            viewportHeight = viewportHeight,
                            toolbarHeightPx = toolbarHeightPx,
                            canvasTopGapPx = canvasTopGapPx,
                        )
                    },
                    cancelHistoryPrefetch = ::cancelHistoryPrefetch,
                    scheduleHistoryPrefetch = ::scheduleHistoryPrefetch,
                    setTransforming = { isTransforming = it },
                    setHistoryCanvasInteracting = ::setHistoryCanvasInteracting,
                    onHistoryZoomGestureObserved = ::markHistoryZoomObserved,
                    canStartViewportFling = { canvasDimensions != null && pageLayout != null },
                    pageIndexProvider = { routeMetrics.currentPageIndex },
                    shouldIgnoreGestureStart = { position ->
                        val sidebarHit =
                            toolbarRouteBindings.sidebarVisible &&
                                position.x <= with(density) { 280.dp.toPx() }
                        val fastScrollHit = isFastScrollGutterHit(
                            position = position,
                            viewportWidth = maxWidth,
                            density = density,
                            fastScrollVisible = fastScrollState.visible,
                            fastScrollDragging = fastScrollState.dragging,
                        )
                        sidebarHit || fastScrollHit
                    },
                )
            },
        contentAlignment = Alignment.TopStart,
        surfaceLayer = {
            CanvasSurfaceLayer(
                modifier = drawingSurfaceModifier,
                contentState = CanvasSurfaceContentState.from(
                    drawingData = drawingData,
                    canvasConfig = canvasConfig,
                    canvasDimensions = canvasDimensions,
                    pageLayout = pageLayout,
                    canvasPageGapPx = canvasPageGapPx,
                    noteId = noteId,
                    pageContents = pageContents,
                    imageObjects = imageObjects,
                    noteContentFileStore = noteContentFileStore,
                ),
                mathState = CanvasSurfaceMathState.from(
                    mathState = mathState,
                    currentMathPageWidgets = mathController.currentMainNoteWidgets(),
                ),
                renderState = CanvasSurfaceRenderState.from(
                    viewportTransform = viewportTransform,
                    viewportRect = viewportRect,
                    isTransforming = isTransforming,
                    historyPresentationTransform = if (historyZoomPresentationActive) viewportTransform else null,
                    loadVersion = loadVersion,
                    appliedLoadVersion = appliedLoadVersion,
                    useAndroidxInkBackend = useAndroidxInkBackend,
                    inputRouteState = inputRouteState,
                    selectedToolType = selectedToolTypeState.value,
                    runtimeActive = runtimeActive,
                ),
                callbacks = CanvasSurfaceCallbacks(
                    onAppliedLoadVersionChange = { appliedLoadVersion = it },
                    onRequestHistoryRedraw = { reason, immediate ->
                        if (immediate) {
                            session.historyRedrawScheduler.flushNow(reason)
                        } else {
                            session.historyRedrawScheduler.requestRedraw(reason)
                        }
                    },
                    onPageBackgroundCanvasViewCreated = { pageBackgroundCanvasViewRef.value = it },
                    onHistoryStrokeIdsRendered = { renderedStrokeIds -> onHistoryStrokeIdsRendered(renderedStrokeIds) },
                    onHandoffOverlayStrokeIdsRendered = { renderedStrokeIds -> onHandoffOverlayStrokeIdsRendered(renderedStrokeIds) },
                    onMathOverlayViewCreated = { mathOverlayViewRef.value = it },
                    onMathOverlayTouchEvent = { event ->
                        if (modalUiVisible || documentMutationBlocked) {
                            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                                Log.d("CanvasInput", "route=math-overlay-blocked note=$noteId loading=$noteLoading pdfImport=${pdfImport.inFlight} modal=$modalUiVisible")
                            }
                            true
                        } else {
                            handleCanvasEmbedTouchEvent(event)
                        }
                    },
                    onHistoryCanvasViewCreated = { historyCanvasViewRef.value = it },
                    onFinishedStrokeHandoffOverlayCreated = { finishedStrokeHandoffOverlayRef.value = it },
                    onLowLatencyHostCreated = { lowLatencyHostRef.value = it },
                    onInProgressViewCreated = { inProgressViewRef.value = it },
                    onLowLatencyTouchEvent = { inkView, rawEvent ->
                        if (documentMutationBlocked) {
                            if (rawEvent.actionMasked == MotionEvent.ACTION_DOWN) {
                                Log.d("CanvasInput", "route=document-blocked note=$noteId loading=$noteLoading pdfImport=${pdfImport.inFlight}")
                            }
                            true
                        } else {
                        val position = Offset(rawEvent.x, rawEvent.y)
                        val fastScrollHit = isFastScrollGutterHit(
                            position = position,
                            viewportWidth = maxWidth,
                            density = density,
                            fastScrollVisible = fastScrollState.visible,
                            fastScrollDragging = fastScrollState.dragging,
                        )
                        if (fastScrollHit) {
                            if (rawEvent.actionMasked == MotionEvent.ACTION_DOWN) {
                                Log.d("CanvasInput", "route=fast-scroll note=$noteId")
                            }
                            false
                        } else if (handleCanvasEmbedTouchEvent(rawEvent)) {
                            if (rawEvent.actionMasked == MotionEvent.ACTION_DOWN) {
                                Log.d("CanvasInput", "route=math-embed note=$noteId")
                            }
                            true
                        } else {
                            val handled = lowLatencyTouchDispatcher.onTouch(inkView, rawEvent)
                            if (rawEvent.actionMasked == MotionEvent.ACTION_DOWN) {
                                onDocumentInteractionStart()
                            }
                            handled
                        }
                        }
                    },
                    onFinishedInkStrokes = { inkView, strokes ->
                        strokeSession.commitAndDrainFinishedSdkStrokes(inkView, strokes)
                    },
                    onDrainFinishedInkCleanupQueue = ::drainFinishedInkCleanupQueue,
                    onLowLatencyHostRender = { lowLatencyHostRef.value?.render() },
                    selectionOverlayLongPressDetectorFactory = { ctx ->
                        GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
                            override fun onDown(e: MotionEvent): Boolean = true

                            override fun onLongPress(e: MotionEvent) {
                                selectionOverlayController.handleLongPressPaste(e.x, e.y)
                            }
                        })
                    },
                    onSelectionOverlayTouchEvent = { event ->
                        selectionOverlayController.handleTouchEvent(
                            CanvasSelectionOverlayTouchInput(
                                event = event,
                                selectedToolIsLasso = selectedToolTypeState.value == ToolType.LASSO,
                                palmRejectionEnabled = palmRejectionEnabledState.value,
                                isSamsungSpenLike = ::isSamsungSpenLike,
                                currentScale = currentCanvasScale(),
                                screenToDocument = { point -> viewportTransform.screenToDocument(point) },
                                selectionHandleTouchRadiusPx = selectionHandleTouchRadiusPx,
                            ),
                        )
                    },
                    onSelectionOverlayLongPressDetectorCreated = { detector ->
                        selectionOverlayController.setSelectionOverlayLongPressDetector(detector)
                    },
                    onSelectionOverlayViewCreated = { selectionOverlayViewRef.value = it },
                ),
            )
        },
        overlayLayer = {
            CanvasOverlayLayer(
                state = CanvasOverlayUiState.from(
                    pageLayout = pageLayout,
                    pageCount = pageCount,
                    viewportTransform = viewportTransform,
                    viewportScale = viewportScale,
                    offsetX = offsetX,
                    offsetY = offsetY,
                    inputRouteState = inputRouteState,
                    eraserSize = toolbarRouteBindings.eraserSize,
                    selectionMenuVisible = selectionMenuVisible,
                    selectionMenuAnchor = selectionMenuAnchor,
                    selectedImageObjectId = selectedImageObjectId,
                    fastScrollVisible = fastScrollState.visible,
                    scrollProgress = scrollProgress,
                    sidebarVisible = toolbarRouteBindings.sidebarVisible,
                    keepSidebarComposed = keepSidebarComposed,
                    drawingData = drawingData,
                    canvasConfig = canvasConfig,
                    canvasPageGapPx = canvasPageGapPx,
                    noteId = noteId,
                    pageContents = pageContents,
                    imageObjects = imageObjects,
                    noteBranches = documentState.noteBranches.toList(),
                    activeNoteBranchId = documentState.activeNoteBranchId,
                    branchActionInFlight = branchActionInFlight,
                    pageActionInFlight = pageActionInFlight,
                    pageDefaults = pageDefaults,
                    noteContentFileStore = noteContentFileStore,
                ),
                onCutSelection = {
                    selectionUiController.copySelection(
                        selectedImageObjectId = selectedImageObjectId,
                        toStrokeData = inkBackend::toStrokeData,
                    )
                    selectionUiController.deleteSelection(
                        selectedImageObjectId = selectedImageObjectId,
                        keepClipboard = true,
                    )
                },
                onCopySelection = {
                    selectionUiController.copySelection(
                        selectedImageObjectId = selectedImageObjectId,
                        toStrokeData = inkBackend::toStrokeData,
                    )
                },
                onDeleteSelection = {
                    selectionUiController.deleteSelection(
                        selectedImageObjectId = selectedImageObjectId,
                        keepClipboard = false,
                    )
                },
                onFastScrollDragStateChange = { dragging ->
                    fastScrollState.onDragStateChange(
                        dragging = dragging,
                        cancelViewportFling = viewportController::cancelFling,
                        setHistoryCanvasInteracting = ::setHistoryCanvasInteracting,
                    )
                },
                onFastScrollProgressChange = { progress ->
                    fastScrollState.applyProgress(
                        progress = progress,
                        currentScale = currentScale,
                        viewportWidth = maxWidth,
                        viewportHeight = maxHeight,
                        toolbarHeightPx = toolbarHeightPx,
                        canvasTopGapPx = canvasTopGapPx,
                        viewportController = viewportController,
                        applyViewportPosition = { position -> canvasUiState.updateViewport(position) },
                    )
                },
                onSidebarVisibleChange = { toolbarRouteBindings.sidebarVisible = it },
                onPageSelected = { index ->
                    fastScrollState.applyPageSelection(
                        pageIndex = index,
                        currentScale = currentScale,
                        viewportWidth = maxWidth,
                        viewportHeight = maxHeight,
                        toolbarHeightPx = toolbarHeightPx,
                        canvasTopGapPx = canvasTopGapPx,
                        viewportController = viewportController,
                        applyViewportPosition = { position -> canvasUiState.updateViewport(position) },
                        onPageSelectedCallback = { toolbarRouteBindings.sidebarVisible = false },
                    )
                },
                onInsertPageAfter = { _, pageIndex ->
                    runPageOperation {
                        pageController.addStandardPage(
                            insertAtPageIndex = pageIndex + 1,
                            clearSelectionUi = ::clearPageMutationUi,
                        )
                    }
                },
                onDuplicatePage = { pageId, pageIndex ->
                    runPageOperation {
                        pageController.copyPage(
                            pageId = pageId,
                            insertAtPageIndex = pageIndex + 1,
                            clearSelectionUi = ::clearPageMutationUi,
                        )
                    }
                },
                onDeletePage = { pageId ->
                    runPageOperation { pageController.deletePage(pageId, ::clearPageMutationUi) }
                },
                onMovePageAfter = { sourcePageId, sourcePageIndex, targetPageId, targetPageIndex ->
                    if (sourcePageId == targetPageId) return@CanvasOverlayLayer
                    val destinationIndex = if (sourcePageIndex < targetPageIndex) targetPageIndex else targetPageIndex + 1
                    runPageOperation { pageController.movePage(sourcePageId, destinationIndex, ::clearPageMutationUi) }
                },
                onUpdatePageDefaults = { defaults ->
                    runPageOperation {
                        pageDefaults = defaults
                        pageController.updatePageDefaults(defaults)
                    }
                },
                onSwitchNoteBranch = { branchId ->
                    if (branchActionInFlight || notifyIfDocumentMutationBlocked()) return@CanvasOverlayLayer
                    scope.launch {
                        branchActionInFlight = true
                        try {
                            selectionUiController.clearSelectionUi()
                            resetLassoState()
                            val result = session.noteBranchController.switchTo(branchId)
                            if (result != null) {
                                selectionMenuVisible = false
                                selectedImageObjectId = null
                                clearFinishedStrokeHandoffOverlay()
                                loadVersion += 1
                            }
                        } finally {
                            branchActionInFlight = false
                        }
                    }
                },
                onRenameNoteBranch = { branchId, name ->
                    if (branchActionInFlight || notifyIfDocumentMutationBlocked()) return@CanvasOverlayLayer
                    scope.launch {
                        branchActionInFlight = true
                        try {
                            session.noteBranchController.rename(branchId, name)
                            clearFinishedStrokeHandoffOverlay()
                            loadVersion += 1
                        } finally {
                            branchActionInFlight = false
                        }
                    }
                },
                onDuplicateNoteBranch = { branchId, name ->
                    if (branchActionInFlight || notifyIfDocumentMutationBlocked()) return@CanvasOverlayLayer
                    scope.launch {
                        branchActionInFlight = true
                        try {
                            selectionUiController.clearSelectionUi()
                            resetLassoState()
                            session.noteBranchController.duplicate(branchId, name)
                            selectionMenuVisible = false
                            selectedImageObjectId = null
                            clearFinishedStrokeHandoffOverlay()
                            loadVersion += 1
                        } finally {
                            branchActionInFlight = false
                        }
                    }
                },
                onDeleteNoteBranch = { branchId ->
                    if (branchActionInFlight || notifyIfDocumentMutationBlocked()) return@CanvasOverlayLayer
                    scope.launch {
                        branchActionInFlight = true
                        try {
                            val deletingActiveBranch = branchId == documentState.activeNoteBranchId
                            if (deletingActiveBranch) {
                                selectionUiController.clearSelectionUi()
                                resetLassoState()
                            }
                            val result = session.noteBranchController.delete(branchId)
                            if (result != null) {
                                if (deletingActiveBranch) {
                                    selectionMenuVisible = false
                                    selectedImageObjectId = null
                                }
                                clearFinishedStrokeHandoffOverlay()
                                loadVersion += 1
                            }
                        } finally {
                            branchActionInFlight = false
                        }
                    }
                },
                onCreateNoteBranchFromCurrent = { name ->
                    if (branchActionInFlight || notifyIfDocumentMutationBlocked()) return@CanvasOverlayLayer
                    scope.launch {
                        branchActionInFlight = true
                        try {
                            selectionUiController.clearSelectionUi()
                            resetLassoState()
                            session.noteBranchController.createAndSwitchTo(name)
                            selectionMenuVisible = false
                            selectedImageObjectId = null
                            clearFinishedStrokeHandoffOverlay()
                            loadVersion += 1
                        } finally {
                            branchActionInFlight = false
                        }
                    }
                },
                onCreateEmptyNoteBranch = { name ->
                    if (branchActionInFlight || notifyIfDocumentMutationBlocked()) return@CanvasOverlayLayer
                    scope.launch {
                        branchActionInFlight = true
                        try {
                            selectionUiController.clearSelectionUi()
                            resetLassoState()
                            session.noteBranchController.createEmptyAndSwitchTo(name)
                            selectionMenuVisible = false
                            selectedImageObjectId = null
                            clearFinishedStrokeHandoffOverlay()
                            loadVersion += 1
                        } finally {
                            branchActionInFlight = false
                        }
                    }
                },
                notesContent = notesSidebarContent,
            )
        },
        chromeLayer = {
            if (!showWorkspaceChrome) return@CanvasRouteSlots
            val toolbarActions = rememberCanvasToolbarActions(
                toolbarConfig = toolbarConfig,
                onToolbarConfigChange = { newConfig ->
                    scope.launch { appPreferences.setToolbarConfig(newConfig) }
                },
                onToolbarBoundsChange = { bounds -> toolbarBoundsPx = bounds },
                routeBindings = toolbarRouteBindings,
                onUndo = historyActions::performUndo,
                onRedo = historyActions::performRedo,
                onAddPage = ::addNextPage,
                documentMutationBlocked = documentMutationBlocked,
                documentMutationBlockedMessage = documentMutationBlockedMessage,
                showToast = { message -> Toast.makeText(context, message, Toast.LENGTH_SHORT).show() },
            )
            val importExportActions = rememberCanvasImportExportActions(
                uiState = CanvasImportExportUiState.from(
                    currentPageIndex = currentPageIndex,
                    pageCount = pageCount,
                    pageLayoutProvider = { pageLayout },
                    pdfImport = pdfImport,
                    imageImport = imageImport,
                    pdfExport = pdfExport,
                    pdfImportLauncher = { mimeTypes -> pdfImportLauncher.launch(mimeTypes) },
                    imageImportLauncher = { mimeTypes -> imageImportLauncher.launch(mimeTypes) },
                    pdfExportController = pdfExportController,
                    setPendingPdfExportOptions = { pendingPdfExportOptions = it },
                    launchPdfExport = { exportFileName -> pdfExportLauncher.launch(exportFileName) },
                    documentMutationBlocked = documentMutationBlocked,
                    documentMutationBlockedMessage = documentMutationBlockedMessage,
                    showToast = { message -> Toast.makeText(context, message, Toast.LENGTH_SHORT).show() },
                ),
            )
            val mathActions = rememberCanvasMathActions(
                onNavigateToMathPage = { openMathWorkspaceFromCanvas() },
                onOpenMathEditor = ::openMathEditor,
                onSelectedShapeModeChange = { selectedShapeMode = it },
                onFlushPendingShapeStrokesForModeChange = { strokeSession.flushPendingShapeStrokes("shape-mode-changed") },
                onDismissMathEditor = {
                    mathController.onMathEditorDismissed()
                    setMathSelectionPreview(null)
                    mathOverlayBridge.onMathEditorDismissed()
                },
                onMathEditorRequestChange = { newRequest ->
                    val selectionChanged = mathController.onMathEditorRequestChange(newRequest)
                    if (selectionChanged) {
                        setMathSelectionPreview(null)
                        mathOverlayBridge.syncMathOverlay()
                    }
                },
                onCreateMathWidgets = { newWidgets ->
                    val storedPageIndex = notePageIndexToStoredMathPageIndex(currentPageIndex)
                    mathController.addMathWidgets(
                        newWidgets.map { widget ->
                            widget.copy(
                                pageIndex = storedPageIndex,
                                storageRole = MathWidgetStorageRole.NOTE_PAGE,
                            )
                        },
                    )
                    setMathSelectionPreview(null)
                    mathOverlayBridge.onWidgetsChanged()
                    persistMathWidgets()
                },
                onRenameSelectedWidget = { newLabel ->
                    selectedMathWidgetIndex?.let { index ->
                        mathController.updateMathWidget(index) { widget -> widget.copy(label = newLabel) }
                        mathOverlayBridge.onWidgetsChanged()
                        persistMathWidgets()
                    }
                },
            )
            val dialogActions = rememberCanvasDialogActions(
                onPdfImportInsertionPointChange = { pdfImport.insertionPoint = it },
                onDismissPdfImportDialog = { if (!pdfImport.inFlight) pdfImport.showDialog = false },
                onDismissPdfExportScreen = { if (!pdfExport.inFlight) pdfExport.showExportScreen = false },
                onDismissPdfImportError = { pdfImport.errorMessage = null },
                onDismissImageImportError = { imageImport.errorMessage = null },
                onDismissPdfExportError = { pdfExport.errorMessage = null },
            )
            val canvasController = rememberCanvasController(
                toolbarActions = toolbarActions,
                importExportActions = importExportActions,
                mathActions = mathActions,
                dialogActions = dialogActions,
            )

            CanvasChromeLayer(
                controller = canvasController,
                toolbarUiState = CanvasToolbarUiState.from(
                    toolbarConfig = toolbarConfig,
                    routeBindings = toolbarRouteBindings,
                    brushState = brushState,
                    pdfImportInFlight = pdfImport.inFlight,
                    imageImportInFlight = imageImport.inFlight,
                    pdfExportInFlight = pdfExport.inFlight,
                ),
                dialogsUiState = dialogState.toCanvasDialogsUiState(
                    noteId = noteId,
                    pageLayout = pageLayout,
                    drawingData = drawingData,
                    canvasConfig = canvasConfig,
                    pageContents = pageContents,
                    imageObjects = imageObjects,
                    mathWidgets = mathWidgets.toList(),
                    noteContentFileStore = noteContentFileStore,
                    mathState = mathState,
                    currentMathPageWidgets = mathController.currentMathPageWidgets(),
                ),
            )
            selectedMathEmbedWidget?.let { embedWidget ->
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 28.dp),
                    tonalElevation = 6.dp,
                    shadowElevation = 2.dp,
                    shape = MaterialTheme.shapes.large,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(onClick = { openMathWorkspaceFromCanvas(editingEmbedId = embedWidget.id) }) {
                            Text("打开源工作区")
                        }
                        FilledTonalButton(
                            onClick = {
                                if (mathController.removeMathWidgetById(embedWidget.id)) {
                                    selectedMathWidgetIndex = null
                                    mathOverlayBridge.onWidgetsChanged()
                                    persistMathWidgets()
                                }
                            },
                        ) {
                            Text("删除嵌入")
                        }
                    }
                }
            }
            when {
                noteLoading -> CanvasBlockingStatusOverlay("正在加载笔记...")
                pdfImport.inFlight -> CanvasBlockingStatusOverlay("正在导入 PDF...")
            }
        },
    )
}
}

@Composable
private fun BoxScope.CanvasBlockingStatusOverlay(message: String) {
    Box(
        modifier = Modifier
            .matchParentSize()
            .background(ComposeColor.Black.copy(alpha = 0.18f)),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
            tonalElevation = 6.dp,
            shape = MaterialTheme.shapes.large,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 28.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator()
                Text(text = message, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
