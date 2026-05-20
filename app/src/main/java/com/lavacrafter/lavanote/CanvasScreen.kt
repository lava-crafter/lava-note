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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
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
import androidx.compose.ui.input.pointer.util.VelocityTracker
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
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.CanvasPersistenceController
import com.lavacrafter.notes.canvas.rememberCanvasUiState
import com.lavacrafter.notes.canvas.rememberCanvasViewRefs
import com.lavacrafter.notes.canvas.selection.ImageSelectionController
import com.lavacrafter.notes.canvas.selection.SelectionSessionController
import com.lavacrafter.notes.canvas.page.resolvePageSpecForPoint
import com.lavacrafter.notes.canvas.page.resolveStrokePageIndex
import com.lavacrafter.notes.canvas.pdf.defaultPdfExportFileName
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


private const val ENABLE_VERBOSE_TOUCH_LOGS = false

private inline fun logCanvasDebug(tag: String = "CanvasScreen", message: () -> String) {
    if (ENABLE_VERBOSE_TOUCH_LOGS) {
        android.util.Log.d(tag, message())
    }
}

internal class LowLatencyInProgressStrokesHost(context: Context) : android.widget.FrameLayout(context) {
    private var lastClipRect: Rect? = null

    val inProgressView: InProgressStrokesView = InProgressStrokesView(context).apply {
        setBackgroundColor(Color.TRANSPARENT)
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    init {
        clipChildren = false
        clipToPadding = false
        addView(inProgressView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        inProgressView.eagerInit()
    }

    fun setClipRect(value: Rect?) {
        if (lastClipRect != value) {
            lastClipRect = value?.let { Rect(it) }
            inProgressView.requestHandoff()
        }
    }

    fun render() {
        inProgressView.requestHandoff()
    }
}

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

private fun selectionMenuAnchorForBounds(
    bounds: SelectionBounds?,
    transform: SelectionTransform,
    viewportTransform: CanvasViewportTransform
): Offset? {
    val currentBounds = bounds ?: return null
    val handlePositions = selectionHandlePositions(currentBounds, transform, 34f / viewportTransform.safeScale)
    return viewportTransform.documentToScreen(handlePositions.topRight)
}

private fun imageObjectSelectionBounds(imageObject: ImageObjectData, pageLayout: PageLayout?): SelectionBounds? {
    val pageTop = pageLayout?.pageTop(imageObject.pageIndex) ?: 0f
    val bounds = imageObject.documentBounds(pageTop)
    if (bounds.width() <= 0f || bounds.height() <= 0f) {
        return null
    }
    return SelectionBounds(bounds.left, bounds.top, bounds.right, bounds.bottom)
}

private fun hitTestImageObject(
    imageObjects: List<ImageObjectData>,
    pageLayout: PageLayout?,
    point: Offset
): ImageObjectData? {
    return imageObjects.asReversed().firstOrNull { imageObject ->
        imageObjectSelectionBounds(imageObject, pageLayout)?.toRectF()?.contains(point.x, point.y) == true
    }
}

private fun isImageTransformHandle(handle: SelectionHandle): Boolean {
    return handle == SelectionHandle.MOVE ||
        handle == SelectionHandle.TOP_LEFT ||
        handle == SelectionHandle.TOP_RIGHT ||
        handle == SelectionHandle.BOTTOM_RIGHT ||
        handle == SelectionHandle.BOTTOM_LEFT
}

private fun transformImageObject(
    imageObject: ImageObjectData,
    startBounds: SelectionBounds,
    transform: SelectionTransform,
    pageLayout: PageLayout?
): ImageObjectData {
    val matrix = buildSelectionMatrix(startBounds, transform)
    val points = floatArrayOf(
        startBounds.left, startBounds.top,
        startBounds.right, startBounds.top,
        startBounds.right, startBounds.bottom,
        startBounds.left, startBounds.bottom,
    )
    matrix.mapPoints(points)
    var left = points[0]
    var top = points[1]
    var right = points[0]
    var bottom = points[1]
    var index = 2
    while (index < points.size) {
        val x = points[index]
        val y = points[index + 1]
        left = minOf(left, x)
        top = minOf(top, y)
        right = maxOf(right, x)
        bottom = maxOf(bottom, y)
        index += 2
    }
    val width = (right - left).coerceAtLeast(16f)
    val height = (bottom - top).coerceAtLeast(16f)
    val center = Offset(left + width * 0.5f, top + height * 0.5f)
    val targetPage = pageLayout?.pageSpecForCanvasY(center.y)
    val targetPageIndex = targetPage?.index ?: imageObject.pageIndex
    val pageTop = targetPage?.topPx ?: pageLayout?.pageTop(targetPageIndex) ?: 0f
    return imageObject.copy(
        pageIndex = targetPageIndex,
        xOnPage = left,
        yOnPage = top - pageTop,
        width = width,
        height = height,
    )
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
    val viewportScroller = remember(context.applicationContext) { OverScroller(context.applicationContext) }
    val canvasConfig = defaultCanvasConfig
    val toolbarHeightDp = 45.dp
    val toolbarHeightPx = with(density) { toolbarHeightDp.toPx() }
    val canvasTopGapPx = with(density) { 12.dp.toPx() }
    val canvasPageGapPx = with(density) { 18.dp.toPx() }
    val selectionHandleTouchRadiusPx = with(density) { 48.dp.toPx() }
    val mathHitRadiusPx = with(density) { 40.dp.toPx() }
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
        if (uri == null) {
            return@rememberLauncherForActivityResult
        }

        val insertionPageIndex = resolvePdfImportInsertAtPageIndex(
            insertionPoint = pdfImportInsertionPoint,
            currentPageIndex = pdfImportAnchorPageIndex,
            pageCount = pdfImportAnchorPageCount,
        )

        scope.launch {
            pdfImportInFlight = true
            pdfImportErrorMessage = null
            try {
                val result = withContext(Dispatchers.IO) {
                    contentRepository.importPdf(
                        noteId = noteId,
                        sourceUri = uri,
                        insertAtPageIndex = insertionPageIndex,
                    )
                }
                pdfImportRefreshToken += 1
                val successMessage = if (result?.insertedPageCount ?: 0 > 0) {
                    "Imported ${result?.insertedPageCount ?: 0} PDF page(s) starting at page ${result?.insertedPageStart ?: 0 + 1}."
                } else {
                    "PDF import completed."
                }
                Toast.makeText(context, successMessage, Toast.LENGTH_SHORT).show()
            } catch (throwable: Throwable) {
                if (throwable is java.util.concurrent.CancellationException) {
                    throw throwable
                }
                pdfImportErrorMessage = throwable.message?.takeIf { it.isNotBlank() }
                    ?: "Unable to import PDF."
            } finally {
                pdfImportInFlight = false
            }
        }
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

    val mathTouchRouter = remember(noteId, mathHitRadiusPx) {
        MathTouchRouter(
            widgetsProvider = { currentMathPageWidgets() },
            updateWidget = { pageLocalIndex, updater ->
                updateMathWidget(pageLocalIndex, updater)
            },
            screenToDocument = { x, y -> Offset(x, y) },
            hitRadiusPx = mathHitRadiusPx,
            displayScaleProvider = { if (scale < 0f) 1f else scale },
            onWidgetsChanged = { changedWidgetIds ->
                val didRebuild = rebuildDependentMathWidgets(mathWidgets, changedWidgetIds)
                changedWidgetIds.firstOrNull()?.let { changedWidgetId ->
                    selectedMathWidgetIndex = currentMathPageWidgets().indexOfFirst { it.id == changedWidgetId }.takeIf { it >= 0 }
                }
                syncMathOverlay()
                if (didRebuild) {
                    persistChanges("saveMathWidgets noteId=$noteId") {
                        val previewPath = contentRepository.saveMathWidgets(noteId, mathWidgets.toList())
                        onPreviewPathUpdated(previewPath)
                    }
                }
            },
            onDragFinished = {
                syncMathOverlay()
                persistMathWidgets()
            },
            onFocusedWidgetChanged = { focusedIndex ->
                selectedMathWidgetIndex = focusedIndex
                mathOverlayViewRef.value?.selectedWidgetIndex = focusedIndex
            }
        )
    }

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
        return selectionSessionController.selectedStrokesSnapshot()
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

    fun selectedImageObject(): ImageObjectData? {
        return imageSelectionController.selectedImageObject(selectedImageObjectId)
    }

    fun selectImageObject(imageObject: ImageObjectData, showMenu: Boolean = false) {
        val bounds = imageObjectSelectionBounds(imageObject, currentPageLayout()) ?: return
        strokeSelectionState.clearSelectedStrokes()
        selectedImageObjectId = imageObject.id
        imageTransformStartObject = null
        selectionController.setSelection(bounds)
        historyCanvasViewRef.value?.hiddenStrokeIds = emptySet()
        refreshSelectionOverlay(previewVisible = false, isLassoTool = selectedToolType == ToolType.LASSO)
        if (showMenu) {
            selectionMenuAnchor = selectionMenuAnchorForBounds(bounds, selectionController.transform, viewportTransform)
            selectionMenuVisible = selectionMenuAnchor != null
        }
    }

    val imageImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) {
            return@rememberLauncherForActivityResult
        }

        scope.launch {
            imageImportInFlight = true
            imageImportErrorMessage = null
            try {
                val result = withContext(Dispatchers.IO) {
                    contentRepository.importImage(
                        noteId = noteId,
                        sourceUri = uri,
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
        selectionController.clearSelection()
        strokeSelectionState.clearSelectedStrokes()
        strokeSelectionState.clearSelectedStrokes()
        selectedImageObjectId = null
        imageTransformStartObject = null
        selectionMenuVisible = false
        selectionMenuAnchor = null
        historyCanvasViewRef.value?.hiddenStrokeIds = emptySet()
        selectionOverlayViewRef.value?.clearSelection()
        activeLassoPageIndex = null
    }

    fun keepSelectionVisible() {
        selectionMenuVisible = false
        selectionMenuAnchor = null
        refreshSelectionOverlay(previewVisible = selectionController.mode == SelectionMode.TRANSFORMING, isLassoTool = selectedToolType == ToolType.LASSO)
    }


    fun rebuildSelectionFromCurrentStrokes(showMenu: Boolean = false) {
        val selectedIds = strokeSelectionState.selectedStrokeIds.toList()
        if (selectedIds.isEmpty()) {
            clearSelectionUi()
            return
        }

        val selectedStrokes = selectedStrokesSnapshot()
        val bounds = selectionBoundsFromStrokes(selectedStrokes)
        if (selectedStrokes.isEmpty() || bounds == null) {
            clearSelectionUi()
            return
        }

        strokeSelectionState.setSelectedStrokeIds(selectedIds)
        selectionController.setSelection(bounds)
        historyCanvasViewRef.value?.hiddenStrokeIds = if (selectionController.mode == SelectionMode.TRANSFORMING) selectedIds.toSet() else emptySet()
        refreshSelectionOverlay(previewVisible = selectionController.mode == SelectionMode.TRANSFORMING, isLassoTool = selectedToolTypeState.value == ToolType.LASSO)

        if (showMenu) {
            selectionMenuAnchor = selectionMenuAnchorForBounds(bounds, selectionController.transform, viewportTransform)
            selectionMenuVisible = true
        }
    }

    fun openSelectionMenu() {
        selectionMenuAnchor = selectionMenuAnchorForBounds(
            selectionController.selectionBounds,
            selectionController.transform,
            viewportTransform
        )
        selectionMenuVisible = selectionMenuAnchor != null
    }

    fun persistSelectionMutation(removedIds: List<Int> = emptyList(), addedStrokes: List<Stroke> = emptyList()) {
        if (removedIds.isEmpty() && addedStrokes.isEmpty()) {
            return
        }
        persistChanges("selection mutation noteId=$noteId") {
            if (removedIds.isNotEmpty()) {
                contentRepository.appendRemoveMany(noteId, removedIds)
                recordPendingOperation()
            }
            for (stroke in addedStrokes) {
                contentRepository.appendAdd(noteId, stroke)
                recordPendingOperation()
            }
            if (pendingOperationCount.get() >= 50) {
                compactNow()
            }
        }
    }

    fun pasteSelectionAt(anchorDocument: Offset): Boolean {
        val layout = currentPageLayout()
        val targetPageSpec = resolvePageSpecForPoint(
            pageLayout = layout,
            documentPoint = anchorDocument,
            fallbackPageWidthPx = canvasConfig.dimensions?.width?.toFloat(),
            fallbackPageHeightPx = currentDocumentHeightPx() ?: canvasConfig.dimensions?.height?.toFloat()
        ) ?: return false
        clearSelectionUi()
        val pastedSelection = selectionSessionController.pasteSelectionAt(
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
        ) ?: return false
        persistSelectionMutation(addedStrokes = pastedSelection.pastedStrokes)
        historyCanvasViewRef.value?.hiddenStrokeIds = emptySet()
        historyCanvasViewRef.value?.rebuildHistory()
        refreshSelectionOverlay(previewVisible = false, isLassoTool = selectedToolType == ToolType.LASSO)
        openSelectionMenu()
        return true
    }

    fun beginSelectionMoveOrTransform(handle: SelectionHandle, pointerCanvas: Offset) {
        selectionMenuVisible = false
        selectionMenuAnchor = null
        activeLassoPageIndex = null
        if (selectedImageObjectId != null && !isImageTransformHandle(handle)) {
            return
        }
        imageTransformStartObject = selectedImageObject()
        selectionSessionController.beginSelectionMoveOrTransform(handle, pointerCanvas)
        historyCanvasViewRef.value?.hiddenStrokeIds = if (selectedImageObjectId == null) strokeSelectionState.selectedStrokeIds.toSet() else emptySet()
        refreshSelectionOverlay(previewVisible = true, isLassoTool = selectedToolType == ToolType.LASSO)
    }

    fun beginNewLasso(pointerCanvas: Offset, pageIndex: Int) {
        logCanvasDebug("LassoDebug") { "beginNewLasso: point=$pointerCanvas, pageIndex=$pageIndex" }
        clearSelectionUi()
        activeLassoPageIndex = pageIndex
        selectionSessionController.beginNewLasso(pointerCanvas)
        refreshSelectionOverlay(previewVisible = false, isLassoTool = selectedToolType == ToolType.LASSO)
    }

    fun appendLassoPoint(pointerCanvas: Offset) {
        if (selectionSessionController.appendLassoPoint(pointerCanvas)) {
            refreshSelectionOverlay(previewVisible = false, isLassoTool = selectedToolType == ToolType.LASSO)
            logCanvasDebug("LassoDebug") { "appendLassoPoint: count=${selectionController.lassoPoints.size}" }
        }
    }

    fun finalizeLassoSelection() {
        val lassoPoints = selectionController.lassoPoints.toList()
        val lassoPageIndex = activeLassoPageIndex
        logCanvasDebug("LassoDebug") { "finalizeLassoSelection: pointsCount=${lassoPoints.size}, pageIndex=$lassoPageIndex" }
        activeLassoPageIndex = null
        val finalizedSelection = selectionSessionController.finalizeLassoSelection(
            activeLassoPageIndex = lassoPageIndex,
            strokeIntersectsLasso = ::strokeIntersectsLasso,
            selectionBoundsFromStrokes = ::selectionBoundsFromStrokes,
        )
        if (finalizedSelection == null) {
            clearSelectionUi()
            return
        }
        logCanvasDebug("LassoDebug") { "selectedStrokesCount=${finalizedSelection.selectedIds.size}" }
        historyCanvasViewRef.value?.hiddenStrokeIds = emptySet()
        refreshSelectionOverlay(previewVisible = false, isLassoTool = selectedToolType == ToolType.LASSO)
        openSelectionMenu()
    }

    fun commitSelectionTransform() {
        val gestureStart = selectionController.gestureStart ?: return
        val currentBounds = selectionController.selectionBounds ?: return
        val selectedImageId = selectedImageObjectId
        if (selectedImageId != null) {
            val before = imageTransformStartObject
            val after = imageObjects.firstOrNull { it.id == selectedImageId }
            if (before != null && after != null && before != after) {
                synchronized(drawingData.lock) {
                    historyController.addUndoAction(HistoryAction.ReplaceImageObject(before, after))
                    historyController.clearRedo()
                }
                persistImageObjects()
            }
            imageTransformStartObject = null
            selectionController.finishTransform()
            selectionController.setSelection(after?.let { imageObjectSelectionBounds(it, currentPageLayout()) } ?: currentBounds)
            historyCanvasViewRef.value?.rebuildHistory()
            refreshSelectionOverlay(previewVisible = false, isLassoTool = selectedToolType == ToolType.LASSO)
            return
        }
        val transformResult = selectionSessionController.commitStrokeTransform(
            transformStroke = { stroke, transform ->
                val matrix = buildSelectionMatrix(currentBounds, transform)
                val transformedStroke = transformStroke(stroke, matrix, strokeManager)
                if (transformedStroke == null) {
                    null
                } else {
                    transformedStroke.copy(
                        pageIndex = resolveStrokePageIndex(
                            pageLayout = currentPageLayout(),
                            stroke = transformedStroke,
                            fallbackPageIndex = transformedStroke.pageIndex
                        )
                    )
                }
            },
            selectionBoundsFromStrokes = ::selectionBoundsFromStrokes,
        )
        if (transformResult == null) {
            selectionSessionController.cancelSelectionTransform()
            historyCanvasViewRef.value?.hiddenStrokeIds = emptySet()
            refreshSelectionOverlay(previewVisible = false, isLassoTool = selectedToolType == ToolType.LASSO)
            return
        }
        persistSelectionMutation(
            removedIds = transformResult.removedIds,
            addedStrokes = transformResult.transformedStrokes
        )
        historyCanvasViewRef.value?.hiddenStrokeIds = emptySet()
        historyCanvasViewRef.value?.rebuildHistory()
        selectionMenuVisible = false
        selectionMenuAnchor = null
        activeLassoPageIndex = null
        refreshSelectionOverlay(previewVisible = false, isLassoTool = selectedToolType == ToolType.LASSO)
        logCanvasDebug { "commitSelectionTransform handle=${gestureStart.handle} strokes=${transformResult.transformedStrokes.size}" }
    }

    fun cancelSelectionTransform() {
        val startImage = imageTransformStartObject
        if (startImage != null && selectedImageObjectId != null) {
            replaceImageObject(startImage)
            historyCanvasViewRef.value?.rebuildHistory()
        }
        imageTransformStartObject = null
        selectionSessionController.cancelSelectionTransform()
        historyCanvasViewRef.value?.hiddenStrokeIds = emptySet()
        selectionMenuVisible = false
        selectionMenuAnchor = selectionMenuAnchorForBounds(
            selectionController.selectionBounds,
            selectionController.transform,
            viewportTransform
        )
        refreshSelectionOverlay(previewVisible = false, isLassoTool = selectedToolType == ToolType.LASSO)
    }

    fun isAllowedLassoInput(event: MotionEvent, pointerIndex: Int): Boolean {
        if (selectedToolTypeState.value != ToolType.LASSO || pointerIndex == -1) {
            return false
        }
        if (!palmRejectionEnabledState.value) {
            return true
        }

        val toolType = event.getToolType(pointerIndex)
        return toolType == MotionEvent.TOOL_TYPE_STYLUS ||
            toolType == MotionEvent.TOOL_TYPE_ERASER ||
            event.isFromSource(InputDevice.SOURCE_STYLUS) ||
            isSamsungSpenLike(event)
    }

    fun handleLassoTouchEvent(event: MotionEvent): Boolean {
        return selectionSessionController.handleLassoTouchEvent(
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

    fun copySelection() {
        val copied = selectionSessionController.copySelection(
            selectedImageObjectId = selectedImageObjectId,
            toStrokeData = inkBackend::toStrokeData,
        )
        if (selectedImageObjectId != null) {
            selectionMenuVisible = false
            return
        }
        if (!copied) {
            return
        }
        selectionMenuVisible = false
    }

    fun deleteSelection(keepClipboard: Boolean = false) {
        val selectedImageId = selectedImageObjectId
        if (selectedImageId != null) {
            val removedImage = imageSelectionController.removeSelectedImage(selectedImageId) ?: return
            synchronized(drawingData.lock) {
                historyController.addUndoAction(HistoryAction.RemoveImageObjects(listOf(removedImage)))
                historyController.clearRedo()
            }
            persistImageObjects()
            selectedImageObjectId = null
            imageTransformStartObject = null
            selectionController.clearSelection()
            historyCanvasViewRef.value?.rebuildHistory()
            selectionMenuVisible = false
            selectionMenuAnchor = null
            selectionOverlayViewRef.value?.clearSelection()
            return
        }
        val selectedStrokes = selectedStrokesSnapshot()
        if (selectedStrokes.isEmpty()) {
            return
        }
        val deletedSelection = selectionSessionController.deleteSelectedStrokes(keepClipboard = keepClipboard) ?: return
        persistSelectionMutation(removedIds = deletedSelection.removedStrokes.map { it.id })
        selectionController.clearSelection()
        historyCanvasViewRef.value?.hiddenStrokeIds = emptySet()
        historyCanvasViewRef.value?.rebuildHistory()
        selectionMenuVisible = false
        selectionMenuAnchor = null
        selectionOverlayViewRef.value?.clearSelection()
    }

    fun cutSelection() {
        copySelection()
        deleteSelection(keepClipboard = true)
    }

    fun performUndo() {
        flushPendingShapeStrokesRef.get().invoke("undo")
        val result = historyController.performUndo() ?: return
        historyCanvasViewRef.value?.rebuildHistory()
        if (result.clearSelectedImage) {
            selectedImageObjectId = null
        }
        if (result.removedStrokeIds.isNotEmpty() || result.addedStrokes.isNotEmpty()) {
            persistSelectionMutation(removedIds = result.removedStrokeIds, addedStrokes = result.addedStrokes)
        }
        if (result.imageObjectsChanged) {
            persistImageObjects()
        }
        selectionMenuVisible = false
        rebuildSelectionFromCurrentStrokes(showMenu = false)
    }

    fun performRedo() {
        flushPendingShapeStrokesRef.get().invoke("redo")
        val result = historyController.performRedo() ?: return
        historyCanvasViewRef.value?.rebuildHistory()
        if (result.clearSelectedImage) {
            selectedImageObjectId = null
        }
        if (result.removedStrokeIds.isNotEmpty() || result.addedStrokes.isNotEmpty()) {
            persistSelectionMutation(removedIds = result.removedStrokeIds, addedStrokes = result.addedStrokes)
        }
        if (result.imageObjectsChanged) {
            persistImageObjects()
        }
        selectionMenuVisible = false
        rebuildSelectionFromCurrentStrokes(showMenu = false)
    }

    fun commitFinishedStroke(s: Stroke) {
        logCanvasDebug {
            "commitFinishedStroke: strokeId=${s.id} pageIndex=${s.pageIndex} points=${s.points.size} activePointerId=$activePointerId inProgressInkId=$inProgressInkId inProgressStrokeId=$inProgressStrokeId"
        }
        synchronized(drawingData.lock) {
            drawingData.strokes.add(s)
            historyController.addUndoAction(HistoryAction.AddStroke(s))
            historyController.clearRedo()
            logCanvasDebug {
                "commitFinishedStroke: stored strokeId=${s.id} totalStrokes=${drawingData.strokes.size} contentRevision=${drawingData.contentRevision} undo=${drawingData.undoStack.size} redo=${drawingData.redoStack.size}"
            }
        }
        if (historyCanvasViewRef.value == null) {
            android.util.Log.e("CanvasScreen", "commitFinishedStroke: historyCanvasViewRef is NULL!")
        }
        historyCanvasViewRef.value?.addStroke(s)
        persistChanges("appendAdd noteId=$noteId strokeId=${s.id}") {
            contentRepository.appendAdd(noteId, s)
            recordPendingOperation()
            if (pendingOperationCount.get() >= 50) {
                compactNow()
            }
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
            commitFinishedStroke = ::commitFinishedStroke,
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
            commitFinishedStroke(stroke)
        }
    }

    fun commitAndDrainFinishedSdkStrokes(
        inkView: InProgressStrokesView,
        finishedStrokes: Map<InProgressStrokeId, InkStroke>? = null
    ): Int {
        var committedCount = 0
        try {
            val finished = finishedStrokes ?: inkBackend.getFinishedInkStrokes(inkView)
            logCanvasDebug {
                "commitAndDrainFinishedSdkStrokes: enter finishedCount=${finished.size} activePointerId=$activePointerId inProgressInkId=$inProgressInkId inProgressStrokeId=$inProgressStrokeId overlayVisible=$inProgressOverlayVisible"
            }
            if (finished.isNotEmpty()) {
                for ((inkId, inkStroke) in finished) {
                    val pendingStroke = pendingStrokesByInkId[inkId]
                    val fallbackBrush = pendingStroke?.brush ?: inProgressInkBrushes[inkId] ?: currentBrushState.value
                    val fallbackPageIndex = pendingStroke?.pageIndex ?: activeStrokePageIndex ?: 0
                    val fallbackStrokeId = pendingStroke?.id ?: inkBackend.allocateStrokeId()
                    val renderReadyStroke = inkBackend.buildStrokeFromInkStroke(
                        fallbackStrokeId,
                        fallbackBrush,
                        inkStroke,
                        fallbackPageIndex,
                        pendingStroke?.points ?: emptyList(),
                        pendingStroke?.strokeUnitLengthCm ?: currentStrokeUnitLengthCm()
                    )
                    val pendingBounds = pendingStroke?.bounds
                    val sdkBounds = renderReadyStroke.bounds
                    val mergedStroke = pendingStroke ?: renderReadyStroke

                    inProgressInkBrushes.remove(inkId)
                    
                    val shouldCommit = committedInkIds.putIfAbsent(inkId, true) == null
                    if (shouldCommit) {
                        if (pendingStroke != null) {
                            if (pendingBounds == null && sdkBounds != null) {
                                android.util.Log.w(
                                    "CanvasScreen",
                                    "commitAndDrainFinishedSdkStrokes: pending bounds missing, sdkBounds=$sdkBounds strokeId=${pendingStroke.id}"
                                )
                            } else if (sdkBounds != null && pendingBounds != null) {
                                val pendingArea = pendingBounds.width().coerceAtLeast(1f) * pendingBounds.height().coerceAtLeast(1f)
                                val sdkArea = sdkBounds.width().coerceAtLeast(1f) * sdkBounds.height().coerceAtLeast(1f)
                                val areaRatio = if (pendingArea > sdkArea) pendingArea / sdkArea else sdkArea / pendingArea
                                if (areaRatio > 6f) {
                                    android.util.Log.w(
                                        "CanvasScreen",
                                        "commitAndDrainFinishedSdkStrokes: SDK/pending bounds diverge strokeId=${pendingStroke.id} areaRatio=$areaRatio pending=$pendingBounds sdk=$sdkBounds"
                                    )
                                }
                            }

                            // Commit the finalized local stroke so history/persistence uses the
                            // non-predicted, filtered input path instead of the realtime front buffer.
                            commitOrQueueFinishedStroke(mergedStroke)
                            committedCount += 1
                            logCanvasDebug {
                                "commitAndDrainFinishedSdkStrokes: committed inkId=$inkId strokeId=${mergedStroke.id} source=sdk-finished"
                            }
                        } else {
                            commitOrQueueFinishedStroke(mergedStroke)
                            committedCount += 1
                            android.util.Log.w("CanvasScreen", "commitAndDrainFinishedSdkStrokes: missing pending stroke for inkId=$inkId, committed fallback")
                        }
                    }
                    
                    inkBackend.removeFinishedInkStrokes(inkView, setOf(inkId))
                    if (pendingStroke != null) {
                        pendingStrokesByInkId.putIfAbsent(inkId, mergedStroke)
                    }
                }
                // Do not remove keys from committedInkIds; keep them so we don't accidentally re-commit
                // duplicate strokes if removeFinishedInkStrokes is asynchronous.
                refreshInProgressOverlayVisibility()
                logCanvasDebug {
                    "commitAndDrainFinishedSdkStrokes: handled=${finished.size} pending=${pendingStrokesByInkId.size} committed=${committedInkIds.size} overlayVisible=$inProgressOverlayVisible"
                }
            }
        } catch (t: Throwable) {
            android.util.Log.w("CanvasScreen", "commitAndDrainFinishedSdkStrokes failed", t)
        }
        return committedCount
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

    val pdfExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf"),
    ) { uri: Uri? ->
        if (uri == null) {
            return@rememberLauncherForActivityResult
        }

        scope.launch {
            pdfExportInFlight = true
            pdfExportErrorMessage = null
            try {
                compactNow()?.join()
                val exportPageLayout = currentPageLayout()
                    ?: throw IllegalStateException("Unable to resolve page layout for PDF export.")
                val exportMathWidgets = mathWidgets.toList()
                val exportPageContents = pageContents.toList()
                val exportImageObjects = imageObjects.toList()
                val exportOptions = pendingPdfExportOptions ?: NotePdfExportOptions(
                    pageIndices = exportPageLayout.orderedPageSpecs().map { it.index }
                )

                withContext(Dispatchers.IO) {
                    notePdfExporter.exportToUri(
                        targetUri = uri,
                        noteId = noteId,
                        drawingData = drawingData,
                        mathWidgets = exportMathWidgets,
                        pageLayout = exportPageLayout,
                        canvasConfig = canvasConfig,
                        pageContents = exportPageContents,
                        imageObjects = exportImageObjects,
                        noteContentFileStore = noteContentFileStore,
                        options = exportOptions,
                    )
                }
                Toast.makeText(context, "PDF exported.", Toast.LENGTH_SHORT).show()
                showPdfExportScreen = false
            } catch (throwable: Throwable) {
                if (throwable is java.util.concurrent.CancellationException) {
                    throw throwable
                }
                android.util.Log.e("CanvasScreen", "exportPdf failed noteId=$noteId", throwable)
                pdfExportErrorMessage = throwable.message?.takeIf { it.isNotBlank() }
                    ?: "Unable to export PDF."
            } finally {
                pdfExportInFlight = false
                pendingPdfExportOptions = null
            }
        }
    }

    fun openPdfExportScreen() {
        if (pdfExportInFlight) {
            return
        }
        scope.launch {
            val noteTitle = withContext(Dispatchers.IO) {
                noteDao.getNoteById(noteId)?.title
            }
            pdfExportDefaultFileName = defaultPdfExportFileName(noteTitle)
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

    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(ComposeColor(0xFFE6E6E6))) {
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

        fun isStylusLikeToolType(toolType: Int): Boolean {
            return toolType == MotionEvent.TOOL_TYPE_STYLUS ||
                toolType == MotionEvent.TOOL_TYPE_ERASER ||
                toolType == MotionEvent.TOOL_TYPE_MOUSE
        }

        fun touchNavigationPoints(event: MotionEvent, excludeActionIndex: Boolean = false): List<Offset> {
            val points = ArrayList<Offset>(event.pointerCount)
            for (index in 0 until event.pointerCount) {
                if (excludeActionIndex && index == event.actionIndex) {
                    continue
                }
                val toolType = event.getToolType(index)
                if (toolType == MotionEvent.TOOL_TYPE_FINGER || toolType == MotionEvent.TOOL_TYPE_UNKNOWN) {
                    points += Offset(event.getX(index), event.getY(index))
                }
            }
            return points
        }

        fun updateTouchNavigationTracking(points: List<Offset>) {
            if (points.isEmpty()) {
                touchNavigationActive = false
                touchNavigationCentroid = null
                touchNavigationSpan = null
                touchNavigationPointerCount = 0
                return
            }

            val centroid = Offset(
                x = points.sumOf { it.x.toDouble() }.toFloat() / points.size,
                y = points.sumOf { it.y.toDouble() }.toFloat() / points.size
            )
            val span = if (points.size >= 2) {
                val averageSquaredDistance = points.sumOf { point ->
                    val dx = (point.x - centroid.x).toDouble()
                    val dy = (point.y - centroid.y).toDouble()
                    dx * dx + dy * dy
                } / points.size
                kotlin.math.sqrt(averageSquaredDistance).toFloat()
            } else {
                null
            }

            touchNavigationActive = true
            touchNavigationCentroid = centroid
            touchNavigationSpan = span
            touchNavigationPointerCount = points.size
        }

        fun applyViewportPanZoom(pan: Offset, zoom: Float, centroid: Offset) {
            if (zoom == 1f && pan == Offset.Zero) {
                return
            }

            val previousScale = scale
            scale = (scale * zoom).coerceIn(minCanvasScale, 10f)
            val scaleRatio = scale / previousScale
            val proposedOffsetX = (offsetX + pan.x - centroid.x) * scaleRatio + centroid.x
            val proposedOffsetY = (offsetY + pan.y - centroid.y) * scaleRatio + centroid.y
            val normalizedOffsets = normalizedViewportOffsets(
                proposedOffsetX = proposedOffsetX,
                proposedOffsetY = proposedOffsetY,
                currentScale = scale,
                viewportWidth = maxWidth,
                viewportHeight = maxHeight
            )
            offsetX = normalizedOffsets.x
            offsetY = normalizedOffsets.y
        }

        fun applyTouchNavigationGesture(event: MotionEvent): Boolean {
            val points = touchNavigationPoints(event)
            if (points.isEmpty()) {
                updateTouchNavigationTracking(emptyList())
                return false
            }

            val centroid = Offset(
                x = points.sumOf { it.x.toDouble() }.toFloat() / points.size,
                y = points.sumOf { it.y.toDouble() }.toFloat() / points.size
            )
            val pan = touchNavigationCentroid?.let { previousCentroid ->
                Offset(centroid.x - previousCentroid.x, centroid.y - previousCentroid.y)
            } ?: Offset.Zero
            val span = if (points.size >= 2) {
                val averageSquaredDistance = points.sumOf { point ->
                    val dx = (point.x - centroid.x).toDouble()
                    val dy = (point.y - centroid.y).toDouble()
                    dx * dx + dy * dy
                } / points.size
                kotlin.math.sqrt(averageSquaredDistance).toFloat()
            } else {
                null
            }
            val zoom = if (points.size >= 2 && touchNavigationPointerCount >= 2) {
                val previousSpan = touchNavigationSpan
                if (previousSpan != null && previousSpan > 0f && span != null && span > 0f) {
                    span / previousSpan
                } else {
                    1f
                }
            } else {
                1f
            }

            applyViewportPanZoom(pan = pan, zoom = zoom, centroid = centroid)
            updateTouchNavigationTracking(points)
            return true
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

    Box(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.systemBars)
            .pointerInput(palmRejectionEnabled, selectedToolType) {
                awaitEachGesture {
                    cancelViewportFling()
                    val firstDown = awaitFirstDown(requireUnconsumed = false)
                    val velocityTracker = VelocityTracker()
                    velocityTracker.addPosition(firstDown.uptimeMillis, firstDown.position)
                    var canvasTransformActive = false
                    var gestureHadMultiTouch = false
                    do {
                        val event = awaitPointerEvent()
                        val validChanges = event.changes.filter { !it.isConsumed }
                        val hasStylus = validChanges.any { it.type == androidx.compose.ui.input.pointer.PointerType.Stylus || it.type == androidx.compose.ui.input.pointer.PointerType.Eraser }
                        val isMultiTouch = validChanges.size >= 2
                        val isSingleFingerTouch = validChanges.size == 1 && validChanges.firstOrNull()?.type == androidx.compose.ui.input.pointer.PointerType.Touch
                        val isViewportGesture = !touchNavigationActiveState.value && !fastScrollDragging && validChanges.isNotEmpty() && !hasStylus && (isMultiTouch || (palmRejectionEnabledState.value && isSingleFingerTouch))
                        
                        if (isViewportGesture) {
                            if (!canvasTransformActive) {
                                canvasTransformActive = true
                                isTransforming = true
                                historyCanvasViewRef.value?.setInteracting(true)
                                cancelHistoryPrefetch()
                            }
                            if (isMultiTouch) {
                                gestureHadMultiTouch = true
                            }
                            val zoom = if (isMultiTouch) event.calculateZoom() else 1f
                            val pan = event.calculatePan()
                            
                            if (zoom != 1f || pan != Offset.Zero) {
                                val oldScale = scale
                                scale = (scale * zoom).coerceIn(minCanvasScale, 10f)
                                val centroid = event.calculateCentroid(useCurrent = false)
                                val scaleRatio = scale / oldScale
                                val proposedOffsetX = (offsetX + pan.x - centroid.x) * scaleRatio + centroid.x
                                val proposedOffsetY = (offsetY + pan.y - centroid.y) * scaleRatio + centroid.y
                                val normalizedOffsets = normalizedViewportOffsets(
                                    proposedOffsetX = proposedOffsetX,
                                    proposedOffsetY = proposedOffsetY,
                                    currentScale = scale,
                                    viewportWidth = maxWidth,
                                    viewportHeight = maxHeight
                                )
                                offsetX = normalizedOffsets.x
                                offsetY = normalizedOffsets.y
                                validChanges.forEach { it.consume() }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                    if (canvasTransformActive) {
                        isTransforming = false
                        historyCanvasViewRef.value?.rebuildHistory()
                        scheduleHistoryPrefetch()
                        historyCanvasViewRef.value?.setInteracting(false)
                        if (!gestureHadMultiTouch && !fastScrollDragging && canvasDimensions != null && pageLayout != null) {
                            val velocity = velocityTracker.calculateVelocity()
                            startViewportFling(velocity.x, velocity.y, maxWidth, maxHeight)
                        }
                    }
                }
            },
        contentAlignment = Alignment.TopStart
    ) {

        // content...

            Box(modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
            ) {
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
                                    val event = rawEvent

                                    val actionIndex = event.actionIndex
                                    val pointerId = event.getPointerId(actionIndex)

                                     val toolCheckIndex = when (event.actionMasked) {
                                         MotionEvent.ACTION_MOVE -> if (activePointerId != -1) event.findPointerIndex(activePointerId) else actionIndex
                                         else -> actionIndex
                                     }
                                     val toolType = if (toolCheckIndex != -1) event.getToolType(toolCheckIndex) else MotionEvent.TOOL_TYPE_UNKNOWN
                                     val deviceName = event.device?.name?.orEmpty().orEmpty()
                                     val isStylusSource = event.isFromSource(InputDevice.SOURCE_STYLUS)
                                     val isStylusLikeTool = isStylusLikeToolType(toolType) || isStylusSource || isSamsungSpenLike(event)
                                     val isStylusOnlyNavigationCandidate = palmRejectionEnabledState.value && selectedToolTypeState.value != ToolType.LASSO

                                     val isActivePointerStylus = if (activePointerId != -1) {
                                         val idx = event.findPointerIndex(activePointerId)
                                         if (idx != -1) {
                                             val type = event.getToolType(idx)
                                             isStylusLikeToolType(type)
                                         } else false
                                     } else false

                                     if (touchNavigationActive && isStylusLikeTool && (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN)) {
                                         updateTouchNavigationTracking(emptyList())
                                     }

                                      if (isStylusOnlyNavigationCandidate && !isStylusLikeTool && !isActivePointerStylus) {
                                          when (event.actionMasked) {
                                             MotionEvent.ACTION_DOWN,
                                             MotionEvent.ACTION_POINTER_DOWN -> {
                                                 updateTouchNavigationTracking(touchNavigationPoints(event))
                                                 return@setOnTouchListener true
                                             }

                                             MotionEvent.ACTION_MOVE -> {
                                                 if (touchNavigationActive) {
                                                     applyTouchNavigationGesture(event)
                                                     return@setOnTouchListener true
                                                 }
                                             }

                                             MotionEvent.ACTION_UP,
                                             MotionEvent.ACTION_POINTER_UP -> {
                                                 if (touchNavigationActive) {
                                                     updateTouchNavigationTracking(touchNavigationPoints(event, excludeActionIndex = true))
                                                     return@setOnTouchListener true
                                                 }
                                             }

                                             MotionEvent.ACTION_CANCEL -> {
                                                 if (touchNavigationActive) {
                                                     updateTouchNavigationTracking(emptyList())
                                                     return@setOnTouchListener true
                                                 }
                                             }
                                         }
                                     }

                                     if (rawEvent.pointerCount >= 2 && !isStylusLikeTool && !isActivePointerStylus) {
                                         logCanvasDebug {
                                             "touch multi-touch bypass pointerCount=${rawEvent.pointerCount} toolType=$toolType stylusSource=$isStylusSource device=$deviceName"
                                         }
                                        // We are bypassing this event and future events for this gesture.
                                        // Ensure we clean up any active stroke that was started by the first finger.
                                            val canceledInkId = inProgressInkId
                                        if (canceledInkId != null && activePointerId != -1) {
                                            logCanvasDebug { "Synthesizing CANCEL due to multi-touch bypass" }
                                            val cancelEvent = MotionEvent.obtain(event)
                                            cancelEvent.action = MotionEvent.ACTION_CANCEL
                                            try {
                                                    inkBackend.cancelInkStroke(inkView, canceledInkId, cancelEvent)
                                                inProgressStrokeId?.let { inkBackend.cancelStroke(it) }
                                                inProgressOverlayVisible = false
                                            } catch (t: Throwable) {
                                                android.util.Log.e("CanvasScreen", "Synthesize CANCEL failed", t)
                                            } finally {
                                                cancelEvent.recycle()
                                            }
                                        }
                                        activePredictionSession = null
                                        inProgressInkId = null
                                        inProgressStrokeId = null
                                        activeStrokePageIndex = null
                                        activeStrokePageBounds = null
                                        activePointerId = -1
                                        activeStrokeEventToDocumentMatrix = null
                                        refreshInProgressOverlayVisibility()
                                        return@setOnTouchListener false
                                    }

                                    val viewport = viewportTransformState.value
                                    val currentScale = viewport.safeScale
                                    val eventToDocumentMatrix = activeStrokeEventToDocumentMatrix ?: viewport.screenToDocumentMatrix()
                                    val documentEvent = MotionEvent.obtain(event)
                                    documentEvent.transform(eventToDocumentMatrix)

                                    val documentPoint = Offset(documentEvent.getX(actionIndex), documentEvent.getY(actionIndex))
                                    fun touchSummary(): String {
                                        return "action=${event.actionMasked} actionIndex=$actionIndex pointerCount=${event.pointerCount} toolType=$toolType stylusSource=$isStylusSource device=$deviceName selectedTool=${selectedToolTypeState.value} mathMode=${mathModeEnabledState.value} showMathEditor=${showMathEditorState.value} activePointerId=$activePointerId inProgressInkId=$inProgressInkId inProgressStrokeId=$inProgressStrokeId scale=$currentScale docPoint=(${documentPoint.x},${documentPoint.y})"
                                    }
                                    logCanvasDebug { "touch dispatch ${touchSummary()}" }

                                    if (mathModeEnabledState.value && toolType == MotionEvent.TOOL_TYPE_FINGER && !isStylusSource) {
                                        logCanvasDebug { "touch math-route finger ${touchSummary()}" }
                                            val mathHandled = mathTouchRouter.onTouchEvent(documentEvent)
                                        if (mathHandled) {
                                            documentEvent.recycle()
                                            return@setOnTouchListener true
                                        }
                                    }

                                    if (mathModeEnabledState.value && showMathEditorState.value && mathEditorRequestState.value.requiresCanvasSelection() && isStylusLikeTool) {
                                        val currentRequest = mathEditorRequestState.value
                                        val screenPoint = Offset(event.getX(actionIndex), event.getY(actionIndex))
                                        val target = mathTouchRouter.pickTargetAt(documentPoint)
                                        val supportsPinnedPointHover =
                                            currentRequest.operation == MathEditorOperation.POINT &&
                                                currentRequest.pointMode in setOf(MathPointDefinitionMode.COORDINATE, MathPointDefinitionMode.INTEGER)
                                        logCanvasDebug {
                                            "touch math-editor-select ${touchSummary()} target=${target?.javaClass?.simpleName ?: "null"} targetWidget=${target.widgetIndexOrNull(currentMathPageWidgets())}"
                                        }
                                        val selectionPoint = if (isStylusLikeTool && (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN)) {
                                            snapIntegerPointForStylus(
                                                documentPoint = documentPoint,
                                                screenPoint = screenPoint,
                                                viewportTransform = viewport,
                                                maxScreenDistancePx = with(density) { 18.dp.toPx() }
                                            )
                                        } else {
                                            documentPoint
                                        }
                                        when (event.actionMasked) {
                                            MotionEvent.ACTION_HOVER_ENTER,
                                            MotionEvent.ACTION_HOVER_MOVE -> {
                                                val previewRequest = when {
                                                    supportsPinnedPointHover && !stylusPointPreviewPinned -> {
                                                        val isIntegerPoint = currentRequest.pointMode == MathPointDefinitionMode.INTEGER
                                                        val hoverPoint = if (target is MathWidgetPickTarget.PointOnLine) {
                                                            target.projectedPoint
                                                        } else if (isIntegerPoint) {
                                                            Offset(selectionPoint.x.roundToInt().toFloat(), selectionPoint.y.roundToInt().toFloat())
                                                        } else {
                                                            selectionPoint
                                                        }
                                                        currentRequest.copy(
                                                            point = hoverPoint,
                                                            pointConstraintWidgetId = if (target is MathWidgetPickTarget.PointOnLine) target.widgetId else null,
                                                            pointConstraintLineIndex = if (target is MathWidgetPickTarget.PointOnLine) target.lineIndex else null
                                                        )
                                                    }

                                                    currentRequest.operation == MathEditorOperation.CIRCLE &&
                                                        currentRequest.circleMode == MathCircleDefinitionMode.RADIUS &&
                                                        currentRequest.circleCenter != null -> {
                                                        val circleCenter = currentRequest.circleCenter
                                                        currentRequest.copy(
                                                            circleRadiusPoint = selectionPoint,
                                                            circleRadius = distance(circleCenter, selectionPoint)
                                                        )
                                                    }

                                                    else -> null
                                                }
                                                if (previewRequest != null && previewRequest != currentRequest) {
                                                    mathEditorRequest = previewRequest
                                                    mathOverlayViewRef.value?.previewWidgets = if (showMathEditorState.value) {
                                                        buildMathWidgetsFromRequest(previewRequest, currentMathPageWidgets(), pageIndex = activeMathPageIndex).map { it.asPreview() }
                                                    } else {
                                                        emptyList()
                                                    }
                                                    mathOverlayViewRef.value?.refresh()
                                                }
                                                setMathSelectionPreview(target.widgetIndexOrNull(currentMathPageWidgets()))
                                            }
                                            MotionEvent.ACTION_HOVER_EXIT,
                                            MotionEvent.ACTION_CANCEL -> {
                                                setMathSelectionPreview(null)
                                            }
                                            MotionEvent.ACTION_DOWN,
                                            MotionEvent.ACTION_POINTER_DOWN -> {
                                                val updatedRequest = currentRequest.applyCanvasSelection(
                                                    target = target,
                                                    documentPoint = selectionPoint,
                                                    widgets = currentMathPageWidgets()
                                                )
                                                if (supportsPinnedPointHover) {
                                                    stylusPointPreviewPinned = true
                                                }
                                                if (updatedRequest != currentRequest) {
                                                    commitMathSelection(updatedRequest)
                                                } else {
                                                    setMathSelectionPreview(null)
                                                }
                                            }
                                            else -> Unit
                                        }
                                        documentEvent.recycle()
                                        return@setOnTouchListener true
                                    }

                                     if (toolCheckIndex != -1) {
                                         if (
                                             palmRejectionEnabledState.value &&
                                             selectedToolTypeState.value != ToolType.LASSO &&
                                             (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) &&
                                             !isStylusLikeTool
                                         ) {
                                             logCanvasDebug { "touch palm-reject ${touchSummary()}" }
                                             documentEvent.recycle(); return@setOnTouchListener isActivePointerStylus
                                         }
                                     }

                                    val isSideButtonPressed = (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
                                    val effectivelyEraser = selectedToolTypeState.value == ToolType.ERASER || isSideButtonPressed
                                    val isLassoTool = selectedToolTypeState.value == ToolType.LASSO
                                    val documentHeightPx = currentDocumentHeightPx()
                                    val layout = currentPageLayout()
                                    val pageSpec = resolvePageSpecForPoint(
                                        pageLayout = layout,
                                        documentPoint = documentPoint,
                                        fallbackPageWidthPx = canvasConfig.dimensions?.width?.toFloat(),
                                        fallbackPageHeightPx = documentHeightPx ?: canvasConfig.dimensions?.height?.toFloat()
                                    )
                                    val pageWidthPx = pageSpec?.widthPx ?: canvasConfig.dimensions?.width?.toFloat()

                                    if (isLassoTool) {
                                        logCanvasDebug { "touch lasso-reject ${touchSummary()}" }
                                        activePredictionSession = null
                                        documentEvent.recycle(); return@setOnTouchListener false
                                    }

                                    if ((event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) && inProgressInkId != null && pointerId != activePointerId) {
                                        android.util.Log.w("CanvasScreen", "touch actionDown clearing stale in-progress state before new stroke ${touchSummary()}")
                                        try {
                                            inProgressInkId?.let { staleInkId ->
                                                    inkBackend.cancelInkStroke(inkView, staleInkId, event)
                                            }
                                        } catch (t: Throwable) {
                                            android.util.Log.w("CanvasScreen", "touch actionDown cancelStroke failed", t)
                                        }
                                        activePredictionSession = null
                                        inProgressInkId?.let { staleInkId ->
                                            inProgressInkBrushes.remove(staleInkId)
                                            committedInkIds.remove(staleInkId)
                                            pendingStrokesByInkId.remove(staleInkId)
                                            pendingFinishedInkIds.remove(staleInkId)
                                        }
                                        inProgressInkId = null
                                        inProgressStrokeId = null
                                        activeStrokePageIndex = null
                                        activeStrokePageBounds = null
                                        activePointerId = -1
                                        activeStrokeEventToDocumentMatrix = null
                                        inProgressOverlayVisible = false
                                    }

                                    if (effectivelyEraser) {
                                        activePredictionSession = null
                                        when (event.actionMasked) {
                                            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                                                cursorPosition = null
                                                isEraserActive = false
                                            }

                                            else -> {
                                                val rawIdx = if (activePointerId != -1) rawEvent.findPointerIndex(activePointerId).takeIf { it != -1 } ?: rawEvent.actionIndex else rawEvent.actionIndex
                                                if (rawIdx != -1) {
                                                    cursorPosition = Offset(documentEvent.getX(rawIdx), documentEvent.getY(rawIdx))
                                                }
                                                isEraserActive = true
                                            }
                                        }
                                    } else {
                                        cursorPosition = null
                                        isEraserActive = false
                                    }

                                    var handled = true
                                    when (event.actionMasked) {
                                        MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                                            if (inProgressInkId == null) {
                                                logCanvasDebug {
                                                    "touch actionDown enter ${touchSummary()} pageIndex=${pageSpec?.index} pageWidth=$pageWidthPx"
                                                }
                                                if (effectivelyEraser) {
                                                    val resolvedPageSpec = pageSpec ?: run {
                                                        documentEvent.recycle(); return@setOnTouchListener false
                                                    }
                                                    logCanvasDebug { "ACTION_DOWN eraser pointerId=$pointerId" }
                                                    activePointerId = pointerId
                                                    activeStrokeEventToDocumentMatrix = Matrix(eventToDocumentMatrix)
                                                    activeStrokePageIndex = resolvedPageSpec.index
                                                    activeStrokePageBounds = RectF(0f, resolvedPageSpec.topPx, resolvedPageSpec.widthPx, resolvedPageSpec.bottomPx)
                                                    val removedStrokes = eraseStrokesAt(documentEvent.getX(actionIndex), documentEvent.getY(actionIndex), (eraserSize / 2) / currentScale, resolvedPageSpec.index, drawingData, historyController)
                                                    if (removedStrokes.isNotEmpty()) {
                                                        val removedIds = removedStrokes.map { it.id }
                                                        persistChanges("appendRemoveMany noteId=$noteId ids=${removedIds.size}") {
                                                            contentRepository.appendRemoveMany(noteId, removedIds)
                                                            recordPendingOperation()
                                                            if (pendingOperationCount.get() >= 50) {
                                                                compactNow()
                                                            }
                                                        }
                                                    }
                                                    historyCanvasViewRef.value?.rebuildHistory()
                                                } else {
                                                    commitAndDrainFinishedSdkStrokes(inkView)
                                                    if (event.findPointerIndex(pointerId) == -1) {
                                                        android.util.Log.w("CanvasScreen", "ACTION_DOWN invalid pointerId=$pointerId")
                                                        documentEvent.recycle(); return@setOnTouchListener false
                                                    }
                                                    val resolvedPageSpec = pageSpec ?: run {
                                                        documentEvent.recycle(); return@setOnTouchListener false
                                                    }
                                                    activePointerId = pointerId
                                                    updateTouchNavigationTracking(emptyList())
                                                    val strokeEventToDocumentMatrix = Matrix(eventToDocumentMatrix)
                                                    activeStrokeEventToDocumentMatrix = Matrix(strokeEventToDocumentMatrix)
                                                    val activeBrush = currentBrushState.value
                                                    val predictionProfile = resolveStrokePredictionProfile(
                                                        refreshRateHz = displayRefreshRate,
                                                        isStylusInput = isStylusLikeTool,
                                                        isSamsungSpenLike = isSamsungSpenLike(event)
                                                    )
                                                    activePredictionSession = if (predictionProfile.enabled) {
                                                        StrokePredictionSession(predictionProfile)
                                                    } else {
                                                        null
                                                    }
                                                    activePredictionSession?.record(event)
                                                    activeStrokePageIndex = resolvedPageSpec.index
                                                    val pageBounds = RectF(0f, resolvedPageSpec.topPx, resolvedPageSpec.widthPx, resolvedPageSpec.bottomPx)
                                                    activeStrokePageBounds = pageBounds
                                                    inProgressStrokeClipBounds = RectF(pageBounds)
                                                    inProgressStrokeId = inkBackend.startStroke(
                                                        documentEvent,
                                                        activeBrush,
                                                        resolvedPageSpec.index,
                                                        pageBounds,
                                                        currentStrokeUnitLengthCm()
                                                    )
                                                    val inkBrush = inkBackend.createInkBrush(activeBrush)
                                                    val inkInputTransform = viewportTransformState.value.inkInputTransform()
                                                     inProgressInkId = inkBackend.startInkStroke(
                                                         inkView,
                                                         event,
                                                         pointerId,
                                                         inkBrush,
                                                         strokeEventToDocumentMatrix,
                                                         inkInputTransform.strokeToWorldMatrix
                                                     )
                                                     lowLatencyHostRef.value?.render()
                                                     inProgressInkId?.let { inProgressInkBrushes[it] = activeBrush }
                                                    inProgressOverlayVisible = true
                                                    logCanvasDebug {
                                                        "ACTION_DOWN startStroke activePointerId=$activePointerId strokeId=$inProgressStrokeId inkId=$inProgressInkId pageIndex=${resolvedPageSpec.index} pointerId=$pointerId toolType=${event.getToolType(actionIndex)}"
                                                    }
                                                }
                                            }
                                        }

                                        MotionEvent.ACTION_MOVE -> {
                                            if (activePointerId != -1) {
                                                val pointerIndex = event.findPointerIndex(activePointerId)
                                                if (pointerIndex != -1) {
                                                    if (effectivelyEraser) {
                                                        val eraserPageIndex = activeStrokePageIndex ?: return@setOnTouchListener false
                                                        val removedStrokes = eraseStrokesAt(documentEvent.getX(pointerIndex), documentEvent.getY(pointerIndex), (eraserSize / 2) / currentScale, eraserPageIndex, drawingData, historyController)
                                                        if (removedStrokes.isNotEmpty()) {
                                                            val removedIds = removedStrokes.map { it.id }
                                                            persistChanges("appendRemoveMany noteId=$noteId ids=${removedIds.size}") {
                                                                contentRepository.appendRemoveMany(noteId, removedIds)
                                                                recordPendingOperation()
                                                                if (pendingOperationCount.get() >= 50) {
                                                                    compactNow()
                                                                }
                                                            }
                                                        }
                                                        historyCanvasViewRef.value?.rebuildHistory()
                                                    } else {
                                                        val predictionEvent = activePredictionSession?.record(event)
                                                        inProgressInkId?.let { inkId ->
                                                      if (predictionEvent != null) {
                                                          inkBackend.addToInkStroke(inkView, event, activePointerId, inkId, predictionEvent)
                                                      } else {
                                                          inkBackend.addToInkStroke(inkView, event, activePointerId, inkId)
                                                      }
                                                        }
                                                        inProgressStrokeId?.let { id ->
                                                            inkBackend.addToStroke(id, documentEvent, pointerIndex)
                                                        }
                                                        if (inProgressInkId == null) {
                                                            android.util.Log.w("CanvasScreen", "touch move with null inProgressInkId ${touchSummary()}")
                                                        }
                                                    }
                                                }
                                            }
                                        }

                                        MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                                            if (pointerId == activePointerId) {
                                                val inkId = inProgressInkId
                                                if (inkId != null) {
                                                    logCanvasDebug {
                                                        "ACTION_UP finishing pointerId=$pointerId activePointerId=$activePointerId inkId=$inkId strokeId=$inProgressStrokeId ${touchSummary()}"
                                                    }
                                                    try {
                                                        val finishedStroke = inProgressStrokeId?.let { inkBackend.finishStroke(it, documentEvent) }
                                                        if (finishedStroke != null) {
                                                            pendingStrokesByInkId[inkId] = finishedStroke
                                                        }
                                                        activePredictionSession?.record(event)
                                                         inkBackend.finishInkStroke(inkView, event, activePointerId, inkId)
                                                         lowLatencyHostRef.value?.render()
                                                         val committedCount = commitAndDrainFinishedSdkStrokes(inkView)
                                                        if (committedCount == 0 && finishedStroke != null) {
                                                            logCanvasDebug {
                                                                "ACTION_UP awaiting onStrokesFinished for inkId=$inkId strokeId=${finishedStroke.id} points=${finishedStroke.points.size}"
                                                            }
                                                        }
                                                        logCanvasDebug { "ACTION_UP finishStroke invoked" }
                                                    } catch (t: Throwable) {
                                                        android.util.Log.e("CanvasScreen", "ACTION_UP finishStroke failed", t)
                                                    }
                                                } else {
                                                    android.util.Log.w("CanvasScreen", "ACTION_UP with null inProgressInkId ${touchSummary()}")
                                                }
                                                activePredictionSession = null
                                                inProgressInkId = null
                                                inProgressStrokeId = null
                                                activeStrokePageIndex = null
                                                activeStrokePageBounds = null
                                                activePointerId = -1
                                                activeStrokeEventToDocumentMatrix = null
                                                refreshInProgressOverlayVisibility()
                                            }
                                        }

                                        MotionEvent.ACTION_CANCEL -> {
                                            val canceledInkId = inProgressInkId
                                            val canceledStrokeId = inProgressStrokeId
                                            val canceledStroke = canceledStrokeId?.let { inkBackend.finishStroke(it, documentEvent) }
                                            if (canceledStroke != null) {
                                                logCanvasDebug { "ACTION_CANCEL finalize strokeId=${canceledStroke.id} ${touchSummary()}" }
                                            }
                                            activePredictionSession?.record(event)

                                            if (canceledInkId != null && canceledStroke != null) {
                                                pendingStrokesByInkId[canceledInkId] = canceledStroke
                                                try {
                                                    inkBackend.finishInkStroke(inkView, event, activePointerId, canceledInkId)
                                                    commitAndDrainFinishedSdkStrokes(inkView)
                                                } catch (t: Throwable) {
                                                    android.util.Log.w("CanvasScreen", "ACTION_CANCEL finish/commit failed, fallback commit", t)
                                                    commitOrQueueFinishedStroke(canceledStroke)
                                                }
                                            } else if (canceledStroke != null) {
                                                commitOrQueueFinishedStroke(canceledStroke)
                                                     } else {
                                                         canceledInkId?.let { inkBackend.cancelInkStroke(inkView, it, event) }
                                                         lowLatencyHostRef.value?.render()
                                                         canceledStrokeId?.let { inkBackend.cancelStroke(it) }
                                                     }

                                            canceledInkId?.let {
                                                inProgressInkBrushes.remove(it)
                                                committedInkIds.remove(it)
                                                pendingStrokesByInkId.remove(it)
                                                pendingFinishedInkIds.remove(it)
                                            }
                                            activePredictionSession = null
                                            inProgressInkId = null
                                            inProgressStrokeId = null
                                            activeStrokePageIndex = null
                                            activeStrokePageBounds = null
                                            activePointerId = -1
                                            activeStrokeEventToDocumentMatrix = null
                                            refreshInProgressOverlayVisibility()
                                        }

                                        else -> {
                                            handled = false
                                        }
                                    }

                                    documentEvent.recycle(); return@setOnTouchListener handled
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
                            if (isAllowedLassoInput(event, pointerIndex)) {
                                selectionOverlayLongPressDetector?.onTouchEvent(event)
                                handleLassoTouchEvent(event)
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
                                handleLassoTouchEvent(event)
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
        }


        if (pageLayout != null && pageCount > 0) {
            ComposeCanvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = viewportScale,
                        scaleY = viewportScale,
                        translationX = offsetX,
                        translationY = offsetY,
                        transformOrigin = TransformOrigin(0f, 0f)
                    )
            ) {
                val textPaint = android.graphics.Paint().apply {
                    isAntiAlias = true
                    color = android.graphics.Color.argb(210, 50, 50, 50)
                    textAlign = android.graphics.Paint.Align.RIGHT
                    textSize = (15f / viewportScale).coerceAtLeast(8f)
                }
                val totalPages = pageCount.coerceAtLeast(1)
                pageLayout.pageSpecs.forEach { spec ->
                    val label = "${spec.index + 1}/$totalPages"
                    val x = spec.widthPx - (14f / viewportScale)
                    val y = spec.bottomPx - (12f / viewportScale)
                    drawContext.canvas.nativeCanvas.drawText(label, x, y, textPaint)
                }
            }
        }

        if (isEraserActive && cursorPosition != null) {
            ComposeCanvas(modifier = Modifier.fillMaxSize().graphicsLayer(
                scaleX = viewportScale,
                scaleY = viewportScale,
                translationX = offsetX,
                translationY = offsetY,
                transformOrigin = TransformOrigin(0f, 0f)
            )) {
                drawCircle(color = ComposeColor.White.copy(alpha = 0.5f), radius = eraserSize / 2, center = cursorPosition!!)
                drawCircle(color = ComposeColor.Black, radius = eraserSize / 2, center = cursorPosition!!, style = ComposeStroke(width = 1.dp.toPx() / viewportScale))
            }
        }

        if (selectionMenuVisible && selectionMenuAnchor != null) {
            val menuAnchor = selectionMenuAnchor!!
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset {
                        androidx.compose.ui.unit.IntOffset(menuAnchor.x.toInt(), menuAnchor.y.toInt())
                    }
            ) {
                DropdownMenu(
                    expanded = true,
                    onDismissRequest = {
                        selectionMenuVisible = false
                    },
                    offset = DpOffset(0.dp, 0.dp),
                    properties = PopupProperties(focusable = true)
                ) {
                    val imageSelected = selectedImageObjectId != null
                    DropdownMenuItem(
                        text = { Text("剪切") },
                        onClick = {
                            cutSelection()
                        },
                        enabled = !imageSelected
                    )
                    DropdownMenuItem(
                        text = { Text("复制") },
                        onClick = {
                            copySelection()
                        },
                        enabled = !imageSelected
                    )
                    DropdownMenuItem(
                        text = { Text("删除") },
                        onClick = {
                            deleteSelection()
                        }
                    )
                }
            }
        }

        RightFastScrollIndicator(
            visible = fastScrollVisible,
            progress = scrollProgress,
            onDragStateChange = { dragging ->
                fastScrollDragging = dragging
                if (dragging) {
                    cancelViewportFling()
                }
                historyCanvasViewRef.value?.setInteracting(dragging)
            },
            onProgressChange = { progress ->
                if (scrollRangePx <= 0f) {
                    return@RightFastScrollIndicator
                }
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
            },
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .padding(end = 10.dp, top = 12.dp, bottom = 12.dp)
        )

        AnimatedVisibility(
            visible = sidebarVisible,
            enter = slideInHorizontally(initialOffsetX = { -it }),
            exit = slideOutHorizontally(targetOffsetX = { -it })
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(280.dp),
                color = ComposeColor(0xFF303030)
            ) {
                PageThumbnailList(
                    pageLayout = pageLayout,
                    drawingData = drawingData,
                    canvasConfig = canvasConfig,
                    canvasPageGapPx = canvasPageGapPx,
                    noteId = noteId,
                    pageContents = pageContents,
                    imageObjects = imageObjects,
                    noteContentFileStore = noteContentFileStore,
                    onPageSelected = { index ->
                        val layout = pageLayout ?: return@PageThumbnailList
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
                )
            }
        }

        IconButton(
            onClick = { sidebarVisible = !sidebarVisible },
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(top = 12.dp, start = 12.dp)
                .background(ComposeColor(0xFF303030).copy(alpha = 0.6f), CircleShape)
        ) {
            Icon(Icons.Default.GridView, contentDescription = "Toggle Sidebar", tint = ComposeColor.White)
        }

        FloatingNoteToolbar(
            config = toolbarConfig,
            onPositionChanged = { newPos ->
                scope.launch {
                    appPreferences.setToolbarConfig(toolbarConfig.copy(position = newPos))
                }
            },
            onBoundsChanged = { bounds ->
                toolbarBoundsPx = bounds
            }
        ) { action ->
            when (action) {
                ToolbarAction.PEN -> {
                    ToolButtonWithMenu(
                        icon = Icons.Default.Draw,
                        isSelected = selectedToolType == ToolType.PEN,
                        onClick = {
                            if (selectedToolType == ToolType.PEN) activeMenuTool = ToolType.PEN
                            selectedToolType = ToolType.PEN
                        },
                        showMenu = activeMenuTool == ToolType.PEN,
                        onDismissMenu = { activeMenuTool = null }
                    ) {
                        BrushSettingsPanel(
                            toolType = ToolType.PEN,
                            selectedPenPresetId = selectedPenPresetId,
                            onSelectedPenPresetIdChange = { selectedPenPresetId = it },
                            selectedHighlighterPresetId = selectedHighlighterPresetId,
                            onSelectedHighlighterPresetIdChange = { selectedHighlighterPresetId = it },
                            penPreset1 = penPreset1,
                            penPreset2 = penPreset2,
                            pencilPreset = pencilPreset,
                            highlighterPreset1 = highlighterPreset1,
                            highlighterPreset2 = highlighterPreset2,
                            onClose = { activeMenuTool = null }
                        )
                    }
                }
                ToolbarAction.HIGHLIGHTER -> {
                    ToolButtonWithMenu(
                        icon = Icons.Default.Brush,
                        isSelected = selectedToolType == ToolType.HIGHLIGHTER,
                        onClick = {
                            if (selectedToolType == ToolType.HIGHLIGHTER) activeMenuTool = ToolType.HIGHLIGHTER
                            selectedToolType = ToolType.HIGHLIGHTER
                        },
                        showMenu = activeMenuTool == ToolType.HIGHLIGHTER,
                        onDismissMenu = { activeMenuTool = null }
                    ) {
                        BrushSettingsPanel(
                            toolType = ToolType.HIGHLIGHTER,
                            selectedPenPresetId = selectedPenPresetId,
                            onSelectedPenPresetIdChange = { selectedPenPresetId = it },
                            selectedHighlighterPresetId = selectedHighlighterPresetId,
                            onSelectedHighlighterPresetIdChange = { selectedHighlighterPresetId = it },
                            penPreset1 = penPreset1,
                            penPreset2 = penPreset2,
                            pencilPreset = pencilPreset,
                            highlighterPreset1 = highlighterPreset1,
                            highlighterPreset2 = highlighterPreset2,
                            onClose = { activeMenuTool = null }
                        )
                    }
                }
                ToolbarAction.ERASER -> {
                    ToolButtonWithMenu(
                        icon = Icons.Default.CleaningServices,
                        isSelected = selectedToolType == ToolType.ERASER,
                        onClick = {
                            if (selectedToolType == ToolType.ERASER) activeMenuTool = ToolType.ERASER
                            selectedToolType = ToolType.ERASER
                        },
                        showMenu = activeMenuTool == ToolType.ERASER,
                        onDismissMenu = { activeMenuTool = null }
                    ) {
                        val configuration = LocalConfiguration.current
                        val menuWidth = (configuration.screenWidthDp.dp - 32.dp).coerceIn(220.dp, 320.dp)
                        val maxMenuHeight = (configuration.screenHeightDp.dp * 0.7f).coerceAtLeast(220.dp)
                        Column(
                            modifier = Modifier
                                .widthIn(max = menuWidth)
                                .heightIn(max = maxMenuHeight)
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp)
                        ) {
                            Text("橡皮擦设置", style = MaterialTheme.typography.titleSmall)
                            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                            Text("大小: ${eraserSize.toInt()}", fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                            Slider(value = eraserSize, onValueChange = { eraserSize = it }, valueRange = 10f..100f)
                        }
                    }
                }
                ToolbarAction.ADD_PAGE -> {
                    IconButton(onClick = { addNextPage() }) {
                        Icon(Icons.Default.Add, contentDescription = "Add next page", tint = ComposeColor.White)
                    }
                }
                ToolbarAction.PDF_IMPORT -> {
                    if (pdfImportInFlight) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.dp,
                            color = ComposeColor.White,
                        )
                    } else {
                        IconButton(
                            onClick = {
                                pdfImportAnchorPageIndex = currentPageIndex
                                pdfImportAnchorPageCount = pageCount
                                pdfImportInsertionPoint = PdfImportInsertionPoint.AFTER_CURRENT_PAGE
                                showPdfImportDialog = true
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Filled.PictureAsPdf,
                                contentDescription = "Import PDF",
                                tint = ComposeColor.White,
                            )
                        }
                    }
                }
                ToolbarAction.LASSO -> {
                    IconToggleButton(checked = selectedToolType == ToolType.LASSO, onCheckedChange = { checked -> selectedToolType = if (checked) ToolType.LASSO else ToolType.PEN }) {
                        Icon(imageVector = MaterialLassoSelect, contentDescription = "Lasso", tint = if (selectedToolType == ToolType.LASSO) ComposeColor.Yellow else ComposeColor.White)
                    }
                }
                ToolbarAction.MATH_PAGE -> {
                    IconButton(onClick = onNavigateToMathPage) {
                        Icon(imageVector = Icons.Default.Functions, contentDescription = "数学页", tint = ComposeColor.White)
                    }
                }
                ToolbarAction.MATH_EDITOR -> {
                    IconButton(onClick = { openMathEditor(MathEditorOperation.FUNCTION) }) {
                        Icon(imageVector = Icons.Default.Calculate, contentDescription = "数学编辑", tint = ComposeColor.White)
                    }
                }
                ToolbarAction.SHAPES -> {
                    ToolButtonWithMenu(
                        icon = Icons.Default.Hexagon,
                        isSelected = selectedToolType == ToolType.SHAPES,
                        onClick = {
                            if (selectedToolType == ToolType.SHAPES) activeMenuTool = ToolType.SHAPES
                            shapesModeEnabled = true
                            selectedToolType = ToolType.SHAPES
                        },
                        showMenu = activeMenuTool == ToolType.SHAPES,
                        onDismissMenu = { activeMenuTool = null }
                    ) {
                        ShapeSettingsPanel(
                            selectedMode = selectedShapeMode,
                            onModeSelected = {
                                flushPendingShapeStrokes("shape-mode-changed")
                                selectedShapeMode = it
                            },
                            onClose = { activeMenuTool = null }
                        )
                    }
                }
                ToolbarAction.UNDO -> {
                    IconButton(onClick = { performUndo() }) {
                        Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo", tint = ComposeColor.White)
                    }
                }
                ToolbarAction.REDO -> {
                    IconButton(onClick = { performRedo() }) {
                        Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "Redo", tint = ComposeColor.White)
                    }
                }
            }
        }

        var showMoreMenu by remember { mutableStateOf(false) }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(16.dp)
        ) {
            FloatingActionButton(
                onClick = { showMoreMenu = true },
                shape = CircleShape,
                containerColor = ComposeColor(0xD9303030),
                contentColor = ComposeColor.White,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(Icons.Default.MoreVert, contentDescription = "More options")
            }

            DropdownMenu(
                expanded = showMoreMenu,
                onDismissRequest = { showMoreMenu = false }
            ) {
                DropdownMenuItem(
                    text = { Text("Add page") },
                    onClick = {
                        addNextPage()
                        showMoreMenu = false
                    },
                    leadingIcon = { Icon(Icons.Default.Add, null) }
                )
                DropdownMenuItem(
                    text = { Text("Import PDF") },
                    onClick = {
                        pdfImportAnchorPageIndex = currentPageIndex
                        pdfImportAnchorPageCount = pageCount
                        pdfImportInsertionPoint = PdfImportInsertionPoint.AFTER_CURRENT_PAGE
                        showPdfImportDialog = true
                        showMoreMenu = false
                    },
                    leadingIcon = { Icon(Icons.Default.PictureAsPdf, null) }
                )
                DropdownMenuItem(
                    text = { Text(if (imageImportInFlight) "Importing image..." else "Import Image") },
                    onClick = {
                        val targetPageSpec = pageLayout?.pageSpec(currentPageIndex)
                        if (targetPageSpec == null) {
                            imageImportErrorMessage = "Unable to resolve current page."
                        } else {
                            imageImportAnchorPageIndex = targetPageSpec.index
                            imageImportAnchorPageWidth = targetPageSpec.widthPx
                            imageImportAnchorPageHeight = targetPageSpec.heightPx
                            imageImportLauncher.launch(arrayOf("image/*"))
                        }
                        showMoreMenu = false
                    },
                    enabled = !imageImportInFlight,
                    leadingIcon = {
                        if (imageImportInFlight) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.Add, null)
                        }
                    }
                )
                DropdownMenuItem(
                    text = { Text(if (pdfExportInFlight) "Exporting PDF..." else "Export PDF") },
                    onClick = {
                        openPdfExportScreen()
                        showMoreMenu = false
                    },
                    enabled = !pdfExportInFlight,
                    leadingIcon = {
                        if (pdfExportInFlight) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.PictureAsPdf, null)
                        }
                    }
                )
                DropdownMenuItem(
                    text = { Text("Math page") },
                    onClick = {
                        onNavigateToMathPage()
                        showMoreMenu = false
                    },
                    leadingIcon = { Icon(Icons.Default.Functions, null) }
                )
                DropdownMenuItem(
                    text = { Text("Math editor") },
                    onClick = {
                        openMathEditor(MathEditorOperation.FUNCTION)
                        showMoreMenu = false
                    },
                    leadingIcon = { Icon(Icons.Default.Calculate, null) }
                )

            }
        }

        
        if (showPdfImportDialog) {
            PdfImportDialog(
                currentPageIndex = pdfImportAnchorPageIndex,
                pageCount = pdfImportAnchorPageCount,
                selectedInsertionPoint = pdfImportInsertionPoint,
                onSelectedInsertionPointChange = { pdfImportInsertionPoint = it },
                onDismissRequest = { showPdfImportDialog = false },
                onChoosePdf = {
                    showPdfImportDialog = false
                    pdfImportErrorMessage = null
                    pdfImportLauncher.launch(arrayOf("application/pdf"))
                },
            )
        }

        if (showPdfExportScreen) {
            val exportPageLayout = pageLayout
            if (exportPageLayout != null) {
                PdfExportScreen(
                    noteId = noteId,
                    defaultFileName = pdfExportDefaultFileName,
                    drawingData = drawingData,
                    pageLayout = exportPageLayout,
                    canvasConfig = canvasConfig,
                    pageContents = pageContents.toList(),
                    imageObjects = imageObjects.toList(),
                    noteContentFileStore = noteContentFileStore,
                    exporting = pdfExportInFlight,
                    onDismiss = {
                        if (!pdfExportInFlight) {
                            showPdfExportScreen = false
                        }
                    },
                    onConfirm = { fileName, options ->
                        exportPdfWithFilePicker(fileName, options)
                    },
                )
            }
        }

        if (pdfImportErrorMessage != null) {
            AlertDialog(
                onDismissRequest = { pdfImportErrorMessage = null },
                title = { Text(text = "PDF import failed") },
                text = {
                    Text(text = pdfImportErrorMessage ?: "Unable to import PDF.")
                },
                confirmButton = {
                    TextButton(onClick = { pdfImportErrorMessage = null }) {
                        Text(text = "OK")
                    }
                },
            )
        }

        if (imageImportErrorMessage != null) {
            AlertDialog(
                onDismissRequest = { imageImportErrorMessage = null },
                title = { Text(text = "Image import failed") },
                text = {
                    Text(text = imageImportErrorMessage ?: "Unable to import image.")
                },
                confirmButton = {
                    TextButton(onClick = { imageImportErrorMessage = null }) {
                        Text(text = "OK")
                    }
                },
            )
        }

        if (pdfExportErrorMessage != null) {
            AlertDialog(
                onDismissRequest = { pdfExportErrorMessage = null },
                title = { Text(text = "PDF export failed") },
                text = {
                    Text(text = pdfExportErrorMessage ?: "Unable to export PDF.")
                },
                confirmButton = {
                    TextButton(onClick = { pdfExportErrorMessage = null }) {
                        Text(text = "OK")
                    }
                },
            )
        }

        if (showMathEditor) {
            MathEditorDialog(
                visible = showMathEditor,
                request = mathEditorRequest,
                widgets = currentMathPageWidgets(),
                pageIndex = activeMathPageIndex,
                onDismiss = {
                    showMathEditor = false
                    mathModeEnabled = false
                    stylusPointPreviewPinned = false
                    setMathSelectionPreview(null)
                },
                onRequestChange = { newRequest ->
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
                onCreateWidgets = { newWidgets ->
                    addMathWidgets(newWidgets)
                    setMathSelectionPreview(null)
                    refreshMathOverlay()
                },
                onRenameSelectedWidget = { newLabel ->
                    val index = selectedMathWidgetIndex ?: return@MathEditorDialog
                    updateMathWidget(index) { widget -> widget.copy(label = newLabel) }
                },
                modifier = Modifier.align(Alignment.TopStart)
            )
        }
    }
}

@Composable
fun ToolButtonWithMenu(icon: androidx.compose.ui.graphics.vector.ImageVector, isSelected: Boolean, onClick: () -> Unit, showMenu: Boolean, onDismissMenu: () -> Unit, menuContent: @Composable ColumnScope.() -> Unit) {
    Box { IconButton(onClick = onClick) { Icon(imageVector = icon, contentDescription = null, tint = if (isSelected) ComposeColor.Yellow else ComposeColor.White) }; DropdownMenu(expanded = showMenu, onDismissRequest = onDismissMenu, offset = DpOffset(0.dp, 10.dp), properties = PopupProperties(focusable = true)) { menuContent() } }
}

@Composable
private fun PageThumbnailList(
    pageLayout: PageLayout?,
    drawingData: DrawingData,
    canvasConfig: CanvasConfig,
    canvasPageGapPx: Float,
    noteId: Long,
    pageContents: List<PageContentData>,
    imageObjects: List<ImageObjectData>,
    noteContentFileStore: NoteContentFileStore?,
    onPageSelected: (Int) -> Unit
) {
    if (pageLayout == null) return
    
    val context = LocalContext.current
    val sharedRenderer = remember(context) { com.lavacrafter.notes.ink.InkBackendFactory.createHistoryRenderer(context) }
    
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(vertical = 8.dp)
    ) {
        items(pageLayout.pageSpecs) { spec ->
            PageThumbnailItem(
                spec = spec,
                pageLayout = pageLayout,
                drawingData = drawingData,
                canvasConfig = canvasConfig,
                canvasPageGapPx = canvasPageGapPx,
                noteId = noteId,
                pageContents = pageContents,
                imageObjects = imageObjects,
                noteContentFileStore = noteContentFileStore,
                renderer = sharedRenderer,
                onPageSelected = onPageSelected
            )
        }
    }
}

@Composable
private fun PageThumbnailItem(
    spec: PageSpec,
    pageLayout: PageLayout?,
    drawingData: DrawingData,
    canvasConfig: CanvasConfig,
    canvasPageGapPx: Float,
    noteId: Long,
    pageContents: List<PageContentData>,
    imageObjects: List<ImageObjectData>,
    noteContentFileStore: NoteContentFileStore?,
    renderer: com.lavacrafter.notes.ink.InkHistoryRenderer,
    onPageSelected: (Int) -> Unit
) {
    val context = LocalContext.current
    val thumbnailImageRenderer = remember { com.lavacrafter.notes.ink.ImageObjectRenderer() }
    val bitmapState = produceState<android.graphics.Bitmap?>(initialValue = null, spec, drawingData.contentRevision, imageObjects.hashCode()) {
        delay(300)
        withContext(Dispatchers.Default) {
            val layout = pageLayout
            val pageWidth = layout?.documentWidthPx ?: 800f
            val pageSpec = layout?.pageSpecs?.getOrNull(spec.index)
            val pageHeight = pageSpec?.bottomPx ?: 1200f
            val pageTop = pageSpec?.topPx ?: 0f
            
            val thumbWidth = 120
            val thumbHeight = (120 * (pageHeight / pageWidth)).toInt().coerceAtLeast(1)
            
            val bitmap = android.graphics.Bitmap.createBitmap(thumbWidth, thumbHeight, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            canvas.drawColor(ComposeColor(0xFFF0F0F0).toArgb())
            
            val scale = thumbWidth / pageWidth
            val transform = CanvasViewportTransform(
                scale = scale,
                offsetX = 0f,
                offsetY = -pageTop * scale
            )
            
            renderer.render(
                canvas,
                InkHistoryRenderState(
                    drawingData = drawingData,
                    hiddenStrokeIds = emptySet(),
                    canvasConfig = canvasConfig,
                    canvasDimensions = android.util.Size(pageWidth.toInt(), pageHeight.toInt()),
                    pageLayout = layout,
                    pageGapPx = canvasPageGapPx,
                    viewportTransform = transform,
                    viewportRect = RectF(0f, pageTop, pageWidth, pageHeight),
                    contentRevision = drawingData.contentRevision,
                    noteId = noteId,
                    pageContents = pageContents,
                    imageObjects = imageObjects,
                    noteContentFileStore = noteContentFileStore,
                    pageBackgroundRenderer = PageBackgroundRenderer(context),
                    preferLowQualityPdf = true,
                    renderImageObjects = false,
                )
            )
            canvas.save()
            try {
                canvas.concat(transform.documentToScreenMatrix())
                imageObjects
                    .filter { it.pageIndex == spec.index }
                    .forEach { imageObject ->
                        thumbnailImageRenderer.renderImage(
                            canvas = canvas,
                            imageObject = imageObject,
                            noteId = noteId,
                            fileStore = noteContentFileStore,
                            pageTopPx = pageTop,
                            scale = scale,
                        )
                    }
            } finally {
                canvas.restore()
            }
            value = bitmap
        }
    }
    
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onPageSelected(spec.index) },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .width(120.dp)
                .height(120.dp * (spec.heightPx / spec.widthPx))
                .clip(RoundedCornerShape(4.dp))
                .background(ComposeColor(0xFFF0F0F0))
                .border(1.dp, ComposeColor.Gray, RoundedCornerShape(4.dp)),
            contentAlignment = Alignment.Center
        ) {
            if (bitmapState.value != null) {
                Image(
                    bitmap = bitmapState.value!!.asImageBitmap(),
                    contentDescription = "Page ${spec.index + 1} thumbnail",
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    Icons.Default.Description,
                    contentDescription = null,
                    tint = ComposeColor.Gray,
                    modifier = Modifier.size(40.dp)
                )
            }
        }
        Text(
            text = "Page ${spec.index + 1}",
            style = MaterialTheme.typography.labelSmall,
            color = ComposeColor.White,
            modifier = Modifier.padding(top = 4.dp)
        )
    }
}
