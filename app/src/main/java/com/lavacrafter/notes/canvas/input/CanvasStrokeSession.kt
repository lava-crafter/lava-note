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
import com.lavacrafter.notes.canvas.tools.ShapeStrokeController
import com.lavacrafter.notes.ink.InkInputBackend
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.ink.RenderedStrokeConfirmation
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.HistoryAction
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.shape.ShapeToolMode
import com.lavacrafter.notes.shape.ShapeDebugRecorder
import kotlinx.coroutines.CoroutineScope

@Stable
internal class CanvasStrokeSession(
    val strokeInputState: StrokeInputState,
    val inProgressInkBrushes: MutableMap<InProgressStrokeId, Brush>,
    val committedInkIds: MutableMap<InProgressStrokeId, Boolean>,
    val pendingInkStrokeMetadataByInkId: MutableMap<InProgressStrokeId, PendingInkStrokeMetadata>,
    val pendingFinishedInkIds: MutableMap<InProgressStrokeId, Boolean>,
    val pendingShapeStrokes: MutableList<Stroke>,
    val shapeRecognitionScope: CoroutineScope,
    val touchNavigationController: TouchNavigationController,
    noteId: Long,
    state: CanvasUiState,
    private val drawingData: DrawingData,
    private val historyController: CanvasHistoryController,
    val historyRedrawScheduler: HistoryRedrawScheduler,
    currentBrushProvider: () -> Brush,
    eraserSizeProvider: () -> Float,
    currentStrokeUnitLengthCmProvider: () -> Float,
    private val currentBranchIdProvider: () -> String,
    currentSceneGenerationProvider: () -> Long,
    currentViewportGenerationProvider: () -> Long,
    private val onCommittedContentChanged: () -> Unit,
    private val persistStrokeAdded: (String, Stroke) -> Unit,
    persistRemovedStrokeIds: (String, List<Int>) -> Unit,
    onRealtimeInputStarted: () -> Unit,
    onRealtimeInputEnded: () -> Unit,
    strokeManager: StrokeManager,
    noteContentFileStoreProvider: () -> NoteContentFileStore?,
    pageLayoutProvider: () -> PageLayout?,
    selectedShapeModeProvider: () -> ShapeToolMode,
    regularShapeEnabledProvider: () -> Boolean,
    onRefreshInProgressOverlayVisibility: () -> Unit,
    strokePredictionEnabledProvider: () -> Boolean,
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
        regularShapeEnabledProvider = regularShapeEnabledProvider,
        noteContentFileStoreProvider = noteContentFileStoreProvider,
        commitFinishedStroke = { stroke, branchId -> commitFinishedStroke(stroke, branchId) },
        commitFinishedStrokes = { strokes, branchId -> commitFinishedStrokes(strokes, branchId) },
        discardSupersededSourceStrokes = strokeController::discardSupersededShapeSourceStrokes,
    )

    val strokeInputController: CanvasStrokeInputController = CanvasStrokeInputController(
        noteId = noteId,
        currentBranchId = currentBranchIdProvider,
        currentSceneGeneration = currentSceneGenerationProvider,
        state = state,
        strokePredictionEnabledProvider = strokePredictionEnabledProvider,
        currentBrush = currentBrushProvider,
        currentStrokeUnitLengthCm = currentStrokeUnitLengthCmProvider,
        commitAndDrainFinishedSdkStrokes = { inkView, finishedStrokes ->
            commitAndDrainFinishedSdkStrokes(inkView, finishedStrokes)
        },
        onUpdateTouchNavigationTracking = { touchNavigationController.cancelTouchNavigation() },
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
        touchNavigationController.cancelTouchNavigation()
    }

    val hasPendingAndroidxInkCompletion: Boolean
        get() = completionTracker.hasPendingAndroidxInkCompletion

    val androidxInkCompletionFailure: AndroidxInkCompletionFailure?
        get() = completionTracker.currentFailure

    fun commitFinishedStroke(stroke: Stroke, branchId: String = currentBranchIdProvider()) {
        strokeController.commitFinishedStroke(stroke, branchId)
    }

    private fun commitFinishedStrokes(strokes: List<Stroke>, branchId: String) {
        if (strokes.isEmpty()) return
        check(currentBranchIdProvider() == branchId) { "Refusing to commit shape strokes to inactive branch $branchId" }
        synchronized(drawingData.lock) {
            drawingData.strokes.addAll(strokes)
            val actions = strokes.map(HistoryAction::AddStroke)
            historyController.addUndoAction(if (actions.size == 1) actions.single() else HistoryAction.Composite(actions))
            historyController.clearRedo()
        }
        val invalidation = HistoryInvalidationScope.strokesAdded(strokes)
        historyRedrawScheduler.recordInvalidation(invalidation)
        onCommittedContentChanged()
        historyRedrawScheduler.requestRedrawAfterInputIdle(
            reason = "shape-strokes-committed",
            invalidationScope = HistoryInvalidationScope.None,
        )
        strokes.forEach { persistStrokeAdded(branchId, it) }
    }

    fun flushPendingShapeStrokes(reason: String) {
        shapeStrokeController.flush(reason)
    }

    fun commitOrQueueFinishedStroke(stroke: Stroke, metadata: PendingInkStrokeMetadata) {
        if (stroke.brush.type == com.lavacrafter.notes.model.ToolType.SHAPES) {
            ShapeDebugRecorder.log(
                "input_routed_to_shape",
                "strokeId=${stroke.id} branch=${metadata.branchId} page=${stroke.pageIndex} points=${stroke.points.size}",
            )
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

    fun resetInputRoutingState() {
        touchNavigationController.cancelTouchNavigation()
        strokeInputState.activePredictionSession = null
        strokeInputState.inProgressInkId = null
        strokeInputState.inProgressStrokeId = null
        strokeInputState.activeStrokePageIndex = null
        strokeInputState.activeStrokePageBounds = null
        strokeInputState.activeStrokeCoordinateSpace = null
        strokeInputState.activeStrokeInputBounds = null
        strokeInputState.inProgressStrokeClipBounds = null
        strokeInputState.activeStrokeEventToDocumentMatrix = null
        strokeInputState.activePointerId = -1
        strokeInputState.inProgressOverlayVisible = false
    }

    fun discardPendingAndroidxInkCompletion(inkView: InProgressStrokesView?) {
        strokeInputController.discardPendingAndroidxInkCompletion(inkView)
        strokeController.discardPendingAndroidxInkCompletion(inkView)
        completionTracker.clearAll()
    }

    fun finishActiveStrokeForCompaction(): Stroke? {
        return strokeController.finishActiveStrokeForCompaction()
    }

    fun createLowLatencyTouchDispatcher(
        environment: CanvasInputEnvironment,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
        stylusPresent: () -> Boolean,
        onApplyTouchNavigationGesture: (MotionEvent) -> TouchNavigationMoveResult,
        cancelViewportFling: () -> Unit,
        beginSpeculativeViewportTransaction: () -> Unit,
        commitSpeculativeViewportTransaction: () -> Unit,
        rollbackSpeculativeViewportTransaction: () -> Unit,
        onTouchNavigationInteractionStart: () -> Unit,
        onTouchNavigationInteractionEnd: () -> Unit,
        canStartViewportFling: () -> Boolean,
        startViewportFling: (Float, Float) -> Unit,
        onRealtimeInkInputActivity: () -> Unit,
        springBackViewportIfNeeded: () -> Boolean = { false },
        onViewportSettled: () -> Unit = {},
        onTouchNavigationRejected: () -> Unit = {},
        clearDirectTouchOverscroll: () -> Unit = {},
    ): LowLatencyTouchDispatcher {
        return LowLatencyTouchDispatcher(
            state = strokeInputState,
            isSamsungSpenLike = isSamsungSpenLike,
            environment = environment,
            touchNavigationController = touchNavigationController,
            stylusPresent = stylusPresent,
            onApplyTouchNavigationGesture = onApplyTouchNavigationGesture,
            cancelViewportFling = cancelViewportFling,
            beginSpeculativeViewportTransactionCallback = beginSpeculativeViewportTransaction,
            commitSpeculativeViewportTransactionCallback = commitSpeculativeViewportTransaction,
            rollbackSpeculativeViewportTransactionCallback = rollbackSpeculativeViewportTransaction,
            onTouchNavigationInteractionStart = onTouchNavigationInteractionStart,
            onTouchNavigationInteractionEnd = onTouchNavigationInteractionEnd,
            canStartViewportFling = canStartViewportFling,
            startViewportFling = startViewportFling,
            onRealtimeInkInputActivity = onRealtimeInkInputActivity,
            strokeInputController = strokeInputController,
            eraserController = eraserController,
            springBackViewportIfNeeded = springBackViewportIfNeeded,
            onViewportSettled = onViewportSettled,
            onTouchNavigationRejected = onTouchNavigationRejected,
            clearDirectTouchOverscroll = clearDirectTouchOverscroll,
        )
    }
}
