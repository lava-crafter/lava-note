package com.lavacrafter.lavanote

import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.view.GestureDetector
import android.view.InputDevice
import android.view.MotionEvent
import android.view.SurfaceView
import android.widget.OverScroller
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.Gesture
import androidx.compose.material.icons.filled.Hexagon
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as ComposeSize
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.drawscope.Stroke as ComposeStroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.PopupProperties
import androidx.compose.runtime.withFrameNanos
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
import com.lavacrafter.lavanote.data.AppPreferences
import com.lavacrafter.lavanote.data.HistoryAction
import com.lavacrafter.lavanote.data.NoteContentRepository
import com.lavacrafter.lavanote.data.DrawingData
import com.lavacrafter.lavanote.manager.StrokeManager
import com.lavacrafter.lavanote.manager.Stroke
import com.lavacrafter.lavanote.model.Brush
import com.lavacrafter.lavanote.model.CanvasConfig
import com.lavacrafter.lavanote.model.CanvasViewportTransform
import com.lavacrafter.lavanote.model.PageLayout
import com.lavacrafter.lavanote.model.PenMode
import com.lavacrafter.lavanote.model.ToolType
import android.view.Surface
import android.view.SurfaceHolder
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlin.math.roundToInt

private const val MAX_UNDO_STEPS = 50

private fun nextPenMode(mode: PenMode): PenMode {
    return when (mode) {
        PenMode.FOUNTAIN_PEN -> PenMode.BALLPOINT_PEN
        PenMode.BALLPOINT_PEN -> PenMode.PENCIL
        PenMode.PENCIL -> PenMode.FOUNTAIN_PEN
        PenMode.FIXED -> PenMode.FOUNTAIN_PEN
    }
}

private fun penModeLabel(mode: PenMode): String {
    return when (mode) {
        PenMode.FOUNTAIN_PEN -> "钢笔"
        PenMode.BALLPOINT_PEN -> "圆珠笔"
        PenMode.PENCIL -> "铅笔"
        PenMode.FIXED -> "固定"
    }
}

private fun penModeDescription(mode: PenMode): String {
    return when (mode) {
        PenMode.FOUNTAIN_PEN -> "钢笔 (压感)"
        PenMode.BALLPOINT_PEN -> "圆珠笔 (固定)"
        PenMode.PENCIL -> "铅笔 (透明度)"
        PenMode.FIXED -> "固定"
    }
}

private fun colorBrightness(color: ComposeColor): Float {
    val hsv = FloatArray(3)
    Color.colorToHSV(color.toArgb(), hsv)
    return hsv[2].coerceIn(0f, 1f)
}

private fun applyBrightness(color: ComposeColor, brightness: Float): ComposeColor {
    val hsv = FloatArray(3)
    Color.colorToHSV(color.toArgb(), hsv)
    hsv[2] = brightness.coerceIn(0f, 1f)
    return ComposeColor(Color.HSVToColor(hsv))
}

private fun addUndoAction(drawingData: DrawingData, action: HistoryAction) {
    drawingData.undoStack.add(action)
    while (drawingData.undoStack.size > MAX_UNDO_STEPS) {
        drawingData.undoStack.removeAt(0)
    }
}

private fun removeStrokeById(strokes: MutableList<Stroke>, id: Int) {
    val idx = strokes.indexOfFirst { it.id == id }
    if (idx != -1) {
        strokes.removeAt(idx)
    }
}

private fun removeStrokesById(strokes: MutableList<Stroke>, toRemove: List<Stroke>) {
    if (toRemove.isEmpty()) return
    val ids = toRemove.map { it.id }.toHashSet()
    strokes.removeAll { it.id in ids }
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

@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3Api::class)
private fun eraseStrokesAt(x: Float, y: Float, radius: Float, drawingData: DrawingData): List<Stroke> {
    synchronized(drawingData.lock) {
        val selectionBox = ImmutableBox.fromCenterAndDimensions(ImmutableVec(x, y), radius * 2, radius * 2)
        val iterator = drawingData.strokes.iterator()
        val removedStrokes = mutableListOf<Stroke>()
        while (iterator.hasNext()) {
            val stroke = iterator.next()
            if (stroke.inkStroke.shape.intersects(selectionBox, AffineTransform.IDENTITY)) {
                iterator.remove()
                removedStrokes.add(stroke)
            }
        }
        if (removedStrokes.isNotEmpty()) {
            addUndoAction(drawingData, HistoryAction.RemoveStrokes(removedStrokes))
            drawingData.redoStack.clear()
        }
        return removedStrokes
    }
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3Api::class)
@Composable
fun CanvasScreen(
    noteId: Long,
    strokeManager: StrokeManager,
    contentRepository: NoteContentRepository,
    onPreviewPathUpdated: (String?) -> Unit,
    onNavigateBack: () -> Unit = {}
) {
    val drawingData = remember(noteId) { DrawingData() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val persistenceScope = (context as? ComponentActivity)?.lifecycleScope ?: scope
    val pendingOperationCount = remember(noteId) { AtomicInteger(0) }
    val compactInFlight = remember(noteId) { AtomicBoolean(false) }
    val compactJobRef = remember(noteId) { AtomicReference<Job?>(null) }
    val exitNavigationInProgress = remember(noteId) { AtomicBoolean(false) }
    var loadVersion by remember(noteId) { mutableStateOf(0) }
    var appliedLoadVersion by remember(noteId) { mutableStateOf(-1) }
    val selectionController = remember(noteId) { SelectionController() }
    val selectionOverlayViewRef = remember { mutableStateOf<SelectionOverlayView?>(null) }
    var selectionMenuVisible by remember { mutableStateOf(false) }
    var selectionMenuAnchor by remember { mutableStateOf<Offset?>(null) }
    var scale by remember { mutableStateOf(-1f) }
    var offsetX by remember { mutableStateOf(0f) }
    var offsetY by remember { mutableStateOf(0f) }
    var isTransforming by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val appPreferences = remember(context.applicationContext) { AppPreferences(context.applicationContext) }
    val defaultCanvasConfig by appPreferences.defaultCanvasConfig.collectAsState(initial = CanvasConfig())
    val isStylusOnlyFlow by appPreferences.isStylusOnly.collectAsState(initial = true)
    val useSdkInProgressRenderer = true
    val noteDao = remember(context.applicationContext) { com.lavacrafter.lavanote.data.AppDatabase.getDatabase(context.applicationContext).noteDao() }
    var inProgressStrokeId by remember { mutableStateOf<Int?>(null) }
    var inProgressInkId by remember { mutableStateOf<InProgressStrokeId?>(null) }
    var activePointerId by remember { mutableStateOf(-1) }
    var inProgressOverlayVisible by remember { mutableStateOf(false) }
    val inProgressInkBrushes = remember(noteId) { mutableStateMapOf<InProgressStrokeId, Brush>() }
    val committedInkIds = remember(noteId) { mutableStateMapOf<InProgressStrokeId, Boolean>() }
    val pendingStrokesByInkId = remember(noteId) { mutableStateMapOf<InProgressStrokeId, Stroke>() }
    val inProgressViewRef = remember { mutableStateOf<InProgressStrokesView?>(null) }
    val historyCanvasViewRef = remember { mutableStateOf<HistoryCanvasView?>(null) }
    var selectionOverlayLongPressDetector by remember { mutableStateOf<GestureDetector?>(null) }
    var savedCanvasPageHeight by remember(noteId) { mutableStateOf<Float?>(null) }
    var viewportFlingJob by remember(noteId) { mutableStateOf<Job?>(null) }
    val viewportScroller = remember(context.applicationContext) { OverScroller(context.applicationContext) }
    val canvasTopGapPx = with(density) { 12.dp.toPx() }
    val canvasPageGapPx = with(density) { 18.dp.toPx() }

    fun snapshotCurrentStrokes(): List<Stroke> = synchronized(drawingData.lock) { drawingData.strokes.toList() }

    fun persistChanges(label: String, block: suspend () -> Unit): Job = persistenceScope.launch {
        try {
            block()
        } catch (t: Throwable) {
            if (t is java.util.concurrent.CancellationException) {
                throw t
            }
            android.util.Log.e("CanvasScreen", "$label failed", t)
        }
    }

    fun recordPendingOperation() {
        pendingOperationCount.incrementAndGet()
    }

    fun compactNow(): Job? {
        compactJobRef.get()?.takeIf { it.isActive }?.let { return it }
        if (!compactInFlight.compareAndSet(false, true)) {
            return compactJobRef.get()?.takeIf { it.isActive }
        }
        val activeStrokeId = inProgressStrokeId
        if (activeStrokeId == null && pendingOperationCount.get() == 0) {
            compactInFlight.set(false)
            return compactJobRef.get()?.takeIf { it.isActive }
        }
        var unfinishedStroke: Stroke? = null
        if (activeStrokeId != null) {
            unfinishedStroke = strokeManager.finishStroke(activeStrokeId, null)
            val activeInkId = inProgressInkId
            if (activeInkId != null) {
                committedInkIds[activeInkId] = true
                inProgressInkBrushes.remove(activeInkId)
                pendingStrokesByInkId.remove(activeInkId)
            }
            inProgressStrokeId = null
            inProgressInkId = null
            activePointerId = -1
            inProgressOverlayVisible = false

            unfinishedStroke?.let { stroke ->
                synchronized(drawingData.lock) {
                    if (drawingData.strokes.none { it.id == stroke.id }) {
                        drawingData.strokes.add(stroke)
                        addUndoAction(drawingData, HistoryAction.AddStroke(stroke))
                        drawingData.redoStack.clear()
                    }
                }
                historyCanvasViewRef.value?.addStroke(stroke)
            }
        }

        val currentStrokes = snapshotCurrentStrokes()
        val job = persistChanges("compact noteId=$noteId") {
            var compactSucceeded = false
            try {
                unfinishedStroke?.let { stroke ->
                    contentRepository.appendAdd(noteId, stroke)
                    recordPendingOperation()
                }
                val previewPath = contentRepository.compact(noteId, currentStrokes)
                compactSucceeded = true
                onPreviewPathUpdated(previewPath)
            } finally {
                if (compactSucceeded) {
                    pendingOperationCount.set(0)
                }
                compactInFlight.set(false)
            }
        }
        compactJobRef.set(job)
        return job
    }

    var savedCanvasWidth by remember(noteId) { mutableStateOf<Float?>(null) }
    var savedCanvasHeight by remember(noteId) { mutableStateOf<Float?>(null) }

    LaunchedEffect(noteId) {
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
            com.lavacrafter.lavanote.data.NoteLoadResult(strokes = emptyList(), pendingOperationCount = 0)
        }
        synchronized(drawingData.lock) {
            drawingData.strokes.clear()
            drawingData.strokes.addAll(result.strokes)
            drawingData.undoStack.clear()
            drawingData.redoStack.clear()
        }
        selectionController.clearSelection()
        selectionMenuVisible = false
        selectionMenuAnchor = null
        historyCanvasViewRef.value?.hiddenStrokeIds = emptySet()
        selectionOverlayViewRef.value?.clearSelection()
        pendingOperationCount.set(result.pendingOperationCount)
        loadVersion += 1
        historyCanvasViewRef.value?.rebuildHistory()
    }
    
    var selectedToolType by remember { mutableStateOf(ToolType.PEN) }
    var palmRejectionEnabled by remember(isStylusOnlyFlow) { mutableStateOf(isStylusOnlyFlow) }
    var penColor by remember { mutableStateOf(ComposeColor.Black) }
    var penSize by remember { mutableStateOf(5f) }
    var penMode by remember { mutableStateOf(PenMode.FOUNTAIN_PEN) }
    var penOpacity by remember { mutableStateOf(0.75f) }
    var highlighterColor by remember { mutableStateOf(ComposeColor.Yellow) }
    var highlighterSize by remember { mutableStateOf(30f) }
    var highlighterAlpha by remember { mutableStateOf(0.4f) }
    var highlighterPaletteBaseColor by remember { mutableStateOf(highlighterColor) }
    var highlighterPaletteBrightness by remember { mutableStateOf(colorBrightness(highlighterColor)) }
    var eraserSize by remember { mutableStateOf(40f) }
    var cursorPosition by remember { mutableStateOf<Offset?>(null) }
    var isEraserActive by remember { mutableStateOf(false) }
    var activeMenuTool by remember { mutableStateOf<ToolType?>(null) }
    var shapesModeEnabled by remember { mutableStateOf(false) }
    val canvasConfig = defaultCanvasConfig
    var quickDotMenuIndex by remember { mutableStateOf<Int?>(null) }
    var quickDotArmedIndex by remember { mutableStateOf<Int?>(null) }
    val quickColors = remember {
        mutableStateListOf(
            ComposeColor.Black,
            ComposeColor.Red,
            ComposeColor(0xFF1976D2),
            ComposeColor(0xFF2E7D32),
            ComposeColor(0xFFF9A825)
        )
    }
    val recentColors = remember {
        mutableStateListOf(
            ComposeColor.Black,
            ComposeColor.Red,
            ComposeColor(0xFF1976D2),
            ComposeColor(0xFF2E7D32),
            ComposeColor(0xFFF9A825),
            ComposeColor(0xFF6A1B9A),
            ComposeColor(0xFF00897B),
            ComposeColor(0xFF5D4037),
            ComposeColor(0xFF424242),
            ComposeColor(0xFF546E7A)
        )
    }
    var brushPaletteBaseColor by remember { mutableStateOf(penColor) }
    var brushPaletteBrightness by remember { mutableStateOf(colorBrightness(penColor)) }
    var quickPaletteBaseColor by remember { mutableStateOf(ComposeColor.Black) }
    var quickPaletteBrightness by remember { mutableStateOf(1f) }
    val toolbarHeightDp = 60.dp
    val toolbarHeightPx = with(density) { toolbarHeightDp.toPx() }
    val selectionHandleTouchRadiusPx = with(density) { 48.dp.toPx() }

    fun cancelViewportFling() {
        viewportFlingJob?.cancel()
        viewportFlingJob = null
        viewportScroller.abortAnimation()
    }

    fun currentDocumentHeightPx(): Float? {
        return savedCanvasHeight ?: defaultCanvasConfig.dimensions?.height?.toFloat()
    }

    fun currentPageHeightPx(): Float? {
        return savedCanvasPageHeight ?: defaultCanvasConfig.dimensions?.height?.toFloat()
    }

    fun persistCanvasHeight(totalHeight: Float, pageHeight: Float) {
        val currentWidth = savedCanvasWidth ?: return
        if (savedCanvasHeight != null && kotlin.math.abs(savedCanvasHeight!! - totalHeight) < 0.5f) {
            return
        }
        savedCanvasHeight = totalHeight
        savedCanvasPageHeight = pageHeight
        historyCanvasViewRef.value?.documentHeightPx = totalHeight
        historyCanvasViewRef.value?.pageSize = android.util.Size(currentWidth.toInt(), pageHeight.toInt())
        persistChanges("updateCanvasSize noteId=$noteId") {
            val note = noteDao.getNoteById(noteId) ?: return@persistChanges
            if (note.canvasHeight != totalHeight || note.canvasPageHeight != pageHeight || note.canvasWidth != currentWidth) {
                noteDao.updateNote(
                    note.copy(
                        canvasWidth = currentWidth,
                        canvasHeight = totalHeight,
                        canvasPageHeight = pageHeight
                    )
                )
            }
        }
    }

    fun normalizedViewportOffsets(
        proposedOffsetX: Float,
        proposedOffsetY: Float,
        currentScale: Float,
        viewportWidth: Float,
        viewportHeight: Float
    ): Offset {
        val pageWidthPx = savedCanvasWidth ?: defaultCanvasConfig.dimensions?.width?.toFloat()
            ?: return Offset(proposedOffsetX, proposedOffsetY)
        val pageHeightPx = currentPageHeightPx() ?: return Offset(proposedOffsetX, proposedOffsetY)
        val documentHeightPx = currentDocumentHeightPx()?.coerceAtLeast(pageHeightPx) ?: pageHeightPx
        val contentWidthPx = pageWidthPx * currentScale
        val contentHeightPx = documentHeightPx * currentScale
        val topAnchorY = toolbarHeightPx + canvasTopGapPx
        val visibleHeightPx = (viewportHeight - topAnchorY).coerceAtLeast(1f)

        val clampedX = if (contentWidthPx <= viewportWidth) {
            (viewportWidth - contentWidthPx) / 2f
        } else {
            proposedOffsetX.coerceIn(viewportWidth - contentWidthPx, 0f)
        }

        val bottomLimitY = if (contentHeightPx <= visibleHeightPx) {
            topAnchorY
        } else {
            topAnchorY - (contentHeightPx - visibleHeightPx)
        }

        val clampedY = proposedOffsetY.coerceIn(bottomLimitY, topAnchorY)
        return Offset(clampedX, clampedY)
    }

    fun startViewportFling(velocityX: Float, velocityY: Float, viewportWidth: Float, viewportHeight: Float) {
        val pageWidthPx = savedCanvasWidth ?: defaultCanvasConfig.dimensions?.width?.toFloat() ?: return
        val pageHeightPx = currentPageHeightPx() ?: return
        val currentScale = if (scale < 0f) 1f else scale
        val documentHeightPx = currentDocumentHeightPx()?.coerceAtLeast(pageHeightPx) ?: pageHeightPx
        val topAnchorY = toolbarHeightPx + canvasTopGapPx
        val contentWidthPx = pageWidthPx * currentScale
        val contentHeightPx = documentHeightPx * currentScale
        val visibleHeightPx = (viewportHeight - topAnchorY).coerceAtLeast(1f)
        val minX = if (contentWidthPx <= viewportWidth) {
            ((viewportWidth - contentWidthPx) / 2f).roundToInt()
        } else {
            (viewportWidth - contentWidthPx).roundToInt()
        }
        val maxX = if (contentWidthPx <= viewportWidth) {
            ((viewportWidth - contentWidthPx) / 2f).roundToInt()
        } else {
            0
        }
        val minY = if (contentHeightPx <= visibleHeightPx) {
            topAnchorY.roundToInt()
        } else {
            (topAnchorY - (contentHeightPx - visibleHeightPx)).roundToInt()
        }
        val maxY = topAnchorY.roundToInt()

        cancelViewportFling()
        viewportScroller.fling(
            offsetX.roundToInt(),
            offsetY.roundToInt(),
            velocityX.roundToInt(),
            velocityY.roundToInt(),
            minX,
            maxX,
            minY,
            maxY,
            0,
            0
        )
        viewportFlingJob = scope.launch {
            isTransforming = true
            try {
                while (viewportScroller.computeScrollOffset()) {
                    val updatedOffsets = normalizedViewportOffsets(
                        proposedOffsetX = viewportScroller.currX.toFloat(),
                        proposedOffsetY = viewportScroller.currY.toFloat(),
                        currentScale = if (scale < 0f) 1f else scale,
                        viewportWidth = viewportWidth,
                        viewportHeight = viewportHeight
                    )
                    offsetX = updatedOffsets.x
                    offsetY = updatedOffsets.y
                    withFrameNanos { }
                }
            } finally {
                isTransforming = false
                viewportFlingJob = null
            }
        }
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

    val currentBrush = remember(selectedToolType, penColor, penSize, penMode, penOpacity, highlighterColor, highlighterSize, highlighterAlpha, eraserSize) {
        when (selectedToolType) {
            ToolType.PEN -> {
                val penBrushColor = when (penMode) {
                    PenMode.PENCIL -> penColor.copy(alpha = penOpacity)
                    else -> penColor
                }
                Brush(ToolType.PEN, penBrushColor.toArgb(), penSize, if (penMode == PenMode.PENCIL) penOpacity else 1f, penMode)
            }
            ToolType.HIGHLIGHTER -> Brush(ToolType.HIGHLIGHTER, highlighterColor.copy(alpha = highlighterAlpha).toArgb(), highlighterSize, highlighterAlpha, PenMode.FIXED)
            ToolType.ERASER -> Brush(ToolType.ERASER, Color.WHITE, eraserSize, 1f, PenMode.FIXED)
            ToolType.LASSO -> Brush.createDefault()
        }
    }
    val selectedToolTypeState = rememberUpdatedState(selectedToolType)
    val palmRejectionEnabledState = rememberUpdatedState(palmRejectionEnabled)
    val currentBrushState = rememberUpdatedState(currentBrush)

    fun pushRecentColor(color: ComposeColor) {
        val existingIndex = recentColors.indexOfFirst { it == color }
        if (existingIndex >= 0) {
            recentColors.removeAt(existingIndex)
        }
        recentColors.add(0, color)
        while (recentColors.size > 10) {
            recentColors.removeAt(recentColors.size - 1)
        }
    }

    fun applyActiveColor(color: ComposeColor) {
        when (selectedToolType) {
            ToolType.PEN -> {
                penColor = color
                pushRecentColor(color)
            }
            ToolType.HIGHLIGHTER -> {
                highlighterColor = color
                pushRecentColor(color)
            }
            else -> Unit
        }
    }

    LaunchedEffect(penColor) {
        brushPaletteBaseColor = penColor
        brushPaletteBrightness = colorBrightness(penColor)
    }

    LaunchedEffect(highlighterColor) {
        highlighterPaletteBaseColor = highlighterColor
        highlighterPaletteBrightness = colorBrightness(highlighterColor)
    }

    LaunchedEffect(selectedToolType) {
        if (selectedToolType != ToolType.LASSO) {
            selectionMenuVisible = false
        }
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

    fun currentCanvasScale(): Float {
        return if (scale < 0f) 1f else scale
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
        val selectedIds = selectionController.selectedStrokeIds.toSet()
        if (selectedIds.isEmpty()) {
            return emptyList()
        }
        return synchronized(drawingData.lock) {
            drawingData.strokes.filter { it.id in selectedIds }
        }
    }

    fun refreshSelectionOverlay(previewVisible: Boolean = selectionController.mode == SelectionMode.TRANSFORMING) {
        val overlayView = selectionOverlayViewRef.value ?: return
        overlayView.updateSelection(
            bounds = selectionController.selectionBounds,
            transform = selectionController.transform,
            lassoPoints = selectionController.lassoPoints,
            previewStrokes = if (previewVisible) selectedStrokesSnapshot() else emptyList(),
            previewVisible = previewVisible,
            displayScale = currentCanvasScale()
        )
        if (selectionMenuVisible) {
            selectionMenuAnchor = selectionMenuAnchorForBounds(
                selectionController.selectionBounds,
                selectionController.transform,
                viewportTransform
            )
        }
    }

    fun clearSelectionUi() {
        selectionController.clearSelection()
        selectionMenuVisible = false
        selectionMenuAnchor = null
        historyCanvasViewRef.value?.hiddenStrokeIds = emptySet()
        selectionOverlayViewRef.value?.clearSelection()
    }

    fun keepSelectionVisible() {
        selectionMenuVisible = false
        selectionMenuAnchor = null
        refreshSelectionOverlay(previewVisible = selectionController.mode == SelectionMode.TRANSFORMING)
    }

    fun rebuildSelectionFromCurrentStrokes(showMenu: Boolean = false) {
        val selectedIds = selectionController.selectedStrokeIds.toList()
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

        selectionController.setSelection(selectedIds, bounds)
        historyCanvasViewRef.value?.hiddenStrokeIds = if (selectionController.mode == SelectionMode.TRANSFORMING) selectedIds.toSet() else emptySet()
        refreshSelectionOverlay(previewVisible = selectionController.mode == SelectionMode.TRANSFORMING)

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
        val clipboardStrokeData = selectionController.clipboardStrokeData
        if (clipboardStrokeData.isEmpty()) {
            return false
        }

        val sourceBounds = selectionBoundsFromStrokeData(clipboardStrokeData) ?: return false
        val translationX = anchorDocument.x - sourceBounds.centerX
        val translationY = anchorDocument.y - sourceBounds.centerY
        val pastedStrokes = clipboardStrokeData.mapNotNull { strokeData ->
            strokeManager.buildStrokeFromData(
                strokeData = strokeData,
                strokeId = strokeManager.allocateStrokeId(),
                translationX = translationX,
                translationY = translationY
            )
        }
        if (pastedStrokes.isEmpty()) {
            return false
        }

        clearSelectionUi()
        synchronized(drawingData.lock) {
            drawingData.strokes.addAll(pastedStrokes)
            addUndoAction(drawingData, HistoryAction.ReplaceStrokes(emptyList(), pastedStrokes))
            drawingData.redoStack.clear()
        }
        persistSelectionMutation(addedStrokes = pastedStrokes)
        selectionController.setSelection(
            pastedStrokes.map { it.id },
            selectionBoundsFromStrokes(pastedStrokes)
        )
        historyCanvasViewRef.value?.hiddenStrokeIds = emptySet()
        historyCanvasViewRef.value?.rebuildHistory()
        refreshSelectionOverlay(previewVisible = false)
        openSelectionMenu()
        return true
    }

    fun beginSelectionMoveOrTransform(handle: SelectionHandle, pointerCanvas: Offset) {
        selectionMenuVisible = false
        selectionMenuAnchor = null
        selectionController.beginTransform(handle, pointerCanvas)
        historyCanvasViewRef.value?.hiddenStrokeIds = selectionController.selectedStrokeIds.toSet()
        refreshSelectionOverlay(previewVisible = true)
    }

    fun beginNewLasso(pointerCanvas: Offset) {
        clearSelectionUi()
        selectionController.beginLasso()
        selectionController.lassoPoints.add(pointerCanvas)
        refreshSelectionOverlay(previewVisible = false)
    }

    fun appendLassoPoint(pointerCanvas: Offset) {
        if (selectionController.lassoPoints.isEmpty()) {
            selectionController.lassoPoints.add(pointerCanvas)
            refreshSelectionOverlay(previewVisible = false)
            return
        }

        val lastPoint = selectionController.lassoPoints.last()
        val deltaX = pointerCanvas.x - lastPoint.x
        val deltaY = pointerCanvas.y - lastPoint.y
        if (deltaX * deltaX + deltaY * deltaY >= 9f) {
            selectionController.lassoPoints.add(pointerCanvas)
            refreshSelectionOverlay(previewVisible = false)
        }
    }

    fun finalizeLassoSelection() {
        val lassoPoints = selectionController.lassoPoints.toList()
        selectionController.finishLasso()
        if (lassoPoints.isEmpty()) {
            clearSelectionUi()
            return
        }

        val selectedStrokes = synchronized(drawingData.lock) {
            drawingData.strokes.filter { strokeIntersectsLasso(it, lassoPoints) }
        }
        if (selectedStrokes.isEmpty()) {
            clearSelectionUi()
            return
        }

        val selectedIds = selectedStrokes.map { it.id }
        val bounds = selectionBoundsFromStrokes(selectedStrokes)
        if (bounds == null) {
            clearSelectionUi()
            return
        }

        selectionController.setSelection(selectedIds, bounds)
        historyCanvasViewRef.value?.hiddenStrokeIds = emptySet()
        refreshSelectionOverlay(previewVisible = false)
        openSelectionMenu()
    }

    fun commitSelectionTransform() {
        val gestureStart = selectionController.gestureStart ?: return
        val currentBounds = selectionController.selectionBounds ?: return
        val selectedIds = selectionController.selectedStrokeIds.toList()
        if (selectedIds.isEmpty()) {
            clearSelectionUi()
            return
        }

        val sourceStrokes = synchronized(drawingData.lock) {
            drawingData.strokes.filter { it.id in selectedIds }
        }
        if (sourceStrokes.isEmpty()) {
            clearSelectionUi()
            return
        }

        val matrix = buildSelectionMatrix(currentBounds, selectionController.transform)
        val transformedStrokes = sourceStrokes.mapNotNull { stroke -> transformStroke(stroke, matrix, strokeManager) }
        if (transformedStrokes.isEmpty()) {
            selectionController.cancelTransform()
            historyCanvasViewRef.value?.hiddenStrokeIds = emptySet()
            refreshSelectionOverlay(previewVisible = false)
            return
        }

        synchronized(drawingData.lock) {
            removeStrokesById(drawingData.strokes, sourceStrokes)
            drawingData.strokes.addAll(transformedStrokes)
            addUndoAction(drawingData, HistoryAction.ReplaceStrokes(sourceStrokes, transformedStrokes))
            drawingData.redoStack.clear()
        }
        persistSelectionMutation(
            removedIds = sourceStrokes.map { it.id },
            addedStrokes = transformedStrokes
        )
        selectionController.setSelection(selectedIds, selectionBoundsFromStrokes(transformedStrokes))
        historyCanvasViewRef.value?.hiddenStrokeIds = emptySet()
        historyCanvasViewRef.value?.rebuildHistory()
        selectionMenuVisible = false
        selectionMenuAnchor = null
        refreshSelectionOverlay(previewVisible = false)
        android.util.Log.d("CanvasScreen", "commitSelectionTransform handle=${gestureStart.handle} strokes=${transformedStrokes.size}")
    }

    fun cancelSelectionTransform() {
        selectionController.cancelTransform()
        historyCanvasViewRef.value?.hiddenStrokeIds = emptySet()
        selectionMenuVisible = false
        selectionMenuAnchor = selectionMenuAnchorForBounds(
            selectionController.selectionBounds,
            selectionController.transform,
            viewportTransform
        )
        refreshSelectionOverlay(previewVisible = false)
    }

    fun handleLassoTouchEvent(event: MotionEvent): Boolean {
        val actionIndex = event.actionIndex
        val pointerId = event.getPointerId(actionIndex)

        val toolCheckIndex = when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (activePointerId != -1) event.findPointerIndex(activePointerId) else actionIndex
            else -> actionIndex
        }

        if (toolCheckIndex != -1) {
            val toolType = event.getToolType(toolCheckIndex)
            if (palmRejectionEnabled && toolType != MotionEvent.TOOL_TYPE_STYLUS && toolType != MotionEvent.TOOL_TYPE_MOUSE) {
                return false
            }
        }

        val currentScale = currentCanvasScale()
        val currentPoint = viewportTransform.screenToDocument(Offset(event.getX(actionIndex), event.getY(actionIndex)))

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                selectionOverlayViewRef.value?.parent?.requestDisallowInterceptTouchEvent(true)
                activePointerId = pointerId
                val bounds = selectionController.selectionBounds
                if (bounds != null && selectionController.hasSelection()) {
                    val handle = hitTestSelectionHandle(
                        point = currentPoint,
                        bounds = bounds,
                        transform = selectionController.transform,
                        handleRadius = selectionHandleTouchRadiusPx / currentScale,
                        rotationHandleOffset = 34f / currentScale
                    )
                    if (handle != SelectionHandle.NONE) {
                        beginSelectionMoveOrTransform(handle, currentPoint)
                        return true
                    }

                    if (hitTestSelectionBody(currentPoint, bounds, selectionController.transform)) {
                        beginSelectionMoveOrTransform(SelectionHandle.MOVE, currentPoint)
                        return true
                    }
                }

                beginNewLasso(currentPoint)
            }

            MotionEvent.ACTION_MOVE -> {
                if (activePointerId != -1) {
                    val pointerIndex = event.findPointerIndex(activePointerId)
                    if (pointerIndex != -1) {
                        val movePoint = viewportTransform.screenToDocument(Offset(event.getX(pointerIndex), event.getY(pointerIndex)))
                        when (selectionController.mode) {
                            SelectionMode.LASSOING -> appendLassoPoint(movePoint)
                            SelectionMode.TRANSFORMING -> {
                                val gestureStart = selectionController.gestureStart
                                if (gestureStart != null) {
                                    selectionController.transform = computeSelectionTransform(gestureStart, movePoint)
                                    refreshSelectionOverlay(previewVisible = true)
                                }
                            }

                            else -> Unit
                        }
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (pointerId == activePointerId) {
                    when (selectionController.mode) {
                        SelectionMode.LASSOING -> finalizeLassoSelection()
                        SelectionMode.TRANSFORMING -> commitSelectionTransform()
                        else -> Unit
                    }
                    activePointerId = -1
                }
                selectionOverlayViewRef.value?.parent?.requestDisallowInterceptTouchEvent(false)
            }

            MotionEvent.ACTION_CANCEL -> {
                when (selectionController.mode) {
                    SelectionMode.LASSOING -> clearSelectionUi()
                    SelectionMode.TRANSFORMING -> cancelSelectionTransform()
                    else -> Unit
                }
                activePointerId = -1
                selectionOverlayViewRef.value?.parent?.requestDisallowInterceptTouchEvent(false)
            }
        }

        return true
    }

    fun copySelection() {
        val selectedStrokes = selectedStrokesSnapshot()
        if (selectedStrokes.isEmpty()) {
            return
        }
        selectionController.clipboardStrokeData = selectedStrokes.map { strokeManager.toStrokeData(it) }
        selectionMenuVisible = false
    }

    fun deleteSelection(keepClipboard: Boolean = false) {
        val selectedStrokes = selectedStrokesSnapshot()
        if (selectedStrokes.isEmpty()) {
            return
        }
        if (!keepClipboard) {
            selectionController.clipboardStrokeData = emptyList()
        }
        synchronized(drawingData.lock) {
            removeStrokesById(drawingData.strokes, selectedStrokes)
            addUndoAction(drawingData, HistoryAction.RemoveStrokes(selectedStrokes))
            drawingData.redoStack.clear()
        }
        persistSelectionMutation(removedIds = selectedStrokes.map { it.id })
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
        var removedIds: List<Int> = emptyList()
        var addedStrokes: List<Stroke> = emptyList()
        synchronized(drawingData.lock) {
            if (drawingData.undoStack.isEmpty()) {
                return
            }
            val action = drawingData.undoStack.removeAt(drawingData.undoStack.size - 1)
            when (action) {
                is HistoryAction.AddStroke -> {
                    removeStrokeById(drawingData.strokes, action.stroke.id)
                    removedIds = listOf(action.stroke.id)
                }

                is HistoryAction.RemoveStrokes -> {
                    drawingData.strokes.addAll(action.strokes)
                    addedStrokes = action.strokes
                }

                is HistoryAction.ReplaceStrokes -> {
                    removeStrokesById(drawingData.strokes, action.added)
                    drawingData.strokes.addAll(action.removed)
                    removedIds = action.added.map { it.id }
                    addedStrokes = action.removed
                }
            }
            drawingData.redoStack.add(action)
            historyCanvasViewRef.value?.rebuildHistory()
        }

        if (removedIds.isNotEmpty() || addedStrokes.isNotEmpty()) {
            persistSelectionMutation(removedIds = removedIds, addedStrokes = addedStrokes)
        }
        selectionMenuVisible = false
        rebuildSelectionFromCurrentStrokes(showMenu = false)
    }

    fun performRedo() {
        var removedIds: List<Int> = emptyList()
        var addedStrokes: List<Stroke> = emptyList()
        synchronized(drawingData.lock) {
            if (drawingData.redoStack.isEmpty()) {
                return
            }
            val action = drawingData.redoStack.removeAt(drawingData.redoStack.size - 1)
            when (action) {
                is HistoryAction.AddStroke -> {
                    drawingData.strokes.add(action.stroke)
                    addedStrokes = listOf(action.stroke)
                }

                is HistoryAction.RemoveStrokes -> {
                    removeStrokesById(drawingData.strokes, action.strokes)
                    removedIds = action.strokes.map { it.id }
                }

                is HistoryAction.ReplaceStrokes -> {
                    removeStrokesById(drawingData.strokes, action.removed)
                    drawingData.strokes.addAll(action.added)
                    removedIds = action.removed.map { it.id }
                    addedStrokes = action.added
                }
            }
            addUndoAction(drawingData, action)
            historyCanvasViewRef.value?.rebuildHistory()
        }

        if (removedIds.isNotEmpty() || addedStrokes.isNotEmpty()) {
            persistSelectionMutation(removedIds = removedIds, addedStrokes = addedStrokes)
        }
        selectionMenuVisible = false
        rebuildSelectionFromCurrentStrokes(showMenu = false)
    }

    fun commitFinishedStroke(s: Stroke) {
        synchronized(drawingData.lock) {
            drawingData.strokes.add(s)
            addUndoAction(drawingData, HistoryAction.AddStroke(s))
            drawingData.redoStack.clear()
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

    fun commitAndDrainFinishedSdkStrokes(
        inkView: InProgressStrokesView,
        finishedStrokes: Map<InProgressStrokeId, InkStroke>? = null
    ) {
        try {
            val finished = finishedStrokes ?: inkView.getFinishedStrokes()
            if (finished.isNotEmpty()) {
                for ((inkId, inkStroke) in finished) {
                    if (committedInkIds.putIfAbsent(inkId, true) == null) {
                        val pendingStroke = pendingStrokesByInkId.remove(inkId)
                        inProgressInkBrushes.remove(inkId)
                        if (pendingStroke != null) {
                            val renderReadyStroke = strokeManager.buildStrokeFromInkStroke(pendingStroke.brush, inkStroke)
                            val mergedStroke = renderReadyStroke.copy(
                                id = pendingStroke.id,
                                points = pendingStroke.points,
                                brush = pendingStroke.brush
                            )
                            commitFinishedStroke(mergedStroke)
                            android.util.Log.d("CanvasScreen", "commitAndDrainFinishedSdkStrokes: committed inkId=$inkId")
                        } else {
                            val fallbackStroke = strokeManager.buildStrokeFromInkStroke(currentBrush, inkStroke)
                            commitFinishedStroke(fallbackStroke)
                            android.util.Log.w("CanvasScreen", "commitAndDrainFinishedSdkStrokes: missing pending stroke for inkId=$inkId, committed fallback")
                        }
                    }
                }
                inkView.removeFinishedStrokes(finished.keys)
                inProgressOverlayVisible = false
                android.util.Log.d("CanvasScreen", "commitAndDrainFinishedSdkStrokes: removed=${finished.size}")
            }
        } catch (t: Throwable) {
            android.util.Log.w("CanvasScreen", "commitAndDrainFinishedSdkStrokes failed", t)
        }
    }

    DisposableEffect(lifecycleOwner, noteId) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                compactNow()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (!exitNavigationInProgress.get()) {
                compactNow()
            }
        }
    }

    val canvasDimensions = if (savedCanvasWidth != null && savedCanvasHeight != null) {
        android.util.Size(savedCanvasWidth!!.toInt(), savedCanvasHeight!!.toInt())
    } else {
        canvasConfig.dimensions
    }

    val canvasPageSize = if (savedCanvasWidth != null && currentPageHeightPx() != null) {
        android.util.Size(savedCanvasWidth!!.toInt(), currentPageHeightPx()!!.toInt())
    } else {
        canvasConfig.dimensions
    }

    val pageLayout = canvasPageSize?.let { pageSize ->
        PageLayout(
            pageWidthPx = pageSize.width.toFloat(),
            pageHeightPx = pageSize.height.toFloat(),
            pageGapPx = canvasPageGapPx
        )
    }

    val drawingSurfaceModifier = Modifier.fillMaxSize()

    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(ComposeColor(0xFF2B2B2B))) {
        val maxWidth = constraints.maxWidth.toFloat()
        val maxHeight = constraints.maxHeight.toFloat()
        val topAnchorY = toolbarHeightPx + canvasTopGapPx
        val minCanvasScale = pageLayout?.minScaleToFit(maxWidth, maxHeight, topAnchorY)?.coerceAtLeast(0.1f) ?: 1f
        val pageCount = pageLayout?.pageCountForDocumentHeight(currentDocumentHeightPx() ?: 0f) ?: 0
        val currentPageIndex = pageLayout?.pageIndexForViewport(
            offsetY = offsetY,
            scale = currentCanvasScale(),
            viewportHeightPx = maxHeight,
            topInsetPx = topAnchorY,
            pageCount = pageCount
        ) ?: 0

        fun addNextPage() {
            val layout = pageLayout ?: return
            val pageHeightPx = currentPageHeightPx() ?: return
            val currentScale = currentCanvasScale()
            val currentDocumentHeight = currentDocumentHeightPx()?.coerceAtLeast(pageHeightPx) ?: pageHeightPx
            val newDocumentHeight = layout.appendPage(currentDocumentHeight)
            val newPageIndex = layout.pageCountForDocumentHeight(newDocumentHeight) - 1
            persistCanvasHeight(newDocumentHeight, pageHeightPx)
            selectionMenuVisible = false
            selectionMenuAnchor = null
            val targetOffsetY = topAnchorY - layout.pageTop(newPageIndex) * currentScale
            val normalizedOffsets = normalizedViewportOffsets(
                proposedOffsetX = offsetX,
                proposedOffsetY = targetOffsetY,
                currentScale = currentScale,
                viewportWidth = maxWidth,
                viewportHeight = maxHeight
            )
            offsetX = normalizedOffsets.x
            offsetY = normalizedOffsets.y
        }
        
        LaunchedEffect(canvasDimensions, maxWidth) {
            if (scale < 0f && canvasDimensions != null && maxWidth > 0f) {
                scale = minCanvasScale
                offsetX = (maxWidth - canvasDimensions.width * scale) / 2f
                offsetY = topAnchorY
            } else if (scale < 0f && canvasDimensions == null) {
                scale = 1f
                offsetX = 0f
                offsetY = topAnchorY
            }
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

        Box(
            modifier = Modifier
                .fillMaxSize()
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
                            val isFingerPan = validChanges.size == 1 && palmRejectionEnabled && !hasStylus && selectedToolType != ToolType.LASSO
                            
                            if (validChanges.isNotEmpty() && (isMultiTouch || isFingerPan)) {
                                if (!canvasTransformActive) {
                                    canvasTransformActive = true
                                    isTransforming = true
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
                                    if (isFingerPan && validChanges.size == 1) {
                                        val change = validChanges.first()
                                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                                    }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                        if (canvasTransformActive) {
                            isTransforming = false
                            if (!gestureHadMultiTouch && canvasDimensions != null && currentPageHeightPx() != null) {
                                val velocity = velocityTracker.calculateVelocity()
                                startViewportFling(velocity.x, velocity.y, maxWidth, maxHeight)
                            }
                        }
                    }
                },
            contentAlignment = Alignment.TopStart
        ) {
            if (pageLayout != null) {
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
                    val pageSpecs = pageLayout.pageSpecs(currentDocumentHeightPx() ?: 0f)
                    pageSpecs.forEach { pageSpec ->
                        drawRect(
                            color = ComposeColor.White,
                            topLeft = Offset(0f, pageSpec.topPx),
                            size = ComposeSize(
                                width = pageLayout.pageWidthPx,
                                height = (pageSpec.bottomPx - pageSpec.topPx).coerceAtLeast(0f)
                            )
                        )
                    }
                }
            }

            Box(modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
            ) {
                AndroidView(
                    modifier = drawingSurfaceModifier,
                    factory = { ctx ->
                        HistoryCanvasView(ctx).apply {
                            initData(drawingData)
                            this.canvasConfig = canvasConfig
                            this.viewportRect = viewportRect
                            this.pageSize = canvasPageSize
                            this.documentHeightPx = currentDocumentHeightPx()
                            this.pageGapPx = canvasPageGapPx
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

                        view.canvasConfig = canvasConfig
                        view.viewportRect = viewportRect
                        view.pageSize = canvasPageSize
                        view.documentHeightPx = currentDocumentHeightPx()
                        view.pageGapPx = canvasPageGapPx
                        
                        view.setLayerType(if (isTransforming) android.view.View.LAYER_TYPE_HARDWARE else android.view.View.LAYER_TYPE_NONE, null)

                        if (appliedLoadVersion != loadVersion) {
                            appliedLoadVersion = loadVersion
                            view.rebuildHistory()
                        } else if (!isTransforming) {
                            view.invalidate()
                        }
                    }
                )

                if (useSdkInProgressRenderer) {
                    AndroidView(
                        modifier = drawingSurfaceModifier,
                        factory = { ctx ->
                            InProgressStrokesView(ctx).apply {
                                setBackgroundColor(Color.TRANSPARENT)
                                useHighLatencyRenderHelper = false

                                addFinishedStrokesListener(object : InProgressStrokesFinishedListener {
                                    override fun onStrokesFinished(strokes: Map<InProgressStrokeId, InkStroke>) {
                                        android.util.Log.d("CanvasScreen", "onStrokesFinished: count=${strokes.size}")
                                        if (strokes.isNotEmpty()) {
                                            commitAndDrainFinishedSdkStrokes(this@apply, strokes)
                                        }
                                    }
                                })

                                // Removed requestUnbufferedDispatch: It bypasses Compose pointer transformations, causing desync with graphicsLayer panning bounds. Compose fully handles scaling mapped hits now.
                                inProgressViewRef.value = this

                                setOnTouchListener { _, rawEvent ->
                                    if (rawEvent.pointerCount >= 2) {
                                        return@setOnTouchListener false
                                    }

                                    val event = rawEvent

                                    val viewport = viewportTransformState.value
                                    val currentScale = viewport.safeScale
                                    val inverseMatrix = viewport.screenToDocumentMatrix()
                                    val documentEvent = MotionEvent.obtain(event)
                                    documentEvent.transform(inverseMatrix)

                                    val actionIndex = event.actionIndex
                                    val pointerId = event.getPointerId(actionIndex)

                                    val toolCheckIndex = when (event.actionMasked) {
                                        MotionEvent.ACTION_MOVE -> if (activePointerId != -1) event.findPointerIndex(activePointerId) else actionIndex
                                        else -> actionIndex
                                    }

                                    if (toolCheckIndex != -1) {
                                        val toolType = event.getToolType(toolCheckIndex)
                                        if (palmRejectionEnabledState.value && selectedToolTypeState.value != ToolType.LASSO && toolType != MotionEvent.TOOL_TYPE_STYLUS && toolType != MotionEvent.TOOL_TYPE_MOUSE) {
                                            documentEvent.recycle(); return@setOnTouchListener false
                                        }
                                    }

                                    val isSideButtonPressed = (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
                                    val effectivelyEraser = selectedToolTypeState.value == ToolType.ERASER || isSideButtonPressed
                                    val isLassoTool = selectedToolTypeState.value == ToolType.LASSO

                                    if (isLassoTool) {
                                        documentEvent.recycle(); return@setOnTouchListener false
                                    }

                                    if (effectivelyEraser) {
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
                                                if (effectivelyEraser) {
                                                    android.util.Log.d("CanvasScreen", "ACTION_DOWN eraser pointerId=$pointerId")
                                                    activePointerId = pointerId
                                                    val removedStrokes = eraseStrokesAt(documentEvent.getX(actionIndex), documentEvent.getY(actionIndex), (eraserSize / 2) / currentScale, drawingData)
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
                                                    commitAndDrainFinishedSdkStrokes(this)
                                                    if (event.findPointerIndex(pointerId) == -1) {
                                                        android.util.Log.w("CanvasScreen", "ACTION_DOWN invalid pointerId=$pointerId")
                                                        documentEvent.recycle(); return@setOnTouchListener false
                                                    }
                                                    activePointerId = pointerId
                                                    val activeBrush = currentBrushState.value
                                                    inProgressStrokeId = strokeManager.startStroke(documentEvent, activeBrush)
                                                    val inkBrush = strokeManager.createInkBrush(activeBrush)
                                                    val inkInputTransform = viewport.inkInputTransform()
                                                    inProgressInkId = this.startStroke(event, pointerId, inkBrush, inkInputTransform.motionEventToWorldMatrix, inkInputTransform.strokeToWorldMatrix)
                                                    inProgressInkId?.let { inProgressInkBrushes[it] = activeBrush }
                                                    inProgressOverlayVisible = true
                                                    android.util.Log.d(
                                                        "CanvasScreen",
                                                        "ACTION_DOWN startStroke activePointerId=$activePointerId strokeId=$inProgressStrokeId inkId=$inProgressInkId"
                                                    )
                                                }
                                            }
                                        }

                                        MotionEvent.ACTION_MOVE -> {
                                            if (activePointerId != -1) {
                                                val pointerIndex = event.findPointerIndex(activePointerId)
                                                if (pointerIndex != -1) {
                                                    if (effectivelyEraser) {
                                                        val removedStrokes = eraseStrokesAt(documentEvent.getX(pointerIndex), documentEvent.getY(pointerIndex), (eraserSize / 2) / currentScale, drawingData)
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
                                                        inProgressInkId?.let { inkId ->
                                                            this.addToStroke(event, activePointerId, inkId)
                                                        }
                                                        inProgressStrokeId?.let { id ->
                                                            strokeManager.addToStroke(id, documentEvent, pointerIndex)
                                                        }
                                                    }
                                                }
                                            }
                                        }

                                        MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                                            if (pointerId == activePointerId) {
                                                val inkId = inProgressInkId
                                                if (inkId != null) {
                                                    android.util.Log.d(
                                                        "CanvasScreen",
                                                        "ACTION_UP finishing pointerId=$pointerId activePointerId=$activePointerId inkId=$inkId strokeId=$inProgressStrokeId"
                                                    )
                                                    try {
                                                        val finishedStroke = inProgressStrokeId?.let { strokeManager.finishStroke(it, documentEvent) }
                                                        if (finishedStroke != null) {
                                                            pendingStrokesByInkId[inkId] = finishedStroke
                                                        }
                                                        this.finishStroke(event, activePointerId, inkId)
                                                        commitAndDrainFinishedSdkStrokes(this)
                                                        android.util.Log.d("CanvasScreen", "ACTION_UP finishStroke invoked")
                                                    } catch (t: Throwable) {
                                                        android.util.Log.e("CanvasScreen", "ACTION_UP finishStroke failed", t)
                                                        inProgressOverlayVisible = false
                                                    }
                                                } else {
                                                    android.util.Log.w("CanvasScreen", "ACTION_UP with null inProgressInkId")
                                                    inProgressOverlayVisible = false
                                                }
                                                inProgressInkId = null
                                                inProgressStrokeId = null
                                                activePointerId = -1
                                            }
                                        }

                                        MotionEvent.ACTION_CANCEL -> {
                                            val canceledInkId = inProgressInkId
                                            val canceledStrokeId = inProgressStrokeId
                                            val canceledStroke = canceledStrokeId?.let { strokeManager.finishStroke(it, documentEvent) }
                                            if (canceledStroke != null) {
                                                android.util.Log.d("CanvasScreen", "ACTION_CANCEL finalize strokeId=${canceledStroke.id}")
                                            }

                                            if (canceledInkId != null && canceledStroke != null) {
                                                pendingStrokesByInkId[canceledInkId] = canceledStroke
                                                try {
                                                    this.finishStroke(event, activePointerId, canceledInkId)
                                                    commitAndDrainFinishedSdkStrokes(this)
                                                } catch (t: Throwable) {
                                                    android.util.Log.w("CanvasScreen", "ACTION_CANCEL finish/commit failed, fallback commit", t)
                                                    commitFinishedStroke(canceledStroke)
                                                }
                                            } else if (canceledStroke != null) {
                                                commitFinishedStroke(canceledStroke)
                                            } else {
                                                canceledInkId?.let { this.cancelStroke(it, event) }
                                                canceledStrokeId?.let { strokeManager.cancelStroke(it) }
                                            }

                                            canceledInkId?.let {
                                                inProgressInkBrushes.remove(it)
                                                committedInkIds.remove(it)
                                                pendingStrokesByInkId.remove(it)
                                            }
                                            inProgressInkId = null
                                            inProgressStrokeId = null
                                            inProgressOverlayVisible = false
                                            activePointerId = -1
                                        }

                                        else -> {
                                            handled = false
                                        }
                                    }

                                    documentEvent.recycle(); return@setOnTouchListener handled
                                }
                            }
                        },
                        update = { inProgressView ->
                            inProgressView.scaleX = 1f
                            inProgressView.scaleY = 1f
                            inProgressView.translationX = 0f
                            inProgressView.translationY = 0f
                            inProgressView.pivotX = 0f
                            inProgressView.pivotY = 0f
                            inProgressView.alpha = if (inProgressOverlayVisible) 1f else 0f
                        }
                    )
                }

                AndroidView(
                    modifier = drawingSurfaceModifier,
                    factory = { ctx ->
                        SelectionOverlayView(ctx).apply {
                            setBackgroundColor(Color.TRANSPARENT)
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
                                    if (selectionController.clipboardStrokeData.isEmpty()) {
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
                        overlayView.setViewportTransform(viewportTransform)
                        refreshSelectionOverlay(previewVisible = selectionController.mode == SelectionMode.TRANSFORMING)
                    }
                )

                if (selectedToolType == ToolType.LASSO) {
                    Box(
                        modifier = drawingSurfaceModifier.pointerInteropFilter { event ->
                            selectionOverlayLongPressDetector?.onTouchEvent(event)
                            handleLassoTouchEvent(event)
                        }
                    )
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
                    DropdownMenuItem(
                        text = { Text("剪切") },
                        onClick = {
                            cutSelection()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("复制") },
                        onClick = {
                            copySelection()
                        }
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

        Box(modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().height(60.dp).background(ComposeColor(0xFF333333)).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ToolButtonWithMenu(icon = Icons.Default.Draw, isSelected = selectedToolType == ToolType.PEN, onClick = { if (selectedToolType == ToolType.PEN) activeMenuTool = ToolType.PEN; selectedToolType = ToolType.PEN }, showMenu = activeMenuTool == ToolType.PEN, onDismissMenu = { activeMenuTool = null }) {
                        Column(modifier = Modifier.width(200.dp).padding(16.dp)) {
                            Text("钢笔设置", style = MaterialTheme.typography.titleSmall)
                            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("模式: ", fontSize = 12.sp)
                                Spacer(modifier = Modifier.weight(1f))
                                TextButton(onClick = { penMode = nextPenMode(penMode) }) {
                                    Text(penModeDescription(penMode))
                                }
                            }
                            Text("颜色", fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                            Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) {
                                listOf(ComposeColor.Black, ComposeColor.Red, ComposeColor.Blue, ComposeColor(0xFF006400)).forEach { c ->
                                    Box(
                                        modifier = Modifier
                                            .size(24.dp)
                                            .background(c, CircleShape)
                                            .clickable { penColor = c; pushRecentColor(c) }
                                            .then(if (penColor == c) Modifier.background(ComposeColor.White.copy(alpha = 0.3f), CircleShape) else Modifier)
                                    )
                                }
                            }
                            Text("粗细: ${penSize.toInt()}", fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                            Slider(value = penSize, onValueChange = { penSize = it }, valueRange = 1f..30f)
                            if (penMode == PenMode.PENCIL) {
                                Text("基准透明度: ${(penOpacity * 100).toInt()}%", fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                                Slider(value = penOpacity, onValueChange = { penOpacity = it }, valueRange = 0.1f..1f)
                            }
                        }
                    }
                    ToolButtonWithMenu(icon = Icons.Default.Brush, isSelected = selectedToolType == ToolType.HIGHLIGHTER, onClick = { if (selectedToolType == ToolType.HIGHLIGHTER) activeMenuTool = ToolType.HIGHLIGHTER; selectedToolType = ToolType.HIGHLIGHTER }, showMenu = activeMenuTool == ToolType.HIGHLIGHTER, onDismissMenu = { activeMenuTool = null }) {
                        Column(modifier = Modifier.width(200.dp).padding(16.dp)) {
                            Text("记号笔设置", style = MaterialTheme.typography.titleSmall)
                            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                            Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) { listOf(ComposeColor.Yellow, ComposeColor.Green, ComposeColor.Cyan, ComposeColor.Magenta).forEach { c -> Box(modifier = Modifier.size(24.dp).background(c.copy(alpha=0.5f), CircleShape).clickable { highlighterColor = c; pushRecentColor(c) }) } }
                            Text("不透明度: ${(highlighterAlpha*100).toInt()}%", fontSize = 12.sp); Slider(value = highlighterAlpha, onValueChange = { highlighterAlpha = it }, valueRange = 0.1f..1f)
                            Text("粗细: ${highlighterSize.toInt()}", fontSize = 12.sp); Slider(value = highlighterSize, onValueChange = { highlighterSize = it }, valueRange = 10f..80f)
                        }
                    }
                    ToolButtonWithMenu(icon = Icons.Default.CleaningServices, isSelected = selectedToolType == ToolType.ERASER, onClick = { if (selectedToolType == ToolType.ERASER) activeMenuTool = ToolType.ERASER; selectedToolType = ToolType.ERASER }, showMenu = activeMenuTool == ToolType.ERASER, onDismissMenu = { activeMenuTool = null }) {
                        Column(modifier = Modifier.width(200.dp).padding(16.dp)) { Text("橡皮擦设置", style = MaterialTheme.typography.titleSmall); HorizontalDivider(); Text("大小: ${eraserSize.toInt()}", fontSize = 12.sp, modifier = Modifier.padding(top=8.dp)); Slider(value = eraserSize, onValueChange = { eraserSize = it }, valueRange = 10f..100f) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (pageLayout != null) {
                        Text(
                            text = "页 ${currentPageIndex + 1} / $pageCount",
                            color = ComposeColor.White,
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.align(Alignment.CenterVertically)
                        )
                        IconButton(onClick = { addNextPage() }) {
                            Icon(Icons.Default.Add, contentDescription = "Add next page", tint = ComposeColor.White)
                        }
                    }
                    IconButton(onClick = { performUndo() }) { Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo", tint = ComposeColor.White) }
                    IconButton(onClick = { performRedo() }) { Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "Redo", tint = ComposeColor.White) }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                ToolButtonWithMenu(icon = Icons.Default.Draw, isSelected = selectedToolType == ToolType.PEN, onClick = { if (selectedToolType == ToolType.PEN) activeMenuTool = ToolType.PEN; selectedToolType = ToolType.PEN }, showMenu = activeMenuTool == ToolType.PEN, onDismissMenu = { activeMenuTool = null }) {
                    
                    var brushMenuExpanded by remember { mutableStateOf(false) }
                    Column(modifier = Modifier.width(360.dp).padding(16.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(onClick = { activeMenuTool = null }) { Text("完成") }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                FilterChip(selected = penMode == PenMode.FOUNTAIN_PEN, onClick = { penMode = PenMode.FOUNTAIN_PEN }, label = { Text("压感") })
                                FilterChip(selected = penMode == PenMode.BALLPOINT_PEN, onClick = { penMode = PenMode.BALLPOINT_PEN }, label = { Text("圆珠") })
                                FilterChip(selected = penMode == PenMode.PENCIL, onClick = { penMode = PenMode.PENCIL }, label = { Text("铅笔") })
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                            Column(modifier = Modifier.width(120.dp)) {
                                Text("笔刷", fontSize = 12.sp)
                                Box {
                                    TextButton(onClick = { brushMenuExpanded = true }) {
                                        Text(penModeLabel(penMode))
                                    }
                                    DropdownMenu(expanded = brushMenuExpanded, onDismissRequest = { brushMenuExpanded = false }) {
                                        DropdownMenuItem(text = { Text("钢笔") }, onClick = { penMode = PenMode.FOUNTAIN_PEN; brushMenuExpanded = false })
                                        DropdownMenuItem(text = { Text("圆珠笔") }, onClick = { penMode = PenMode.BALLPOINT_PEN; brushMenuExpanded = false })
                                        DropdownMenuItem(text = { Text("铅笔") }, onClick = { penMode = PenMode.PENCIL; brushMenuExpanded = false })
                                    }
                                }
                                if (penMode == PenMode.PENCIL) {
                                    Text("基准透明度", fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                                    Slider(value = penOpacity, onValueChange = { penOpacity = it }, valueRange = 0.1f..1f)
                                }
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.width(150.dp)) {
                                Text("最近颜色", fontSize = 12.sp)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                                    recentColors.take(5).forEach { c ->
                                        Box(modifier = Modifier.size(16.dp).background(c, CircleShape).clickable { penColor = c; pushRecentColor(c) })
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                                    recentColors.drop(5).take(5).forEach { c ->
                                        Box(modifier = Modifier.size(16.dp).background(c, CircleShape).clickable { penColor = c; pushRecentColor(c) })
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.width(90.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("明暗", fontSize = 12.sp)
                                Slider(
                                    value = brushPaletteBrightness,
                                    onValueChange = {
                                        brushPaletteBrightness = it
                                        penColor = applyBrightness(brushPaletteBaseColor, brushPaletteBrightness)
                                        pushRecentColor(penColor)
                                    },
                                    valueRange = 0.1f..1f
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.width(140.dp)) {
                                Text("调色盘", fontSize = 12.sp)
                                ColorWheel(
                                    selectedColor = penColor,
                                    onColorPick = { base ->
                                        brushPaletteBaseColor = base
                                        penColor = applyBrightness(brushPaletteBaseColor, brushPaletteBrightness)
                                        pushRecentColor(penColor)
                                    }
                                )
                            }
                        }
                    }
                }
                ToolButtonWithMenu(icon = Icons.Default.Brush, isSelected = selectedToolType == ToolType.HIGHLIGHTER, onClick = { if (selectedToolType == ToolType.HIGHLIGHTER) activeMenuTool = ToolType.HIGHLIGHTER; selectedToolType = ToolType.HIGHLIGHTER }, showMenu = activeMenuTool == ToolType.HIGHLIGHTER, onDismissMenu = { activeMenuTool = null }) {
                    Column(modifier = Modifier.width(260.dp).padding(16.dp)) {
                        Text("荧光笔设置", style = MaterialTheme.typography.titleSmall)
                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                        Text("最近颜色", fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                            recentColors.take(5).forEach { c ->
                                Box(
                                    modifier = Modifier
                                        .size(16.dp)
                                        .background(c, CircleShape)
                                        .clickable { highlighterColor = c; pushRecentColor(c) }
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                            recentColors.drop(5).take(5).forEach { c ->
                                Box(
                                    modifier = Modifier
                                        .size(16.dp)
                                        .background(c, CircleShape)
                                        .clickable { highlighterColor = c; pushRecentColor(c) }
                                )
                            }
                        }
                        Text("不透明度: ${(highlighterAlpha * 100).toInt()}%", fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                        Slider(value = highlighterAlpha, onValueChange = { highlighterAlpha = it }, valueRange = 0.1f..1f)
                        Text("粗细: ${highlighterSize.toInt()}", fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                        Slider(value = highlighterSize, onValueChange = { highlighterSize = it }, valueRange = 10f..80f)
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("调色盘", fontSize = 12.sp)
                        ColorWheel(
                            selectedColor = highlighterColor,
                            onColorPick = { base ->
                                highlighterPaletteBaseColor = base
                                highlighterColor = applyBrightness(highlighterPaletteBaseColor, highlighterPaletteBrightness)
                                pushRecentColor(highlighterColor)
                            }
                        )
                        Text("明暗", fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                        Slider(
                            value = highlighterPaletteBrightness,
                            onValueChange = {
                                highlighterPaletteBrightness = it
                                highlighterColor = applyBrightness(highlighterPaletteBaseColor, highlighterPaletteBrightness)
                                pushRecentColor(highlighterColor)
                            },
                            valueRange = 0.1f..1f
                        )
                    }
                }
                ToolButtonWithMenu(icon = Icons.Default.CleaningServices, isSelected = selectedToolType == ToolType.ERASER, onClick = { if (selectedToolType == ToolType.ERASER) activeMenuTool = ToolType.ERASER; selectedToolType = ToolType.ERASER }, showMenu = activeMenuTool == ToolType.ERASER, onDismissMenu = { activeMenuTool = null }) {
                    Column(modifier = Modifier.width(200.dp).padding(16.dp)) {
                        Text("橡皮擦设置", style = MaterialTheme.typography.titleSmall)
                        HorizontalDivider()
                        Text("大小: ${eraserSize.toInt()}", fontSize = 12.sp, modifier = Modifier.padding(top=8.dp))
                        Slider(value = eraserSize, onValueChange = { eraserSize = it }, valueRange = 10f..100f)
                    }
                }
                IconToggleButton(checked = selectedToolType == ToolType.LASSO, onCheckedChange = { checked -> selectedToolType = if (checked) ToolType.LASSO else ToolType.PEN }) {
                    Icon(imageVector = Icons.Default.Gesture, contentDescription = "Lasso", tint = if (selectedToolType == ToolType.LASSO) ComposeColor.Yellow else ComposeColor.White)
                }
                IconToggleButton(checked = shapesModeEnabled, onCheckedChange = { shapesModeEnabled = it }) {
                    Icon(imageVector = Icons.Default.Hexagon, contentDescription = "Shapes", tint = if (shapesModeEnabled) ComposeColor.Yellow else ComposeColor.White)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    quickColors.forEachIndexed { index, c ->
                        Box {
                            Box(
                                modifier = Modifier
                                    .size(18.dp)
                                    .background(c, CircleShape)
                                    .then(if (quickDotArmedIndex == index) Modifier.background(ComposeColor.White.copy(alpha = 0.2f), CircleShape) else Modifier)
                                    .clickable {
                                        if (quickDotArmedIndex == index) {
                                            quickDotMenuIndex = index
                                            quickPaletteBaseColor = c
                                            quickPaletteBrightness = colorBrightness(c)
                                        } else {
                                            quickDotArmedIndex = index
                                            applyActiveColor(c)
                                        }
                                    }
                            )
                            DropdownMenu(
                                expanded = quickDotMenuIndex == index,
                                onDismissRequest = {
                                    quickDotMenuIndex = null
                                    quickDotArmedIndex = null
                                }
                            ) {
                                Column(modifier = Modifier.width(220.dp).padding(12.dp)) {
                                    Text("调色盘", style = MaterialTheme.typography.titleSmall)
                                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                                    ColorWheel(
                                        selectedColor = c,
                                        onColorPick = { base ->
                                            quickPaletteBaseColor = base
                                            val newColor = applyBrightness(quickPaletteBaseColor, quickPaletteBrightness)
                                            quickColors[index] = newColor
                                            applyActiveColor(newColor)
                                        }
                                    )
                                    Text("明暗", fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                                    Slider(
                                        value = quickPaletteBrightness,
                                        onValueChange = {
                                            quickPaletteBrightness = it
                                            val newColor = applyBrightness(quickPaletteBaseColor, quickPaletteBrightness)
                                            quickColors[index] = newColor
                                            applyActiveColor(newColor)
                                        },
                                        valueRange = 0.1f..1f
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                IconButton(onClick = { performUndo() }) { Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo", tint = ComposeColor.White) }
                IconButton(onClick = { performRedo() }) { Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "Redo", tint = ComposeColor.White) }
            }
        }
    }
}

@Composable
fun ToolButtonWithMenu(icon: androidx.compose.ui.graphics.vector.ImageVector, isSelected: Boolean, onClick: () -> Unit, showMenu: Boolean, onDismissMenu: () -> Unit, menuContent: @Composable ColumnScope.() -> Unit) {
    Box { IconButton(onClick = onClick) { Icon(imageVector = icon, contentDescription = null, tint = if (isSelected) ComposeColor.Yellow else ComposeColor.White) }; DropdownMenu(expanded = showMenu, onDismissRequest = onDismissMenu, offset = DpOffset(0.dp, 10.dp), properties = PopupProperties(focusable = true)) { menuContent() } }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ColorWheel(selectedColor: ComposeColor, onColorPick: (ComposeColor) -> Unit) {
    val density = LocalDensity.current
    val wheelRadius = 80.dp
    val wheelRadiusPx = with(density) { wheelRadius.toPx() }
    
    Box(
        modifier = Modifier
            .size(wheelRadius * 2)
            .background(ComposeColor.White, CircleShape)
            .pointerInteropFilter { event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                        val cx = wheelRadiusPx
                        val cy = wheelRadiusPx
                        val dx = event.x - cx
                        val dy = event.y - cy
                        val distance = kotlin.math.sqrt((dx * dx + dy * dy).toDouble()).toFloat()
                        
                        if (distance <= wheelRadiusPx) {
                            val angle = (kotlin.math.atan2(dy.toDouble(), dx.toDouble()) * 180 / kotlin.math.PI).toFloat()
                            val hue = (angle + 360) % 360
                            val saturation = (distance / wheelRadiusPx).coerceIn(0f, 1f)
                            
                            val hsv = FloatArray(3)
                            Color.colorToHSV(selectedColor.toArgb(), hsv)
                            hsv[0] = hue
                            hsv[1] = saturation
                            
                            onColorPick(ComposeColor(Color.HSVToColor(hsv)))
                        }
                        true
                    }
                    else -> false
                }
            }
    ) {
        ComposeCanvas(modifier = Modifier.fillMaxSize()) {
            val steps = 360
            val radiusStep = wheelRadiusPx / 20
            for (i in 0 until steps) {
                val angle1Rad = (i * 2f * kotlin.math.PI / steps)
                val angle2Rad = ((i + 1) * 2f * kotlin.math.PI / steps)
                
                for (r in 0 until 20) {
                    val saturation = (r + 1) / 20f
                    val hsv = floatArrayOf(i.toFloat(), saturation, 1f)
                    val color = ComposeColor(Color.HSVToColor(hsv))
                    
                    val r1 = radiusStep * r
                    val r2 = radiusStep * (r + 1)
                    
                    val x1 = center.x + r1 * kotlin.math.cos(angle1Rad.toDouble()).toFloat()
                    val y1 = center.y + r1 * kotlin.math.sin(angle1Rad.toDouble()).toFloat()
                    val x2 = center.x + r2 * kotlin.math.cos(angle1Rad.toDouble()).toFloat()
                    val y2 = center.y + r2 * kotlin.math.sin(angle1Rad.toDouble()).toFloat()
                    val x3 = center.x + r2 * kotlin.math.cos(angle2Rad.toDouble()).toFloat()
                    val y3 = center.y + r2 * kotlin.math.sin(angle2Rad.toDouble()).toFloat()
                    val x4 = center.x + r1 * kotlin.math.cos(angle2Rad.toDouble()).toFloat()
                    val y4 = center.y + r1 * kotlin.math.sin(angle2Rad.toDouble()).toFloat()
                    
                    drawLine(color, Offset(x1, y1), Offset(x2, y2), strokeWidth = 1.dp.toPx())
                    drawLine(color, Offset(x2, y2), Offset(x3, y3), strokeWidth = 1.dp.toPx())
                    drawLine(color, Offset(x3, y3), Offset(x4, y4), strokeWidth = 1.dp.toPx())
                }
            }
            drawCircle(ComposeColor.White, radius = wheelRadiusPx * 0.15f, center = center)
        }
    }
}
