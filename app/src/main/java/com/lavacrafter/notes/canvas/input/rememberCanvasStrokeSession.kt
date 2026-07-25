package com.lavacrafter.notes.canvas.input

import android.view.MotionEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import com.lavacrafter.notes.canvas.CanvasPersistenceController
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.ink.InkInputBackend
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.shape.ShapeToolMode
import kotlinx.coroutines.CoroutineScope

@Composable
internal fun rememberCanvasStrokeSession(
    noteId: Long,
    canvasUiState: CanvasUiState,
    strokeInputState: StrokeInputState,
    historyController: CanvasHistoryController,
    persistenceController: CanvasPersistenceController,
    drawingData: DrawingData,
    historyRedrawScheduler: HistoryRedrawScheduler,
    currentBrushProvider: () -> Brush,
    postStrokeCorrectionEnabledProvider: () -> Boolean,
    eraserSizeProvider: () -> Float,
    currentStrokeUnitLengthCmProvider: () -> Float,
    currentBranchIdProvider: () -> String,
    currentSceneGenerationProvider: () -> Long,
    currentViewportGenerationProvider: () -> Long,
    onCommittedContentChanged: () -> Unit,
    strokeManager: StrokeManager,
    noteContentFileStore: NoteContentFileStore?,
    pageLayoutProvider: () -> PageLayout?,
    selectedShapeMode: ShapeToolMode,
    onRefreshInProgressOverlayVisibility: () -> Unit,
    displayRefreshRateProvider: () -> Float,
    isSamsungSpenLike: (MotionEvent) -> Boolean,
    viewportProvider: () -> CanvasViewportTransform,
    onLowLatencyHostRender: () -> Unit,
    onHandoffStrokeAdded: (Stroke) -> Boolean,
    onHandoffStrokeRemoveRequested: (Set<Int>) -> Unit,
    scheduleAfterNextFrame: (() -> Unit) -> Unit,
    inkBackend: InkInputBackend,
    touchNavigationController: TouchNavigationController,
    shapeRecognitionScope: CoroutineScope,
    completionTracker: AndroidxInkCompletionTracker,
): CanvasStrokeSession {
    val strokeSession = remember(
        noteId,
        canvasUiState,
        strokeInputState,
        historyController,
        persistenceController,
        strokeManager,
        noteContentFileStore,
        selectedShapeMode,
        historyRedrawScheduler,
        inkBackend,
        touchNavigationController,
        completionTracker,
    ) {
        CanvasStrokeSession(
            strokeInputState = strokeInputState,
            inProgressInkBrushes = mutableStateMapOf(),
            committedInkIds = mutableStateMapOf(),
            pendingStrokesByInkId = mutableStateMapOf(),
            pendingInkStrokeMetadataByInkId = mutableStateMapOf(),
            pendingFinishedInkIds = mutableStateMapOf(),
            pendingShapeStrokes = mutableStateListOf(),
            shapeRecognitionScope = shapeRecognitionScope,
            touchNavigationController = touchNavigationController,
            noteId = noteId,
            state = canvasUiState,
            drawingData = drawingData,
            historyController = historyController,
            historyRedrawScheduler = historyRedrawScheduler,
            currentBrushProvider = currentBrushProvider,
            postStrokeCorrectionEnabledProvider = postStrokeCorrectionEnabledProvider,
            eraserSizeProvider = eraserSizeProvider,
            currentStrokeUnitLengthCmProvider = currentStrokeUnitLengthCmProvider,
            currentBranchIdProvider = currentBranchIdProvider,
            currentSceneGenerationProvider = currentSceneGenerationProvider,
            currentViewportGenerationProvider = currentViewportGenerationProvider,
            onCommittedContentChanged = onCommittedContentChanged,
            persistStrokeAdded = persistenceController::persistStrokeAdded,
            persistRemovedStrokeIds = persistenceController::persistStrokesRemoved,
            onRealtimeInputStarted = {
                historyRedrawScheduler.onRealtimeInputStarted()
                persistenceController.onRealtimeInputStarted()
            },
            onRealtimeInputEnded = {
                historyRedrawScheduler.onRealtimeInputEnded()
                persistenceController.onRealtimeInputEnded()
            },
            strokeManager = strokeManager,
            noteContentFileStoreProvider = { noteContentFileStore },
            pageLayoutProvider = pageLayoutProvider,
            selectedShapeModeProvider = { selectedShapeMode },
            onRefreshInProgressOverlayVisibility = onRefreshInProgressOverlayVisibility,
            displayRefreshRateProvider = displayRefreshRateProvider,
            isSamsungSpenLike = isSamsungSpenLike,
            viewportProvider = viewportProvider,
            onLowLatencyHostRender = onLowLatencyHostRender,
            onHandoffStrokeAdded = onHandoffStrokeAdded,
            onHandoffStrokeRemoveRequested = onHandoffStrokeRemoveRequested,
            scheduleAfterNextFrame = scheduleAfterNextFrame,
            inkBackend = inkBackend,
            completionTracker = completionTracker,
        )
    }

    return strokeSession
}
