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


import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.SystemClock
import android.view.GestureDetector
import android.view.InputDevice
import android.view.MotionEvent
import android.view.SurfaceView
import android.net.Uri
import android.widget.OverScroller
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.ChangeHistory
import androidx.compose.material.icons.filled.HorizontalRule
import androidx.compose.material.icons.filled.Pentagon
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Rectangle
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.Circle
import com.lavacrafter.notes.ink.pdf.PdfRenderCoordinator
import com.lavacrafter.notes.ink.pdf.PdfRenderRequest
import com.lavacrafter.notes.ink.pdf.PdfPageIdentity
import com.lavacrafter.notes.ink.pdf.PdfRenderQuality
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material.icons.filled.Menu
import java.io.File
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Functions
import androidx.compose.material.icons.filled.Hexagon
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.FormatListBulleted
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as ComposeSize
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.drawscope.Stroke as ComposeStroke
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.PopupProperties
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.graphics.lowlatency.GLFrontBufferedRenderer
import androidx.graphics.opengl.egl.EGLManager
import androidx.ink.geometry.ImmutableBox
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import androidx.ink.geometry.ImmutableVec
import androidx.ink.geometry.Intersection.intersects
import androidx.ink.geometry.AffineTransform
import androidx.ink.brush.InputToolType
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.*
import com.lavacrafter.notes.canvas.logCanvasDebug
import com.lavacrafter.notes.canvas.rememberCanvasController
import com.lavacrafter.notes.canvas.CanvasController
import com.lavacrafter.notes.canvas.CanvasToolbarActions
import com.lavacrafter.notes.canvas.CanvasDialogActions
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.CanvasHistoryActions
import com.lavacrafter.notes.canvas.CanvasPersistenceController
import com.lavacrafter.notes.canvas.input.CanvasInputRouter
import com.lavacrafter.notes.canvas.input.handleViewportGestures
import com.lavacrafter.notes.canvas.input.LowLatencyTouchDispatcher
import com.lavacrafter.notes.canvas.rememberCanvasUiState
import com.lavacrafter.notes.canvas.rememberCanvasViewRefs
import com.lavacrafter.notes.canvas.pdf.CanvasPdfExportController
import com.lavacrafter.notes.canvas.pdf.CanvasPdfExportSnapshot
import com.lavacrafter.notes.canvas.pdf.CanvasPdfImportController
import com.lavacrafter.notes.canvas.selection.ImageSelectionController
import com.lavacrafter.notes.canvas.selection.CanvasSelectionController
import com.lavacrafter.notes.canvas.selection.SelectionSessionController
import com.lavacrafter.notes.canvas.ui.CanvasDialogs
import com.lavacrafter.notes.canvas.ui.CanvasOverlayLayer
import com.lavacrafter.notes.canvas.ui.CanvasSurfaceLayer
import com.lavacrafter.notes.canvas.ui.CanvasToolbarLayer
import com.lavacrafter.notes.canvas.page.resolvePageSpecForPoint
import com.lavacrafter.notes.canvas.page.resolveStrokePageIndex
import com.lavacrafter.notes.canvas.pdf.defaultPdfExportFileName
import com.lavacrafter.notes.canvas.stroke.CanvasStrokeController
import com.lavacrafter.notes.canvas.tools.BrushPresetId
import com.lavacrafter.notes.canvas.tools.BrushPresetState
import com.lavacrafter.notes.canvas.tools.ShapeStrokeController
import com.lavacrafter.notes.canvas.tools.penMode
import com.lavacrafter.notes.canvas.tools.supportsOpacity
import com.lavacrafter.notes.canvas.tools.toolType
import com.lavacrafter.notes.canvas.ui.BrushSettingsPanel
import com.lavacrafter.notes.canvas.ui.ShapeSettingsPanel
import com.lavacrafter.notes.canvas.viewport.CanvasViewportController
import com.lavacrafter.notes.canvas.viewport.toInProgressStrokeMaskPath
import com.lavacrafter.notes.canvas.viewport.toScreenClipBounds
import com.lavacrafter.notes.canvas.viewport.viewportCenterDocumentPoint
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.ink.*
import com.lavacrafter.notes.manager.*
import com.lavacrafter.notes.math.*
import com.lavacrafter.notes.model.*
import com.lavacrafter.notes.shape.ShapeToolMode
import com.lavacrafter.notes.ui.system.WindowExperienceController
import com.lavacrafter.notes.ui.toolbar.FloatingNoteToolbar
import com.lavacrafter.notes.ui.toolbar.MaterialLassoSelect
import com.lavacrafter.notes.ui.toolbar.RightFastScrollIndicator
import com.lavacrafter.notes.ui.toolbar.ToolbarAction
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig
import android.view.View
import android.view.Surface
import android.view.SurfaceHolder
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.Stable
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt


private fun rebuildDependentMathWidgets(
    widgets: MutableList<MathWidget>,
    changedWidgetIds: Set<Long>
): Boolean {
    if (changedWidgetIds.isEmpty()) {
        return false
    }

    var dirtySourceIds = changedWidgetIds.toMutableSet()
    var didRebuild = false
    repeat(16) {
        if (dirtySourceIds.isEmpty()) {
            return didRebuild
        }

        val snapshot = widgets.toList()
        val dependencyGroups = snapshot.withIndex()
            .mapNotNull { indexedWidget ->
                indexedWidget.value.dependency?.let { dependency -> indexedWidget.index to dependency }
            }
            .groupBy({ it.second.groupId }, { it.first to it.second })
            .values
            .map { group -> group.sortedBy { it.first } }
            .filter { group ->
                group.any { (_, dependency) -> dependency.sourceWidgetIds.any { sourceWidgetId -> sourceWidgetId in dirtySourceIds } }
            }
            .sortedByDescending { group -> group.first().first }

        if (dependencyGroups.isEmpty()) {
            return didRebuild
        }

        val nextDirtyIds = mutableSetOf<Long>()
        dependencyGroups.forEach { group ->
            val oldIndices = group.map { it.first }
            val oldWidgets = oldIndices.map { snapshot[it] }
            val dependency = oldWidgets.firstOrNull()?.dependency ?: return@forEach
            val rebuiltWidgets = buildMathWidgetsFromDependency(dependency, snapshot, pageIndex = oldWidgets.firstOrNull()?.pageIndex ?: 0)

            oldIndices.sortedDescending().forEach { index ->
                widgets.removeAt(index)
            }

            if (rebuiltWidgets.isEmpty()) {
                nextDirtyIds.addAll(oldWidgets.map { it.id })
                didRebuild = true
                return@forEach
            }

            val preservedWidgets = rebuiltWidgets.mapIndexed { index, widget ->
                if (index < oldWidgets.size) {
                    widget.copy(
                        id = oldWidgets[index].id,
                        measurementDisplayMode = oldWidgets[index].measurementDisplayMode,
                        pageIndex = oldWidgets[index].pageIndex
                    )
                } else {
                    widget
                }
            }
            widgets.addAll(oldIndices.first(), preservedWidgets)
            nextDirtyIds.addAll(preservedWidgets.map { it.id })
            if (oldWidgets.size > preservedWidgets.size) {
                nextDirtyIds.addAll(oldWidgets.drop(preservedWidgets.size).map { it.id })
            }
            didRebuild = true
        }

        dirtySourceIds = nextDirtyIds
    }

    return didRebuild
}

private fun resolveDisplayRefreshRate(context: Context): Float {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        context.display.refreshRate
    } else {
        @Suppress("DEPRECATION")
        (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay?.refreshRate
    } ?: 60f
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3Api::class)
private fun eraseStrokesAt(
    x: Float,
    y: Float,
    radius: Float,
    pageIndex: Int,
    drawingData: DrawingData,
    historyController: CanvasHistoryController,
): List<Stroke> {
    synchronized(drawingData.lock) {
        val selectionBox = ImmutableBox.fromCenterAndDimensions(ImmutableVec(x, y), radius * 2, radius * 2)
        val pageStrokes = drawingData.strokesInPage(pageIndex).toList()
        val removedStrokes = mutableListOf<Stroke>()
        pageStrokes.forEach { stroke ->
            if (stroke.inkStroke.shape.intersects(selectionBox, AffineTransform.IDENTITY)) {
                historyController.removeStrokeById(stroke.id)
                removedStrokes.add(stroke)
            }
        }
        if (removedStrokes.isNotEmpty()) {
            historyController.addUndoAction(HistoryAction.RemoveStrokes(removedStrokes))
            historyController.clearRedo()
        }
        return removedStrokes
    }
}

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
    val drawingData = remember(noteId) { DrawingData() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val activity = context as? ComponentActivity
    // Use lifecycleScope for operations that should be cancelled when the screen is destroyed.
    val persistenceScope = (context as? ComponentActivity)?.lifecycleScope ?: scope
    
    // Selection state for lasso and transformation tools.
    val selectionController = remember(noteId) { SelectionController() }
    val strokeSelectionState = remember(noteId) { StrokeSelectionState() }
    val viewRefs = rememberCanvasViewRefs()
    val selectionOverlayViewRef = viewRefs.selectionOverlayViewRef
    val inProgressViewRef = viewRefs.inProgressViewRef
    val lowLatencyHostRef = viewRefs.lowLatencyHostRef
    val historyCanvasViewRef = viewRefs.historyCanvasViewRef
    val mathOverlayViewRef = viewRefs.mathOverlayViewRef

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

    // Versioning to trigger redraws when content is loaded from disk.
    var loadVersion by canvasUiState::loadVersion
    var appliedLoadVersion by canvasUiState::appliedLoadVersion

    var selectionMenuVisible by canvasUiState::selectionMenuVisible
    var selectionMenuAnchor by canvasUiState::selectionMenuAnchor

    // Viewport transformation: scale and offset for panning and zooming.
    var scale by canvasUiState::scale
    var offsetX by canvasUiState::offsetX
    var offsetY by canvasUiState::offsetY
    var isTransforming by canvasUiState::isTransforming

    // Tool state.
    var activeMenuTool by canvasUiState::activeMenuTool
    var shapesModeEnabled by canvasUiState::shapesModeEnabled
    var sidebarVisible by canvasUiState::sidebarVisible

    val useAndroidxInkBackend = true
    val noteDao = remember(context.applicationContext) { com.lavacrafter.notes.data.AppDatabase.getDatabase(context.applicationContext).noteDao() }
    val inkBackend = remember(noteId) { InkBackendFactory.createInputBackend(strokeManager) }
    var inProgressStrokeId by canvasUiState::inProgressStrokeId
    var inProgressInkId by canvasUiState::inProgressInkId
    var activePredictionSession by canvasUiState::activePredictionSession
    var activePointerId by canvasUiState::activePointerId
    var activeStrokePageIndex by canvasUiState::activeStrokePageIndex
    var activeStrokePageBounds by canvasUiState::activeStrokePageBounds
    var inProgressStrokeClipBounds by canvasUiState::inProgressStrokeClipBounds
    var activeStrokeEventToDocumentMatrix by canvasUiState::activeStrokeEventToDocumentMatrix
    var touchNavigationActive by canvasUiState::touchNavigationActive
    var touchNavigationCentroid by canvasUiState::touchNavigationCentroid
    var touchNavigationSpan by canvasUiState::touchNavigationSpan
    var touchNavigationPointerCount by canvasUiState::touchNavigationPointerCount
    var activeLassoPageIndex by canvasUiState::activeLassoPageIndex
    var inProgressOverlayVisible by canvasUiState::inProgressOverlayVisible
    val inProgressInkBrushes = remember(noteId) { mutableStateMapOf<InProgressStrokeId, Brush>() }
    val committedInkIds = remember(noteId) { mutableStateMapOf<InProgressStrokeId, Boolean>() }
    val pendingStrokesByInkId = remember(noteId) { mutableStateMapOf<InProgressStrokeId, Stroke>() }
    val pendingFinishedInkIds = remember(noteId) { mutableStateMapOf<InProgressStrokeId, Boolean>() }
    val pendingShapeStrokes = remember(noteId) { mutableStateListOf<Stroke>() }
    val shapeRecognitionScope = rememberCoroutineScope()
    val flushPendingShapeStrokesRef = remember(noteId) { AtomicReference<(String) -> Unit>({}) }
    val mathWidgets = remember(noteId) { mutableStateListOf<MathWidget>() }
    val pageContents = remember(noteId) { mutableStateListOf<PageContentData>() }
    val imageObjects = remember(noteId) { mutableStateListOf<ImageObjectData>() }
    val historyController = remember(noteId, drawingData, imageObjects) {
        CanvasHistoryController(
            drawingData = drawingData,
            imageObjects = imageObjects,
        )
    }
    val imageSelectionController = remember(noteId, imageObjects) {
        ImageSelectionController(imageObjects = imageObjects)
    }
    val selectionSessionController = remember(noteId, drawingData, selectionController, strokeSelectionState) {
        SelectionSessionController(
            drawingData = drawingData,
            selectionController = selectionController,
            strokeSelectionState = strokeSelectionState,
            historyController = historyController,
        )
    }
    val noteContentFileStore = remember(contentRepository) { contentRepository.noteContentFileStore() }
    val notePdfExporter = remember(context.applicationContext) { NotePdfExporter(context.applicationContext) }
    var activeMathPageIndex by canvasUiState::activeMathPageIndex
    var selectedMathWidgetIndex by canvasUiState::selectedMathWidgetIndex
    var selectedImageObjectId by canvasUiState::selectedImageObjectId
    var imageTransformStartObject by canvasUiState::imageTransformStartObject
    var selectionOverlayLongPressDetector by canvasUiState::selectionOverlayLongPressDetector
    var savedCanvasPageHeight by canvasUiState::savedCanvasPageHeight
    var viewportFlingJob by canvasUiState::viewportFlingJob
    val historyPrefetchJobRef = remember(noteId) { AtomicReference<Job?>(null) }
    val strokeControllerRef = remember(noteId) { AtomicReference<CanvasStrokeController?>(null) }
    val viewportScroller = remember(context.applicationContext) { OverScroller(context.applicationContext) }
    val canvasConfig = defaultCanvasConfig
    val toolbarHeightDp = 45.dp
    val toolbarHeightPx = with(density) { toolbarHeightDp.toPx() }
    val canvasTopGapPx = with(density) { 12.dp.toPx() }
    val canvasPageGapPx = with(density) { 18.dp.toPx() }
    val selectionHandleTouchRadiusPx = with(density) { 48.dp.toPx() }
    var mathModeEnabled by canvasUiState::mathModeEnabled
    var mathMenuVisible by canvasUiState::mathMenuVisible
    var showMathEditor by canvasUiState::showMathEditor
    var stylusPointPreviewPinned by canvasUiState::stylusPointPreviewPinned
    var mathEditorOperation by canvasUiState::mathEditorOperation
    var mathEditorRequest by remember(noteId) {
        mutableStateOf(defaultMathEditorRequest(MathEditorOperation.FUNCTION, Offset.Zero, selectedMathWidgetIndex, mathWidgets.filter { it.pageIndex == activeMathPageIndex }))
    }
    var mathSelectionPreviewWidgetIndex by canvasUiState::mathSelectionPreviewWidgetIndex
    var showPdfImportDialog by rememberSaveable { mutableStateOf(false) }
    var pdfImportInsertionPoint by rememberSaveable {
        mutableStateOf(PdfImportInsertionPoint.AFTER_CURRENT_PAGE)
    }
    var pdfImportErrorMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var pdfImportInFlight by rememberSaveable { mutableStateOf(false) }
    var pdfImportRefreshToken by rememberSaveable { mutableIntStateOf(0) }
    var pdfImportAnchorPageIndex by rememberSaveable { mutableIntStateOf(0) }
    var pdfImportAnchorPageCount by rememberSaveable { mutableIntStateOf(0) }
    var imageImportErrorMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var imageImportInFlight by rememberSaveable { mutableStateOf(false) }
    var imageImportAnchorPageIndex by rememberSaveable { mutableIntStateOf(0) }
    var imageImportAnchorPageWidth by rememberSaveable { mutableStateOf(0f) }
    var imageImportAnchorPageHeight by rememberSaveable { mutableStateOf(0f) }
    var pdfExportErrorMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var pdfExportInFlight by rememberSaveable { mutableStateOf(false) }
    var showPdfExportScreen by rememberSaveable { mutableStateOf(false) }
    var pdfExportDefaultFileName by rememberSaveable { mutableStateOf(defaultPdfExportFileName(null)) }
    var pendingPdfExportOptions by canvasUiState::pendingPdfExportOptions
    var toolbarBoundsPx by canvasUiState::toolbarBoundsPx
    var statusBarHeightPx by canvasUiState::statusBarHeightPx

    var savedCanvasWidth by canvasUiState::savedCanvasWidth
    var savedCanvasHeight by canvasUiState::savedCanvasHeight

    var selectedToolType by canvasUiState::selectedToolType
    var selectedPenPresetId by canvasUiState::selectedPenPresetId
    var selectedHighlighterPresetId by canvasUiState::selectedHighlighterPresetId
    var selectedShapeMode by canvasUiState::selectedShapeMode
    var brushSettingsLoaded by canvasUiState::brushSettingsLoaded

    var cursorPosition by canvasUiState::cursorPosition
    var initialViewportSet by canvasUiState::initialViewportSet
    var lastViewportSize by canvasUiState::lastViewportSize

    val pdfImportController = remember(noteId, contentRepository, scope) {
        CanvasPdfImportController(
            noteId = noteId,
            contentRepository = contentRepository,
            scope = scope,
        )
    }

    fun refreshInProgressOverlayVisibility() {
        lowLatencyHostRef.value?.visibility = if (inProgressOverlayVisible && !isTransforming) android.view.View.VISIBLE else android.view.View.INVISIBLE
    }

    fun snapshotCurrentStrokes(): List<Stroke> = synchronized(drawingData.lock) {
        drawingData.strokes.toList()
    }

    fun syncMathOverlay() {
        mathOverlayViewRef.value?.invalidate()
    }

    fun currentMathPageWidgets(): List<MathWidget> = mathWidgets.filter { it.pageIndex == activeMathPageIndex }

    fun cancelViewportFling() {
        viewportFlingJob?.cancel()
    }
    
    fun cancelHistoryPrefetch() {
        historyPrefetchJobRef.getAndSet(null)?.cancel()
    }
    
    fun scheduleHistoryPrefetch() {
        // No-op
    }

    fun updateMathWidget(index: Int, updater: (MathWidget) -> MathWidget) {
        if (index in mathWidgets.indices) {
            mathWidgets[index] = updater(mathWidgets[index])
        }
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

    fun addMathWidgets(newWidgets: List<MathWidget>) {
        mathWidgets.addAll(newWidgets)
    }

    val persistenceController = remember(noteId, persistenceScope, contentRepository, onPreviewPathUpdated) {
        CanvasPersistenceController(
            noteId = noteId,
            persistenceScope = persistenceScope,
            contentRepository = contentRepository,
            onPreviewPathUpdated = onPreviewPathUpdated,
            currentActiveStrokeId = { canvasUiState.inProgressStrokeId },
            finishActiveStrokeForCompaction = {
                val activeStrokeId = canvasUiState.inProgressStrokeId
                if (activeStrokeId == null) {
                    null
                } else {
                    val unfinishedStroke = inkBackend.finishStroke(activeStrokeId, null)
                    val activeInkId = canvasUiState.inProgressInkId
                    if (activeInkId != null) {
                        committedInkIds[activeInkId] = true
                        inProgressInkBrushes.remove(activeInkId)
                        pendingStrokesByInkId.remove(activeInkId)
                    }
                    canvasUiState.activePredictionSession = null
                    canvasUiState.inProgressStrokeId = null
                    canvasUiState.inProgressInkId = null
                    canvasUiState.activePointerId = -1
                    canvasUiState.activeStrokeEventToDocumentMatrix = null
                    canvasUiState.inProgressOverlayVisible = false
                    lowLatencyHostRef.value?.visibility = if (canvasUiState.inProgressOverlayVisible && !canvasUiState.isTransforming) {
                        android.view.View.VISIBLE
                    } else {
                        android.view.View.INVISIBLE
                    }

                    unfinishedStroke?.let { stroke ->
                        synchronized(drawingData.lock) {
                            if (drawingData.strokes.none { it.id == stroke.id }) {
                                drawingData.strokes.add(stroke)
                                historyController.addUndoAction(HistoryAction.AddStroke(stroke))
                                historyController.clearRedo()
                            }
                        }
                        historyCanvasViewRef.value?.addStroke(stroke)
                    }
                    unfinishedStroke
                }
            },
            snapshotCurrentStrokes = {
                synchronized(drawingData.lock) {
                    drawingData.strokes.toList()
                }
            }
        )
    }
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

    val viewportController = remember(noteId, scope, viewportScroller, noteDao, canvasUiState) {
        CanvasViewportController(
            noteId = noteId,
            state = canvasUiState,
            scope = scope,
            viewportScroller = viewportScroller,
            defaultCanvasConfigProvider = { defaultCanvasConfig },
            canvasPageGapPxProvider = { canvasPageGapPx },
            pageContentsProvider = { pageContents.toList() },
            imageObjectsProvider = { imageObjects.toList() },
            mathWidgetsProvider = { mathWidgets.toList() },
            strokePageCountProvider = {
                synchronized(drawingData.lock) {
                    (drawingData.strokes.maxOfOrNull { it.pageIndex } ?: -1) + 1
                }
            },
            noteDao = noteDao,
            persistChanges = ::persistChanges,
            historyCanvasViewProvider = { historyCanvasViewRef.value },
            onViewportFlingFinished = {
                historyCanvasViewRef.value?.rebuildHistory()
                scheduleHistoryPrefetch()
            },
        )
    }

    fun persistMathWidgets() {
        persistChanges("saveMathWidgets noteId=$noteId") {
            contentRepository.saveMathWidgets(noteId, mathWidgets.toList())
        }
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
            insertionPoint = pdfImportInsertionPoint,
            currentPageIndex = pdfImportAnchorPageIndex,
            pageCount = pdfImportAnchorPageCount,
            resolveInsertAtPageIndex = ::resolvePdfImportInsertAtPageIndex,
            onStarted = {
                pdfImportInFlight = true
                pdfImportErrorMessage = null
            },
            onImported = { successMessage ->
                pdfImportRefreshToken += 1
                Toast.makeText(context, successMessage, Toast.LENGTH_SHORT).show()
            },
            onError = { errorMessage ->
                pdfImportErrorMessage = errorMessage
            },
            onFinished = {
                pdfImportInFlight = false
            },
        )
    }

    LaunchedEffect(noteId, pdfImportRefreshToken) {
        val noteEntity = noteDao.getNoteById(noteId)
        savedCanvasWidth = noteEntity?.canvasWidth
        savedCanvasHeight = noteEntity?.canvasHeight
        savedCanvasPageHeight = noteEntity?.canvasPageHeight ?: defaultCanvasConfig.dimensions?.height?.toFloat()

        val result = try {
            contentRepository.loadNote(noteId)
        } catch (t: Throwable) {
            if (t is java.util.concurrent.CancellationException) {
                throw t
            }
            android.util.Log.e("CanvasScreen", "loadNote failed noteId=$noteId", t)
            NoteLoadResult(strokes = emptyList(), mathWidgets = emptyList(), pageContents = emptyList(), pendingOperationCount = 0)
        }
        synchronized(drawingData.lock) {
            drawingData.strokes.replaceAll(result.strokes)
            historyController.clearHistory()
        }
        mathWidgets.clear()
        mathWidgets.addAll(result.mathWidgets)
        pageContents.clear()
        pageContents.addAll(result.pageContents)
        imageObjects.clear()
        imageObjects.addAll(result.imageObjects)
        selectionController.clearSelection()
        strokeSelectionState.clearSelectedStrokes()
        selectionMenuVisible = false
        selectionMenuAnchor = null
        historyCanvasViewRef.value?.hiddenStrokeIds = emptySet()
        selectionOverlayViewRef.value?.clearSelection()
        selectionOverlayViewRef.value?.visibility = android.view.View.GONE
        selectedMathWidgetIndex = null
        selectedImageObjectId = null
        persistenceController.setPendingOperationCount(result.pendingOperationCount)
        loadVersion += 1
        historyCanvasViewRef.value?.rebuildHistory()
        syncMathOverlay()
    }
    
    var palmRejectionEnabled by remember(isStylusOnlyFlow) { mutableStateOf(isStylusOnlyFlow) }

    val penPreset1 = remember(noteId) {
        BrushPresetState(BrushPresetId.PEN_1, ComposeColor.Black, 5f, 1f)
    }
    val penPreset2 = remember(noteId) {
        BrushPresetState(BrushPresetId.PEN_2, ComposeColor(0xFF1565C0), 5.5f, 1f)
    }
    val pencilPreset = remember(noteId) {
        BrushPresetState(BrushPresetId.PENCIL, ComposeColor(0xFF616161), 4.5f, 0.72f)
    }
    val highlighterPreset1 = remember(noteId) {
        BrushPresetState(BrushPresetId.HIGHLIGHTER_1, ComposeColor(0xFFF9A825), 30f, 0.4f)
    }
    val highlighterPreset2 = remember(noteId) {
        BrushPresetState(BrushPresetId.HIGHLIGHTER_2, ComposeColor(0xFF80CBC4), 30f, 0.4f)
    }

    val displayRefreshRate = remember(context) { resolveDisplayRefreshRate(context) }
    val displayPredictionProfile = remember(displayRefreshRate) {
        resolveStrokePredictionProfile(
            refreshRateHz = displayRefreshRate,
            isStylusInput = true,
            isSamsungSpenLike = false
        )
    }
    val canvasInputRouter = remember(noteId, selectionSessionController) { CanvasInputRouter(canvasUiState, selectionSessionController) }

    fun brushSettingsSnapshot(): BrushSettingsSnapshot {
        return BrushSettingsSnapshot(
            selectedPenPresetId = selectedPenPresetId.name,
            selectedHighlighterPresetId = selectedHighlighterPresetId.name,
            pen1 = penPreset1.snapshot(),
            pen2 = penPreset2.snapshot(),
            pencil = pencilPreset.snapshot(),
            highlighter1 = highlighterPreset1.snapshot(),
            highlighter2 = highlighterPreset2.snapshot()
        )
    }

    fun applyBrushSettingsSnapshot(snapshot: BrushSettingsSnapshot) {
        penPreset1.restore(snapshot.pen1)
        penPreset2.restore(snapshot.pen2)
        pencilPreset.restore(snapshot.pencil)
        highlighterPreset1.restore(snapshot.highlighter1)
        highlighterPreset2.restore(snapshot.highlighter2)

        selectedPenPresetId = runCatching { BrushPresetId.valueOf(snapshot.selectedPenPresetId) }
            .getOrDefault(BrushPresetId.PEN_1)
            .takeIf { it.toolType() == ToolType.PEN }
            ?: BrushPresetId.PEN_1
        selectedHighlighterPresetId = runCatching { BrushPresetId.valueOf(snapshot.selectedHighlighterPresetId) }
            .getOrDefault(BrushPresetId.HIGHLIGHTER_1)
            .takeIf { it.toolType() == ToolType.HIGHLIGHTER }
            ?: BrushPresetId.HIGHLIGHTER_1
    }

    fun openMathEditor(operation: MathEditorOperation) {
        mathEditorOperation = operation
        mathEditorRequest = defaultMathEditorRequest(operation, Offset.Zero, selectedMathWidgetIndex, currentMathPageWidgets())
        stylusPointPreviewPinned = false
        mathSelectionPreviewWidgetIndex = null
        mathOverlayViewRef.value?.previewWidgetIndex = null
        mathModeEnabled = true
        showMathEditor = true
    }

    LaunchedEffect(noteId) {
        applyBrushSettingsSnapshot(appPreferences.brushSettings.first())
        brushSettingsLoaded = true
    }

    LaunchedEffect(brushSettingsLoaded, selectedPenPresetId, selectedHighlighterPresetId, penPreset1.color, penPreset1.size, penPreset1.alpha, penPreset2.color, penPreset2.size, penPreset2.alpha, pencilPreset.color, pencilPreset.size, pencilPreset.alpha, highlighterPreset1.color, highlighterPreset1.size, highlighterPreset1.alpha, highlighterPreset2.color, highlighterPreset2.size, highlighterPreset2.alpha) {
        if (!brushSettingsLoaded) {
            return@LaunchedEffect
        }
        delay(250)
        appPreferences.setBrushSettings(brushSettingsSnapshot())
    }

    var eraserSize by remember { mutableStateOf(40f) }
    var isEraserActive by remember { mutableStateOf(false) }

    fun currentPageLayout(): PageLayout? {
        return viewportController.currentPageLayout()
    }

    fun persistCanvasMetrics(pageLayout: PageLayout?) {
        viewportController.persistCanvasMetrics()
    }

    fun currentDocumentHeightPx(): Float? {
        return viewportController.currentDocumentHeightPx()
    }

    fun currentPageHeightPx(): Float? {
        return viewportController.currentPageHeightPx()
    }

    fun normalizedViewportOffsets(
        proposedOffsetX: Float,
        proposedOffsetY: Float,
        currentScale: Float,
        viewportWidth: Float,
        viewportHeight: Float
    ): Offset {
        return viewportController.normalizedViewportOffsets(
            proposedOffsetX = proposedOffsetX,
            proposedOffsetY = proposedOffsetY,
            currentScale = currentScale,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            toolbarHeightPx = toolbarHeightPx,
            canvasTopGapPx = canvasTopGapPx,
        )
    }

    fun startViewportFling(velocityX: Float, velocityY: Float, viewportWidth: Float, viewportHeight: Float) {
        viewportController.startFling(
            velocityX = velocityX,
            velocityY = velocityY,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            toolbarHeightPx = toolbarHeightPx,
            canvasTopGapPx = canvasTopGapPx,
        )
    }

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

    fun brushPresetState(id: BrushPresetId): BrushPresetState {
        return when (id) {
            BrushPresetId.PEN_1 -> penPreset1
            BrushPresetId.PEN_2 -> penPreset2
            BrushPresetId.PENCIL -> pencilPreset
            BrushPresetId.HIGHLIGHTER_1 -> highlighterPreset1
            BrushPresetId.HIGHLIGHTER_2 -> highlighterPreset2
        }
    }

    val currentBrush = remember(
        selectedToolType,
        selectedPenPresetId,
        selectedHighlighterPresetId,
        penPreset1.color,
        penPreset1.size,
        penPreset1.alpha,
        penPreset2.color,
        penPreset2.size,
        penPreset2.alpha,
        pencilPreset.color,
        pencilPreset.size,
        pencilPreset.alpha,
        highlighterPreset1.color,
        highlighterPreset1.size,
        highlighterPreset1.alpha,
        highlighterPreset2.color,
        highlighterPreset2.size,
        highlighterPreset2.alpha,
        eraserSize
    ) {
        when (selectedToolType) {
            ToolType.PEN -> {
                val preset = brushPresetState(selectedPenPresetId)
                Brush(
                    ToolType.PEN,
                    preset.effectiveColor.toArgb(),
                    preset.size,
                    if (preset.id.supportsOpacity()) preset.alpha else 1f,
                    preset.id.penMode(),
                    epsilon = 0.1f
                )
            }
            ToolType.HIGHLIGHTER -> {
                val preset = brushPresetState(selectedHighlighterPresetId)
                Brush(
                    ToolType.HIGHLIGHTER,
                    preset.effectiveColor.toArgb(),
                    preset.size,
                    if (preset.id.supportsOpacity()) preset.alpha else 1f,
                    preset.id.penMode(),
                    epsilon = 0.1f
                )
            }
            ToolType.ERASER -> Brush(ToolType.ERASER, Color.WHITE, eraserSize, 1f, PenMode.FIXED, epsilon = 0.1f)
            ToolType.LASSO -> Brush.createDefault()
            ToolType.SHAPES -> {
                val preset = brushPresetState(selectedPenPresetId)
                Brush(
                    ToolType.SHAPES,
                    preset.effectiveColor.toArgb(),
                    preset.size,
                    if (preset.id.supportsOpacity()) preset.alpha else 1f,
                    preset.id.penMode(),
                    epsilon = 0.1f
                )
            }
        }
    }
    val selectedToolTypeState = rememberUpdatedState(selectedToolType)
    val palmRejectionEnabledState = rememberUpdatedState(palmRejectionEnabled)
    val touchNavigationActiveState = rememberUpdatedState(touchNavigationActive)
    val mathModeEnabledState = rememberUpdatedState(mathModeEnabled)
    val showMathEditorState = rememberUpdatedState(showMathEditor)
    val mathEditorRequestState = rememberUpdatedState(mathEditorRequest)
    val currentBrushState = rememberUpdatedState(currentBrush)

    fun resetLassoState() {
        activePointerId = -1
        activeLassoPageIndex = null
        selectionOverlayViewRef.value?.parent?.requestDisallowInterceptTouchEvent(false)
    }

    LaunchedEffect(selectedToolType) {
        if (selectedToolType != ToolType.SHAPES) {
            flushPendingShapeStrokesRef.get().invoke("tool-changed")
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

    LaunchedEffect(mathModeEnabled, selectedToolType) {
        if (!mathModeEnabled) {
            mathMenuVisible = false
            showMathEditor = false
            return@LaunchedEffect
        }
        if (selectedToolType == ToolType.LASSO) {
            selectedToolType = ToolType.PEN
        }
    }

    fun currentCanvasScale(): Float {
        return viewportController.currentCanvasScale()
    }

    fun currentStrokeUnitLengthCm(): Float {
        val metrics = context.resources.displayMetrics
        val xdpi = if (metrics.xdpi > 0f) metrics.xdpi else metrics.densityDpi.toFloat()
        val ydpi = if (metrics.ydpi > 0f) metrics.ydpi else metrics.densityDpi.toFloat()
        val dpi = listOf(xdpi, ydpi).filter { it > 0f }.takeIf { it.isNotEmpty() }?.average()?.toFloat() ?: 0f
        if (dpi <= 0f) {
            return androidx.ink.strokes.StrokeInput.NO_STROKE_UNIT_LENGTH
        }
        return 2.54f / dpi * currentCanvasScale()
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

    fun selectedStrokesSnapshot(): List<Stroke> {
        return synchronized(drawingData.lock) {
            drawingData.strokes.filter { it.id in strokeSelectionState.selectedStrokeIds.toSet() }
        }
    }

    fun refreshSelectionOverlay(
        previewVisible: Boolean = selectionController.mode == SelectionMode.TRANSFORMING,
        isLassoTool: Boolean = false
    ) {
        val overlayView = selectionOverlayViewRef.value ?: return
        val selectionVisible = selectionController.selectionBounds != null || selectionController.lassoPoints.isNotEmpty() || previewVisible || isLassoTool
        overlayView.visibility = if (selectionVisible) android.view.View.VISIBLE else android.view.View.GONE
        val previewStrokes = if (previewVisible) selectedStrokesSnapshot() else emptyList()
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
            currentPageLayoutProvider = ::currentPageLayout,
            viewportTransformProvider = { viewportTransform },
            selectedToolTypeProvider = { selectedToolType },
            refreshSelectionOverlay = ::refreshSelectionOverlay,
            selectionSessionController = selectionSessionController,
            strokeIntersectsLasso = ::strokeIntersectsLasso,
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

    fun selectedImageObject(): ImageObjectData? {
        return imageSelectionController.selectedImageObject(selectedImageObjectId)
    }

    fun selectImageObject(imageObject: ImageObjectData, showMenu: Boolean = false) {
        selectionUiController.selectImageObject(imageObject, showMenu)
    }

    val imageImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        val selectedUri = uri ?: run {
            return@rememberLauncherForActivityResult
        }

        scope.launch {
            imageImportInFlight = true
            imageImportErrorMessage = null
            try {
                val result = withContext(Dispatchers.IO) {
                    contentRepository.importImage(
                        noteId = noteId,
                        sourceUri = selectedUri,
                        pageIndex = imageImportAnchorPageIndex,
                        pageWidthPx = imageImportAnchorPageWidth,
                        pageHeightPx = imageImportAnchorPageHeight,
                    )
                } ?: throw IllegalStateException("Unable to import image. Supported formats: JPG, PNG, WEBP, BMP.")
                imageObjects.add(result.imageObject)
                synchronized(drawingData.lock) {
                    historyController.addUndoAction(HistoryAction.AddImageObject(result.imageObject))
                    historyController.clearRedo()
                }
                historyCanvasViewRef.value?.rebuildHistory()
                selectImageObject(result.imageObject, showMenu = true)
                Toast.makeText(context, "Image imported.", Toast.LENGTH_SHORT).show()
            } catch (throwable: Throwable) {
                if (throwable is java.util.concurrent.CancellationException) {
                    throw throwable
                }
                imageImportErrorMessage = throwable.message?.takeIf { it.isNotBlank() }
                    ?: "Unable to import image."
            } finally {
                imageImportInFlight = false
            }
        }
    }

    fun clearSelectionUi() {
        selectionUiController.clearSelectionUi()
    }

    fun keepSelectionVisible() {
        selectionUiController.keepSelectionVisible()
    }


    fun rebuildSelectionFromCurrentStrokes(showMenu: Boolean = false) {
        selectionUiController.rebuildSelectionFromCurrentStrokes(
            selectedStrokesSnapshot = ::selectedStrokesSnapshot,
            selectionBoundsFromStrokes = ::selectionBoundsFromStrokes,
            showMenu = showMenu,
        )
    }

    fun openSelectionMenu() {
        selectionUiController.openSelectionMenu()
    }

    fun pasteSelectionAt(anchorDocument: Offset): Boolean {
        val layout = currentPageLayout()
        val targetPageSpec = resolvePageSpecForPoint(
            pageLayout = layout,
            documentPoint = anchorDocument,
            fallbackPageWidthPx = canvasConfig.dimensions?.width?.toFloat(),
            fallbackPageHeightPx = currentDocumentHeightPx() ?: canvasConfig.dimensions?.height?.toFloat()
            ) ?: return false
        return selectionUiController.pasteSelectionAt(
            anchorDocument = anchorDocument,
            targetPageIndex = targetPageSpec.index,
            selectionBoundsFromStrokeData = ::selectionBoundsFromStrokeData,
            selectionBoundsFromStrokes = ::selectionBoundsFromStrokes,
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

    fun beginSelectionMoveOrTransform(handle: SelectionHandle, pointerCanvas: Offset) {
        selectionUiController.beginSelectionMoveOrTransform(
            handle = handle,
            pointerCanvas = pointerCanvas,
            selectedImageObjectId = selectedImageObjectId,
            selectedImageObjectProvider = ::selectedImageObject,
            isImageTransformHandle = ::isImageTransformHandle,
            imageTransformStartObjectSetter = { imageTransformStartObject = it },
        )
    }

    fun beginNewLasso(pointerCanvas: Offset, pageIndex: Int) {
        logCanvasDebug("LassoDebug") { "beginNewLasso: point=$pointerCanvas, pageIndex=$pageIndex" }
        selectionUiController.beginNewLasso(pointerCanvas, pageIndex)
    }

    fun appendLassoPoint(pointerCanvas: Offset) {
        if (selectionUiController.appendLassoPoint(pointerCanvas)) {
            logCanvasDebug("LassoDebug") { "appendLassoPoint: count=${selectionController.lassoPoints.size}" }
        }
    }

    fun finalizeLassoSelection() {
        val lassoPoints = selectionController.lassoPoints.toList()
        val lassoPageIndex = activeLassoPageIndex
        logCanvasDebug("LassoDebug") { "finalizeLassoSelection: pointsCount=${lassoPoints.size}, pageIndex=$lassoPageIndex" }
        val finalizedSelection = selectionUiController.finalizeLassoSelection()
        if (finalizedSelection == null) {
            clearSelectionUi()
            return
        }
        logCanvasDebug("LassoDebug") { "selectedStrokesCount=${finalizedSelection.selectedIds.size}" }
    }

    fun commitSelectionTransform() {
        val currentBounds = selectionController.selectionBounds ?: return
        selectionUiController.commitSelectionTransform(
            selectedImageObjectId = selectedImageObjectId,
            currentBounds = currentBounds,
            imageTransformStartObject = imageTransformStartObject,
            selectedImageObjectProvider = ::selectedImageObject,
            replaceImageObject = ::replaceImageObject,
            rebuildHistory = { historyCanvasViewRef.value?.rebuildHistory() },
            currentPageLayoutProvider = ::currentPageLayout,
            transformStroke = { stroke, matrix -> transformStroke(stroke, matrix, strokeManager) },
            imageTransformStartObjectSetter = { imageTransformStartObject = it },
            activeLassoPageIndexSetter = { activeLassoPageIndex = it },
        )
    }

    fun cancelSelectionTransform() {
        selectionUiController.cancelSelectionTransform(
            selectedImageObjectId = selectedImageObjectId,
            startImage = imageTransformStartObject,
            replaceImageObject = ::replaceImageObject,
            rebuildHistory = { historyCanvasViewRef.value?.rebuildHistory() },
            imageTransformStartObjectSetter = { imageTransformStartObject = it },
        )
    }

    fun copySelection() {
        selectionUiController.copySelection(selectedImageObjectId = selectedImageObjectId, toStrokeData = inkBackend::toStrokeData)
    }

    fun deleteSelection(keepClipboard: Boolean = false) {
        selectionUiController.deleteSelection(selectedImageObjectId = selectedImageObjectId, keepClipboard = keepClipboard)
    }

    fun cutSelection() {
        copySelection()
        deleteSelection(keepClipboard = true)
    }

    val historyActions = remember(noteId, historyController, historyCanvasViewRef, persistenceController) {
        CanvasHistoryActions(
            historyController = historyController,
            historyCanvasViewProvider = { historyCanvasViewRef.value },
            flushPendingShapeStrokes = { reason -> flushPendingShapeStrokesRef.get().invoke(reason) },
            setSelectedImageObjectId = { selectedImageObjectId = it },
            persistSelectionMutation = { removedIds, addedStrokes ->
                persistenceController.persistSelectionMutation(removedIds = removedIds, addedStrokes = addedStrokes)
            },
            persistImageObjects = ::persistImageObjects,
            setSelectionMenuVisible = { selectionMenuVisible = it },
            rebuildSelectionFromCurrentStrokes = { rebuildSelectionFromCurrentStrokes(showMenu = false) },
        )
    }

    fun performUndo() {
        historyActions.performUndo()
    }

    fun performRedo() {
        historyActions.performRedo()
    }

    val strokeController = remember(noteId, drawingData, historyController, noteContentFileStore) {
        CanvasStrokeController(
            noteId = noteId,
            state = canvasUiState,
            drawingData = drawingData,
            historyController = historyController,
            historyCanvasViewProvider = { historyCanvasViewRef.value },
            currentBrushProvider = { currentBrushState.value },
            currentStrokeUnitLengthCmProvider = ::currentStrokeUnitLengthCm,
            contentRepository = contentRepository,
            pendingOperationCount = pendingOperationCount,
            persistChanges = ::persistChanges,
            recordPendingOperation = ::recordPendingOperation,
            compactNow = ::compactNow,
            inProgressInkBrushes = inProgressInkBrushes,
            committedInkIds = committedInkIds,
            pendingStrokesByInkId = pendingStrokesByInkId,
            onCommitFinishedStroke = { stroke ->
                val controller = strokeControllerRef.get()
                if (controller != null) {
                    controller.commitFinishedStroke(stroke)
                } else {
                    android.util.Log.w("CanvasScreen", "commitFinishedStroke dropped before controller ready")
                }
            },
            onRefreshInProgressOverlayVisibility = ::refreshInProgressOverlayVisibility,
            inkBackend = inkBackend,
        )
    }

    DisposableEffect(strokeController) {
        strokeControllerRef.set(strokeController)
        onDispose {
            strokeControllerRef.set(null)
        }
    }

    val shapeStrokeController = remember(noteId, drawingData, strokeManager, historyController, noteContentFileStore) {
        ShapeStrokeController(
            noteId = noteId,
            state = canvasUiState,
            pendingShapeStrokes = pendingShapeStrokes,
            drawingData = drawingData,
            strokeManager = strokeManager,
            historyController = historyController,
            historyViewProvider = { historyCanvasViewRef.value },
            shapeRecognitionScope = shapeRecognitionScope,
            selectedShapeModeProvider = { selectedShapeMode },
            noteContentFileStoreProvider = { noteContentFileStore },
            commitFinishedStroke = { stroke ->
                val controller = strokeControllerRef.get()
                if (controller != null) {
                    controller.commitFinishedStroke(stroke)
                } else {
                    android.util.Log.w("CanvasScreen", "commitFinishedStroke dropped before controller ready")
                }
            },
        )
    }

    fun flushPendingShapeStrokes(reason: String = "manual") {
        shapeStrokeController.flush(reason)
    }
    flushPendingShapeStrokesRef.set(::flushPendingShapeStrokes)

    fun schedulePendingShapeRecognition() {
        shapeStrokeController.scheduleRecognition()
    }

    fun queueShapeStroke(stroke: Stroke) {
        shapeStrokeController.queueStroke(stroke)
    }

    fun commitOrQueueFinishedStroke(stroke: Stroke) {
        if (stroke.brush.type == ToolType.SHAPES) {
            queueShapeStroke(stroke)
        } else {
            val controller = strokeControllerRef.get()
            if (controller != null) {
                controller.commitFinishedStroke(stroke)
            } else {
                android.util.Log.w("CanvasScreen", "commitFinishedStroke dropped before controller ready")
            }
        }
    }

    fun commitAndDrainFinishedSdkStrokes(
        inkView: InProgressStrokesView,
        finishedStrokes: Map<InProgressStrokeId, InkStroke>? = null
    ): Int {
        return strokeController.commitAndDrainFinishedSdkStrokes(inkView, finishedStrokes)
    }

    DisposableEffect(lifecycleOwner, noteId) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                flushPendingShapeStrokes("lifecycle-${event.name}")
                compactNow()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (!exitNavigationInProgress.get()) {
                flushPendingShapeStrokes("dispose")
                compactNow()
            }
        }
    }

    val pageLayout = currentPageLayout()
    val canvasDimensions = pageLayout?.let {
        android.util.Size(it.documentWidthPx.roundToInt(), it.documentHeightPx.roundToInt())
    } ?: if (savedCanvasWidth != null && savedCanvasHeight != null) {
        android.util.Size(savedCanvasWidth!!.toInt(), savedCanvasHeight!!.toInt())
    } else {
        canvasConfig.dimensions
    }

    val pdfExportController = remember(noteId, scope, noteDao, notePdfExporter, pageLayout, canvasConfig, noteContentFileStore) {
        CanvasPdfExportController(
            noteId = noteId,
            scope = scope,
            noteDao = noteDao,
            notePdfExporter = notePdfExporter,
            compactNow = { compactNow()?.join() },
            getExportSnapshot = {
                val exportPageLayout = currentPageLayout()
                if (exportPageLayout == null) {
                    null
                } else {
                    CanvasPdfExportSnapshot(
                        drawingData = drawingData,
                        mathWidgets = mathWidgets.toList(),
                        pageLayout = exportPageLayout,
                        canvasConfig = canvasConfig,
                        pageContents = pageContents.toList(),
                        imageObjects = imageObjects.toList(),
                        noteContentFileStore = noteContentFileStore,
                    )
                }
            },
        )
    }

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
                pdfExportInFlight = true
                pdfExportErrorMessage = null
            },
            onSuccess = {
                Toast.makeText(context, "PDF exported.", Toast.LENGTH_SHORT).show()
                showPdfExportScreen = false
            },
            onError = { errorMessage ->
                pdfExportErrorMessage = errorMessage
            },
            onFinished = {
                pdfExportInFlight = false
                pendingPdfExportOptions = null
            },
        )
    }

    fun openPdfExportScreen() {
        if (pdfExportInFlight) {
            return
        }
        pdfExportController.loadDefaultFileName { fileName ->
            pdfExportDefaultFileName = fileName
            showPdfExportScreen = true
        }
    }

    fun exportPdfWithFilePicker(fileName: String, options: NotePdfExportOptions) {
        if (pdfExportInFlight) {
            return
        }
        pendingPdfExportOptions = options
        pdfExportLauncher.launch(fileName)
    }

    LaunchedEffect(pageLayout) {
        persistCanvasMetrics(pageLayout)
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
        val documentHeightPx = currentDocumentHeightPx()?.coerceAtLeast(0f) ?: 0f
        val contentHeightPx = documentHeightPx * currentScale
        val visibleHeightPx = (maxHeight - topAnchorY).coerceAtLeast(1f)
        val scrollRangePx = (contentHeightPx - visibleHeightPx).coerceAtLeast(0f)
        val scrollProgress = if (scrollRangePx <= 0f) {
            0f
        } else {
            ((topAnchorY - offsetY) / scrollRangePx).coerceIn(0f, 1f)
        }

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
            activeMathPageIndex = currentPageIndex
            selectedMathWidgetIndex = null
            mathSelectionPreviewWidgetIndex = null
            syncMathOverlay()
        }

        fun addNextPage() {
            val layout = pageLayout ?: return
            val currentScale = currentCanvasScale()
            val updatedPageContents = PageLayout.canonicalPageContents(
                pageContents = pageContents.toList(),
                minimumPageCount = layout.pageCount + 1,
                legacyDocumentHeightPx = savedCanvasHeight,
                legacyPageHeightPx = currentPageHeightPx()
            )
            pageContents.clear()
            pageContents.addAll(updatedPageContents)
            val updatedLayout = currentPageLayout() ?: return
            persistCanvasMetrics(updatedLayout)
            selectionMenuVisible = false
            selectionMenuAnchor = null
            val newPageIndex = updatedLayout.pageCount - 1
            val targetOffsetY = topAnchorY - updatedLayout.pageTop(newPageIndex) * currentScale
            val normalizedOffsets = normalizedViewportOffsets(
                proposedOffsetX = offsetX,
                proposedOffsetY = targetOffsetY,
                currentScale = currentScale,
                viewportWidth = maxWidth,
                viewportHeight = maxHeight
            )
            offsetX = normalizedOffsets.x
            offsetY = normalizedOffsets.y
            persistChanges("savePageContents noteId=$noteId") {
                contentRepository.savePageContents(noteId, updatedPageContents)
            }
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

        fun refreshMathOverlay() {
            syncMathOverlay()
        }

        fun setMathSelectionPreview(previewWidgetIndex: Int?) {
            if (mathSelectionPreviewWidgetIndex == previewWidgetIndex) {
                return
            }
            mathSelectionPreviewWidgetIndex = previewWidgetIndex
            mathOverlayViewRef.value?.previewWidgetIndex = previewWidgetIndex
        }

        fun commitMathSelection(updatedRequest: MathEditorRequest) {
            mathEditorRequest = updatedRequest
            mathEditorOperation = updatedRequest.operation
            selectedMathWidgetIndex = updatedRequest.selectedWidgetIndex
            setMathSelectionPreview(null)
            refreshMathOverlay()
        }

        val lowLatencyTouchDispatcher = LowLatencyTouchDispatcher(
            state = canvasUiState,
            isStylusLikeToolType = canvasInputRouter::isStylusLikeToolType,
            isSamsungSpenLike = ::isSamsungSpenLike,
            viewportTransformProvider = { viewportTransformState.value },
            currentCanvasScale = ::currentCanvasScale,
            currentPageLayout = { pageLayout },
            currentDocumentHeightPx = ::currentDocumentHeightPx,
            canvasConfig = { canvasConfig },
            resolvePageSpecForPoint = { point ->
                resolvePageSpecForPoint(
                    pageLayout = pageLayout,
                    documentPoint = point,
                    fallbackPageWidthPx = canvasConfig.dimensions?.width?.toFloat(),
                    fallbackPageHeightPx = currentDocumentHeightPx() ?: canvasConfig.dimensions?.height?.toFloat()
                )
            },
            displayRefreshRate = { displayRefreshRate },
            currentBrush = { currentBrushState.value },
            currentStrokeUnitLengthCm = ::currentStrokeUnitLengthCm,
            selectedToolType = { selectedToolTypeState.value },
            palmRejectionEnabled = { palmRejectionEnabledState.value },
            onTouchNavigationPoints = { event, exclude -> canvasInputRouter.touchNavigationPoints(event, exclude) },
            onUpdateTouchNavigationTracking = { canvasInputRouter.updateTouchNavigationTracking(it) },
            onApplyTouchNavigationGesture = { event ->
                canvasInputRouter.applyTouchNavigationGesture(
                    event = event,
                    currentScale = currentCanvasScale(),
                    minCanvasScale = minCanvasScale,
                    viewportWidth = maxWidth,
                    viewportHeight = maxHeight,
                    normalizeViewportOffsets = { proposedOffsetX, proposedOffsetY, currentScale, viewportWidth, viewportHeight ->
                        normalizedViewportOffsets(
                            proposedOffsetX = proposedOffsetX,
                            proposedOffsetY = proposedOffsetY,
                            currentScale = currentScale,
                            viewportWidth = viewportWidth,
                            viewportHeight = viewportHeight
                        )
                    },
                    setScale = { scale = it },
                    setOffsets = { newOffsetX, newOffsetY ->
                        offsetX = newOffsetX
                        offsetY = newOffsetY
                    }
                )
            },
            commitAndDrainFinishedSdkStrokes = { view, strokes -> commitAndDrainFinishedSdkStrokes(view, strokes) },
            commitOrQueueFinishedStroke = ::commitOrQueueFinishedStroke,
            eraseStrokesAt = { x, y, radius, pageIndex -> eraseStrokesAt(x, y, radius, pageIndex, drawingData, historyController) },
            noteId = noteId,
            contentRepository = contentRepository,
            pendingOperationCount = pendingOperationCount,
            persistChanges = ::persistChanges,
            recordPendingOperation = ::recordPendingOperation,
            compactNow = ::compactNow,
            onActivePointerIdChanged = { activePointerId = it },
            onActivePredictionSessionChanged = { activePredictionSession = it },
            onInProgressInkIdChanged = { inProgressInkId = it },
            onInProgressStrokeIdChanged = { inProgressStrokeId = it },
            onActiveStrokePageIndexChanged = { activeStrokePageIndex = it },
            onActiveStrokePageBoundsChanged = { activeStrokePageBounds = it },
            onActiveStrokeEventToDocumentMatrixChanged = { activeStrokeEventToDocumentMatrix = it },
            onInProgressOverlayVisibleChanged = { inProgressOverlayVisible = it },
            onCursorPositionChanged = { cursorPosition = it },
            onIsEraserActiveChanged = { isEraserActive = it },
            onRefreshInProgressOverlayVisibility = ::refreshInProgressOverlayVisibility,
            onLowLatencyHostRender = { lowLatencyHostRef.value?.render() },
            inProgressInkBrushes = inProgressInkBrushes,
            committedInkIds = committedInkIds,
            pendingStrokesByInkId = pendingStrokesByInkId,
            pendingFinishedInkIds = pendingFinishedInkIds,
            inkBackend = inkBackend,
        )

    Box(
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
                    cancelViewportFling = ::cancelViewportFling,
                    normalizedViewportOffsets = { proposedOffsetX, proposedOffsetY, currentScale, viewportWidth, viewportHeight ->
                        normalizedViewportOffsets(
                            proposedOffsetX = proposedOffsetX,
                            proposedOffsetY = proposedOffsetY,
                            currentScale = currentScale,
                            viewportWidth = viewportWidth,
                            viewportHeight = viewportHeight,
                        )
                    },
                    startViewportFling = { velocityX, velocityY, viewportWidth, viewportHeight ->
                        startViewportFling(velocityX, velocityY, viewportWidth, viewportHeight)
                    },
                    cancelHistoryPrefetch = ::cancelHistoryPrefetch,
                    scheduleHistoryPrefetch = ::scheduleHistoryPrefetch,
                    setTransforming = { isTransforming = it },
                    setHistoryCanvasInteracting = { historyCanvasViewRef.value?.setInteracting(it) },
                    canStartViewportFling = { canvasDimensions != null && pageLayout != null },
                )
            },
        contentAlignment = Alignment.TopStart
    ) {

        CanvasSurfaceLayer {
                AndroidView(
                    modifier = drawingSurfaceModifier.pointerInteropFilter { false },
                    factory = { ctx ->
                        MathOverlayView(ctx).apply {
                            setBackgroundColor(Color.TRANSPARENT)
                            isClickable = false
                            isFocusable = false
                            isFocusableInTouchMode = false
                            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            mathOverlayViewRef.value = this
                        }
                    },
                    update = { view ->
                        val mathOverlayVisible = mathModeEnabledState.value || showMathEditorState.value || currentMathPageWidgets().isNotEmpty() || mathSelectionPreviewWidgetIndex != null
                        view.visibility = if (mathOverlayVisible) android.view.View.VISIBLE else android.view.View.INVISIBLE
                        view.scaleX = 1f
                        view.scaleY = 1f
                        view.translationX = 0f
                        view.translationY = 0f
                        view.pivotX = 0f
                        view.pivotY = 0f
                        view.viewportTransform = viewportTransform
                        view.viewportRect = viewportRect
                        view.mathWidgets = currentMathPageWidgets()
                         view.selectedWidgetIndex = selectedMathWidgetIndex
                        view.previewWidgetIndex = mathSelectionPreviewWidgetIndex
                        view.showAnchors = mathModeEnabledState.value
                        if (!isTransforming) {
                            view.invalidate()
                        }
                    }
                )

                AndroidView(
                    modifier = historySurfaceModifier,
                    factory = { ctx ->
                        HistoryCanvasView(ctx).apply {
                            initData(drawingData)
                            this.canvasConfig = canvasConfig
                            this.canvasDimensions = canvasDimensions
                            this.viewportRect = viewportRect
                            this.pageLayout = pageLayout
                            this.pageGapPx = canvasPageGapPx
                        this.noteId = noteId
                        this.pageContents = pageContents.toList()
                        this.imageObjects = imageObjects.toList()
                        this.noteContentFileStore = noteContentFileStore
                            historyCanvasViewRef.value = this
                        }
                    },
                    update = { view ->
                        view.scaleX = 1f
                        view.scaleY = 1f
                        view.translationX = 0f
                        view.translationY = 0f
                        view.pivotX = 0f
                        view.pivotY = 0f
                        view.setViewportTransform(viewportTransform)
                        view.setRenderScaleBucket(viewportTransform.safeScale)

                        view.canvasConfig = canvasConfig
                        view.canvasDimensions = canvasDimensions
                        view.viewportRect = viewportRect
                        view.pageLayout = pageLayout
                        view.pageGapPx = canvasPageGapPx
                        view.noteId = noteId
                        view.pageContents = pageContents.toList()
                        view.imageObjects = imageObjects.toList()
                        view.noteContentFileStore = noteContentFileStore

                        if (appliedLoadVersion != loadVersion) {
                            appliedLoadVersion = loadVersion
                            view.rebuildHistory()
                        } else if (!isTransforming) {
                            view.invalidate()
                        }
                        view.onRenderedStrokeIds = { renderedStrokeIds ->
                            onHistoryStrokeIdsRendered(renderedStrokeIds)
                        }
                    }
                )

                if (useAndroidxInkBackend) {
                    AndroidView(
                        modifier = drawingSurfaceModifier,
                        factory = { ctx ->
                            LowLatencyInProgressStrokesHost(ctx).apply {
                                val inkView = inProgressView
                                inkBackend.prepareInProgressView(inkView, displayPredictionProfile.handoffDebounceMs)

                                inkView.addFinishedStrokesListener(object : InProgressStrokesFinishedListener {
                                    override fun onStrokesFinished(strokes: Map<InProgressStrokeId, InkStroke>) {
                                        logCanvasDebug { "onStrokesFinished: count=${strokes.size}" }
                                        if (strokes.isNotEmpty()) {
                                            commitAndDrainFinishedSdkStrokes(inkView, strokes)
                                        }
                                    }
                                })

                                // Removed requestUnbufferedDispatch: It bypasses Compose pointer transformations, causing desync with graphicsLayer panning bounds. Compose fully handles scaling mapped hits now.
                                inProgressViewRef.value = inkView
                                lowLatencyHostRef.value = this

                                inkView.setOnTouchListener { _, rawEvent ->
                                    lowLatencyTouchDispatcher.onTouch(inkView, rawEvent, activePointerId)
                                }
                            }
                        },
                        update = { host ->
                            val inProgressView = host.inProgressView
                            val screenClipRect = inProgressStrokeClipBounds?.toScreenClipBounds(viewportTransform)
                            val inProgressMaskPath = screenClipRect.toInProgressStrokeMaskPath(
                                host.width,
                                host.height
                            )
                            inProgressView.scaleX = 1f
                            inProgressView.scaleY = 1f
                            inProgressView.translationX = 0f
                            inProgressView.translationY = 0f
                            inProgressView.pivotX = 0f
                            inProgressView.pivotY = 0f

                            drainFinishedInkCleanupQueue(inProgressView)
                            host.setClipRect(screenClipRect)
                            inProgressView.clipBounds = screenClipRect
                            inProgressView.maskPath = inProgressMaskPath

                            val shouldBeVisible = inProgressOverlayVisible && !isTransforming
                            host.visibility = android.view.View.VISIBLE
                            host.alpha = if (shouldBeVisible) 1f else 0f
                            inProgressView.visibility = android.view.View.VISIBLE
                        }
                    )
                }

                AndroidView(
                    modifier = if (selectedToolType == ToolType.LASSO) {
                        drawingSurfaceModifier.pointerInteropFilter { event ->
                            val pointerIndex = when (event.actionMasked) {
                                MotionEvent.ACTION_MOVE -> if (activePointerId != -1) event.findPointerIndex(activePointerId) else event.actionIndex
                                else -> event.actionIndex
                            }
                             if (canvasInputRouter.isAllowedLassoInput(event, pointerIndex, selectedToolTypeState.value == ToolType.LASSO, palmRejectionEnabledState.value, ::isSamsungSpenLike)) {
                                selectionOverlayLongPressDetector?.onTouchEvent(event)
                                canvasInputRouter.handleLassoTouchEvent(
                                    event = event,
                                    activePointerId = activePointerId,
                                    selectedToolIsLasso = selectedToolTypeState.value == ToolType.LASSO,
                                    palmRejectionEnabled = palmRejectionEnabledState.value,
                                    isSamsungSpenLike = ::isSamsungSpenLike,
                                    currentScale = currentCanvasScale(),
                                    screenToDocument = { point -> viewportTransform.screenToDocument(point) },
                                    resolvePageIndexForPoint = { point ->
                                        resolvePageSpecForPoint(
                                            pageLayout = currentPageLayout(),
                                            documentPoint = point,
                                            fallbackPageWidthPx = canvasConfig.dimensions?.width?.toFloat(),
                                            fallbackPageHeightPx = currentDocumentHeightPx() ?: canvasConfig.dimensions?.height?.toFloat(),
                                        )?.index
                                    },
                                    hitSelectionHandle = ::hitTestSelectionTouchHandle,
                                    hitImageObject = { point -> hitTestImageObject(imageObjects.toList(), currentPageLayout(), point) },
                                    onRequestDisallowIntercept = { disallow ->
                                        selectionOverlayViewRef.value?.parent?.requestDisallowInterceptTouchEvent(disallow)
                                    },
                                    onSetActivePointerId = { activePointerId = it },
                                    onBeginSelectionMoveOrTransform = ::beginSelectionMoveOrTransform,
                                    onSelectImageObject = { image -> selectImageObject(image, showMenu = true) },
                                    onBeginNewLasso = ::beginNewLasso,
                                    onTransformingMove = { movePoint ->
                                        val gestureStart = selectionController.gestureStart ?: return@handleLassoTouchEvent
                                        if (selectedImageObjectId != null) {
                                            val startImage = imageTransformStartObject
                                            if (startImage != null) {
                                                val imageTransform = computeSelectionTransform(gestureStart, movePoint)
                                                val updatedImage = transformImageObject(
                                                    imageObject = startImage,
                                                    startBounds = gestureStart.bounds,
                                                    transform = imageTransform,
                                                    pageLayout = currentPageLayout()
                                                )
                                                replaceImageObject(updatedImage)
                                                selectionController.selectionBounds = imageObjectSelectionBounds(updatedImage, currentPageLayout())
                                                selectionController.transform = SelectionTransform()
                                                historyCanvasViewRef.value?.rebuildHistory()
                                            }
                                        } else {
                                            selectionController.transform = computeSelectionTransform(gestureStart, movePoint)
                                        }
                                        refreshSelectionOverlay(previewVisible = selectedImageObjectId == null, isLassoTool = selectedToolType == ToolType.LASSO)
                                    },
                                    onFinalizeLassoSelection = ::finalizeLassoSelection,
                                    onCommitSelectionTransform = ::commitSelectionTransform,
                                    onClearSelectionUi = ::clearSelectionUi,
                                    onCancelSelectionTransform = ::cancelSelectionTransform,
                                    onClearActiveLassoPageIndex = { activeLassoPageIndex = null },
                                    selectionHandleTouchRadiusPx = selectionHandleTouchRadiusPx,
                                )
                            } else {
                                false
                            }
                        }
                    } else {
                        drawingSurfaceModifier
                    },
                    factory = { ctx ->
                        SelectionOverlayView(ctx).apply {
                            setBackgroundColor(Color.TRANSPARENT)
                            visibility = android.view.View.GONE
                            isClickable = true
                            isFocusable = false
                            isFocusableInTouchMode = false
                            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            onLassoTouchEvent = { event ->
                                 selectionOverlayLongPressDetector?.onTouchEvent(event)
                                 canvasInputRouter.handleLassoTouchEvent(
                                     event = event,
                                     activePointerId = activePointerId,
                                     selectedToolIsLasso = selectedToolTypeState.value == ToolType.LASSO,
                                     palmRejectionEnabled = palmRejectionEnabledState.value,
                                     isSamsungSpenLike = ::isSamsungSpenLike,
                                     currentScale = currentCanvasScale(),
                                     screenToDocument = { point -> viewportTransform.screenToDocument(point) },
                                     resolvePageIndexForPoint = { point ->
                                         resolvePageSpecForPoint(
                                             pageLayout = currentPageLayout(),
                                             documentPoint = point,
                                             fallbackPageWidthPx = canvasConfig.dimensions?.width?.toFloat(),
                                             fallbackPageHeightPx = currentDocumentHeightPx() ?: canvasConfig.dimensions?.height?.toFloat(),
                                         )?.index
                                     },
                                     hitSelectionHandle = ::hitTestSelectionTouchHandle,
                                     hitImageObject = { point -> hitTestImageObject(imageObjects.toList(), currentPageLayout(), point) },
                                     onRequestDisallowIntercept = { disallow ->
                                         selectionOverlayViewRef.value?.parent?.requestDisallowInterceptTouchEvent(disallow)
                                     },
                                     onSetActivePointerId = { activePointerId = it },
                                     onBeginSelectionMoveOrTransform = ::beginSelectionMoveOrTransform,
                                     onSelectImageObject = { image -> selectImageObject(image, showMenu = true) },
                                     onBeginNewLasso = ::beginNewLasso,
                                     onTransformingMove = { movePoint ->
                                         val gestureStart = selectionController.gestureStart ?: return@handleLassoTouchEvent
                                         if (selectedImageObjectId != null) {
                                             val startImage = imageTransformStartObject
                                             if (startImage != null) {
                                                 val imageTransform = computeSelectionTransform(gestureStart, movePoint)
                                                 val updatedImage = transformImageObject(
                                                     imageObject = startImage,
                                                     startBounds = gestureStart.bounds,
                                                     transform = imageTransform,
                                                     pageLayout = currentPageLayout()
                                                 )
                                                 replaceImageObject(updatedImage)
                                                 selectionController.selectionBounds = imageObjectSelectionBounds(updatedImage, currentPageLayout())
                                                 selectionController.transform = SelectionTransform()
                                                 historyCanvasViewRef.value?.rebuildHistory()
                                             }
                                         } else {
                                             selectionController.transform = computeSelectionTransform(gestureStart, movePoint)
                                         }
                                         refreshSelectionOverlay(previewVisible = selectedImageObjectId == null, isLassoTool = selectedToolType == ToolType.LASSO)
                                     },
                                     onFinalizeLassoSelection = ::finalizeLassoSelection,
                                     onCommitSelectionTransform = ::commitSelectionTransform,
                                     onClearSelectionUi = ::clearSelectionUi,
                                     onCancelSelectionTransform = ::cancelSelectionTransform,
                                     onClearActiveLassoPageIndex = { activeLassoPageIndex = null },
                                     selectionHandleTouchRadiusPx = selectionHandleTouchRadiusPx,
                                 )
                             }
                            selectionOverlayLongPressDetector = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
                                override fun onDown(e: MotionEvent): Boolean {
                                    return true
                                }
                                 override fun onLongPress(e: MotionEvent) {
                                     if (selectedToolTypeState.value != ToolType.LASSO) {
                                         return
                                     }
                                     if (selectionController.mode == SelectionMode.TRANSFORMING) {
                                         return
                                     }
                                      if (strokeSelectionState.clipboardStrokeData.isEmpty()) {
                                          return
                                      }
                                     pasteSelectionAt(viewportTransformState.value.screenToDocument(Offset(e.x, e.y)))
                                 }
                             })
                             selectionOverlayViewRef.value = this
                         }

                    },
                    update = { overlayView ->
                        overlayView.scaleX = 1f
                        overlayView.scaleY = 1f
                        overlayView.translationX = 0f
                        overlayView.translationY = 0f
                        overlayView.pivotX = 0f
                        overlayView.pivotY = 0f
                        overlayView.isClickable = selectedToolType == ToolType.LASSO
                        overlayView.bringToFront()
                        overlayView.setViewportTransform(viewportTransform)
        refreshSelectionOverlay(previewVisible = selectionController.mode == SelectionMode.TRANSFORMING, isLassoTool = selectedToolType == ToolType.LASSO)

                    }
                )
        }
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
            onCutSelection = ::cutSelection,
            onCopySelection = ::copySelection,
            onDeleteSelection = { deleteSelection() },
            fastScrollVisible = fastScrollVisible,
            scrollProgress = scrollProgress,
            onFastScrollDragStateChange = { dragging ->
                fastScrollDragging = dragging
                if (dragging) {
                    cancelViewportFling()
                }
                historyCanvasViewRef.value?.setInteracting(dragging)
            },
            onFastScrollProgressChange = { progress ->
                if (scrollRangePx > 0f) {
                    val targetOffsetY = topAnchorY - (progress.coerceIn(0f, 1f) * scrollRangePx)
                    val normalizedOffsets = normalizedViewportOffsets(
                        proposedOffsetX = offsetX,
                        proposedOffsetY = targetOffsetY,
                        currentScale = currentScale,
                        viewportWidth = maxWidth,
                        viewportHeight = maxHeight
                    )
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
                val layout = pageLayout
                if (layout != null) {
                    val targetOffsetY = topAnchorY - layout.pageTop(index) * currentScale
                    val normalizedOffsets = normalizedViewportOffsets(
                        proposedOffsetX = offsetX,
                        proposedOffsetY = targetOffsetY,
                        currentScale = currentScale,
                        viewportWidth = maxWidth,
                        viewportHeight = maxHeight
                    )
                    offsetX = normalizedOffsets.x
                    offsetY = normalizedOffsets.y
                    sidebarVisible = false
                }
            },
        )

        val canvasController = rememberCanvasController(
            toolbarConfig = toolbarConfig,
            currentPageIndex = currentPageIndex,
            pageCount = pageCount,
            pageLayoutProvider = { pageLayout },
            onToolbarConfigChange = { newConfig ->
                scope.launch {
                    appPreferences.setToolbarConfig(newConfig)
                }
            },
            onToolbarBoundsChange = { bounds -> toolbarBoundsPx = bounds },
            onActiveMenuToolChange = { activeMenuTool = it },
            onSelectedToolTypeChange = { selectedToolType = it },
            onShapesModeEnabled = { shapesModeEnabled = true },
            onSelectedPenPresetIdChange = { selectedPenPresetId = it },
            onSelectedHighlighterPresetIdChange = { selectedHighlighterPresetId = it },
            onEraserSizeChange = { eraserSize = it },
            onPdfImportInsertionPointChange = { pdfImportInsertionPoint = it },
            onSetPdfImportDialogVisible = { showPdfImportDialog = it },
            onChoosePdfImport = {
                showPdfImportDialog = false
                pdfImportErrorMessage = null
                pdfImportLauncher.launch(arrayOf("application/pdf"))
            },
            onNavigateToMathPage = onNavigateToMathPage,
            onOpenMathEditor = ::openMathEditor,
            onSelectedShapeModeChange = { selectedShapeMode = it },
            onFlushPendingShapeStrokesForModeChange = { flushPendingShapeStrokes("shape-mode-changed") },
            onUndo = ::performUndo,
            onRedo = ::performRedo,
            onAddPage = ::addNextPage,
            onImportImageError = { imageImportErrorMessage = it },
            onLaunchImageImport = {
                val targetPageSpec = pageLayout?.pageSpec(currentPageIndex)
                if (targetPageSpec == null) {
                    imageImportErrorMessage = "Unable to resolve current page."
                } else {
                    imageImportAnchorPageIndex = targetPageSpec.index
                    imageImportAnchorPageWidth = targetPageSpec.widthPx
                    imageImportAnchorPageHeight = targetPageSpec.heightPx
                    imageImportLauncher.launch(arrayOf("image/*"))
                }
            },
            onOpenPdfExport = ::openPdfExportScreen,
            onDismissPdfExportScreen = {
                if (!pdfExportInFlight) {
                    showPdfExportScreen = false
                }
            },
            onConfirmPdfExport = ::exportPdfWithFilePicker,
            onDismissPdfImportError = { pdfImportErrorMessage = null },
            onDismissImageImportError = { imageImportErrorMessage = null },
            onDismissPdfExportError = { pdfExportErrorMessage = null },
            onDismissMathEditor = {
                showMathEditor = false
                mathModeEnabled = false
                stylusPointPreviewPinned = false
                setMathSelectionPreview(null)
            },
            onMathEditorRequestChange = { newRequest ->
                val selectionChanged = newRequest.selectionChangedComparedTo(mathEditorRequest)
                val supportsPinnedPointHover =
                    newRequest.operation == MathEditorOperation.POINT &&
                        newRequest.pointMode in setOf(MathPointDefinitionMode.COORDINATE, MathPointDefinitionMode.INTEGER)
                if (!supportsPinnedPointHover) {
                    stylusPointPreviewPinned = false
                }
                mathEditorRequest = newRequest
                mathEditorOperation = newRequest.operation
                selectedMathWidgetIndex = newRequest.selectedWidgetIndex
                if (selectionChanged) {
                    setMathSelectionPreview(null)
                    refreshMathOverlay()
                }
            },
            onCreateMathWidgets = { newWidgets ->
                addMathWidgets(newWidgets)
                setMathSelectionPreview(null)
                refreshMathOverlay()
            },
            onRenameSelectedWidget = { newLabel ->
                selectedMathWidgetIndex?.let { index ->
                    updateMathWidget(index) { widget -> widget.copy(label = newLabel) }
                }
            },
        )

        CanvasToolbarLayer(
            toolbarConfig = toolbarConfig,
            onToolbarPositionChanged = canvasController.toolbarActions.onToolbarPositionChanged,
            onToolbarBoundsChanged = canvasController.toolbarActions.onToolbarBoundsChanged,
            selectedToolType = selectedToolType,
            activeMenuTool = activeMenuTool,
            onActiveMenuToolChange = canvasController.toolbarActions.onActiveMenuToolChange,
            onSelectedToolTypeChange = canvasController.toolbarActions.onSelectedToolTypeChange,
            onShapesModeEnabled = canvasController.toolbarActions.onShapesModeEnabled,
            selectedPenPresetId = selectedPenPresetId,
            onSelectedPenPresetIdChange = canvasController.toolbarActions.onSelectedPenPresetIdChange,
            selectedHighlighterPresetId = selectedHighlighterPresetId,
            onSelectedHighlighterPresetIdChange = canvasController.toolbarActions.onSelectedHighlighterPresetIdChange,
            penPreset1 = penPreset1,
            penPreset2 = penPreset2,
            pencilPreset = pencilPreset,
            highlighterPreset1 = highlighterPreset1,
            highlighterPreset2 = highlighterPreset2,
            eraserSize = eraserSize,
            onEraserSizeChange = canvasController.toolbarActions.onEraserSizeChange,
            pdfImportInFlight = pdfImportInFlight,
            onOpenPdfImport = canvasController.toolbarActions.onOpenPdfImport,
            onNavigateToMathPage = canvasController.toolbarActions.onNavigateToMathPage,
            onOpenMathEditor = canvasController.toolbarActions.onOpenMathEditor,
            selectedShapeMode = selectedShapeMode,
            onSelectedShapeModeChange = canvasController.toolbarActions.onSelectedShapeModeChange,
            onFlushPendingShapeStrokesForModeChange = canvasController.toolbarActions.onFlushPendingShapeStrokesForModeChange,
            onUndo = canvasController.toolbarActions.onUndo,
            onRedo = canvasController.toolbarActions.onRedo,
            onAddPage = canvasController.toolbarActions.onAddPage,
            imageImportInFlight = imageImportInFlight,
            onImportImage = canvasController.toolbarActions.onImportImage,
            pdfExportInFlight = pdfExportInFlight,
            onOpenPdfExport = canvasController.toolbarActions.onOpenPdfExport,
        )

        CanvasDialogs(
            showPdfImportDialog = showPdfImportDialog,
            pdfImportAnchorPageIndex = pdfImportAnchorPageIndex,
            pdfImportAnchorPageCount = pdfImportAnchorPageCount,
            pdfImportInsertionPoint = pdfImportInsertionPoint,
            onPdfImportInsertionPointChange = canvasController.dialogActions.onPdfImportInsertionPointChange,
            onDismissPdfImportDialog = canvasController.dialogActions.onDismissPdfImportDialog,
            onChoosePdfImport = canvasController.dialogActions.onChoosePdfImport,
            showPdfExportScreen = showPdfExportScreen,
            pageLayout = pageLayout,
            noteId = noteId,
            pdfExportDefaultFileName = pdfExportDefaultFileName,
            drawingData = drawingData,
            canvasConfig = canvasConfig,
            pageContents = pageContents.toList(),
            imageObjects = imageObjects.toList(),
            noteContentFileStore = noteContentFileStore,
            pdfExportInFlight = pdfExportInFlight,
            onDismissPdfExportScreen = canvasController.dialogActions.onDismissPdfExportScreen,
            onConfirmPdfExport = canvasController.dialogActions.onConfirmPdfExport,
            pdfImportErrorMessage = pdfImportErrorMessage,
            onDismissPdfImportError = canvasController.dialogActions.onDismissPdfImportError,
            imageImportErrorMessage = imageImportErrorMessage,
            onDismissImageImportError = canvasController.dialogActions.onDismissImageImportError,
            pdfExportErrorMessage = pdfExportErrorMessage,
            onDismissPdfExportError = canvasController.dialogActions.onDismissPdfExportError,
            showMathEditor = showMathEditor,
            mathEditorRequest = mathEditorRequest,
            currentMathPageWidgets = currentMathPageWidgets(),
            activeMathPageIndex = activeMathPageIndex,
            onDismissMathEditor = canvasController.dialogActions.onDismissMathEditor,
            onMathEditorRequestChange = canvasController.dialogActions.onMathEditorRequestChange,
            onCreateMathWidgets = canvasController.dialogActions.onCreateMathWidgets,
            onRenameSelectedWidget = canvasController.dialogActions.onRenameSelectedWidget,
        )
    }
}
}
