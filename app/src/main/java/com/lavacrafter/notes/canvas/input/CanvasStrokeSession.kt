package com.lavacrafter.notes.canvas.input

import android.graphics.RectF
import android.view.MotionEvent
import androidx.compose.runtime.Stable
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.geometry.StrokeSpaceHelper
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.canvas.stroke.CanvasStrokeController
import com.lavacrafter.notes.canvas.stroke.StrokeCommitSource
import com.lavacrafter.notes.canvas.tools.ShapeStrokeController
import com.lavacrafter.notes.ink.InkInputBackend
import com.lavacrafter.notes.ink.RenderedStrokeConfirmation
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.shape.ShapeToolMode
import kotlinx.coroutines.CoroutineScope

@Stable
internal class CanvasStrokeSession(
    val strokeInputState: StrokeInputState,
    val inProgressInkBrushes: MutableMap<InProgressStrokeId, Brush>,
    val committedInkIds: MutableMap<InProgressStrokeId, Boolean>,
    val pendingStrokesByInkId: MutableMap<InProgressStrokeId, Stroke>,
    val pendingInkStrokeMetadataByInkId: MutableMap<InProgressStrokeId, PendingInkStrokeMetadata>,
    val pendingFinishedInkIds: MutableMap<InProgressStrokeId, Boolean>,
    val pendingShapeStrokes: MutableList<Stroke>,
    val shapeRecognitionScope: CoroutineScope,
    val touchNavigationController: TouchNavigationController,
    noteId: Long,
    state: CanvasUiState,
    drawingData: DrawingData,
    historyController: CanvasHistoryController,
    val historyRedrawScheduler: HistoryRedrawScheduler,
    currentBrushProvider: () -> Brush,
    postStrokeCorrectionEnabledProvider: () -> Boolean,
    eraserSizeProvider: () -> Float,
    currentStrokeUnitLengthCmProvider: () -> Float,
    private val currentBranchIdProvider: () -> String,
    currentSceneGenerationProvider: () -> Long,
    currentViewportGenerationProvider: () -> Long,
    onCommittedContentChanged: () -> Unit,
    persistStrokeAdded: (String, Stroke) -> Unit,
    persistRemovedStrokeIds: (String, List<Int>) -> Unit,
    onRealtimeInputStarted: () -> Unit,
    onRealtimeInputEnded: () -> Unit,
    strokeManager: StrokeManager,
    noteContentFileStoreProvider: () -> NoteContentFileStore?,
    pageLayoutProvider: () -> PageLayout?,
    selectedShapeModeProvider: () -> ShapeToolMode,
    onRefreshInProgressOverlayVisibility: () -> Unit,
    displayRefreshRateProvider: () -> Float,
    isSamsungSpenLike: (MotionEvent) -> Boolean,
    viewportProvider: () -> com.lavacrafter.notes.model.CanvasViewportTransform,
    onLowLatencyHostRender: () -> Unit,
    onHandoffStrokeAdded: (Stroke) -> Boolean,
    onHandoffStrokeRemoveRequested: (Set<Int>) -> Unit,
    scheduleAfterNextFrame: (() -> Unit) -> Unit,
    inkBackend: InkInputBackend,
    private val completionTracker: AndroidxInkCompletionTracker,
) {
    private val pendingShapeBranchIds = mutableMapOf<Int, String>()

    val strokeController: CanvasStrokeController = CanvasStrokeController(
        state = state,
        drawingData = drawingData,
        historyController = historyController,
        historyRedrawScheduler = historyRedrawScheduler,
        currentBrushProvider = currentBrushProvider,
        currentStrokeUnitLengthCmProvider = currentStrokeUnitLengthCmProvider,
        currentBranchIdProvider = currentBranchIdProvider,
        noteId = noteId,
        currentSceneGenerationProvider = currentSceneGenerationProvider,
        currentViewportGenerationProvider = currentViewportGenerationProvider,
        onCommittedContentChanged = onCommittedContentChanged,
        persistStrokeAdded = persistStrokeAdded,
        inProgressInkBrushes = inProgressInkBrushes,
        committedInkIds = committedInkIds,
        pendingStrokesByInkId = pendingStrokesByInkId,
        pendingInkStrokeMetadataByInkId = pendingInkStrokeMetadataByInkId,
        pendingFinishedInkIds = pendingFinishedInkIds,
        onCommitFinishedStroke = { stroke, metadata -> commitOrQueueFinishedStroke(stroke, metadata) },
        onRefreshInProgressOverlayVisibility = onRefreshInProgressOverlayVisibility,
        onLowLatencyHostRender = onLowLatencyHostRender,
        onHandoffStrokeAdded = onHandoffStrokeAdded,
        onHandoffStrokeRemoveRequested = onHandoffStrokeRemoveRequested,
        scheduleAfterNextFrame = scheduleAfterNextFrame,
        inkBackend = inkBackend,
        completionTracker = completionTracker,
    )

    val shapeStrokeController: ShapeStrokeController = ShapeStrokeController(
        noteId = noteId,
        state = state,
        pendingShapeStrokes = pendingShapeStrokes,
        pendingShapeBranchIds = pendingShapeBranchIds,
        drawingData = drawingData,
        strokeManager = strokeManager,
        historyController = historyController,
        historyRedrawScheduler = historyRedrawScheduler,
        shapeRecognitionScope = shapeRecognitionScope,
        selectedShapeModeProvider = selectedShapeModeProvider,
        noteContentFileStoreProvider = noteContentFileStoreProvider,
        commitFinishedStroke = { stroke, branchId -> commitFinishedStroke(stroke, branchId) },
    )

    val strokeInputController: CanvasStrokeInputController = CanvasStrokeInputController(
        noteId = noteId,
        currentBranchId = currentBranchIdProvider,
        currentSceneGeneration = currentSceneGenerationProvider,
        state = state,
        isSamsungSpenLike = isSamsungSpenLike,
        displayRefreshRate = displayRefreshRateProvider,
        currentBrush = currentBrushProvider,
        currentStrokeUnitLengthCm = currentStrokeUnitLengthCmProvider,
        commitAndDrainFinishedSdkStrokes = { inkView, finishedStrokes ->
            commitAndDrainFinishedSdkStrokes(inkView, finishedStrokes)
        },
        onUpdateTouchNavigationTracking = touchNavigationController::updateTouchNavigationTracking,
        onRefreshInProgressOverlayVisibility = onRefreshInProgressOverlayVisibility,
        onLowLatencyHostRender = onLowLatencyHostRender,
        onRealtimeInputStarted = onRealtimeInputStarted,
        onRealtimeInputEnded = onRealtimeInputEnded,
        viewportProvider = viewportProvider,
        inkBackend = inkBackend,
        inProgressInkBrushes = inProgressInkBrushes,
        pendingInkStrokeMetadataByInkId = pendingInkStrokeMetadataByInkId,
        pendingFinishedInkIds = pendingFinishedInkIds,
        completionTracker = completionTracker,
    )

    val eraserController: CanvasEraserController = CanvasEraserController(
        state = strokeInputState,
        eraseStrokesAt = { x, y, radius, pageIndex ->
            com.lavacrafter.notes.canvas.eraseStrokesAt(
                x = x,
                y = y,
                radius = radius,
                pageIndex = pageIndex,
                drawingData = drawingData,
                historyController = historyController,
            ) { index ->
                when {
                    state.activeStrokePageIndex == index && state.activeStrokePageBounds != null -> {
                        RectF(state.activeStrokePageBounds)
                    }
                    else -> StrokeSpaceHelper.resolvePageRect(
                        pageIndex = index,
                        pageLayout = pageLayoutProvider(),
                    )
                }
            }
        },
        eraserSizeProvider = eraserSizeProvider,
        historyRedrawScheduler = historyRedrawScheduler,
        currentBranchIdProvider = currentBranchIdProvider,
        persistRemovedStrokeIds = persistRemovedStrokeIds,
    )

    init {
        touchNavigationController.updateTouchNavigationTracking(emptyList())
    }

    val hasPendingAndroidxInkCompletion: Boolean
        get() = completionTracker.hasPendingAndroidxInkCompletion

    val androidxInkCompletionFailure: AndroidxInkCompletionFailure?
        get() = completionTracker.currentFailure

    fun commitFinishedStroke(stroke: Stroke, branchId: String = currentBranchIdProvider()) {
        strokeController.commitFinishedStroke(stroke, branchId)
    }

    fun flushPendingShapeStrokes(reason: String) {
        shapeStrokeController.flush(reason)
    }

    fun commitOrQueueFinishedStroke(stroke: Stroke, metadata: PendingInkStrokeMetadata) {
        if (stroke.brush.type == com.lavacrafter.notes.model.ToolType.SHAPES) {
            shapeStrokeController.queueStroke(stroke, metadata.branchId)
        } else {
            commitFinishedStroke(stroke, metadata.branchId)
        }
    }

    fun commitAndDrainFinishedSdkStrokes(
        inkView: InProgressStrokesView,
        finishedStrokes: Map<InProgressStrokeId, InkStroke>? = null,
    ): Int {
        return strokeController.commitAndDrainFinishedSdkStrokes(inkView, finishedStrokes)
    }

    fun onHistoryStrokeIdsRendered(
        inkView: InProgressStrokesView?,
        confirmation: RenderedStrokeConfirmation,
    ) {
        strokeController.onHistoryStrokeIdsRendered(inkView, confirmation)
    }

    fun onHandoffOverlayStrokeIdsRendered(
        inkView: InProgressStrokesView?,
        renderedStrokeIds: Set<Int>,
    ) {
        strokeController.onHandoffOverlayStrokeIdsRendered(inkView, renderedStrokeIds)
    }

    fun clearHandoffState() {
        strokeController.clearHandoffState()
    }

    fun discardPendingAndroidxInkCompletion(inkView: InProgressStrokesView?) {
        strokeInputController.discardPendingAndroidxInkCompletion(inkView)
        strokeController.discardPendingAndroidxInkCompletion(inkView)
        completionTracker.clearAll()
    }

    fun commitPendingStrokeOnce(
        inkId: InProgressStrokeId,
        source: StrokeCommitSource = StrokeCommitSource.PendingFallback,
    ): Boolean {
        return strokeController.commitPendingStrokeOnce(inkId, source)
    }

    fun queueCommittedPendingStrokeHandoff(
        inkView: InProgressStrokesView,
        inkId: InProgressStrokeId,
        cleanupEvent: MotionEvent?,
    ): Boolean {
        return strokeController.queueCommittedPendingStrokeHandoff(inkView, inkId, cleanupEvent)
    }

    fun commitPendingStrokeAfterSdkUnavailable(
        inkView: InProgressStrokesView,
        inkId: InProgressStrokeId,
        cleanupEvent: MotionEvent?,
    ): Boolean {
        return strokeController.commitPendingStrokeAfterSdkUnavailable(inkView, inkId, cleanupEvent)
    }

    fun finishActiveStrokeForCompaction(): Stroke? {
        return strokeController.finishActiveStrokeForCompaction()
    }

    fun createLowLatencyTouchDispatcher(
        environment: CanvasInputEnvironment,
        isStylusLikeToolType: (Int) -> Boolean,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
        onApplyTouchNavigationGesture: (MotionEvent) -> Boolean,
        cancelViewportFling: () -> Unit,
        onTouchNavigationInteractionStart: () -> Unit,
        onTouchNavigationInteractionEnd: () -> Unit,
        canStartViewportFling: () -> Boolean,
        startViewportFling: (Float, Float) -> Unit,
        onRealtimeInkInputActivity: () -> Unit,
    ): LowLatencyTouchDispatcher {
        return LowLatencyTouchDispatcher(
            state = strokeInputState,
            isStylusLikeToolType = isStylusLikeToolType,
            isSamsungSpenLike = isSamsungSpenLike,
            environment = environment,
            touchNavigationController = touchNavigationController,
            onApplyTouchNavigationGesture = onApplyTouchNavigationGesture,
            cancelViewportFling = cancelViewportFling,
            onTouchNavigationInteractionStart = onTouchNavigationInteractionStart,
            onTouchNavigationInteractionEnd = onTouchNavigationInteractionEnd,
            canStartViewportFling = canStartViewportFling,
            startViewportFling = startViewportFling,
            onRealtimeInkInputActivity = onRealtimeInkInputActivity,
            strokeInputController = strokeInputController,
            eraserController = eraserController,
        )
    }
}
