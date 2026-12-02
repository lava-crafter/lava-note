// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.graphics.Matrix
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.geometry.PageGeometry
import com.lavacrafter.notes.ink.InkInputBackend
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasViewportTransform

internal class CanvasStrokeInputController(
    private val noteId: Long,
    private val currentBranchId: () -> String,
    private val currentSceneGeneration: () -> Long,
    private val state: CanvasUiState,
    private val strokePredictionEnabledProvider: () -> Boolean,
    private val currentBrush: () -> Brush,
    private val currentStrokeUnitLengthCm: () -> Float,
    private val commitAndDrainFinishedSdkStrokes: (InProgressStrokesView, Map<InProgressStrokeId, InkStroke>?) -> Int,
    private val onUpdateTouchNavigationTracking: (List<androidx.compose.ui.geometry.Offset>) -> Unit,
    private val onRefreshInProgressOverlayVisibility: () -> Unit,
    private val onLowLatencyHostRender: () -> Unit,
    private val onRealtimeInputStarted: () -> Unit,
    private val onRealtimeInputEnded: () -> Unit,
    private val viewportProvider: () -> CanvasViewportTransform,
    private val inkBackend: InkInputBackend,
    private val inProgressInkBrushes: MutableMap<InProgressStrokeId, Brush>,
    private val pendingInkStrokeMetadataByInkId: MutableMap<InProgressStrokeId, PendingInkStrokeMetadata>,
    private val pendingFinishedInkIds: MutableMap<InProgressStrokeId, Boolean>,
    private val completionTracker: AndroidxInkCompletionTracker,
) {
    private val handler = InkStrokeInputHandler(
        noteId = noteId,
        currentBranchId = currentBranchId,
        currentSceneGeneration = currentSceneGeneration,
        state = state,
        strokePredictionEnabledProvider = strokePredictionEnabledProvider,
        currentBrush = currentBrush,
        currentStrokeUnitLengthCm = currentStrokeUnitLengthCm,
        commitAndDrainFinishedSdkStrokes = commitAndDrainFinishedSdkStrokes,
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
        pendingInkStrokeMetadataByInkId = pendingInkStrokeMetadataByInkId,
        pendingFinishedInkIds = pendingFinishedInkIds,
        completionTracker = completionTracker,
    )

    fun handleTouchEvent(
        inkView: InProgressStrokesView,
        event: MotionEvent,
        rawEvent: MotionEvent,
        activePointerId: Int,
        actionIndex: Int,
        pointerId: Int,
        documentPoint: Offset?,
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
            documentPoint = documentPoint,
            pageGeometry = pageGeometry,
            eventToDocumentMatrix = eventToDocumentMatrix,
            isStylusLikeTool = isStylusLikeTool,
        )
    }

    fun discardPendingAndroidxInkCompletion(inkView: InProgressStrokesView?) {
        handler.discardPendingAndroidxInkCompletion(inkView)
    }

    fun prepareStrokePrediction(inkView: InProgressStrokesView) {
        handler.prepareStrokePrediction(inkView)
    }

    fun cancelActiveStroke(
        inkView: InProgressStrokesView? = null,
        event: MotionEvent? = null,
        reason: String,
    ): Boolean {
        return handler.cancelActiveStroke(
            inkView = inkView,
            sourceEvent = event,
            reason = reason,
        )
    }
}
