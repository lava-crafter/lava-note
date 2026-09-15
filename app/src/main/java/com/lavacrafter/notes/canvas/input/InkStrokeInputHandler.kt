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
import com.lavacrafter.notes.ink.InkInputBackend
import com.lavacrafter.notes.manager.StrokePredictionSession
import com.lavacrafter.notes.manager.MotionEventPredictorFactory
import com.lavacrafter.notes.manager.defaultMotionEventPredictorFactory
import com.lavacrafter.notes.manager.resolveStrokePredictionProfile
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType

private const val ENABLE_STROKE_HANDOFF_DIAGNOSTICS = false

internal interface InkStrokeInputCallbackDispatcher {
    fun postDelayed(runnable: Runnable, delayMs: Long)

    fun removeCallbacks(runnable: Runnable)
}

internal fun interface UnbufferedDispatchRequester {
    fun request(inkView: InProgressStrokesView, event: MotionEvent)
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
    private val noteId: Long,
    private val currentBranchId: () -> String,
    private val currentSceneGeneration: () -> Long,
    private val state: CanvasUiState,
    private val strokePredictionEnabledProvider: () -> Boolean,
    private val currentBrush: () -> Brush,
    private val currentStrokeUnitLengthCm: () -> Float,
    private val commitAndDrainFinishedSdkStrokes: (InProgressStrokesView, Map<InProgressStrokeId, InkStroke>?) -> Int,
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
    private val pendingInkStrokeMetadataByInkId: MutableMap<InProgressStrokeId, PendingInkStrokeMetadata>,
    private val pendingFinishedInkIds: MutableMap<InProgressStrokeId, Boolean>,
    private val completionTracker: AndroidxInkCompletionTracker,
    private val callbackDispatcher: InkStrokeInputCallbackDispatcher = MainThreadInkStrokeInputCallbackDispatcher(),
    private val clock: () -> Long = { SystemClock.uptimeMillis() },
    private val predictorFactory: MotionEventPredictorFactory = defaultMotionEventPredictorFactory,
    private val recyclePredictedEvent: (MotionEvent) -> Unit = MotionEvent::recycle,
    private val unbufferedDispatchRequester: UnbufferedDispatchRequester =
        UnbufferedDispatchRequester { inkView, event -> inkView.requestUnbufferedDispatch(event) },
) {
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
        val unavailableWarningLogged: Boolean = false,
    )

    private var realtimeInputStarted = false
    private var activeInkView: InProgressStrokesView? = null
    private var predictionInputView: InProgressStrokesView? = null
    private var reusablePredictionSession: StrokePredictionSession? = null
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
                        "scheduleSdkFinishedDrain: inkIds=${entriesForView.map { it.key }} pendingFinished=${pendingFinishedInkIds.size} pendingMetadata=${pendingInkStrokeMetadataByInkId.size} finishedMapSize=$finishedMapSize drained=${finishedByInkId.size}"
                    )
                }

                val handledFinishedCount = if (finishedByInkId.isNotEmpty()) {
                    logDiagnostics("scheduleSdkFinishedDrain: draining inkIds=${finishedByInkId.keys}")
                    commitAndDrainFinishedSdkStrokes(inkView, finishedByInkId)
                } else {
                    0
                }
                if (handledFinishedCount == finishedByInkId.size && finishedByInkId.isNotEmpty()) {
                    finishedByInkId.keys.forEach { drainedInkId ->
                        pendingSdkFinishedDrains.remove(drainedInkId)?.cleanupEvent?.let(::recycleCleanupEvent)
                    }
                }

                entriesForView.forEach { (inkId, pending) ->
                    if (inkId in finishedByInkId && inkId !in pendingSdkFinishedDrains) {
                        return@forEach
                    }
                    val nextAttemptIndex = (pending.attemptIndex + 1)
                        .coerceAtMost(SDK_FINISHED_RETRY_DELAYS_MS.lastIndex)
                    val shouldWarn = pending.attemptIndex == SDK_FINISHED_RETRY_DELAYS_MS.lastIndex &&
                        !pending.unavailableWarningLogged
                    if (shouldWarn) {
                        val metadata = pendingInkStrokeMetadataByInkId[inkId]
                        completionTracker.markFailed(
                            inkId = inkId,
                            strokeId = metadata?.strokeId,
                            reason = "androidx-finished-stroke-unavailable",
                        )
                        Log.w(
                            "CanvasScreen",
                            "scheduleSdkFinishedDrain: AndroidX finished stroke still unavailable; retaining realtime stroke and retrying inkId=$inkId strokeId=${metadata?.strokeId} pageIndex=${metadata?.pageIndex} coordinateSpace=${metadata?.coordinateSpace}"
                        )
                    } else {
                        logDiagnostics("scheduleSdkFinishedDrain: retry inkId=$inkId nextAttempt=$nextAttemptIndex")
                    }
                    pendingSdkFinishedDrains[inkId] = pending.copy(
                        attemptIndex = nextAttemptIndex,
                        dueAtUptimeMs = nowUptimeMs + SDK_FINISHED_RETRY_DELAYS_MS[nextAttemptIndex],
                        unavailableWarningLogged = pending.unavailableWarningLogged || shouldWarn,
                    )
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
        documentPoint: Offset?,
        pageGeometry: PageGeometry?,
        eventToDocumentMatrix: Matrix,
        isStylusLikeTool: Boolean,
    ): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_DOWN &&
            event.actionMasked != MotionEvent.ACTION_POINTER_DOWN
        ) {
            state.activePredictionSession?.record(event)
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (state.inProgressInkId == null) {
                    if (event.findPointerIndex(pointerId) == -1) {
                        return false
                    }
                    val resolvedPageGeometry = pageGeometry ?: return false
                    val activeBrush = currentBrush()
                    val strokeCoordinateSpace = resolveCoordinateSpace(activeBrush)
                    val predictionProfile = resolveStrokePredictionProfile(
                        isStylusInput = isStylusLikeTool,
                    )
                    val viewport = viewportProvider()
                    val motionEventToWorldMatrix = createMotionEventToWorldMatrix(
                        viewport = viewport,
                        pageRect = resolvedPageGeometry.visualPageRect,
                        coordinateSpace = strokeCoordinateSpace,
                    )
                    val strokeToWorldMatrix = createStrokeToWorldMatrix(
                        pageRect = resolvedPageGeometry.visualPageRect,
                        coordinateSpace = strokeCoordinateSpace,
                    )
                    val inkId = inkBackend.startInkStroke(
                        inkView,
                        event,
                        pointerId,
                        inkBackend.createInkBrush(activeBrush),
                        motionEventToWorldMatrix,
                        strokeToWorldMatrix,
                    )
                    activeInkView = inkView
                    try {
                        onInProgressInkIdChanged(inkId)
                        if (event.actionMasked == MotionEvent.ACTION_DOWN && isStylusLikeTool) {
                            runCatching { unbufferedDispatchRequester.request(inkView, rawEvent) }
                                .onFailure { error ->
                                    Log.w("CanvasScreen", "requestUnbufferedDispatch failed; continuing buffered input", error)
                                }
                        }
                        onActivePointerIdChanged(pointerId)
                        // This barrier is local to the canvas route. Publish it only after the
                        // AndroidX start succeeds; clearActiveStrokeState handles every terminal
                        // and failed-start path.
                        state.activeStylusStroke = isStylusLikeTool
                        state.inProgressStrokeClipBounds = RectF(resolvedPageGeometry.visualPageRect)
                        onInProgressOverlayVisibleChanged(true)
                        onRefreshInProgressOverlayVisibility()

                        val appStrokeId = inkBackend.allocateStrokeId()
                        val strokeUnitLengthCm = currentStrokeUnitLengthCm()
                        onInProgressStrokeIdChanged(appStrokeId)
                        onUpdateTouchNavigationTracking(emptyList())
                        onActiveStrokeEventToDocumentMatrixChanged(Matrix(eventToDocumentMatrix))
                        onActiveStrokePageIndexChanged(resolvedPageGeometry.pageIndex)
                        onActiveStrokePageBoundsChanged(RectF(resolvedPageGeometry.visualPageRect))
                        onActiveStrokeCoordinateSpaceChanged(strokeCoordinateSpace)
                        state.activeStrokeInputBounds = RectF(resolvedPageGeometry.inputAcceptRect)
                        inProgressInkBrushes[inkId] = activeBrush
                        pendingInkStrokeMetadataByInkId[inkId] = PendingInkStrokeMetadata(
                            noteId = noteId,
                            branchId = currentBranchId(),
                            strokeId = appStrokeId,
                            brush = activeBrush,
                            pageIndex = resolvedPageGeometry.pageIndex,
                            pageId = resolvedPageGeometry.pageId,
                            strokeUnitLengthCm = strokeUnitLengthCm,
                            coordinateSpace = strokeCoordinateSpace,
                            startSceneGeneration = currentSceneGeneration(),
                        )
                        completionTracker.markActive(inkId, appStrokeId)
                        onActivePredictionSessionChanged(
                            if (strokePredictionEnabledProvider() && predictionProfile.enabled) {
                                obtainPredictionSession(inkView).also { it.start(event, pointerId) }
                            } else {
                                null
                            },
                        )
                        if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
                            lastActualInputSample = captureInputSampleDiagnostics(event, pointerId, documentPoint)
                            lastPredictedInputSample = null
                        }
                        logPageLocalStrokeStart(
                            pageGeometry = resolvedPageGeometry,
                            coordinateSpace = strokeCoordinateSpace,
                            viewport = viewport,
                            motionEventToWorldMatrix = motionEventToWorldMatrix,
                            strokeToWorldMatrix = strokeToWorldMatrix,
                        )
                        notifyRealtimeInputStarted()
                    } catch (error: Throwable) {
                        cancelActiveStroke(
                            inkId = inkId,
                            inkView = inkView,
                            sourceEvent = event,
                            reason = "start-stroke-initialization-failed",
                            failureReason = "start-stroke-initialization-failed",
                            failureCause = error,
                        )
                        throw error
                    }
                } else {
                    state.activePredictionSession?.record(event)
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (activePointerId != -1 && event.findPointerIndex(activePointerId) != -1) {
                    val predictionSession = state.activePredictionSession
                    val predictionCandidate = predictionSession?.predict()
                    val predictionEvent = predictionCandidate?.takeIf { prediction ->
                        predictionSession.isPredictionUsable(prediction, activePointerId)
                    }
                    try {
                        if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
                            lastActualInputSample = captureInputSampleDiagnostics(event, activePointerId, documentPoint)
                            lastPredictedInputSample = predictionEvent?.let { predicted ->
                                captureInputSampleDiagnostics(predicted, activePointerId, documentPoint = null)
                            }
                        }
                        state.inProgressInkId?.let { inkId ->
                            if (predictionEvent != null) {
                                inkBackend.addToInkStroke(inkView, event, activePointerId, inkId, predictionEvent)
                            } else {
                                inkBackend.addToInkStroke(inkView, event, activePointerId, inkId)
                            }
                        }
                    } finally {
                        predictionCandidate?.let(recyclePredictedEvent)
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (pointerId == activePointerId) {
                    if (event.isCanceledTermination()) {
                        cancelActiveStroke(
                            inkView = inkView,
                            sourceEvent = event,
                            reason = "canceled-termination",
                        )
                        return true
                    }
                    try {
                        logStrokeReleaseInput(event, documentPoint, activePointerId)
                        val inkId = state.inProgressInkId
                        if (inkId != null) {
                            pendingFinishedInkIds[inkId] = true
                            completionTracker.markAwaitingFinishedStroke(inkId, state.inProgressStrokeId)
                            val finishError = try {
                                inkBackend.finishInkStroke(inkView, event, activePointerId, inkId)
                                null
                            } catch (error: Throwable) {
                                error
                            }
                            if (finishError != null) {
                                Log.w("CanvasScreen", "finishInkStroke failed on ACTION_UP inkId=$inkId", finishError)
                                cancelActiveStroke(
                                    inkId = inkId,
                                    inkView = inkView,
                                    sourceEvent = event,
                                    reason = "finish-ink-stroke-failed",
                                    failureReason = "finish-stroke-failed",
                                    failureCause = finishError,
                                )
                            } else {
                                onLowLatencyHostRender()
                                scheduleSdkFinishedDrain(inkView, inkId, MotionEvent.obtain(event))
                                clearActiveStrokeState(clearClip = false)
                            }
                        }
                    } finally {
                        notifyPotentialRealtimeInputEnded()
                    }
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelActiveStroke(
                    inkView = inkView,
                    sourceEvent = event,
                    reason = "action-cancel",
                )
            }

            else -> return false
        }

        return true
    }

    /** Initializes the predictor outside the first stylus DOWN hot path. */
    fun prepareStrokePrediction(inkView: InProgressStrokesView) {
        if (strokePredictionEnabledProvider()) obtainPredictionSession(inkView)
    }

    /**
     * Cancels the AndroidX stroke before releasing the application-side routing state.
     * This is the only non-completion path that may discard an active ink stream.
     */
    fun cancelActiveStroke(
        inkView: InProgressStrokesView? = null,
        sourceEvent: MotionEvent? = null,
        reason: String,
    ): Boolean {
        val inkId = state.inProgressInkId ?: return false
        return cancelActiveStroke(
            inkId = inkId,
            inkView = activeInkView ?: inkView,
            sourceEvent = sourceEvent,
            reason = reason,
            failureReason = null,
            failureCause = null,
        )
    }

    private fun cancelActiveStroke(
        inkId: InProgressStrokeId,
        inkView: InProgressStrokesView?,
        sourceEvent: MotionEvent?,
        reason: String,
        failureReason: String?,
        failureCause: Throwable?,
    ): Boolean {
        val strokeId = state.inProgressStrokeId
        val cleanupEvent = createCancellationEvent(sourceEvent)
        try {
            clearPendingSdkFinishedDrain(inkId)
            if (inkView != null) {
                cleanupRealtimeInkStroke(inkView, inkId, cleanupEvent, reason)
            } else {
                Log.w("CanvasScreen", "Unable to cancel active AndroidX stroke without its view inkId=$inkId reason=$reason")
            }
            inProgressInkBrushes.remove(inkId)
            pendingInkStrokeMetadataByInkId.remove(inkId)
            pendingFinishedInkIds.remove(inkId)
            if (failureReason != null) {
                completionTracker.markFailed(
                    inkId = inkId,
                    strokeId = strokeId,
                    reason = failureReason,
                    cause = failureCause,
                )
                completionTracker.complete(inkId, clearFailure = false)
            } else {
                completionTracker.complete(inkId)
            }
            clearActiveStrokeState(clearClip = true)
            onInProgressOverlayVisibleChanged(false)
            onLowLatencyHostRender()
            onRefreshInProgressOverlayVisibility()
            return true
        } finally {
            recycleCleanupEvent(cleanupEvent)
            notifyPotentialRealtimeInputEnded()
        }
    }

    private fun obtainPredictionSession(inkView: InProgressStrokesView): StrokePredictionSession {
        val current = reusablePredictionSession
        if (predictionInputView === inkView && current?.isAvailable == true) return current
        return StrokePredictionSession(
            inputView = inkView,
            enabled = true,
            predictorFactory = predictorFactory,
        ).also { created ->
            predictionInputView = inkView
            reusablePredictionSession = created
        }
    }

    private fun clearPendingSdkFinishedDrain(inkId: InProgressStrokeId) {
        pendingSdkFinishedDrains.remove(inkId)?.cleanupEvent?.let(::recycleCleanupEvent)
        reschedulePendingSdkFinishedDrain()
    }

    fun discardPendingAndroidxInkCompletion(inkView: InProgressStrokesView?) {
        callbackDispatcher.removeCallbacks(sdkFinishedDrainRunnable)
        val activeInkId = state.inProgressInkId
        val allInkIds = linkedSetOf<InProgressStrokeId>().apply {
            activeInkId?.let(::add)
            addAll(pendingFinishedInkIds.keys)
            addAll(pendingSdkFinishedDrains.keys)
        }
        allInkIds.forEach { inkId ->
            val pending = pendingSdkFinishedDrains.remove(inkId)
            val cleanupEvent = pending?.cleanupEvent ?: MotionEvent.obtain(
                0L,
                SystemClock.uptimeMillis(),
                MotionEvent.ACTION_CANCEL,
                0f,
                0f,
                0,
            )
            val ownerView = when {
                inkId == activeInkId -> activeInkView ?: inkView
                pending != null -> pending.inkView
                else -> inkView
            }
            if (ownerView != null) {
                cleanupRealtimeInkStroke(ownerView, inkId, cleanupEvent, "session-detached")
            } else {
                Log.w("CanvasScreen", "Unable to discard AndroidX stroke without its view inkId=$inkId")
            }
            recycleCleanupEvent(cleanupEvent)
            inProgressInkBrushes.remove(inkId)
            pendingInkStrokeMetadataByInkId.remove(inkId)
            pendingFinishedInkIds.remove(inkId)
            completionTracker.complete(inkId)
        }
        pendingSdkFinishedDrains.values.forEach { it.cleanupEvent?.let(::recycleCleanupEvent) }
        pendingSdkFinishedDrains.clear()
        clearActiveStrokeState(clearClip = true)
        onInProgressOverlayVisibleChanged(false)
        onLowLatencyHostRender()
        onRefreshInProgressOverlayVisibility()
        notifyPotentialRealtimeInputEnded()
        if (inkView == null || predictionInputView === inkView) {
            predictionInputView = null
            reusablePredictionSession = null
        }
    }

    private fun clearActiveStrokeState(clearClip: Boolean) {
        activeInkView = null
        state.activeStylusStroke = false
        onActivePredictionSessionChanged(null)
        onInProgressInkIdChanged(null)
        onInProgressStrokeIdChanged(null)
        onActiveStrokePageIndexChanged(null)
        onActiveStrokePageBoundsChanged(null)
        onActiveStrokeCoordinateSpaceChanged(null)
        state.activeStrokeInputBounds = null
        if (clearClip) {
            state.inProgressStrokeClipBounds = null
        }
        onActivePointerIdChanged(-1)
        onActiveStrokeEventToDocumentMatrixChanged(null)
        lastActualInputSample = null
        lastPredictedInputSample = null
    }

    private fun logDiagnostics(message: String) {
        if (ENABLE_STROKE_HANDOFF_DIAGNOSTICS) {
            Log.d("CanvasScreen", message)
        }
    }

    private fun captureInputSampleDiagnostics(
        event: MotionEvent,
        pointerId: Int,
        documentPoint: Offset?,
    ): InputSampleDiagnostics? {
        val pointerIndex = event.findPointerIndex(pointerId)
        if (pointerIndex == -1) {
            return null
        }
        return InputSampleDiagnostics(
            eventTimeMs = event.eventTime,
            rawX = event.getX(pointerIndex),
            rawY = event.getY(pointerIndex),
            documentX = documentPoint?.x,
            documentY = documentPoint?.y,
            pressure = event.getPressure(pointerIndex),
            historySize = event.historySize,
        )
    }

    private fun logStrokeReleaseInput(
        event: MotionEvent,
        documentPoint: Offset?,
        pointerId: Int,
    ) {
        if (!LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
            return
        }
        val up = captureInputSampleDiagnostics(event, pointerId, documentPoint)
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

    private fun createCancellationEvent(sourceEvent: MotionEvent?): MotionEvent {
        return if (sourceEvent != null) {
            MotionEvent.obtain(sourceEvent).apply { action = MotionEvent.ACTION_CANCEL }
        } else {
            MotionEvent.obtain(
                0L,
                SystemClock.uptimeMillis(),
                MotionEvent.ACTION_CANCEL,
                0f,
                0f,
                0,
            )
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
        viewport: com.lavacrafter.notes.model.CanvasViewportTransform,
        motionEventToWorldMatrix: Matrix,
        strokeToWorldMatrix: Matrix,
    ) {
        if ((!LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) || coordinateSpace != StrokeCoordinateSpace.PageLocal) {
            return
        }
        Log.d(
            LONG_NOTE_INK_EXPERIMENT_TAG,
            "pageLocalStrokeStart: pageIndex=${pageGeometry.pageIndex} coordinateSpace=$coordinateSpace pageRect=${pageGeometry.visualPageRect} inputAcceptRect=${pageGeometry.inputAcceptRect} viewportScale=${viewport.safeScale} viewportOrigin=(${viewport.screenOriginDocumentX},${viewport.screenOriginDocumentY}) motionEventToWorld=${matrixSummary(motionEventToWorldMatrix)} strokeToWorld=${matrixSummary(strokeToWorldMatrix)}"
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
