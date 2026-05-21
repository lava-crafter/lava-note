package com.lavacrafter.notes.canvas.input

import android.view.MotionEvent
import androidx.compose.runtime.Stable
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.HistoryCanvasView
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.input.CanvasEraserController
import com.lavacrafter.notes.canvas.input.CanvasInputEnvironment
import com.lavacrafter.notes.canvas.input.CanvasStrokeInputController
import com.lavacrafter.notes.canvas.input.LowLatencyTouchDispatcher
import com.lavacrafter.notes.canvas.input.TouchNavigationController
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.stroke.CanvasStrokeController
import com.lavacrafter.notes.canvas.tools.ShapeStrokeController
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.ink.InkInputBackend
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.shape.ShapeToolMode
import kotlinx.coroutines.CoroutineScope

@Stable
internal class CanvasStrokeSession(
    val strokeInputState: StrokeInputState,
    val inProgressInkBrushes: MutableMap<InProgressStrokeId, Brush>,
    val committedInkIds: MutableMap<InProgressStrokeId, Boolean>,
    val pendingStrokesByInkId: MutableMap<InProgressStrokeId, Stroke>,
    val pendingFinishedInkIds: MutableMap<InProgressStrokeId, Boolean>,
    val pendingShapeStrokes: MutableList<Stroke>,
    val shapeRecognitionScope: CoroutineScope,
    val touchNavigationController: TouchNavigationController,
    noteId: Long,
    state: CanvasUiState,
    drawingData: DrawingData,
    historyController: CanvasHistoryController,
    historyCanvasViewProvider: () -> HistoryCanvasView?,
    currentBrushProvider: () -> Brush,
    currentStrokeUnitLengthCmProvider: () -> Float,
    contentRepository: DocumentSource,
    pendingOperationCount: java.util.concurrent.atomic.AtomicInteger,
    persistChanges: (String, suspend () -> Unit) -> kotlinx.coroutines.Job,
    recordPendingOperation: () -> Unit,
    compactNow: () -> kotlinx.coroutines.Job?,
    strokeManager: StrokeManager,
    noteContentFileStoreProvider: () -> NoteContentFileStore?,
    selectedShapeModeProvider: () -> ShapeToolMode,
    onRefreshInProgressOverlayVisibility: () -> Unit,
    displayRefreshRateProvider: () -> Float,
    isSamsungSpenLike: (MotionEvent) -> Boolean,
    viewportProvider: () -> com.lavacrafter.notes.model.CanvasViewportTransform,
    onLowLatencyHostRender: () -> Unit,
    inkBackend: InkInputBackend,
) {
    val strokeController: CanvasStrokeController = CanvasStrokeController(
        noteId = noteId,
        state = state,
        drawingData = drawingData,
        historyController = historyController,
        historyCanvasViewProvider = historyCanvasViewProvider,
        currentBrushProvider = currentBrushProvider,
        currentStrokeUnitLengthCmProvider = currentStrokeUnitLengthCmProvider,
        contentRepository = contentRepository,
        pendingOperationCount = pendingOperationCount,
        persistChanges = persistChanges,
        recordPendingOperation = recordPendingOperation,
        compactNow = compactNow,
        inProgressInkBrushes = inProgressInkBrushes,
        committedInkIds = committedInkIds,
        pendingStrokesByInkId = pendingStrokesByInkId,
        onCommitFinishedStroke = { stroke -> commitFinishedStroke(stroke) },
        onRefreshInProgressOverlayVisibility = onRefreshInProgressOverlayVisibility,
        inkBackend = inkBackend,
    )

    val shapeStrokeController: ShapeStrokeController = ShapeStrokeController(
        noteId = noteId,
        state = state,
        pendingShapeStrokes = pendingShapeStrokes,
        drawingData = drawingData,
        strokeManager = strokeManager,
        historyController = historyController,
        historyViewProvider = historyCanvasViewProvider,
        shapeRecognitionScope = shapeRecognitionScope,
        selectedShapeModeProvider = selectedShapeModeProvider,
        noteContentFileStoreProvider = noteContentFileStoreProvider,
        commitFinishedStroke = { stroke -> commitFinishedStroke(stroke) },
    )

    val strokeInputController: CanvasStrokeInputController = CanvasStrokeInputController(
        state = state,
        isSamsungSpenLike = isSamsungSpenLike,
        displayRefreshRate = displayRefreshRateProvider,
        currentBrush = currentBrushProvider,
        currentStrokeUnitLengthCm = currentStrokeUnitLengthCmProvider,
        commitAndDrainFinishedSdkStrokes = { inkView, finishedStrokes ->
            commitAndDrainFinishedSdkStrokes(inkView, finishedStrokes)
        },
        commitOrQueueFinishedStroke = { stroke -> commitOrQueueFinishedStroke(stroke) },
        onUpdateTouchNavigationTracking = touchNavigationController::updateTouchNavigationTracking,
        onLowLatencyHostRender = onLowLatencyHostRender,
        viewportProvider = viewportProvider,
        inkBackend = inkBackend,
        inProgressInkBrushes = inProgressInkBrushes,
        committedInkIds = committedInkIds,
        pendingStrokesByInkId = pendingStrokesByInkId,
        pendingFinishedInkIds = pendingFinishedInkIds,
    )

    val eraserController: CanvasEraserController = CanvasEraserController(
        state = strokeInputState,
        eraseStrokesAt = { x, y, radius, pageIndex ->
            val drawingData = drawingData
            val historyController = historyController
            val historyCanvasViewProvider = historyCanvasViewProvider
            com.lavacrafter.notes.canvas.eraseStrokesAt(x, y, radius, pageIndex, drawingData, historyController)
        },
        persistChanges = persistChanges,
        recordPendingOperation = recordPendingOperation,
        compactNow = compactNow,
        noteId = noteId,
        contentRepository = contentRepository,
        pendingOperationCount = pendingOperationCount,
    )

    init {
        touchNavigationController.updateTouchNavigationTracking(emptyList())
    }

    fun commitFinishedStroke(stroke: Stroke) {
        strokeController.commitFinishedStroke(stroke)
    }

    fun flushPendingShapeStrokes(reason: String) {
        shapeStrokeController.flush(reason)
    }

    fun commitOrQueueFinishedStroke(stroke: Stroke) {
        if (stroke.brush.type == com.lavacrafter.notes.model.ToolType.SHAPES) {
            shapeStrokeController.queueStroke(stroke)
        } else {
            commitFinishedStroke(stroke)
        }
    }

    fun commitAndDrainFinishedSdkStrokes(
        inkView: InProgressStrokesView,
        finishedStrokes: Map<InProgressStrokeId, InkStroke>? = null,
    ): Int {
        return strokeController.commitAndDrainFinishedSdkStrokes(inkView, finishedStrokes)
    }

    fun finishActiveStrokeForCompaction(): Stroke? {
        return strokeController.finishActiveStrokeForCompaction()
    }

    fun createLowLatencyTouchDispatcher(
        environment: CanvasInputEnvironment,
        isStylusLikeToolType: (Int) -> Boolean,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
        onApplyTouchNavigationGesture: (MotionEvent) -> Boolean,
    ): LowLatencyTouchDispatcher {
        return LowLatencyTouchDispatcher(
            state = strokeInputState,
            isStylusLikeToolType = isStylusLikeToolType,
            isSamsungSpenLike = isSamsungSpenLike,
            environment = environment,
            touchNavigationController = touchNavigationController,
            onApplyTouchNavigationGesture = onApplyTouchNavigationGesture,
            strokeInputController = strokeInputController,
            eraserController = eraserController,
        )
    }
}
