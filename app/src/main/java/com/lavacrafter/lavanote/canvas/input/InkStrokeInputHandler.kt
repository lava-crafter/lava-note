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
import android.graphics.RectF
import android.util.Log
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.geometry.PageGeometry
import com.lavacrafter.notes.canvas.geometry.StrokeSpaceHelper
import com.lavacrafter.notes.canvas.stroke.StrokeCommitSource
import com.lavacrafter.notes.ink.InkInputBackend
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePredictionSession
import com.lavacrafter.notes.manager.resolveStrokePredictionProfile
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType

private const val ENABLE_STROKE_HANDOFF_DIAGNOSTICS = false

internal class InkStrokeInputHandler(
    private val state: CanvasUiState,
    private val currentBrush: () -> Brush,
    private val currentStrokeUnitLengthCm: () -> Float,
    private val displayRefreshRate: () -> Float,
    private val isSamsungSpenLike: (MotionEvent) -> Boolean,
    private val commitPendingStrokeOnce: (InProgressStrokeId, StrokeCommitSource) -> Boolean,
    private val commitPendingStrokeAfterSdkUnavailable: (InProgressStrokesView, InProgressStrokeId, MotionEvent?) -> Boolean,
    private val commitAndDrainFinishedSdkStrokes: (InProgressStrokesView, Map<InProgressStrokeId, InkStroke>?) -> Int,
    private val commitOrQueueFinishedStroke: (Stroke) -> Unit,
    private val onUpdateTouchNavigationTracking: (List<Offset>) -> Unit,
    private val onActivePointerIdChanged: (Int) -> Unit,
    private val onActivePredictionSessionChanged: (StrokePredictionSession?) -> Unit,
    private val onInProgressInkIdChanged: (InProgressStrokeId?) -> Unit,
    private val onInProgressStrokeIdChanged: (Int?) -> Unit,
    private val onActiveStrokePageIndexChanged: (Int?) -> Unit,
    private val onActiveStrokePageBoundsChanged: (RectF?) -> Unit,
    private val onActiveStrokeCoordinateSpaceChanged: (StrokeCoordinateSpace?) -> Unit,
    private val onActiveStrokeEventToDocumentMatrixChanged: (Matrix?) -> Unit,
    private val onInProgressOverlayVisibleChanged: (Boolean) -> Unit,
    private val onRefreshInProgressOverlayVisibility: () -> Unit,
    private val onLowLatencyHostRender: () -> Unit,
    private val onRealtimeInputStarted: () -> Unit,
    private val onRealtimeInputEnded: () -> Unit,
    private val viewportProvider: () -> com.lavacrafter.notes.model.CanvasViewportTransform,
    private val inkBackend: InkInputBackend,
    private val inProgressInkBrushes: MutableMap<InProgressStrokeId, Brush>,
    private val committedInkIds: MutableMap<InProgressStrokeId, Boolean>,
    private val pendingStrokesByInkId: MutableMap<InProgressStrokeId, Stroke>,
    private val pendingFinishedInkIds: MutableMap<InProgressStrokeId, Boolean>,
) {
    private var realtimeInputStarted = false

    private fun cleanupRealtimeInkStroke(
        inkView: InProgressStrokesView,
        inkId: InProgressStrokeId,
        cleanupEvent: MotionEvent,
        reason: String,
    ) {
        var removedFinished = false
        val finishedContainsInkId = runCatching {
            inkBackend.getFinishedInkStrokes(inkView).containsKey(inkId)
        }.getOrElse { error ->
            Log.w("CanvasScreen", "cleanupRealtimeInkStroke: read finished failed inkId=$inkId reason=$reason", error)
            false
        }

        if (finishedContainsInkId) {
            runCatching {
                inkBackend.removeFinishedInkStrokes(inkView, setOf(inkId))
                removedFinished = true
            }.onFailure { error ->
                Log.w("CanvasScreen", "cleanupRealtimeInkStroke: remove finished failed inkId=$inkId reason=$reason", error)
            }
        }

        if (!removedFinished) {
            runCatching {
                inkBackend.cancelInkStroke(inkView, inkId, cleanupEvent)
            }.onFailure { error ->
                Log.w("CanvasScreen", "cleanupRealtimeInkStroke: cancel failed inkId=$inkId reason=$reason", error)
            }
        }

        logDiagnostics(
            "cleanupRealtimeInkStroke: inkId=$inkId reason=$reason finishedContains=$finishedContainsInkId removedFinished=$removedFinished"
        )
        onLowLatencyHostRender()
        onRefreshInProgressOverlayVisibility()
    }

    private fun scheduleSdkFinishedDrainRetry(
        inkView: InProgressStrokesView,
        inkId: InProgressStrokeId,
        cleanupEvent: MotionEvent?,
        attemptIndex: Int = 0,
    ) {
        val delayMs = SDK_FINISHED_RETRY_DELAYS_MS[attemptIndex]
        inkView.postDelayed({
            if (pendingFinishedInkIds[inkId] != true) {
                logDiagnostics("scheduleSdkFinishedDrainRetry: skip cleared inkId=$inkId attempt=$attemptIndex")
                recycleCleanupEvent(cleanupEvent)
                return@postDelayed
            }
            var finishedMapSize = -1
            var finishedContainsInkId = false
            val finishedStroke = runCatching {
                val finishedMap = inkBackend.getFinishedInkStrokes(inkView)
                finishedMapSize = finishedMap.size
                finishedContainsInkId = finishedMap.containsKey(inkId)
                finishedMap[inkId]
            }.getOrElse { error ->
                Log.w("CanvasScreen", "scheduleSdkFinishedDrainRetry: read failed inkId=$inkId attempt=$attemptIndex", error)
                null
            }
            if (BuildConfig.DEBUG) {
                Log.d(
                    "CanvasScreen",
                    "scheduleSdkFinishedDrainRetry: attempt=$attemptIndex inkId=$inkId pendingFinished=${pendingFinishedInkIds.size} pendingStrokes=${pendingStrokesByInkId.size} finishedMapSize=$finishedMapSize containsInkId=$finishedContainsInkId"
                )
            }
            if (finishedStroke != null) {
                logDiagnostics("scheduleSdkFinishedDrainRetry: draining finished inkId=$inkId attempt=$attemptIndex")
                commitAndDrainFinishedSdkStrokes(inkView, mapOf(inkId to finishedStroke))
                recycleCleanupEvent(cleanupEvent)
                return@postDelayed
            }

            val nextAttemptIndex = attemptIndex + 1
            if (nextAttemptIndex < SDK_FINISHED_RETRY_DELAYS_MS.size) {
                logDiagnostics("scheduleSdkFinishedDrainRetry: retry inkId=$inkId nextAttempt=$nextAttemptIndex")
                scheduleSdkFinishedDrainRetry(inkView, inkId, cleanupEvent, nextAttemptIndex)
            } else {
                val pendingStroke = pendingStrokesByInkId[inkId]
                val fallbackCommitted = commitPendingStrokeAfterSdkUnavailable(inkView, inkId, cleanupEvent)
                Log.w(
                    "CanvasScreen",
                    "scheduleSdkFinishedDrainRetry: sdk finished unavailable; fallbackCommitted=$fallbackCommitted inkId=$inkId attempts=${SDK_FINISHED_RETRY_DELAYS_MS.size} pendingStrokeExists=${pendingStroke != null} pendingStrokeId=${pendingStroke?.id} pageIndex=${pendingStroke?.pageIndex} coordinateSpace=${pendingStroke?.coordinateSpace} alreadyCommitted=${committedInkIds[inkId] == true}"
                )
            }
        }, delayMs)
    }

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
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (state.inProgressInkId == null) {
                    if (event.findPointerIndex(pointerId) == -1) {
                        return false
                    }
                    val resolvedPageGeometry = pageGeometry ?: return false
                    onActivePointerIdChanged(pointerId)
                    onUpdateTouchNavigationTracking(emptyList())
                    val strokeEventToDocumentMatrix = Matrix().apply { set(eventToDocumentMatrix) }
                    onActiveStrokeEventToDocumentMatrixChanged(strokeEventToDocumentMatrix)
                    val activeBrush = currentBrush()
                    val strokeCoordinateSpace = resolveCoordinateSpace(activeBrush)
                    val predictionProfile = resolveStrokePredictionProfile(
                        refreshRateHz = displayRefreshRate(),
                        isStylusInput = isStylusLikeTool,
                        isSamsungSpenLike = isSamsungSpenLike(event),
                    )
                    onActivePredictionSessionChanged(if (predictionProfile.enabled) StrokePredictionSession(predictionProfile) else null)
                    state.activePredictionSession?.record(event)
                    onActiveStrokePageIndexChanged(resolvedPageGeometry.pageIndex)
                    onActiveStrokePageBoundsChanged(RectF(resolvedPageGeometry.visualPageRect))
                    onActiveStrokeCoordinateSpaceChanged(strokeCoordinateSpace)
                    state.activeStrokeInputBounds = RectF(resolvedPageGeometry.inputAcceptRect)
                    state.inProgressStrokeClipBounds = RectF(resolvedPageGeometry.visualPageRect)
                    val strokeEvent = createStrokeSpaceEvent(
                        rawEvent = rawEvent,
                        documentEvent = documentEvent,
                        viewport = viewportProvider(),
                        pageRect = resolvedPageGeometry.visualPageRect,
                        coordinateSpace = strokeCoordinateSpace,
                    )
                    val strokeBounds = when (strokeCoordinateSpace) {
                        StrokeCoordinateSpace.DocumentGlobal -> RectF(resolvedPageGeometry.inputAcceptRect)
                        StrokeCoordinateSpace.PageLocal -> StrokeSpaceHelper.pageBoundsInStrokeSpace(
                            coordinateSpace = strokeCoordinateSpace,
                            pageRect = resolvedPageGeometry.visualPageRect,
                        )
                    }
                    state.inProgressStrokeId = try {
                        inkBackend.startStroke(
                            event = strokeEvent,
                            brush = activeBrush,
                            pageIndex = resolvedPageGeometry.pageIndex,
                            pageBounds = strokeBounds,
                            strokeUnitLengthCm = currentStrokeUnitLengthCm(),
                            coordinateSpace = strokeCoordinateSpace,
                        )
                    } finally {
                        strokeEvent.recycle()
                    }
                    val inkBrush = inkBackend.createInkBrush(activeBrush)
                    val motionEventToWorldMatrix = createMotionEventToWorldMatrix(
                        viewport = viewportProvider(),
                        pageRect = resolvedPageGeometry.visualPageRect,
                        coordinateSpace = strokeCoordinateSpace,
                    )
                    val strokeToWorldMatrix = createStrokeToWorldMatrix(
                        pageRect = resolvedPageGeometry.visualPageRect,
                        coordinateSpace = strokeCoordinateSpace,
                    )
                    logPageLocalStrokeStart(
                        pageGeometry = resolvedPageGeometry,
                        coordinateSpace = strokeCoordinateSpace,
                        strokeBounds = strokeBounds,
                        motionEventToWorldMatrix = motionEventToWorldMatrix,
                        strokeToWorldMatrix = strokeToWorldMatrix,
                    )
                    state.inProgressInkId = inkBackend.startInkStroke(
                        inkView,
                        event,
                        pointerId,
                        inkBrush,
                        motionEventToWorldMatrix,
                        strokeToWorldMatrix,
                    )
                    state.inProgressInkId?.let { inProgressInkBrushes[it] = activeBrush }
                    notifyRealtimeInputStarted()
                    onInProgressOverlayVisibleChanged(true)
                    onRefreshInProgressOverlayVisibility()
                    onLowLatencyHostRender()
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (activePointerId != -1) {
                    val pointerIndex = event.findPointerIndex(activePointerId)
                    if (pointerIndex != -1) {
                        val predictionEvent = state.activePredictionSession?.record(event)
                        state.inProgressInkId?.let { inkId ->
                            if (predictionEvent != null) {
                                inkBackend.addToInkStroke(inkView, event, activePointerId, inkId, predictionEvent)
                            } else {
                                inkBackend.addToInkStroke(inkView, event, activePointerId, inkId)
                            }
                        }
                        state.inProgressStrokeId?.let { id ->
                            val strokeEvent = createActiveStrokeEvent(rawEvent, documentEvent)
                            try {
                                inkBackend.addToStroke(id, strokeEvent, pointerIndex)
                            } finally {
                                strokeEvent.recycle()
                            }
                        }
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (pointerId == activePointerId) {
                    try {
                        val inkId = state.inProgressInkId
                        if (inkId != null) {
                            val finishedStroke = state.inProgressStrokeId?.let { strokeId ->
                                val strokeEvent = createActiveStrokeEvent(rawEvent, documentEvent)
                                try {
                                    inkBackend.finishStroke(strokeId, strokeEvent)
                                } finally {
                                    strokeEvent.recycle()
                                }
                            }
                            if (finishedStroke != null) {
                                pendingStrokesByInkId[inkId] = finishedStroke
                                pendingFinishedInkIds[inkId] = true
                            }
                            state.activePredictionSession?.record(event)
                            inkBackend.finishInkStroke(inkView, event, activePointerId, inkId)
                            onLowLatencyHostRender()
                            scheduleSdkFinishedDrainRetry(inkView, inkId, MotionEvent.obtain(event))
                        }
                        onActivePredictionSessionChanged(null)
                        onInProgressInkIdChanged(null)
                        onInProgressStrokeIdChanged(null)
                        onActiveStrokePageIndexChanged(null)
                        onActiveStrokePageBoundsChanged(null)
                        onActiveStrokeCoordinateSpaceChanged(null)
                        state.activeStrokeInputBounds = null
                        state.inProgressStrokeClipBounds = null
                        onActivePointerIdChanged(-1)
                        onActiveStrokeEventToDocumentMatrixChanged(null)
                    } finally {
                        notifyPotentialRealtimeInputEnded()
                    }
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                try {
                    val canceledInkId = state.inProgressInkId
                    val canceledStrokeId = state.inProgressStrokeId
                    val canceledStroke = canceledStrokeId?.let { strokeId ->
                        val strokeEvent = createActiveStrokeEvent(rawEvent, documentEvent)
                        try {
                            inkBackend.finishStroke(strokeId, strokeEvent)
                        } finally {
                            strokeEvent.recycle()
                        }
                    }
                    state.activePredictionSession?.record(event)
                    if (canceledInkId != null && canceledStroke != null) {
                        pendingStrokesByInkId[canceledInkId] = canceledStroke
                        pendingFinishedInkIds[canceledInkId] = true
                        try {
                            inkBackend.finishInkStroke(inkView, event, activePointerId, canceledInkId)
                            scheduleSdkFinishedDrainRetry(inkView, canceledInkId, MotionEvent.obtain(event))
                        } catch (_: Throwable) {
                            if (!commitPendingStrokeOnce(canceledInkId, StrokeCommitSource.CancelFallback)) {
                                commitOrQueueFinishedStroke(canceledStroke)
                            }
                            inProgressInkBrushes.remove(canceledInkId)
                            pendingStrokesByInkId.remove(canceledInkId)
                            pendingFinishedInkIds.remove(canceledInkId)
                            cleanupRealtimeInkStroke(inkView, canceledInkId, event, "cancel-fallback")
                        }
                    } else if (canceledStroke != null) {
                        commitOrQueueFinishedStroke(canceledStroke)
                    } else {
                        canceledInkId?.let { inkBackend.cancelInkStroke(inkView, it, event) }
                        onLowLatencyHostRender()
                        canceledStrokeId?.let { inkBackend.cancelStroke(it) }
                    }
                    canceledInkId?.let {
                        inProgressInkBrushes.remove(it)
                        if (pendingFinishedInkIds[it] != true) {
                            pendingStrokesByInkId.remove(it)
                            pendingFinishedInkIds.remove(it)
                        }
                    }
                    onActivePredictionSessionChanged(null)
                    onInProgressInkIdChanged(null)
                    onInProgressStrokeIdChanged(null)
                    onActiveStrokePageIndexChanged(null)
                    onActiveStrokePageBoundsChanged(null)
                    onActiveStrokeCoordinateSpaceChanged(null)
                    state.activeStrokeInputBounds = null
                    state.inProgressStrokeClipBounds = null
                    onActivePointerIdChanged(-1)
                    onActiveStrokeEventToDocumentMatrixChanged(null)
                    onInProgressOverlayVisibleChanged(false)
                    onRefreshInProgressOverlayVisibility()
                } finally {
                    notifyPotentialRealtimeInputEnded()
                }
            }

            else -> return false
        }

        return true
    }

    private fun logDiagnostics(message: String) {
        if (ENABLE_STROKE_HANDOFF_DIAGNOSTICS) {
            Log.d("CanvasScreen", message)
        }
    }

    private fun recycleCleanupEvent(event: MotionEvent?) {
        runCatching { event?.recycle() }
    }

    private fun notifyRealtimeInputStarted() {
        if (!realtimeInputStarted) {
            realtimeInputStarted = true
            onRealtimeInputStarted()
        }
    }

    private fun notifyPotentialRealtimeInputEnded() {
        if (realtimeInputStarted) {
            realtimeInputStarted = false
            onRealtimeInputEnded()
        }
    }

    private fun createActiveStrokeEvent(
        rawEvent: MotionEvent,
        documentEvent: MotionEvent,
    ): MotionEvent {
        val coordinateSpace = state.activeStrokeCoordinateSpace ?: StrokeCoordinateSpace.DocumentGlobal
        return createStrokeSpaceEvent(
            rawEvent = rawEvent,
            documentEvent = documentEvent,
            viewport = viewportProvider(),
            pageRect = state.activeStrokePageBounds,
            coordinateSpace = coordinateSpace,
        )
    }

    private fun createStrokeSpaceEvent(
        rawEvent: MotionEvent,
        documentEvent: MotionEvent,
        viewport: com.lavacrafter.notes.model.CanvasViewportTransform,
        pageRect: RectF?,
        coordinateSpace: StrokeCoordinateSpace,
    ): MotionEvent {
        if (coordinateSpace == StrokeCoordinateSpace.PageLocal && pageRect != null) {
            return PageLocalMotionEventMapper.createPageLocalEvent(rawEvent, viewport, pageRect)
        }
        return MotionEvent.obtain(documentEvent)
    }

    private fun createMotionEventToWorldMatrix(
        viewport: com.lavacrafter.notes.model.CanvasViewportTransform,
        pageRect: RectF,
        coordinateSpace: StrokeCoordinateSpace,
    ): Matrix {
        if (coordinateSpace == StrokeCoordinateSpace.DocumentGlobal) {
            return viewport.screenToDocumentMatrix()
        }
        val scale = viewport.safeScale.toDouble().coerceAtLeast(0.001)
        val sx = 1.0 / scale
        val sy = if (viewport.invertYAxis) -1.0 / scale else 1.0 / scale
        val tx = -viewport.offsetX.toDouble() / scale - pageRect.left.toDouble()
        val ty = if (viewport.invertYAxis) {
            viewport.offsetY.toDouble() / scale - pageRect.top.toDouble()
        } else {
            -viewport.offsetY.toDouble() / scale - pageRect.top.toDouble()
        }
        return Matrix().apply {
            setValues(
                floatArrayOf(
                    sx.toFloat(), 0f, tx.toFloat(),
                    0f, sy.toFloat(), ty.toFloat(),
                    0f, 0f, 1f,
                )
            )
        }
    }

    private fun createStrokeToWorldMatrix(
        pageRect: RectF,
        coordinateSpace: StrokeCoordinateSpace,
    ): Matrix {
        return when (coordinateSpace) {
            StrokeCoordinateSpace.DocumentGlobal -> Matrix()
            StrokeCoordinateSpace.PageLocal -> Matrix()
        }
    }

    private fun logPageLocalStrokeStart(
        pageGeometry: PageGeometry,
        coordinateSpace: StrokeCoordinateSpace,
        strokeBounds: RectF,
        motionEventToWorldMatrix: Matrix,
        strokeToWorldMatrix: Matrix,
    ) {
        if (!BuildConfig.DEBUG || coordinateSpace != StrokeCoordinateSpace.PageLocal) {
            return
        }
        Log.d(
            "CanvasScreen",
            "pageLocalStrokeStart: pageIndex=${pageGeometry.pageIndex} pageRect=${pageGeometry.visualPageRect} inputAcceptRect=${pageGeometry.inputAcceptRect} strokeBounds=$strokeBounds motionEventToWorld=${matrixSummary(motionEventToWorldMatrix)} strokeToWorld=${matrixSummary(strokeToWorldMatrix)}"
        )
    }

    private fun matrixSummary(matrix: Matrix): String {
        val values = FloatArray(9)
        matrix.getValues(values)
        return "[${values.joinToString(",")}]"
    }

    private fun resolveCoordinateSpace(brush: Brush): StrokeCoordinateSpace {
        return when (brush.type) {
            ToolType.PEN, ToolType.HIGHLIGHTER -> StrokeCoordinateSpace.PageLocal
            ToolType.ERASER, ToolType.LASSO, ToolType.SHAPES -> StrokeCoordinateSpace.DocumentGlobal
        }
    }

    private companion object {
        val SDK_FINISHED_RETRY_DELAYS_MS = longArrayOf(64L, 128L, 256L, 512L, 1024L)
    }
}
