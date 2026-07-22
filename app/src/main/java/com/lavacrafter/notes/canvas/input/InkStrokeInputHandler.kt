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

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED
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

internal interface InkStrokeInputCallbackDispatcher {
    fun postDelayed(runnable: Runnable, delayMs: Long)

    fun removeCallbacks(runnable: Runnable)
}

private class MainThreadInkStrokeInputCallbackDispatcher : InkStrokeInputCallbackDispatcher {
    private val handler = Handler(Looper.getMainLooper())

    override fun postDelayed(runnable: Runnable, delayMs: Long) {
        handler.postDelayed(runnable, delayMs)
    }

    override fun removeCallbacks(runnable: Runnable) {
        handler.removeCallbacks(runnable)
    }
}

internal class InkStrokeInputHandler(
    private val state: CanvasUiState,
    private val currentBrush: () -> Brush,
    private val postStrokeCorrectionEnabled: () -> Boolean,
    private val currentStrokeUnitLengthCm: () -> Float,
    private val displayRefreshRate: () -> Float,
    private val isSamsungSpenLike: (MotionEvent) -> Boolean,
    private val commitPendingStrokeOnce: (InProgressStrokeId, StrokeCommitSource) -> Boolean,
    private val queueCommittedPendingStrokeHandoff: (InProgressStrokesView, InProgressStrokeId, MotionEvent?) -> Boolean,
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
    private val callbackDispatcher: InkStrokeInputCallbackDispatcher = MainThreadInkStrokeInputCallbackDispatcher(),
    private val clock: () -> Long = { SystemClock.uptimeMillis() },
) {
    private var activeStrokePageId: Long = 0L

    private data class InputSampleDiagnostics(
        val eventTimeMs: Long,
        val rawX: Float,
        val rawY: Float,
        val documentX: Float?,
        val documentY: Float?,
        val pressure: Float,
        val historySize: Int,
    )

    private var lastActualInputSample: InputSampleDiagnostics? = null
    private var lastPredictedInputSample: InputSampleDiagnostics? = null

    private data class PendingSdkFinishedDrain(
        val inkView: InProgressStrokesView,
        val cleanupEvent: MotionEvent?,
        val attemptIndex: Int,
        val dueAtUptimeMs: Long,
    )

    private var realtimeInputStarted = false
    private val sdkFinishedDrainRunnable = Runnable { drainPendingSdkFinishedStrokes() }
    private val pendingSdkFinishedDrains = LinkedHashMap<InProgressStrokeId, PendingSdkFinishedDrain>()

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

    private fun scheduleSdkFinishedDrain(
        inkView: InProgressStrokesView,
        inkId: InProgressStrokeId,
        cleanupEvent: MotionEvent?,
    ) {
        val nowUptimeMs = clock()
        pendingSdkFinishedDrains.put(
            inkId,
            PendingSdkFinishedDrain(
                inkView = inkView,
                cleanupEvent = cleanupEvent,
                attemptIndex = 0,
                dueAtUptimeMs = nowUptimeMs + SDK_FINISHED_RETRY_DELAYS_MS.first(),
            ),
        )?.cleanupEvent?.let(::recycleCleanupEvent)
        reschedulePendingSdkFinishedDrain(nowUptimeMs)
    }

    private fun drainPendingSdkFinishedStrokes() {
        val nowUptimeMs = clock()
        val dueEntries = pendingSdkFinishedDrains.entries.filter { it.value.dueAtUptimeMs <= nowUptimeMs }
        if (dueEntries.isEmpty()) {
            reschedulePendingSdkFinishedDrain(nowUptimeMs)
            return
        }

        val activeDueEntries = dueEntries.filter { (inkId, _) ->
            val stillPending = pendingFinishedInkIds[inkId] == true
            if (!stillPending) {
                logDiagnostics("scheduleSdkFinishedDrain: skip cleared inkId=$inkId")
                pendingSdkFinishedDrains.remove(inkId)?.cleanupEvent?.let(::recycleCleanupEvent)
            }
            stillPending
        }

        activeDueEntries
            .groupBy { (_, pending) -> pending.inkView }
            .forEach { (inkView, entriesForView) ->
                var finishedMapSize = -1
                val finishedMap = runCatching {
                    inkBackend.getFinishedInkStrokes(inkView).also { finishedMapSize = it.size }
                }.getOrElse { error ->
                    Log.w("CanvasScreen", "scheduleSdkFinishedDrain: read failed inkIds=${entriesForView.map { it.key }}", error)
                    emptyMap()
                }
                val finishedByInkId = entriesForView.mapNotNull { (inkId, _) ->
                    finishedMap[inkId]?.let { inkId to it }
                }.toMap()

                if (BuildConfig.DEBUG) {
                    Log.d(
                        "CanvasScreen",
                        "scheduleSdkFinishedDrain: inkIds=${entriesForView.map { it.key }} pendingFinished=${pendingFinishedInkIds.size} pendingStrokes=${pendingStrokesByInkId.size} finishedMapSize=$finishedMapSize drained=${finishedByInkId.size}"
                    )
                }

                if (finishedByInkId.isNotEmpty()) {
                    logDiagnostics("scheduleSdkFinishedDrain: draining inkIds=${finishedByInkId.keys}")
                    commitAndDrainFinishedSdkStrokes(inkView, finishedByInkId)
                    finishedByInkId.keys.forEach { drainedInkId ->
                        pendingSdkFinishedDrains.remove(drainedInkId)?.cleanupEvent?.let(::recycleCleanupEvent)
                    }
                }

                entriesForView.forEach { (inkId, pending) ->
                    if (inkId in finishedByInkId) {
                        return@forEach
                    }
                    val nextAttemptIndex = pending.attemptIndex + 1
                    if (nextAttemptIndex < SDK_FINISHED_RETRY_DELAYS_MS.size) {
                        logDiagnostics("scheduleSdkFinishedDrain: retry inkId=$inkId nextAttempt=$nextAttemptIndex")
                        pendingSdkFinishedDrains[inkId] = pending.copy(
                            attemptIndex = nextAttemptIndex,
                            dueAtUptimeMs = nowUptimeMs + SDK_FINISHED_RETRY_DELAYS_MS[nextAttemptIndex],
                        )
                    } else {
                        pendingSdkFinishedDrains.remove(inkId)
                        val pendingStroke = pendingStrokesByInkId[inkId]
                        val fallbackCommitted = commitPendingStrokeAfterSdkUnavailable(inkView, inkId, pending.cleanupEvent)
                        Log.w(
                            "CanvasScreen",
                            "scheduleSdkFinishedDrain: sdk finished unavailable; fallbackCommitted=$fallbackCommitted inkId=$inkId attempts=${SDK_FINISHED_RETRY_DELAYS_MS.size} pendingStrokeExists=${pendingStroke != null} pendingStrokeId=${pendingStroke?.id} pageIndex=${pendingStroke?.pageIndex} coordinateSpace=${pendingStroke?.coordinateSpace} alreadyCommitted=${committedInkIds[inkId] == true}"
                        )
                    }
                }
            }

        reschedulePendingSdkFinishedDrain(nowUptimeMs)
    }

    private fun reschedulePendingSdkFinishedDrain(nowUptimeMs: Long = clock()) {
        callbackDispatcher.removeCallbacks(sdkFinishedDrainRunnable)
        val nextDueAtUptimeMs = pendingSdkFinishedDrains.values.minOfOrNull { it.dueAtUptimeMs } ?: return
        callbackDispatcher.postDelayed(
            sdkFinishedDrainRunnable,
            (nextDueAtUptimeMs - nowUptimeMs).coerceAtLeast(0L),
        )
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
                    inkBackend.prepareInProgressView(inkView, predictionProfile.handoffDebounceMs)
                    onActivePredictionSessionChanged(if (predictionProfile.enabled) StrokePredictionSession(predictionProfile) else null)
                    state.activePredictionSession?.record(event)?.recycle()
                    lastActualInputSample = captureInputSampleDiagnostics(event, pointerId, documentEvent)
                    lastPredictedInputSample = null
                    onActiveStrokePageIndexChanged(resolvedPageGeometry.pageIndex)
                    activeStrokePageId = resolvedPageGeometry.pageId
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
                            postStrokeCorrectionEnabled = postStrokeCorrectionEnabled(),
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
                        viewport = viewportProvider(),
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
                        lastActualInputSample = captureInputSampleDiagnostics(event, activePointerId, documentEvent)
                        lastPredictedInputSample = predictionEvent?.let { predicted ->
                            captureInputSampleDiagnostics(predicted, activePointerId, documentEvent = null)
                        }
                        state.inProgressInkId?.let { inkId ->
                            if (predictionEvent != null) {
                                try {
                                    inkBackend.addToInkStroke(inkView, event, activePointerId, inkId, predictionEvent)
                                } finally {
                                    predictionEvent.recycle()
                                }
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
                        logStrokeReleaseInput(event, documentEvent, activePointerId)
                        val inkId = state.inProgressInkId
                        if (inkId != null) {
                            val finishedStroke = state.inProgressStrokeId?.let { strokeId ->
                                val strokeEvent = createActiveStrokeEvent(rawEvent, documentEvent)
                                try {
                                    inkBackend.finishStroke(strokeId, strokeEvent)?.copy(pageId = activeStrokePageId)
                                } finally {
                                    strokeEvent.recycle()
                                }
                            }
                            if (finishedStroke != null) {
                                pendingStrokesByInkId[inkId] = finishedStroke
                                pendingFinishedInkIds[inkId] = true
                            }
                            state.activePredictionSession?.record(event)?.recycle()

                            val committedPendingStroke = finishedStroke != null &&
                                commitPendingStrokeOnce(inkId, StrokeCommitSource.PendingOnUp)
                            val queuedCanonicalHandoff = if (committedPendingStroke) {
                                queueCommittedPendingStrokeHandoff(
                                    inkView,
                                    inkId,
                                    obtainCancelEvent(event),
                                )
                            } else {
                                false
                            }

                            if (!queuedCanonicalHandoff) {
                                try {
                                    inkBackend.finishInkStroke(inkView, event, activePointerId, inkId)
                                    onLowLatencyHostRender()
                                    scheduleSdkFinishedDrain(inkView, inkId, MotionEvent.obtain(event))
                                } catch (error: Throwable) {
                                    Log.w("CanvasScreen", "finishInkStroke failed on ACTION_UP inkId=$inkId", error)
                                    cleanupRealtimeInkStroke(inkView, inkId, event, "finish-ink-stroke-failed")
                                    inProgressInkBrushes.remove(inkId)
                                    pendingStrokesByInkId.remove(inkId)
                                    pendingFinishedInkIds.remove(inkId)
                                }
                            }
                        }
                        onActivePredictionSessionChanged(null)
                        onInProgressInkIdChanged(null)
                        onInProgressStrokeIdChanged(null)
                        onActiveStrokePageIndexChanged(null)
                        activeStrokePageId = 0L
                        onActiveStrokePageBoundsChanged(null)
                        onActiveStrokeCoordinateSpaceChanged(null)
                        state.activeStrokeInputBounds = null
                        // Keep the realtime clip stable until the canonical overlay has drawn and
                        // the SDK stroke is canceled. Clearing it here requests a front-buffer
                        // handoff while the just-finished realtime stroke is still visible.
                        onActivePointerIdChanged(-1)
                        onActiveStrokeEventToDocumentMatrixChanged(null)
                        lastActualInputSample = null
                        lastPredictedInputSample = null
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
                            inkBackend.finishStroke(strokeId, strokeEvent)?.copy(pageId = activeStrokePageId)
                        } finally {
                            strokeEvent.recycle()
                        }
                    }
                    state.activePredictionSession?.record(event)?.recycle()
                    if (canceledInkId != null && canceledStroke != null) {
                        pendingStrokesByInkId[canceledInkId] = canceledStroke
                        pendingFinishedInkIds[canceledInkId] = true
                        try {
                            inkBackend.finishInkStroke(inkView, event, activePointerId, canceledInkId)
                            scheduleSdkFinishedDrain(inkView, canceledInkId, MotionEvent.obtain(event))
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
                    activeStrokePageId = 0L
                    onActiveStrokePageBoundsChanged(null)
                    onActiveStrokeCoordinateSpaceChanged(null)
                    state.activeStrokeInputBounds = null
                    state.inProgressStrokeClipBounds = null
                    onActivePointerIdChanged(-1)
                    onActiveStrokeEventToDocumentMatrixChanged(null)
                    onInProgressOverlayVisibleChanged(false)
                    onRefreshInProgressOverlayVisibility()
                    lastActualInputSample = null
                    lastPredictedInputSample = null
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

    private fun captureInputSampleDiagnostics(
        event: MotionEvent,
        pointerId: Int,
        documentEvent: MotionEvent?,
    ): InputSampleDiagnostics? {
        val pointerIndex = event.findPointerIndex(pointerId)
        if (pointerIndex == -1) {
            return null
        }
        val documentPointerIndex = documentEvent?.findPointerIndex(pointerId) ?: -1
        return InputSampleDiagnostics(
            eventTimeMs = event.eventTime,
            rawX = event.getX(pointerIndex),
            rawY = event.getY(pointerIndex),
            documentX = if (documentPointerIndex != -1) documentEvent?.getX(documentPointerIndex) else null,
            documentY = if (documentPointerIndex != -1) documentEvent?.getY(documentPointerIndex) else null,
            pressure = event.getPressure(pointerIndex),
            historySize = event.historySize,
        )
    }

    private fun logStrokeReleaseInput(
        event: MotionEvent,
        documentEvent: MotionEvent,
        pointerId: Int,
    ) {
        if (!LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
            return
        }
        val up = captureInputSampleDiagnostics(event, pointerId, documentEvent)
        val actual = lastActualInputSample
        val predicted = lastPredictedInputSample
        val upDelta = if (up != null && actual != null) {
            "(${up.rawX - actual.rawX},${up.rawY - actual.rawY})"
        } else {
            "null"
        }
        val predictionDelta = if (predicted != null && actual != null) {
            "(${predicted.rawX - actual.rawX},${predicted.rawY - actual.rawY})"
        } else {
            "null"
        }
        Log.d(
            LONG_NOTE_INK_EXPERIMENT_TAG,
            "strokeReleaseInput: strokeId=${state.inProgressStrokeId} inkId=${state.inProgressInkId} pointerId=$pointerId lastActual=$actual lastPrediction=$predicted up=$up upDeltaRaw=$upDelta predictionDeltaRaw=$predictionDelta",
        )
    }

    private fun recycleCleanupEvent(event: MotionEvent?) {
        runCatching { event?.recycle() }
    }

    private fun obtainCancelEvent(event: MotionEvent): MotionEvent {
        return MotionEvent.obtain(event).apply {
            action = MotionEvent.ACTION_CANCEL
        }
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
        val inverse = Matrix()
        val pageLocalToScreenMatrix = StrokeSpaceHelper.pageLocalToScreenMatrix(
            pageRect = pageRect,
            viewportTransform = viewport,
        )
        if (pageLocalToScreenMatrix.invert(inverse)) {
            return inverse
        }
        Log.w(
            "CanvasScreen",
            "createMotionEventToWorldMatrix: failed to invert pageLocalToScreenMatrix pageRect=$pageRect viewportScale=${viewport.safeScale}"
        )
        val scale = viewport.safeScale.toDouble().coerceAtLeast(0.001)
        return Matrix().apply {
            setValues(
                floatArrayOf(
                    (1.0 / scale).toFloat(), 0f, (viewport.screenOriginDocumentX - pageRect.left.toDouble()).toFloat(),
                    0f, (if (viewport.invertYAxis) -1.0 / scale else 1.0 / scale).toFloat(), (viewport.screenOriginDocumentY - pageRect.top.toDouble()).toFloat(),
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
        viewport: com.lavacrafter.notes.model.CanvasViewportTransform,
        motionEventToWorldMatrix: Matrix,
        strokeToWorldMatrix: Matrix,
    ) {
        if ((!LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) || coordinateSpace != StrokeCoordinateSpace.PageLocal) {
            return
        }
        Log.d(
            LONG_NOTE_INK_EXPERIMENT_TAG,
            "pageLocalStrokeStart: pageIndex=${pageGeometry.pageIndex} coordinateSpace=$coordinateSpace pageRect=${pageGeometry.visualPageRect} inputAcceptRect=${pageGeometry.inputAcceptRect} strokeBounds=$strokeBounds viewportScale=${viewport.safeScale} viewportOrigin=(${viewport.screenOriginDocumentX},${viewport.screenOriginDocumentY}) motionEventToWorld=${matrixSummary(motionEventToWorldMatrix)} strokeToWorld=${matrixSummary(strokeToWorldMatrix)}"
        )
    }

    private fun matrixSummary(matrix: Matrix): String {
        val values = FloatArray(9)
        matrix.getValues(values)
        return "[${values.joinToString(",")}]"
    }

    private fun resolveCoordinateSpace(brush: Brush): StrokeCoordinateSpace {
        return when (brush.type) {
            ToolType.PEN, ToolType.HIGHLIGHTER, ToolType.SHAPES -> StrokeCoordinateSpace.PageLocal
            ToolType.ERASER, ToolType.LASSO -> StrokeCoordinateSpace.DocumentGlobal
        }
    }

    private companion object {
        val SDK_FINISHED_RETRY_DELAYS_MS = longArrayOf(64L, 128L, 256L, 512L, 1024L)
    }
}
