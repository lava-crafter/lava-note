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


import android.graphics.RectF
import android.os.SystemClock
import android.view.GestureDetector
import android.view.MotionEvent
import android.net.Uri
import android.widget.OverScroller
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Image
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.atomic.AtomicReference
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.*
import com.lavacrafter.notes.canvas.logCanvasDebug
import com.lavacrafter.notes.canvas.rememberCanvasController
import com.lavacrafter.notes.canvas.image.CanvasImageImportController
import com.lavacrafter.notes.canvas.CanvasPersistenceController
import com.lavacrafter.notes.canvas.input.CanvasInputRouter
import com.lavacrafter.notes.canvas.input.CanvasInputEnvironment
import com.lavacrafter.notes.canvas.input.handleViewportGestures
import com.lavacrafter.notes.canvas.input.currentStrokeUnitLengthCm
import com.lavacrafter.notes.canvas.input.CanvasStrokeSession
import com.lavacrafter.notes.canvas.input.TouchNavigationController
import com.lavacrafter.notes.canvas.input.rememberStrokeInputState
import com.lavacrafter.notes.canvas.rememberCanvasController
import com.lavacrafter.notes.canvas.rememberCanvasToolbarActions
import com.lavacrafter.notes.canvas.rememberCanvasImportExportActions
import com.lavacrafter.notes.canvas.rememberCanvasMathActions
import com.lavacrafter.notes.canvas.rememberCanvasDialogActions
import com.lavacrafter.notes.canvas.rememberCanvasUiState
import com.lavacrafter.notes.canvas.rememberCanvasViewRefs
import com.lavacrafter.notes.canvas.selection.CanvasSelectionController
import com.lavacrafter.notes.canvas.selection.CanvasSelectionOverlayController
import com.lavacrafter.notes.canvas.ui.CanvasChromeLayer
import com.lavacrafter.notes.canvas.ui.CanvasSurfaceCallbacks
import com.lavacrafter.notes.canvas.ui.CanvasSurfaceContentState
import com.lavacrafter.notes.canvas.ui.CanvasOverlayLayer
import com.lavacrafter.notes.canvas.ui.CanvasSurfaceMathState
import com.lavacrafter.notes.canvas.ui.CanvasSurfaceRenderState
import com.lavacrafter.notes.canvas.ui.CanvasSurfaceLayer
import com.lavacrafter.notes.canvas.ui.CanvasToolbarUiState
import com.lavacrafter.notes.canvas.page.resolvePageSpecForPoint
import com.lavacrafter.notes.canvas.page.CanvasPageController
import com.lavacrafter.notes.canvas.math.CanvasMathController
import com.lavacrafter.notes.canvas.rememberCanvasSession
import com.lavacrafter.notes.canvas.history.CanvasHistoryActions
import com.lavacrafter.notes.canvas.viewport.CanvasViewportController
import com.lavacrafter.notes.canvas.viewport.toScreenClipBounds
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.ink.*
import com.lavacrafter.notes.manager.*
import com.lavacrafter.notes.math.*
import com.lavacrafter.notes.canvas.eraseStrokesAt
import com.lavacrafter.notes.canvas.resolveDisplayRefreshRate
import com.lavacrafter.notes.model.*
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import com.lavacrafter.notes.ui.system.WindowExperienceController
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlin.math.roundToInt

@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3Api::class)
@Composable
fun CanvasScreen(
    noteId: Long,
    strokeManager: StrokeManager,
    contentRepository: DocumentSource,
    onPreviewPathUpdated: (String?) -> Unit,
    onNavigateToMathPage: () -> Unit = {},
    onNavigateBack: () -> Unit = {}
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
    val historyCanvasViewRef = viewRefs.historyCanvasViewRef
    val mathOverlayViewRef = viewRefs.mathOverlayViewRef
    val strokeSessionRef = remember { AtomicReference<CanvasStrokeSession?>(null) }

    val lifecycleOwner = LocalLifecycleOwner.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val appPreferences = remember(context.applicationContext) { AppPreferences(context.applicationContext) }
    val defaultCanvasConfig by appPreferences.defaultCanvasConfig.collectAsState(initial = CanvasConfig())
    val toolbarConfig by appPreferences.toolbarConfig.collectAsState(initial = ToolbarLayoutConfig())
    val isStylusOnlyFlow by appPreferences.isStylusOnly.collectAsState(initial = true)
    val canvasUiState = rememberCanvasUiState(
        noteId = noteId,
        initialSavedCanvasPageHeight = defaultCanvasConfig.dimensions?.height?.toFloat()
    )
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
    )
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

    // Versioning to trigger redraws when content is loaded from disk.
    var loadVersion by viewportState::loadVersion
    var appliedLoadVersion by viewportState::appliedLoadVersion

    var selectionMenuVisible by selectionState::selectionMenuVisible
    var selectionMenuAnchor by selectionState::selectionMenuAnchor

    // Viewport transformation: scale and offset for panning and zooming.
    var scale by viewportState::scale
    var offsetX by viewportState::offsetX
    var offsetY by viewportState::offsetY
    var isTransforming by viewportState::isTransforming

    // Tool state.
    var activeMenuTool by toolState::activeMenuTool
    var shapesModeEnabled by toolState::shapesModeEnabled
    var sidebarVisible by toolState::sidebarVisible

    val useAndroidxInkBackend = true
    val inkBackend = remember(noteId) { InkBackendFactory.createInputBackend(strokeManager) }
    var inProgressStrokeId by inputState::inProgressStrokeId
    var inProgressInkId by inputState::inProgressInkId
    var activePredictionSession by inputState::activePredictionSession
    var activePointerId by inputState::activePointerId
    var activeStrokePageIndex by inputState::activeStrokePageIndex
    var activeStrokePageBounds by inputState::activeStrokePageBounds
    var inProgressStrokeClipBounds by inputState::inProgressStrokeClipBounds
    var activeStrokeEventToDocumentMatrix by inputState::activeStrokeEventToDocumentMatrix
    var touchNavigationActive by inputState::touchNavigationActive
    var touchNavigationCentroid by inputState::touchNavigationCentroid
    var touchNavigationSpan by inputState::touchNavigationSpan
    var touchNavigationPointerCount by inputState::touchNavigationPointerCount
    var activeLassoPageIndex by selectionState::activeLassoPageIndex
    var inProgressOverlayVisible by inputState::inProgressOverlayVisible
    val strokeInputState = rememberStrokeInputState(noteId, canvasUiState)
    val touchNavigationController = remember(noteId, strokeInputState) { TouchNavigationController(strokeInputState) }
    val mathState = session.mathState
    var selectedImageObjectId by selectionState::selectedImageObjectId
    var imageTransformStartObject by selectionState::imageTransformStartObject
    var selectionOverlayLongPressDetector by transientState::selectionOverlayLongPressDetector
    var savedCanvasPageHeight by transientState::savedCanvasPageHeight
    var viewportFlingJob by viewportState::viewportFlingJob
    val historyPrefetchJobRef = remember(noteId) { AtomicReference<Job?>(null) }
    val toolbarHeightDp = 45.dp
    val toolbarHeightPx = with(density) { toolbarHeightDp.toPx() }
    val canvasTopGapPx = with(density) { 12.dp.toPx() }
    val selectionHandleTouchRadiusPx = with(density) { 48.dp.toPx() }
    var mathModeEnabled by mathState::mathModeEnabled
    var mathMenuVisible by transientState::mathMenuVisible
    var showMathEditor by mathState::showMathEditor
    var stylusPointPreviewPinned by mathState::stylusPointPreviewPinned
    var mathEditorOperation by mathState::mathEditorOperation
    var mathSelectionPreviewWidgetIndex by mathState::mathSelectionPreviewWidgetIndex
    val dialogState = session.dialogState
    val pdfImportDialog = dialogState.pdfImport
    val imageImportDialog = dialogState.imageImport
    val pdfExportDialog = dialogState.pdfExport
    val pdfImport = pdfImportDialog
    val imageImport = imageImportDialog
    val pdfExport = pdfExportDialog
    var pendingPdfExportOptions by transientState::pendingPdfExportOptions
    var toolbarBoundsPx by viewportState::toolbarBoundsPx
    var statusBarHeightPx by viewportState::statusBarHeightPx

    var savedCanvasWidth by viewportState::savedCanvasWidth
    var savedCanvasHeight by viewportState::savedCanvasHeight

    var selectedToolType by toolState::selectedToolType
    var selectedPenPresetId by brushState::selectedPenPresetId
    var selectedHighlighterPresetId by brushState::selectedHighlighterPresetId
    var selectedShapeMode by toolState::selectedShapeMode
    var brushSettingsLoaded by toolState::brushSettingsLoaded

    var cursorPosition by transientState::cursorPosition
    var initialViewportSet by viewportState::initialViewportSet
    var lastViewportSize by viewportState::lastViewportSize

    val pdfImportController = session.pdfImportController

    fun refreshInProgressOverlayVisibility() {
        lowLatencyHostRef.value?.visibility = if (inProgressOverlayVisible && !isTransforming) android.view.View.VISIBLE else android.view.View.INVISIBLE
    }

    fun syncMathOverlay() {
        mathOverlayViewRef.value?.invalidate()
    }

    fun cancelHistoryPrefetch() {
        historyPrefetchJobRef.getAndSet(null)?.cancel()
    }
    
    fun scheduleHistoryPrefetch() {
        // No-op
    }

    fun replaceImageObject(updated: ImageObjectData) {
        imageSelectionController.replaceImageObject(updated)
    }


    fun onHistoryStrokeIdsRendered(renderedStrokeIds: Set<Int>) {
        // No-op
    }

    fun drainFinishedInkCleanupQueue(inkView: InProgressStrokesView) {
        inkBackend.removeFinishedInkStrokes(inkView, emptySet())
    }

    val persistenceController = session.persistenceController
    val loadController = session.loadController
    val pendingOperationCount = persistenceController.pendingOperationCount
    val exitNavigationInProgress = persistenceController.exitNavigationInProgress

    fun persistChanges(label: String, block: suspend () -> Unit): Job {
        return persistenceController.persistChanges(label, block)
    }

    fun recordPendingOperation() {
        persistenceController.recordPendingOperation()
    }

    fun compactNow(): Job? {
        return persistenceController.compactNow()
    }

    val strokeSession = remember(
        noteId,
        canvasUiState,
        strokeInputState,
        historyController,
        brushController,
        persistenceController,
        noteContentFileStore,
        strokeManager,
        session.viewportController,
        inkBackend,
        selectedShapeMode,
        touchNavigationController,
    ) {
        CanvasStrokeSession(
            strokeInputState = strokeInputState,
            inProgressInkBrushes = mutableStateMapOf(),
            committedInkIds = mutableStateMapOf(),
            pendingStrokesByInkId = mutableStateMapOf(),
            pendingFinishedInkIds = mutableStateMapOf(),
            pendingShapeStrokes = mutableStateListOf(),
            shapeRecognitionScope = scope,
            noteId = noteId,
            state = canvasUiState,
            drawingData = drawingData,
            historyController = historyController,
            historyCanvasViewProvider = { historyCanvasViewRef.value },
            currentBrushProvider = { brushController.currentBrush(selectedToolType) },
            currentStrokeUnitLengthCmProvider = { currentStrokeUnitLengthCm(context, session.viewportController.currentCanvasScale()) },
            contentRepository = contentRepository,
            pendingOperationCount = pendingOperationCount,
            persistChanges = ::persistChanges,
            recordPendingOperation = ::recordPendingOperation,
            compactNow = ::compactNow,
            strokeManager = strokeManager,
            noteContentFileStoreProvider = { noteContentFileStore },
            selectedShapeModeProvider = { selectedShapeMode },
            onRefreshInProgressOverlayVisibility = ::refreshInProgressOverlayVisibility,
            displayRefreshRateProvider = { resolveDisplayRefreshRate(context) },
            isSamsungSpenLike = ::isSamsungSpenLike,
            viewportProvider = {
                CanvasViewportTransform(
                    scale = session.viewportController.currentCanvasScale(),
                    offsetX = offsetX,
                    offsetY = offsetY,
                )
            },
            onLowLatencyHostRender = { lowLatencyHostRef.value?.render() },
            inkBackend = inkBackend,
            touchNavigationController = touchNavigationController,
        )
    }
    strokeSessionRef.set(strokeSession)
    val inProgressInkBrushes = strokeSession.inProgressInkBrushes
    val committedInkIds = strokeSession.committedInkIds
    val pendingStrokesByInkId = strokeSession.pendingStrokesByInkId
    val pendingFinishedInkIds = strokeSession.pendingFinishedInkIds
    val pendingShapeStrokes = strokeSession.pendingShapeStrokes
    val shapeRecognitionScope = strokeSession.shapeRecognitionScope

    val mathController = session.mathController
    var activeMathPageIndex by mathState::activeMathPageIndex
    var selectedMathWidgetIndex by mathState::selectedMathWidgetIndex

    val viewportController = session.viewportController

    val pageController = session.pageController

    fun persistMathWidgets() {
        mathController.persistMathWidgets()
    }

    fun persistImageObjects() {
        persistChanges("saveImageObjects noteId=$noteId") {
            contentRepository.saveImageObjects(noteId, imageObjects.toList())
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
    val pdfImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        val selectedUri = uri ?: run {
            return@rememberLauncherForActivityResult
        }

        pdfImportController.importPdf(
            sourceUri = selectedUri,
            insertionPoint = pdfImport.insertionPoint,
            currentPageIndex = pdfImport.anchorPageIndex,
            pageCount = pdfImport.anchorPageCount,
            resolveInsertAtPageIndex = ::resolvePdfImportInsertAtPageIndex,
            onStarted = {
                pdfImport.inFlight = true
                pdfImport.errorMessage = null
            },
            onImported = { successMessage ->
                pdfImport.refreshToken += 1
                Toast.makeText(context, successMessage, Toast.LENGTH_SHORT).show()
            },
            onError = { errorMessage ->
                pdfImport.errorMessage = errorMessage
            },
            onFinished = {
                pdfImport.inFlight = false
            },
        )
    }

    LaunchedEffect(noteId, pdfImport.refreshToken) {
        val loadResult = loadController.loadNote()
        savedCanvasWidth = loadResult.savedCanvasWidth
        savedCanvasHeight = loadResult.savedCanvasHeight
        savedCanvasPageHeight = loadResult.savedCanvasPageHeight ?: defaultCanvasConfig.dimensions?.height?.toFloat()
        selectionMenuVisible = false
        selectionMenuAnchor = null
        selectionOverlayViewRef.value?.clearSelection()
        selectionOverlayViewRef.value?.visibility = android.view.View.GONE
        selectedMathWidgetIndex = null
        selectedImageObjectId = null
        loadVersion += 1
        syncMathOverlay()
    }
    
    var palmRejectionEnabled by remember(isStylusOnlyFlow) { mutableStateOf(isStylusOnlyFlow) }

    val displayRefreshRate = remember(context) { resolveDisplayRefreshRate(context) }
    val displayPredictionProfile = remember(displayRefreshRate) {
        resolveStrokePredictionProfile(
            refreshRateHz = displayRefreshRate,
            isStylusInput = true,
            isSamsungSpenLike = false
        )
    }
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

    var eraserSize by brushState::eraserSize
    var isEraserActive by remember { mutableStateOf(false) }

    BackHandler {
        if (!exitNavigationInProgress.compareAndSet(false, true)) {
            return@BackHandler
        }
        persistenceScope.launch {
            try {
                compactNow()?.join()
            } finally {
                onNavigateBack()
            }
        }
    }

    val currentBrush = brushController.currentBrush(selectedToolType)
    val selectedToolTypeState = rememberUpdatedState(selectedToolType)
    val palmRejectionEnabledState = rememberUpdatedState(palmRejectionEnabled)
    val touchNavigationActiveState = rememberUpdatedState(touchNavigationActive)
    val currentBrushState = rememberUpdatedState(currentBrush)

    fun resetLassoState() {
        activePointerId = -1
        activeLassoPageIndex = null
        selectionOverlayViewRef.value?.parent?.requestDisallowInterceptTouchEvent(false)
    }

    LaunchedEffect(selectedToolType) {
        if (selectedToolType != ToolType.SHAPES) {
            strokeSession.flushPendingShapeStrokes("tool-changed")
        }
        shapesModeEnabled = selectedToolType == ToolType.SHAPES
        if (selectedToolType != ToolType.LASSO) {
            selectionController.clearSelection()
            strokeSelectionState.clearSelectedStrokes()
            selectedImageObjectId = null
            imageTransformStartObject = null
            selectionMenuVisible = false
            selectionMenuAnchor = null
            historyCanvasViewRef.value?.hiddenStrokeIds = emptySet()
            selectionOverlayViewRef.value?.clearSelection()
            selectionOverlayViewRef.value?.visibility = android.view.View.GONE
            resetLassoState()
        }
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
    val viewportTransform = remember(viewportScale, offsetX, offsetY) {
        CanvasViewportTransform(
            scale = viewportScale,
            offsetX = offsetX,
            offsetY = offsetY
        )
    }
    val viewportTransformState = rememberUpdatedState(viewportTransform)

    fun refreshSelectionOverlay(
        previewVisible: Boolean = selectionController.mode == SelectionMode.TRANSFORMING,
        isLassoTool: Boolean = false
    ) {
        val overlayView = selectionOverlayViewRef.value ?: return
        val selectionVisible = selectionController.selectionBounds != null || selectionController.lassoPoints.isNotEmpty() || previewVisible || isLassoTool
        overlayView.visibility = if (selectionVisible) android.view.View.VISIBLE else android.view.View.GONE
        val previewStrokes = if (previewVisible) {
            synchronized(drawingData.lock) {
                drawingData.strokes.filter { it.id in strokeSelectionState.selectedStrokeIds.toSet() }
            }
        } else emptyList()
        overlayView.updateSelection(
            state = selectionController.overlayState(
                previewVisible = previewVisible,
                displayScale = currentCanvasScale()
            ),
            previewRenderer = if (previewStrokes.isEmpty()) {
                null
            } else {
                { canvas ->
                    previewStrokes.forEach { stroke ->
                        StrokePreviewRenderer.drawStroke(canvas, stroke, alphaMultiplier = 0.85f)
                    }
                }
            }
        )
        if (selectionMenuVisible) {
            selectionMenuAnchor = selectionMenuAnchorForBounds(
                selectionController.selectionBounds,
                selectionController.transform,
                viewportTransform
            )
        }
    }

    val selectionUiController = remember(noteId, selectionController, strokeSelectionState, historyCanvasViewRef, selectionOverlayViewRef, viewportTransform) {
        CanvasSelectionController(
            selectionController = selectionController,
            strokeSelectionState = strokeSelectionState,
            historyCanvasViewProvider = { historyCanvasViewRef.value },
            selectionOverlayViewProvider = { selectionOverlayViewRef.value },
            selectedImageObjectIdSetter = { selectedImageObjectId = it },
            imageTransformStartObjectSetter = { imageTransformStartObject = it },
            selectionMenuVisibleSetter = { selectionMenuVisible = it },
            selectionMenuAnchorSetter = { selectionMenuAnchor = it },
            activeLassoPageIndexSetter = { activeLassoPageIndex = it },
            activeLassoPageIndexProvider = { activeLassoPageIndex },
            currentPageLayoutProvider = { viewportController.currentPageLayout() },
            viewportTransformProvider = { viewportTransform },
            selectedToolTypeProvider = { selectedToolType },
            refreshSelectionOverlay = ::refreshSelectionOverlay,
            selectionSessionController = selectionSessionController,
            strokeIntersectsLasso = ::strokeIntersectsLasso,
            selectionBoundsFromStrokeDataProvider = ::selectionBoundsFromStrokeData,
            selectionBoundsFromStrokesProvider = ::selectionBoundsFromStrokes,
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
        )
    }
    val selectionOverlayController = remember(
        noteId,
        selectionController,
        selectionUiController,
        historyCanvasViewRef,
        selectionOverlayViewRef,
        viewportTransform,
    ) {
        CanvasSelectionOverlayController(
            selectionController = selectionController,
            selectionUiController = selectionUiController,
            historyCanvasViewProvider = { historyCanvasViewRef.value },
            selectionOverlayViewProvider = { selectionOverlayViewRef.value },
            selectedStrokesProvider = {
                synchronized(drawingData.lock) {
                    drawingData.strokes.filter { it.id in strokeSelectionState.selectedStrokeIds.toSet() }
                }
            },
            selectionMenuVisibleProvider = { selectionMenuVisible },
            selectionMenuAnchorSetter = { selectionMenuAnchor = it },
            selectedToolTypeProvider = { selectedToolType },
            currentCanvasScaleProvider = ::currentCanvasScale,
            viewportTransformProvider = { viewportTransform },
        )
    }

    val imageImportController = session.imageImportController

    val imageImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        val selectedUri = uri ?: run {
            return@rememberLauncherForActivityResult
        }

        imageImportController.importImage(
            sourceUri = selectedUri,
            pageIndex = imageImport.anchorPageIndex,
            pageWidthPx = imageImport.anchorPageWidth,
            pageHeightPx = imageImport.anchorPageHeight,
            onStarted = {
                imageImport.inFlight = true
                imageImport.errorMessage = null
            },
            onImported = { imageObject ->
                selectionUiController.selectImageObject(imageObject, showMenu = true)
                Toast.makeText(context, "Image imported.", Toast.LENGTH_SHORT).show()
            },
            onError = { errorMessage ->
                imageImport.errorMessage = errorMessage
            },
            onFinished = {
                imageImport.inFlight = false
            },
        )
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
            historyCanvasViewProvider = { historyCanvasViewRef.value },
            flushPendingShapeStrokes = { reason -> strokeSession.flushPendingShapeStrokes(reason) },
            setSelectedImageObjectId = { selectedImageObjectId = it },
            persistSelectionMutation = { removedIds, addedStrokes ->
                persistenceController.persistSelectionMutation(removedIds = removedIds, addedStrokes = addedStrokes)
            },
            persistImageObjects = ::persistImageObjects,
            setSelectionMenuVisible = { selectionMenuVisible = it },
            rebuildSelectionFromCurrentStrokes = { rebuildSelectionFromCurrentStrokes(showMenu = false) },
        )
    }

    DisposableEffect(lifecycleOwner, noteId) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                strokeSession.flushPendingShapeStrokes("lifecycle-${event.name}")
                compactNow()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (!exitNavigationInProgress.get()) {
                strokeSession.flushPendingShapeStrokes("dispose")
                compactNow()
            }
        }
    }

    val pageLayout = viewportController.currentPageLayout()
    val canvasDimensions = pageLayout?.let {
        android.util.Size(it.documentWidthPx.roundToInt(), it.documentHeightPx.roundToInt())
    } ?: if (savedCanvasWidth != null && savedCanvasHeight != null) {
        android.util.Size(savedCanvasWidth!!.toInt(), savedCanvasHeight!!.toInt())
    } else {
        canvasConfig.dimensions
    }

    val pdfExportController = session.pdfExportController

    val pdfExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf"),
    ) { uri: Uri? ->
        val targetUri = uri ?: run {
            return@rememberLauncherForActivityResult
        }

        pdfExportController.exportToUri(
            targetUri = targetUri,
            options = pendingPdfExportOptions,
            onStarted = {
                pdfExport.inFlight = true
                pdfExport.errorMessage = null
            },
            onSuccess = {
                Toast.makeText(context, "PDF exported.", Toast.LENGTH_SHORT).show()
                pdfExport.showExportScreen = false
            },
            onError = { errorMessage ->
                pdfExport.errorMessage = errorMessage
            },
            onFinished = {
                pdfExport.inFlight = false
                pendingPdfExportOptions = null
            },
        )
    }

    LaunchedEffect(pageLayout) {
        viewportController.persistCanvasMetrics()
    }

    val drawingSurfaceModifier = Modifier.fillMaxSize()
    val historySurfaceModifier = drawingSurfaceModifier

    CanvasRoute(modifier = Modifier.fillMaxSize().background(ComposeColor(0xFFE6E6E6))) {
        val maxWidth = constraints.maxWidth.toFloat()
        val maxHeight = constraints.maxHeight.toFloat()
        
        val topAnchorY = canvasTopInsetPx()
        val minCanvasScale = pageLayout?.minScaleToFit(maxWidth, maxHeight, topAnchorY)?.coerceAtLeast(0.1f) ?: 1f
        val pageCount = pageLayout?.pageCount ?: 0
        val currentPageIndex = pageLayout?.pageIndexForViewport(
            offsetY = offsetY,
            scale = currentCanvasScale(),
            viewportHeightPx = maxHeight,
            topInsetPx = topAnchorY
        ) ?: 0

        var fastScrollVisible by remember { mutableStateOf(false) }
        var fastScrollVisibleUntilMs by remember { mutableStateOf(0L) }
        var lastScrollSampleTimeMs by remember { mutableStateOf(0L) }
        var lastScrollSampleOffsetY by remember { mutableStateOf(offsetY) }
        var fastScrollDragging by remember { mutableStateOf(false) }
        val fastScrollDraggingState = rememberUpdatedState(fastScrollDragging)

        val currentScale = currentCanvasScale()
        val scrollProgress = viewportController.fastScrollProgress(
            offsetY = offsetY,
            currentScale = currentScale,
            viewportHeight = maxHeight,
            toolbarHeightPx = toolbarHeightPx,
            canvasTopGapPx = canvasTopGapPx,
        )

        LaunchedEffect(offsetY, isTransforming, viewportFlingJob != null) {
            val now = SystemClock.uptimeMillis()
            val dt = (now - lastScrollSampleTimeMs).coerceAtLeast(1L)
            val dy = kotlin.math.abs(offsetY - lastScrollSampleOffsetY)
            val velocityPxPerSec = dy * 1000f / dt
            val flingActive = viewportFlingJob != null
            if (velocityPxPerSec >= 1400f || flingActive) {
                fastScrollVisible = true
                fastScrollVisibleUntilMs = now + 700L
            } else if (now > fastScrollVisibleUntilMs && !isTransforming) {
                fastScrollVisible = false
            }
            lastScrollSampleTimeMs = now
            lastScrollSampleOffsetY = offsetY
        }

        LaunchedEffect(currentPageIndex) {
            mathController.onCurrentPageChanged(currentPageIndex)
            syncMathOverlay()
        }

        fun addNextPage() {
            pageController.addNextPageAndScrollToIt(
                currentOffsetX = offsetX,
                viewportWidth = maxWidth,
                viewportHeight = maxHeight,
                currentScale = currentCanvasScale(),
                topAnchorY = topAnchorY,
                toolbarHeightPx = toolbarHeightPx,
                canvasTopGapPx = canvasTopGapPx,
                legacyDocumentHeightPx = savedCanvasHeight,
                legacyPageHeightPx = viewportController.currentPageHeightPx(),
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
    
    LaunchedEffect(canvasDimensions, maxWidth, maxHeight, toolbarBoundsPx, statusBarHeightPx) {
            viewportController.handleViewportSizeChanged(
                canvasDimensions = canvasDimensions,
                viewportWidth = maxWidth,
                viewportHeight = maxHeight,
                minCanvasScale = minCanvasScale,
                toolbarHeightPx = toolbarHeightPx,
                canvasTopGapPx = canvasTopGapPx,
            )
        }
        
        val viewportRect = remember(scale, offsetX, offsetY, maxWidth, maxHeight) {
            val invScale = 1f / scale.coerceAtLeast(0.001f)
            RectF(
                -offsetX * invScale,
                -offsetY * invScale,
                (-offsetX + maxWidth) * invScale,
                (-offsetY + maxHeight) * invScale
            )
        }

        fun setMathSelectionPreview(previewWidgetIndex: Int?) {
            if (mathSelectionPreviewWidgetIndex == previewWidgetIndex) {
                return
            }
            mathSelectionPreviewWidgetIndex = previewWidgetIndex
            mathOverlayViewRef.value?.previewWidgetIndex = previewWidgetIndex
        }

        val inputEnvironment = CanvasInputEnvironment(
            viewportTransformProvider = { viewportTransformState.value },
            currentCanvasScale = ::currentCanvasScale,
            currentPageLayout = { pageLayout },
            currentDocumentHeightPx = { viewportController.currentDocumentHeightPx() },
            canvasConfig = { canvasConfig },
            resolvePageSpecForPoint = { point ->
                resolvePageSpecForPoint(
                    pageLayout = pageLayout,
                    documentPoint = point,
                    fallbackPageWidthPx = canvasConfig.dimensions?.width?.toFloat(),
                    fallbackPageHeightPx = viewportController.currentDocumentHeightPx() ?: canvasConfig.dimensions?.height?.toFloat()
                )
            },
            displayRefreshRate = { displayRefreshRate },
            currentBrush = { currentBrushState.value },
            currentStrokeUnitLengthCm = { currentStrokeUnitLengthCm(context, currentCanvasScale()) },
            selectedToolType = { selectedToolTypeState.value },
            palmRejectionEnabled = { palmRejectionEnabledState.value },
        )

        val lowLatencyTouchDispatcher = strokeSession.createLowLatencyTouchDispatcher(
            environment = inputEnvironment,
            isStylusLikeToolType = canvasInputRouter::isStylusLikeToolType,
            isSamsungSpenLike = ::isSamsungSpenLike,
            onApplyTouchNavigationGesture = { event ->
                canvasInputRouter.applyTouchNavigationGesture(
                    event = event,
                    currentScale = currentCanvasScale(),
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
                    setScale = { scale = it },
                    setOffsets = { newOffsetX, newOffsetY ->
                        offsetX = newOffsetX
                        offsetY = newOffsetY
                    }
                )
            },
        )

    CanvasRouteSlots(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.systemBars)
            .pointerInput(palmRejectionEnabled, selectedToolType) {
                handleViewportGestures(
                    state = canvasUiState,
                    touchNavigationActive = { touchNavigationActiveState.value },
                    palmRejectionEnabled = { palmRejectionEnabledState.value },
                    fastScrollDragging = { fastScrollDraggingState.value },
                    currentCanvasScale = ::currentCanvasScale,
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
                    setHistoryCanvasInteracting = { historyCanvasViewRef.value?.setInteracting(it) },
                    canStartViewportFling = { canvasDimensions != null && pageLayout != null },
                )
            },
        contentAlignment = Alignment.TopStart,
        surfaceLayer = {
            CanvasSurfaceLayer(
                modifier = drawingSurfaceModifier.pointerInteropFilter { false },
                contentState = CanvasSurfaceContentState(
                    drawingData = drawingData,
                    canvasConfig = canvasConfig,
                    canvasDimensions = canvasDimensions,
                    pageLayout = pageLayout,
                    canvasPageGapPx = canvasPageGapPx,
                    noteId = noteId,
                    pageContents = pageContents.toList(),
                    imageObjects = imageObjects.toList(),
                    noteContentFileStore = noteContentFileStore,
                ),
                mathState = CanvasSurfaceMathState(
                    currentMathPageWidgets = mathController.currentMathPageWidgets(),
                    selectedMathWidgetIndex = selectedMathWidgetIndex,
                    mathSelectionPreviewWidgetIndex = mathSelectionPreviewWidgetIndex,
                    mathModeEnabled = mathState.mathModeEnabled,
                    showMathEditor = mathState.showMathEditor,
                ),
                renderState = CanvasSurfaceRenderState(
                    viewportTransform = viewportTransform,
                    viewportRect = viewportRect,
                    isTransforming = isTransforming,
                    loadVersion = loadVersion,
                    appliedLoadVersion = appliedLoadVersion,
                    useAndroidxInkBackend = useAndroidxInkBackend,
                    inProgressStrokeClipBounds = inProgressStrokeClipBounds?.toScreenClipBounds(viewportTransform),
                    inProgressOverlayVisible = inProgressOverlayVisible,
                    selectedToolType = selectedToolTypeState.value,
                ),
                callbacks = CanvasSurfaceCallbacks(
                    onAppliedLoadVersionChange = { appliedLoadVersion = it },
                    onHistoryStrokeIdsRendered = { renderedStrokeIds -> onHistoryStrokeIdsRendered(renderedStrokeIds) },
                    onMathOverlayViewCreated = { mathOverlayViewRef.value = it },
                    onHistoryCanvasViewCreated = { historyCanvasViewRef.value = it },
                    onLowLatencyHostCreated = { lowLatencyHostRef.value = it },
                    onInProgressViewCreated = { inProgressViewRef.value = it },
                    onLowLatencyTouchEvent = { inkView, rawEvent ->
                        lowLatencyTouchDispatcher.onTouch(inkView, rawEvent, activePointerId)
                    },
                    onDrainFinishedInkCleanupQueue = ::drainFinishedInkCleanupQueue,
                    onLowLatencyHostRender = { lowLatencyHostRef.value?.render() },
                    selectionOverlayLongPressDetectorFactory = { ctx ->
                        GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
                            override fun onDown(e: MotionEvent): Boolean = true

                            override fun onLongPress(e: MotionEvent) {
                                if (selectedToolTypeState.value != ToolType.LASSO) {
                                    return
                                }
                                if (selectionController.mode == SelectionMode.TRANSFORMING) {
                                    return
                                }
                                val anchorDocument = viewportTransformState.value.screenToDocument(Offset(e.x, e.y))
                                val targetLayout = viewportController.currentPageLayout()
                                val targetPageSpec = resolvePageSpecForPoint(
                                    pageLayout = targetLayout,
                                    documentPoint = anchorDocument,
                                    fallbackPageWidthPx = canvasConfig.dimensions?.width?.toFloat(),
                                    fallbackPageHeightPx = viewportController.currentDocumentHeightPx() ?: canvasConfig.dimensions?.height?.toFloat(),
                                )
                                if (targetPageSpec != null) {
                                    selectionUiController.handleLongPressPaste(
                                        anchorDocument = anchorDocument,
                                        targetPageIndex = targetPageSpec.index,
                                        buildStrokeFromData = { strokeData, translationX, translationY ->
                                            inkBackend.buildStrokeFromData(
                                                strokeData = strokeData,
                                                strokeId = inkBackend.allocateStrokeId(),
                                                translationX = translationX,
                                                translationY = translationY,
                                            )
                                        },
                                    )
                                }
                            }
                        })
                    },
                    onSelectionOverlayTouchEvent = { event ->
                        selectionOverlayController.handleTouchEvent(
                                event = event,
                                activePointerId = activePointerId,
                                selectedToolIsLasso = selectedToolTypeState.value == ToolType.LASSO,
                                palmRejectionEnabled = palmRejectionEnabledState.value,
                                isSamsungSpenLike = ::isSamsungSpenLike,
                                currentScale = currentCanvasScale(),
                                screenToDocument = { point -> viewportTransform.screenToDocument(point) },
                                resolvePageIndexForPoint = { point ->
                                    resolvePageSpecForPoint(
                                        pageLayout = viewportController.currentPageLayout(),
                                        documentPoint = point,
                                        fallbackPageWidthPx = canvasConfig.dimensions?.width?.toFloat(),
                                        fallbackPageHeightPx = viewportController.currentDocumentHeightPx() ?: canvasConfig.dimensions?.height?.toFloat(),
                                    )?.index
                                },
                                hitSelectionHandle = ::hitTestSelectionTouchHandle,
                                hitImageObject = { point -> hitTestImageObject(imageObjects.toList(), viewportController.currentPageLayout(), point) },
                                onRequestDisallowIntercept = { disallow ->
                                    selectionOverlayViewRef.value?.parent?.requestDisallowInterceptTouchEvent(disallow)
                                },
                                onSetActivePointerId = { activePointerId = it },
                                onBeginSelectionMoveOrTransform = { handle, pointerCanvas ->
                                    selectionUiController.beginSelectionMoveOrTransform(
                                        handle = handle,
                                        pointerCanvas = pointerCanvas,
                                        selectedImageObjectId = selectedImageObjectId,
                                        selectedImageObjectProvider = { imageSelectionController.selectedImageObject(selectedImageObjectId) },
                                        isImageTransformHandle = ::isImageTransformHandle,
                                        imageTransformStartObjectSetter = { imageTransformStartObject = it },
                                    )
                                },
                                onSelectImageObject = { image -> selectionUiController.selectImageObject(image, showMenu = true) },
                                onBeginNewLasso = { pointerCanvas, pageIndex ->
                                    logCanvasDebug("LassoDebug") { "beginNewLasso: point=$pointerCanvas, pageIndex=$pageIndex" }
                                    selectionUiController.beginNewLasso(pointerCanvas, pageIndex)
                                },
                                onTransformingMove = { movePoint ->
                                    val gestureStart = selectionController.gestureStart
                                    if (gestureStart != null) {
                                        selectionOverlayController.updateTransformingMove(
                                            movePoint = movePoint,
                                            selectedImageObjectId = selectedImageObjectId,
                                            imageTransformStartObject = imageTransformStartObject,
                                            replaceImageObject = ::replaceImageObject,
                                            rebuildHistory = { historyCanvasViewRef.value?.rebuildHistory() },
                                            currentPageLayoutProvider = { viewportController.currentPageLayout() },
                                        )
                                    }
                                },
                                onFinalizeLassoSelection = {
                                    val lassoPoints = selectionController.lassoPoints.toList()
                                    val lassoPageIndex = activeLassoPageIndex
                                    logCanvasDebug("LassoDebug") { "finalizeLassoSelection: pointsCount=${lassoPoints.size}, pageIndex=$lassoPageIndex" }
                                    val finalizedSelection = selectionUiController.finalizeLassoSelection()
                                    if (finalizedSelection == null) {
                                        selectionUiController.clearSelectionUi()
                                    } else {
                                        logCanvasDebug("LassoDebug") { "selectedStrokesCount=${finalizedSelection.selectedIds.size}" }
                                    }
                                },
                                onCommitSelectionTransform = {
                                    val currentBounds = selectionController.selectionBounds ?: return@handleTouchEvent
                                    selectionUiController.commitSelectionTransform(
                                        selectedImageObjectId = selectedImageObjectId,
                                        currentBounds = currentBounds,
                                        imageTransformStartObject = imageTransformStartObject,
                                        selectedImageObjectProvider = { imageSelectionController.selectedImageObject(selectedImageObjectId) },
                                        replaceImageObject = ::replaceImageObject,
                                        rebuildHistory = { historyCanvasViewRef.value?.rebuildHistory() },
                                        currentPageLayoutProvider = { viewportController.currentPageLayout() },
                                        transformStroke = { stroke, matrix -> transformStroke(stroke, matrix, strokeManager) },
                                        imageTransformStartObjectSetter = { imageTransformStartObject = it },
                                        activeLassoPageIndexSetter = { activeLassoPageIndex = it },
                                    )
                                },
                                onClearSelectionUi = { selectionUiController.clearSelectionUi() },
                                onCancelSelectionTransform = {
                                    selectionUiController.cancelSelectionTransform(
                                        selectedImageObjectId = selectedImageObjectId,
                                        startImage = imageTransformStartObject,
                                        replaceImageObject = ::replaceImageObject,
                                        rebuildHistory = { historyCanvasViewRef.value?.rebuildHistory() },
                                        imageTransformStartObjectSetter = { imageTransformStartObject = it },
                                    )
                                },
                                onClearActiveLassoPageIndex = { activeLassoPageIndex = null },
                                selectionHandleTouchRadiusPx = selectionHandleTouchRadiusPx,
                                onSelectionOverlayRawEvent = { rawEvent ->
                                    selectionOverlayLongPressDetector?.onTouchEvent(rawEvent)
                                },
                            )
                    },
                    onSelectionOverlayLongPressDetectorCreated = { detector -> selectionOverlayLongPressDetector = detector },
                    onSelectionOverlayViewCreated = { selectionOverlayViewRef.value = it },
                ),
            )
        },
        overlayLayer = {
            CanvasOverlayLayer(
                pageLayout = pageLayout,
                pageCount = pageCount,
                viewportScale = viewportScale,
                offsetX = offsetX,
                offsetY = offsetY,
                isEraserActive = isEraserActive,
                cursorPosition = cursorPosition,
                eraserSize = eraserSize,
                selectionMenuVisible = selectionMenuVisible,
                selectionMenuAnchor = selectionMenuAnchor,
                selectedImageObjectId = selectedImageObjectId,
                onDismissSelectionMenu = { selectionMenuVisible = false },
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
                fastScrollVisible = fastScrollVisible,
                scrollProgress = scrollProgress,
                onFastScrollDragStateChange = { dragging ->
                    fastScrollDragging = dragging
                    if (dragging) {
                        viewportController.cancelFling()
                    }
                    historyCanvasViewRef.value?.setInteracting(dragging)
                },
                onFastScrollProgressChange = { progress ->
                    viewportController.offsetForFastScrollProgress(
                        progress = progress,
                        currentOffsetX = offsetX,
                        currentScale = currentScale,
                        viewportWidth = maxWidth,
                        viewportHeight = maxHeight,
                        toolbarHeightPx = toolbarHeightPx,
                        canvasTopGapPx = canvasTopGapPx,
                    )?.let { normalizedOffsets ->
                        offsetX = normalizedOffsets.x
                        offsetY = normalizedOffsets.y
                        fastScrollVisible = true
                        fastScrollVisibleUntilMs = SystemClock.uptimeMillis() + 900L
                    }
                },
                sidebarVisible = sidebarVisible,
                onSidebarVisibleChange = { sidebarVisible = it },
                drawingData = drawingData,
                canvasConfig = canvasConfig,
                canvasPageGapPx = canvasPageGapPx,
                noteId = noteId,
                pageContents = pageContents,
                imageObjects = imageObjects,
                noteContentFileStore = noteContentFileStore,
                onPageSelected = { index ->
                    viewportController.offsetForPageIndex(
                        pageIndex = index,
                        currentOffsetX = offsetX,
                        currentScale = currentScale,
                        viewportWidth = maxWidth,
                        viewportHeight = maxHeight,
                        toolbarHeightPx = toolbarHeightPx,
                        canvasTopGapPx = canvasTopGapPx,
                    )?.let { normalizedOffsets ->
                        offsetX = normalizedOffsets.x
                        offsetY = normalizedOffsets.y
                        sidebarVisible = false
                    }
                },
            )
        },
        chromeLayer = {
            val toolbarActions = rememberCanvasToolbarActions(
                toolbarConfig = toolbarConfig,
                onToolbarConfigChange = { newConfig ->
                    scope.launch { appPreferences.setToolbarConfig(newConfig) }
                },
                onToolbarBoundsChange = { bounds -> toolbarBoundsPx = bounds },
                onActiveMenuToolChange = { activeMenuTool = it },
                onSelectedToolTypeChange = { selectedToolType = it },
                onShapesModeEnabled = { shapesModeEnabled = true },
                onSelectedPenPresetIdChange = { selectedPenPresetId = it },
                onSelectedHighlighterPresetIdChange = { selectedHighlighterPresetId = it },
                onEraserSizeChange = { eraserSize = it },
                onUndo = historyActions::performUndo,
                onRedo = historyActions::performRedo,
                onAddPage = ::addNextPage,
            )
            val importExportActions = rememberCanvasImportExportActions(
                currentPageIndex = currentPageIndex,
                pageCount = pageCount,
                pageLayoutProvider = { pageLayout },
                onPdfImportInsertionPointChange = { pdfImport.insertionPoint = it },
                onSetPdfImportAnchorPageIndex = { pdfImport.anchorPageIndex = it },
                onSetPdfImportAnchorPageCount = { pdfImport.anchorPageCount = it },
                onSetPdfImportDialogVisible = { pdfImport.showDialog = it },
                onChoosePdfImport = {
                    pdfImport.showDialog = false
                    pdfImport.errorMessage = null
                    pdfImportLauncher.launch(arrayOf("application/pdf"))
                },
                onImportImageError = { imageImport.errorMessage = it },
                onLaunchImageImport = {
                    val targetPageSpec = pageLayout?.pageSpec(currentPageIndex)
                    if (targetPageSpec == null) {
                        imageImport.errorMessage = "Unable to resolve current page."
                    } else {
                        imageImport.anchorPageIndex = targetPageSpec.index
                        imageImport.anchorPageWidth = targetPageSpec.widthPx
                        imageImport.anchorPageHeight = targetPageSpec.heightPx
                        imageImportLauncher.launch(arrayOf("image/*"))
                    }
                },
                onOpenPdfExport = {
                    pdfExportController.openExportScreen(
                        isExportInFlight = pdfExport.inFlight,
                        onReady = { fileName ->
                            pdfExport.defaultFileName = fileName
                            pdfExport.showExportScreen = true
                        },
                    )
                },
                onConfirmPdfExport = { fileName, options ->
                    pdfExportController.requestExportWithFilePicker(
                        isExportInFlight = pdfExport.inFlight,
                        fileName = fileName,
                        options = options,
                        setPendingOptions = { pendingPdfExportOptions = it },
                        launchFilePicker = { exportFileName -> pdfExportLauncher.launch(exportFileName) },
                    )
                },
            )
            val mathActions = rememberCanvasMathActions(
                onNavigateToMathPage = onNavigateToMathPage,
                onOpenMathEditor = ::openMathEditor,
                onSelectedShapeModeChange = { selectedShapeMode = it },
                onFlushPendingShapeStrokesForModeChange = { strokeSession.flushPendingShapeStrokes("shape-mode-changed") },
                onDismissMathEditor = {
                    mathController.onMathEditorDismissed()
                    setMathSelectionPreview(null)
                },
                onMathEditorRequestChange = { newRequest ->
                    val selectionChanged = mathController.onMathEditorRequestChange(newRequest)
                    if (selectionChanged) {
                        setMathSelectionPreview(null)
                        syncMathOverlay()
                    }
                },
                onCreateMathWidgets = { newWidgets ->
                    mathController.addMathWidgets(newWidgets)
                    setMathSelectionPreview(null)
                    syncMathOverlay()
                },
                onRenameSelectedWidget = { newLabel ->
                    selectedMathWidgetIndex?.let { index ->
                        mathController.updateMathWidget(index) { widget -> widget.copy(label = newLabel) }
                    }
                },
            )
            val dialogActions = rememberCanvasDialogActions(
                onPdfImportInsertionPointChange = { pdfImport.insertionPoint = it },
                onDismissPdfImportDialog = { pdfImport.showDialog = false },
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
                toolbarUiState = CanvasToolbarUiState(
                    toolbarConfig = toolbarConfig,
                    selectedToolType = selectedToolType,
                    activeMenuTool = activeMenuTool,
                    selectedPenPresetId = selectedPenPresetId,
                    selectedHighlighterPresetId = selectedHighlighterPresetId,
                    penPreset1 = brushState.penPreset1,
                    penPreset2 = brushState.penPreset2,
                    pencilPreset = brushState.pencilPreset,
                    highlighterPreset1 = brushState.highlighterPreset1,
                    highlighterPreset2 = brushState.highlighterPreset2,
                    eraserSize = eraserSize,
                    pdfImportInFlight = pdfImport.inFlight,
                    selectedShapeMode = selectedShapeMode,
                    imageImportInFlight = imageImport.inFlight,
                    pdfExportInFlight = pdfExport.inFlight,
                ),
                dialogsUiState = dialogState.toCanvasDialogsUiState(
                    noteId = noteId,
                    pageLayout = pageLayout,
                    drawingData = drawingData,
                    canvasConfig = canvasConfig,
                    pageContents = pageContents.toList(),
                    imageObjects = imageObjects.toList(),
                    noteContentFileStore = noteContentFileStore,
                    mathState = mathState,
                    currentMathPageWidgets = mathController.currentMathPageWidgets(),
                ),
            )
        },
    )
}
}
