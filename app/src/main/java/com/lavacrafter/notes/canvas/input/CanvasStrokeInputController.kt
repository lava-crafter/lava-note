package com.lavacrafter.notes.canvas.input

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

import android.graphics.Matrix
import android.view.MotionEvent
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.ink.InkInputBackend
import com.lavacrafter.notes.canvas.stroke.StrokeCommitSource
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePredictionSession
import com.lavacrafter.notes.canvas.geometry.PageGeometry
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.model.CanvasViewportTransform

internal class CanvasStrokeInputController(
    private val state: CanvasUiState,
    private val isSamsungSpenLike: (MotionEvent) -> Boolean,
    private val displayRefreshRate: () -> Float,
    private val currentBrush: () -> Brush,
    private val postStrokeCorrectionEnabled: () -> Boolean,
    private val currentStrokeUnitLengthCm: () -> Float,
    private val commitPendingStrokeOnce: (InProgressStrokeId, StrokeCommitSource) -> Boolean,
    private val queueCommittedPendingStrokeHandoff: (InProgressStrokesView, InProgressStrokeId, MotionEvent?) -> Boolean,
    private val commitPendingStrokeAfterSdkUnavailable: (InProgressStrokesView, InProgressStrokeId, MotionEvent?) -> Boolean,
    private val commitAndDrainFinishedSdkStrokes: (InProgressStrokesView, Map<InProgressStrokeId, InkStroke>?) -> Int,
    private val commitOrQueueFinishedStroke: (Stroke) -> Unit,
    private val onUpdateTouchNavigationTracking: (List<androidx.compose.ui.geometry.Offset>) -> Unit,
    private val onRefreshInProgressOverlayVisibility: () -> Unit,
    private val onLowLatencyHostRender: () -> Unit,
    private val onRealtimeInputStarted: () -> Unit,
    private val onRealtimeInputEnded: () -> Unit,
    private val viewportProvider: () -> CanvasViewportTransform,
    private val inkBackend: InkInputBackend,
    private val inProgressInkBrushes: MutableMap<InProgressStrokeId, Brush>,
    private val committedInkIds: MutableMap<InProgressStrokeId, Boolean>,
    private val pendingStrokesByInkId: MutableMap<InProgressStrokeId, Stroke>,
    private val pendingFinishedInkIds: MutableMap<InProgressStrokeId, Boolean>,
) {
    private val handler = InkStrokeInputHandler(
        state = state,
        currentBrush = currentBrush,
        postStrokeCorrectionEnabled = postStrokeCorrectionEnabled,
        currentStrokeUnitLengthCm = currentStrokeUnitLengthCm,
        displayRefreshRate = displayRefreshRate,
        isSamsungSpenLike = isSamsungSpenLike,
        commitPendingStrokeOnce = commitPendingStrokeOnce,
        queueCommittedPendingStrokeHandoff = queueCommittedPendingStrokeHandoff,
        commitPendingStrokeAfterSdkUnavailable = commitPendingStrokeAfterSdkUnavailable,
        commitAndDrainFinishedSdkStrokes = commitAndDrainFinishedSdkStrokes,
        commitOrQueueFinishedStroke = commitOrQueueFinishedStroke,
        onUpdateTouchNavigationTracking = onUpdateTouchNavigationTracking,
        onActivePointerIdChanged = { state.activePointerId = it },
        onActivePredictionSessionChanged = { state.activePredictionSession = it },
        onInProgressInkIdChanged = { state.inProgressInkId = it },
        onInProgressStrokeIdChanged = { state.inProgressStrokeId = it },
        onActiveStrokePageIndexChanged = { state.activeStrokePageIndex = it },
        onActiveStrokePageBoundsChanged = { state.activeStrokePageBounds = it },
        onActiveStrokeCoordinateSpaceChanged = { state.activeStrokeCoordinateSpace = it },
        onActiveStrokeEventToDocumentMatrixChanged = { state.activeStrokeEventToDocumentMatrix = it },
        onInProgressOverlayVisibleChanged = { state.inProgressOverlayVisible = it },
        onRefreshInProgressOverlayVisibility = onRefreshInProgressOverlayVisibility,
        onLowLatencyHostRender = onLowLatencyHostRender,
        onRealtimeInputStarted = onRealtimeInputStarted,
        onRealtimeInputEnded = onRealtimeInputEnded,
        viewportProvider = viewportProvider,
        inkBackend = inkBackend,
        inProgressInkBrushes = inProgressInkBrushes,
        committedInkIds = committedInkIds,
        pendingStrokesByInkId = pendingStrokesByInkId,
        pendingFinishedInkIds = pendingFinishedInkIds,
    )

    fun handleTouchEvent(
        inkView: InProgressStrokesView,
        event: MotionEvent,
        rawEvent: MotionEvent,
        activePointerId: Int,
        actionIndex: Int,
        pointerId: Int,
        documentEvent: MotionEvent,
        pageGeometry: PageGeometry?,
        eventToDocumentMatrix: Matrix,
        isStylusLikeTool: Boolean,
    ): Boolean {
        return handler.handleTouchEvent(
            inkView = inkView,
            event = event,
            rawEvent = rawEvent,
            activePointerId = activePointerId,
            actionIndex = actionIndex,
            pointerId = pointerId,
            documentEvent = documentEvent,
            pageGeometry = pageGeometry,
            eventToDocumentMatrix = eventToDocumentMatrix,
            isStylusLikeTool = isStylusLikeTool,
        )
    }
}
