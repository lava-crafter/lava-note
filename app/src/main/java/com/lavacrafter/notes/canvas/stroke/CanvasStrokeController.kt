package com.lavacrafter.notes.canvas.stroke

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

import android.util.Log
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.data.HistoryAction
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.ink.InkInputBackend
import com.lavacrafter.notes.ink.RenderedStrokeConfirmation
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import java.util.ArrayDeque

// The overlay's onDraw callback does not guarantee that its hardware layer has reached the
// display. Keep the proven realtime stroke visible until history has rendered instead.
private const val ENABLE_FINISHED_STROKE_HANDOFF_OVERLAY = false
private const val ENABLE_STROKE_HANDOFF_OVERLAY_DIAGNOSTICS = false
private const val FINISHED_INK_HISTORY_REPAIR_DELAY_MS = 1_500L

internal enum class FinishedStrokeVisibilityState {
    RealtimeOwned,
    CommittedAwaitingHistory,
    HistoryConfirmed,
    RealtimeRemovalScheduled,
    Completed,
}

internal enum class FinishedStrokeVisibleOwner {
    Realtime,
    RealtimeAndHandoffOverlay,
    HandoffOverlay,
    History,
}

internal class CanvasStrokeController(
    private val state: CanvasUiState,
    private val drawingData: com.lavacrafter.notes.data.DrawingData,
    private val historyController: CanvasHistoryController,
    private val historyRedrawScheduler: HistoryRedrawScheduler,
    private val currentBrushProvider: () -> Brush,
    private val currentStrokeUnitLengthCmProvider: () -> Float,
    private val currentBranchIdProvider: () -> String,
    private val noteId: Long,
    private val currentSceneGenerationProvider: () -> Long,
    private val currentViewportGenerationProvider: () -> Long,
    private val onCommittedContentChanged: () -> Unit,
    private val persistStrokeAdded: (String, Stroke) -> Unit,
    private val inProgressInkBrushes: MutableMap<InProgressStrokeId, Brush>,
    private val committedInkIds: MutableMap<InProgressStrokeId, Boolean>,
    private val pendingStrokesByInkId: MutableMap<InProgressStrokeId, Stroke>,
    private val pendingFinishedInkIds: MutableMap<InProgressStrokeId, Boolean>,
    private val onCommitFinishedStroke: (Stroke) -> Unit,
    private val onRefreshInProgressOverlayVisibility: () -> Unit,
    private val onLowLatencyHostRender: () -> Unit,
    private val onHandoffStrokeAdded: (Stroke) -> Boolean,
    private val onHandoffStrokeRemoveRequested: (Set<Int>) -> Unit,
    private val scheduleAfterNextFrame: (() -> Unit) -> Unit,
    private val inkBackend: InkInputBackend,
    private val handoffOverlayEnabled: Boolean = ENABLE_FINISHED_STROKE_HANDOFF_OVERLAY,
) {
    private data class FinishedStrokeHandoffRecord(
        val stroke: Stroke,
        val strokeId: Int,
        val noteId: Long,
        val branchId: String,
        val committedContentRevision: Long,
        val sceneGeneration: Long,
        val inkId: InProgressStrokeId,
        val committedAtUptimeMillis: Long,
        val state: FinishedStrokeVisibilityState,
        val visibleOwner: FinishedStrokeVisibleOwner,
        val repairAttempts: Int = 0,
    )

    private data class PendingHandoffStroke(
        val strokeId: Int,
        val inkId: InProgressStrokeId,
        val committedAtUptimeMillis: Long,
    )

    private data class PendingRealtimeCleanupAfterOverlay(
        val strokeId: Int,
        val inkId: InProgressStrokeId,
        val queuedAtUptimeMillis: Long,
        val cleanupEvent: MotionEvent?,
    )

    private data class PendingRealtimeHistoryRemoval(
        val strokeId: Int,
        val inkId: InProgressStrokeId,
        val queuedAtUptimeMillis: Long,
        val cleanupEvent: MotionEvent?,
    )

    private val committedInkIdOrder = ArrayDeque<InProgressStrokeId>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val hideOverlayAfterHandoffRunnable = Runnable { hideOverlayAfterHandoffIfIdle() }
    private val realtimeCleanupFailsafeRunnable = Runnable { removeExpiredPendingRealtimeCleanups() }
    private val pendingRealtimeRemovalFailsafeRunnable = Runnable { removeExpiredPendingRealtimeRemovals() }
    private val pendingRealtimeRemovalByStrokeId = LinkedHashMap<Int, PendingRealtimeHistoryRemoval>()
    private val pendingRealtimeRemovalInkIds = HashSet<InProgressStrokeId>()
    private val pendingRealtimeRemovalStrokeIdsScheduled = HashSet<Int>()
    private val pendingRealtimeCleanupByStrokeId = LinkedHashMap<Int, PendingRealtimeCleanupAfterOverlay>()
    private val pendingRealtimeCleanupStrokeIdsScheduled = HashSet<Int>()
    private val pendingHandoffByStrokeId = LinkedHashMap<Int, PendingHandoffStroke>()
    private val pendingHandoffByInkId = HashMap<InProgressStrokeId, Int>()
    private val handoffRemovalScheduledStrokeIds = HashSet<Int>()
    private val handoffRecordsByStrokeId = LinkedHashMap<Int, FinishedStrokeHandoffRecord>()
    private var pendingRealtimeRemovalInkView: InProgressStrokesView? = null
    private var pendingRealtimeCleanupInkView: InProgressStrokesView? = null
    private var loggedMissingHandoffOverlay = false

    fun commitFinishedStroke(stroke: Stroke) {
        logDiagnostics(
            "commitFinishedStroke: strokeId=${stroke.id} pageIndex=${stroke.pageIndex} points=${stroke.points.size} activePointerId=${state.activePointerId} inProgressInkId=${state.inProgressInkId} inProgressStrokeId=${state.inProgressStrokeId}"
        )
        synchronized(drawingData.lock) {
            drawingData.strokes.add(stroke)
            historyController.addUndoAction(HistoryAction.AddStroke(stroke))
            historyController.clearRedo()
            logDiagnostics(
                "commitFinishedStroke: stored strokeId=${stroke.id} totalStrokes=${drawingData.strokes.size} contentRevision=${drawingData.contentRevision}"
            )
        }
        onCommittedContentChanged()
        historyRedrawScheduler.requestRedrawAfterInputIdle(
            reason = "stroke-committed",
            invalidationScope = HistoryInvalidationScope.strokeAdded(stroke),
        )
        persistStrokeAdded(currentBranchIdProvider(), stroke)
    }

    fun finishActiveStrokeForCompaction(): Stroke? {
        val activeStrokeId = state.inProgressStrokeId ?: return null
        val unfinishedStroke = inkBackend.finishStroke(activeStrokeId, null)
        val activeInkId = state.inProgressInkId
        if (activeInkId != null) {
            markCommittedOnce(activeInkId)
            inProgressInkBrushes.remove(activeInkId)
            pendingStrokesByInkId.remove(activeInkId)
            pendingFinishedInkIds.remove(activeInkId)
        }
        state.activePredictionSession = null
        state.inProgressStrokeId = null
        state.inProgressInkId = null
        state.activePointerId = -1
        state.activeStrokePageIndex = null
        state.activeStrokePageBounds = null
        state.activeStrokeCoordinateSpace = null
        state.activeStrokeInputBounds = null
        state.inProgressStrokeClipBounds = null
        state.activeStrokeEventToDocumentMatrix = null
        state.inProgressOverlayVisible = false
        onRefreshInProgressOverlayVisibility()

        unfinishedStroke?.let { stroke ->
            synchronized(drawingData.lock) {
                if (drawingData.strokes.none { it.id == stroke.id }) {
                    drawingData.strokes.add(stroke)
                    historyController.addUndoAction(HistoryAction.AddStroke(stroke))
                    historyController.clearRedo()
                }
            }
            onCommittedContentChanged()
            historyRedrawScheduler.requestRedraw(
                reason = "finish-active-stroke-for-compaction",
                invalidationScope = HistoryInvalidationScope.strokeAdded(stroke),
            )
        }
        return unfinishedStroke
    }

    fun commitAndDrainFinishedSdkStrokes(
        inkView: InProgressStrokesView,
        finishedStrokes: Map<InProgressStrokeId, InkStroke>? = null,
    ): Int {
        var committedCount = 0
        val finished = runCatching {
            finishedStrokes ?: inkBackend.getFinishedInkStrokes(inkView)
        }.getOrElse { error ->
            Log.w("CanvasScreen", "commitAndDrainFinishedSdkStrokes: failed to read finished strokes", error)
            return 0
        }
        val finishedEntries = finished.entries.toList()
        if (finishedEntries.isEmpty()) {
            return 0
        }
        logHandoffState("commitAndDrainFinishedSdkStrokes:enter", inkView, finishedEntries.size)
        logDiagnostics(
            "commitAndDrainFinishedSdkStrokes: enter finishedCount=${finishedEntries.size} activePointerId=${state.activePointerId} inProgressInkId=${state.inProgressInkId} inProgressStrokeId=${state.inProgressStrokeId} overlayVisible=${state.inProgressOverlayVisible}"
        )
        for ((inkId, inkStroke) in finishedEntries) {
            val pendingStroke = pendingStrokesByInkId[inkId]
            logSdkPendingBounds(inkId, inkStroke, pendingStroke)
            val shouldCommit = markCommittedOnce(inkId)
            var removedStrokeId: Int? = pendingStroke?.id
            var committedStrokeId: Int? = null
            var committedStroke: Stroke? = null
            var handoffOverlayOwnsStroke = false
            try {
                if (shouldCommit) {
                    val fallbackBrush = pendingStroke?.brush ?: inProgressInkBrushes[inkId] ?: currentBrushProvider()
                    val fallbackPageIndex = pendingStroke?.pageIndex ?: state.activeStrokePageIndex ?: 0
                    val fallbackStrokeId = pendingStroke?.id ?: inkBackend.allocateStrokeId()
                    val renderReadyStroke = inkBackend.buildStrokeFromInkStroke(
                        fallbackStrokeId,
                        fallbackBrush,
                        inkStroke,
                        fallbackPageIndex,
                        pendingStroke?.points ?: emptyList(),
                        pendingStroke?.strokeUnitLengthCm ?: currentStrokeUnitLengthCmProvider(),
                        pendingStroke?.coordinateSpace ?: StrokeCoordinateSpace.DocumentGlobal,
                    )
                    val pendingBounds = pendingStroke?.bounds
                    val sdkBounds = renderReadyStroke.bounds
                    val mergedStroke = canonicalCommittedStroke(pendingStroke, renderReadyStroke)
                    if (BuildConfig.DEBUG && pendingStroke?.coordinateSpace == StrokeCoordinateSpace.PageLocal) {
                        Log.d(
                            "CanvasScreen",
                            "commitAndDrainFinishedSdkStrokes: prefer pending PageLocal strokeId=${pendingStroke.id} pageIndex=${pendingStroke.pageIndex} pendingBounds=$pendingBounds sdkBounds=$sdkBounds"
                        )
                    }
                    removedStrokeId = mergedStroke.id
                    handoffOverlayOwnsStroke = addStrokeToHandoffOverlay(mergedStroke, inkId)

                    if (pendingStroke != null) {
                        if (ENABLE_STROKE_HANDOFF_OVERLAY_DIAGNOSTICS && pendingBounds == null && sdkBounds != null) {
                            Log.w(
                                "CanvasScreen",
                                "commitAndDrainFinishedSdkStrokes: pending bounds missing, sdkBounds=$sdkBounds strokeId=${pendingStroke.id}"
                            )
                        } else if (ENABLE_STROKE_HANDOFF_OVERLAY_DIAGNOSTICS && sdkBounds != null && pendingBounds != null) {
                            val pendingArea = pendingBounds.width().coerceAtLeast(1f) * pendingBounds.height().coerceAtLeast(1f)
                            val sdkArea = sdkBounds.width().coerceAtLeast(1f) * sdkBounds.height().coerceAtLeast(1f)
                            val areaRatio = if (pendingArea > sdkArea) pendingArea / sdkArea else sdkArea / pendingArea
                            if (areaRatio > 6f) {
                                Log.w(
                                    "CanvasScreen",
                                    "commitAndDrainFinishedSdkStrokes: SDK/pending bounds diverge strokeId=${pendingStroke.id} areaRatio=$areaRatio pending=$pendingBounds sdk=$sdkBounds"
                                )
                            }
                        }

                        onCommitFinishedStroke(mergedStroke)
                        logCommittedPageLocalStroke(mergedStroke, pendingBounds, sdkBounds)
                        committedCount += 1
                        committedStrokeId = mergedStroke.id
                        committedStroke = mergedStroke
                        logCommit(inkId, mergedStroke.id, StrokeCommitSource.SdkFinished)
                    } else {
                        onCommitFinishedStroke(mergedStroke)
                        logCommittedPageLocalStroke(mergedStroke, pendingBounds, sdkBounds)
                        committedCount += 1
                        committedStrokeId = mergedStroke.id
                        committedStroke = mergedStroke
                        Log.w("CanvasScreen", "commitAndDrainFinishedSdkStrokes: missing pending stroke for inkId=$inkId, committed fallback")
                    }
                } else if (pendingStroke != null && !isRealtimeCleanupQueued(inkId)) {
                    removedStrokeId = pendingStroke.id
                    handoffOverlayOwnsStroke = addStrokeToHandoffOverlay(pendingStroke, inkId)
                    committedStrokeId = pendingStroke.id
                    committedStroke = pendingStroke
                    logDiagnostics("commitAndDrainFinishedSdkStrokes: already committed; queued cleanup inkId=$inkId strokeId=${pendingStroke.id}")
                }
            } catch (t: Throwable) {
                Log.w("CanvasScreen", "commitAndDrainFinishedSdkStrokes: commit failed inkId=$inkId", t)
                if (shouldCommit && pendingStroke != null) {
                    runCatching {
                        handoffOverlayOwnsStroke = addStrokeToHandoffOverlay(pendingStroke, inkId)
                        onCommitFinishedStroke(pendingStroke)
                        committedCount += 1
                        removedStrokeId = pendingStroke.id
                        committedStrokeId = pendingStroke.id
                        committedStroke = pendingStroke
                        Log.w("CanvasScreen", commitLogMessage(inkId, pendingStroke.id, StrokeCommitSource.PendingFallback))
                    }.onFailure { fallbackError ->
                        Log.w(
                            "CanvasScreen",
                            "commitAndDrainFinishedSdkStrokes: fallback commit failed inkId=$inkId",
                            fallbackError
                        )
                    }
                }
            } finally {
                if (committedStrokeId != null) {
                    val handoffStroke = requireNotNull(committedStroke ?: pendingStroke)
                    if (handoffOverlayOwnsStroke) {
                        queueHandoff(handoffStroke, inkId)
                        queueRealtimeCleanupAfterOverlayDraw(inkView, handoffStroke, inkId)
                    } else {
                        queueFinishedInkRemovalAfterHistoryRender(inkView, handoffStroke, inkId)
                    }
                } else if (isRealtimeCleanupQueued(inkId)) {
                    logDiagnostics("commitAndDrainFinishedSdkStrokes: remove already queued inkId=$inkId strokeId=$removedStrokeId")
                } else {
                    if (handoffOverlayOwnsStroke && removedStrokeId != null) {
                        onHandoffStrokeRemoveRequested(setOf(removedStrokeId))
                    }
                    removeFinishedInkStrokeNow(inkView, inkId, removedStrokeId, "no-commit")
                }
            }
        }
        onLowLatencyHostRender()
        scheduleHideOverlayAfterHandoff()
        logDiagnostics(
            "commitAndDrainFinishedSdkStrokes: handled=${finishedEntries.size} pending=${pendingStrokesByInkId.size} committed=${committedInkIds.size} overlayVisible=${state.inProgressOverlayVisible}"
        )
        logHandoffState("commitAndDrainFinishedSdkStrokes:exit", inkView)
        return committedCount
    }

    fun onHistoryStrokeIdsRendered(
        inkView: InProgressStrokesView?,
        confirmation: RenderedStrokeConfirmation,
    ) {
        if (confirmation.strokeIds.isEmpty()) {
            return
        }

        if (inkView != null) {
            scheduleHistoryRenderedFinishedInkStrokesRemoval(inkView, confirmation)
            logHandoffState("onHistoryStrokeIdsRendered", inkView)
        }

        val readyHandoffStrokeIds = pendingHandoffByStrokeId.keys
            .filterTo(linkedSetOf()) { strokeId ->
                strokeId in confirmation.strokeIds &&
                    strokeId !in handoffRemovalScheduledStrokeIds &&
                    isValidHistoryConfirmation(handoffRecordsByStrokeId[strokeId], confirmation)
            }
        if (readyHandoffStrokeIds.isEmpty()) {
            return
        }

        handoffRemovalScheduledStrokeIds.addAll(readyHandoffStrokeIds)
        logHandoffDebug("handoffOverlay: historyConfirmed ready strokeIds=$readyHandoffStrokeIds")
        scheduleAfterNextFrame {
            scheduleAfterNextFrame {
                val stillConfirmed = readyHandoffStrokeIds.filterTo(linkedSetOf()) { strokeId ->
                    isValidHistoryConfirmation(handoffRecordsByStrokeId[strokeId], confirmation)
                }
                onHandoffStrokeRemoveRequested(stillConfirmed)
                completeHandoffRecords(stillConfirmed)
                clearHandoffTracking(stillConfirmed)
                handoffRemovalScheduledStrokeIds.removeAll(readyHandoffStrokeIds - stillConfirmed)
                hideOverlayAfterHandoffIfIdle()
                logHandoffDebug("handoffOverlay: historyConfirmed remove strokeIds=$stillConfirmed pendingAfter=${pendingHandoffByStrokeId.size}")
            }
        }
    }

    fun onHandoffOverlayStrokeIdsRendered(
        inkView: InProgressStrokesView?,
        renderedStrokeIds: Set<Int>,
    ) {
        if (renderedStrokeIds.isEmpty()) {
            return
        }
        if (inkView != null) {
            pendingRealtimeCleanupInkView = inkView
        }

        val readyCleanupStrokeIds = pendingRealtimeCleanupByStrokeId.keys
            .filterTo(linkedSetOf()) { strokeId ->
                strokeId in renderedStrokeIds && strokeId !in pendingRealtimeCleanupStrokeIdsScheduled
            }
        if (readyCleanupStrokeIds.isEmpty()) {
            return
        }

        pendingRealtimeCleanupStrokeIdsScheduled.addAll(readyCleanupStrokeIds)
        updateHandoffRecordState(
            readyCleanupStrokeIds,
            FinishedStrokeVisibilityState.RealtimeRemovalScheduled,
            FinishedStrokeVisibleOwner.HandoffOverlay,
        )
        logHandoffDebug("handoffOverlay: rendered strokeIds=$readyCleanupStrokeIds")
        scheduleAfterNextFrame {
            removePendingRealtimeCleanups(
                inkView = pendingRealtimeCleanupInkView ?: inkView,
                strokeIds = readyCleanupStrokeIds,
                reason = "handoff-overlay-rendered",
            )
        }
    }

    fun clearHandoffState() {
        pendingRealtimeRemovalByStrokeId.values.forEach { it.cleanupEvent?.let(::recycleCleanupEvent) }
        pendingRealtimeCleanupByStrokeId.values.forEach { it.cleanupEvent?.let(::recycleCleanupEvent) }
        pendingHandoffByStrokeId.clear()
        pendingHandoffByInkId.clear()
        handoffRemovalScheduledStrokeIds.clear()
        handoffRecordsByStrokeId.clear()
        pendingRealtimeRemovalByStrokeId.clear()
        pendingRealtimeRemovalInkIds.clear()
        pendingRealtimeRemovalStrokeIdsScheduled.clear()
        pendingRealtimeRemovalInkView = null
        pendingRealtimeCleanupByStrokeId.clear()
        pendingRealtimeCleanupStrokeIdsScheduled.clear()
        pendingRealtimeCleanupInkView = null
        mainHandler.removeCallbacks(realtimeCleanupFailsafeRunnable)
        mainHandler.removeCallbacks(pendingRealtimeRemovalFailsafeRunnable)
    }

    private fun scheduleHistoryRenderedFinishedInkStrokesRemoval(
        inkView: InProgressStrokesView,
        confirmation: RenderedStrokeConfirmation,
    ) {
        val readyRemovalStrokeIds = pendingRealtimeRemovalByStrokeId.keys
            .filterTo(linkedSetOf()) { strokeId ->
                strokeId in confirmation.strokeIds &&
                    strokeId !in pendingRealtimeRemovalStrokeIdsScheduled &&
                    isValidHistoryConfirmation(handoffRecordsByStrokeId[strokeId], confirmation)
            }
        if (readyRemovalStrokeIds.isEmpty()) {
            return
        }

        updateHandoffRecordState(
            readyRemovalStrokeIds,
            FinishedStrokeVisibilityState.HistoryConfirmed,
            FinishedStrokeVisibleOwner.History,
        )
        pendingRealtimeRemovalStrokeIdsScheduled.addAll(readyRemovalStrokeIds)
        updateHandoffRecordState(
            readyRemovalStrokeIds,
            FinishedStrokeVisibilityState.RealtimeRemovalScheduled,
            FinishedStrokeVisibleOwner.History,
        )
        logHandoffDebug("finishedInkCleanup: historyConfirmed ready strokeIds=$readyRemovalStrokeIds")
        scheduleAfterNextFrame {
            scheduleAfterNextFrame {
                removeHistoryRenderedFinishedInkStrokes(inkView, readyRemovalStrokeIds, confirmation)
            }
        }
    }

    private fun removeHistoryRenderedFinishedInkStrokes(
        inkView: InProgressStrokesView,
        renderedStrokeIds: Set<Int>,
        confirmation: RenderedStrokeConfirmation,
    ) {
        if (pendingRealtimeRemovalByStrokeId.isEmpty()) {
            return
        }
        val renderedRemovals = pendingRealtimeRemovalByStrokeId.entries
            .filter { (strokeId, _) ->
                strokeId in renderedStrokeIds &&
                    isValidHistoryConfirmation(handoffRecordsByStrokeId[strokeId], confirmation)
            }
            .map { it.key to it.value.inkId }
        if (renderedRemovals.isEmpty()) {
            pendingRealtimeRemovalStrokeIdsScheduled.removeAll(renderedStrokeIds)
            updateHandoffRecordState(
                renderedStrokeIds,
                FinishedStrokeVisibilityState.CommittedAwaitingHistory,
                FinishedStrokeVisibleOwner.Realtime,
            )
            return
        }

        renderedRemovals.forEach { (strokeId, inkId) ->
            val cleanup = pendingRealtimeRemovalByStrokeId[strokeId]
            removeOrCancelRealtimeInkStroke(
                inkView = inkView,
                inkId = inkId,
                strokeId = strokeId,
                cleanupEvent = cleanup?.cleanupEvent,
                reason = "history-confirmed",
            )
            clearPendingRealtimeTracking(strokeId, inkId, recycleEvents = false)
            completeHandoffRecords(setOf(strokeId))
            logDiagnostics("removeHistoryRenderedFinishedInkStrokes: removed inkId=$inkId strokeId=$strokeId")
        }
        pendingRealtimeRemovalStrokeIdsScheduled.removeAll(renderedStrokeIds)
        logHandoffDebug(
            "finishedInkCleanup: historyConfirmed strokeIds=$renderedStrokeIds removed=${renderedRemovals.size} pendingAfter=${pendingRealtimeRemovalByStrokeId.size}"
        )
        logHandoffState("removeHistoryRenderedFinishedInkStrokes", inkView)
        onLowLatencyHostRender()
        scheduleHideOverlayAfterHandoff()
    }

    fun commitPendingStrokeOnce(
        inkId: InProgressStrokeId,
        source: StrokeCommitSource = StrokeCommitSource.PendingFallback,
    ): Boolean {
        val pendingStroke = pendingStrokesByInkId[inkId] ?: return false
        if (!markCommittedOnce(inkId)) {
            return false
        }
        return runCatching {
            onCommitFinishedStroke(pendingStroke)
            logCommit(inkId, pendingStroke.id, source)
            true
        }.getOrElse { error ->
            committedInkIds.remove(inkId)
            Log.w("CanvasScreen", "commitPendingStrokeOnce: failed inkId=$inkId strokeId=${pendingStroke.id}", error)
            false
        }
    }

    fun queueCommittedPendingStrokeHandoff(
        inkView: InProgressStrokesView,
        inkId: InProgressStrokeId,
        cleanupEvent: MotionEvent?,
    ): Boolean {
        val pendingStroke = pendingStrokesByInkId[inkId]
        if (pendingStroke == null) {
            recycleCleanupEvent(cleanupEvent)
            Log.w("CanvasScreen", "queueCommittedPendingStrokeHandoff: missing pending stroke inkId=$inkId alreadyCommitted=${committedInkIds[inkId] == true}")
            return false
        }
        if (committedInkIds[inkId] != true) {
            recycleCleanupEvent(cleanupEvent)
            Log.w("CanvasScreen", "queueCommittedPendingStrokeHandoff: stroke not committed inkId=$inkId strokeId=${pendingStroke.id}")
            return false
        }
        if (isRealtimeCleanupQueued(inkId)) {
            recycleCleanupEvent(cleanupEvent)
            logDiagnostics("queueCommittedPendingStrokeHandoff: cleanup already queued inkId=$inkId strokeId=${pendingStroke.id}")
            return true
        }

        val handoffOverlayOwnsStroke = addStrokeToHandoffOverlay(pendingStroke, inkId)
        if (handoffOverlayOwnsStroke) {
            queueHandoff(pendingStroke, inkId)
            queueRealtimeCleanupAfterOverlayDraw(inkView, pendingStroke, inkId, cleanupEvent)
        } else {
            queueFinishedInkRemovalAfterHistoryRender(inkView, pendingStroke, inkId, cleanupEvent)
        }
        scheduleHideOverlayAfterHandoff()
        return true
    }

    fun commitPendingStrokeAfterSdkUnavailable(
        inkView: InProgressStrokesView,
        inkId: InProgressStrokeId,
        cleanupEvent: MotionEvent?,
    ): Boolean {
        val pendingStroke = pendingStrokesByInkId[inkId]
        if (pendingStroke == null) {
            Log.w(
                "CanvasScreen",
                "commitPendingStrokeAfterSdkUnavailable: missing pending stroke inkId=$inkId alreadyCommitted=${committedInkIds[inkId] == true} pendingFinished=${pendingFinishedInkIds[inkId] == true}"
            )
            recycleCleanupEvent(cleanupEvent)
            return false
        }
        if (!markCommittedOnce(inkId)) {
            logDiagnostics("commitPendingStrokeAfterSdkUnavailable: already committed inkId=$inkId strokeId=${pendingStroke.id}")
            if (!isRealtimeCleanupQueued(inkId)) {
                return queueCommittedPendingStrokeHandoff(inkView, inkId, cleanupEvent)
            }
            recycleCleanupEvent(cleanupEvent)
            return true
        }

        var handoffOverlayOwnsStroke = false
        try {
            handoffOverlayOwnsStroke = addStrokeToHandoffOverlay(pendingStroke, inkId)
            onCommitFinishedStroke(pendingStroke)
            logCommit(inkId, pendingStroke.id, StrokeCommitSource.SdkFinishedUnavailableFallback)
        } catch (error: Throwable) {
            committedInkIds.remove(inkId)
            if (handoffOverlayOwnsStroke) {
                onHandoffStrokeRemoveRequested(setOf(pendingStroke.id))
            }
            recycleCleanupEvent(cleanupEvent)
            Log.w(
                "CanvasScreen",
                "commitPendingStrokeAfterSdkUnavailable: commit failed inkId=$inkId strokeId=${pendingStroke.id}",
                error
            )
            return false
        }

        if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
            Log.d(
                LONG_NOTE_INK_EXPERIMENT_TAG,
                "sdkUnavailableFallback: committed inkId=$inkId strokeId=${pendingStroke.id} pageIndex=${pendingStroke.pageIndex} coordinateSpace=${pendingStroke.coordinateSpace} bounds=${pendingStroke.bounds} handoffOverlay=$handoffOverlayOwnsStroke"
            )
        }
        runCatching {
            if (handoffOverlayOwnsStroke) {
                queueHandoff(pendingStroke, inkId)
                queueRealtimeCleanupAfterOverlayDraw(inkView, pendingStroke, inkId, cleanupEvent)
            } else {
                queueFinishedInkRemovalAfterHistoryRender(inkView, pendingStroke, inkId, cleanupEvent)
            }
        }.onFailure { error ->
            Log.w(
                "CanvasScreen",
                "commitPendingStrokeAfterSdkUnavailable: cleanup queue failed inkId=$inkId strokeId=${pendingStroke.id}",
                error
            )
            removeOrCancelRealtimeInkStroke(
                inkView = inkView,
                inkId = inkId,
                strokeId = pendingStroke.id,
                cleanupEvent = cleanupEvent,
                reason = "sdk-unavailable-fallback-queue-failed",
            )
        }
        onLowLatencyHostRender()
        scheduleHideOverlayAfterHandoff()
        return true
    }

    private fun markCommittedOnce(inkId: InProgressStrokeId): Boolean {
        val firstCommit = committedInkIds.putIfAbsent(inkId, true) == null
        if (firstCommit) {
            committedInkIdOrder.addLast(inkId)
            while (committedInkIdOrder.size > MAX_COMMITTED_INK_TOMBSTONES) {
                committedInkIds.remove(committedInkIdOrder.removeFirst())
            }
        }
        return firstCommit
    }

    private fun clearFinishedInkTrackingAfterRemove(inkId: InProgressStrokeId) {
        inProgressInkBrushes.remove(inkId)
        pendingStrokesByInkId.remove(inkId)
        pendingFinishedInkIds.remove(inkId)
    }

    private fun queueFinishedInkRemovalAfterHistoryRender(
        inkView: InProgressStrokesView,
        stroke: Stroke,
        inkId: InProgressStrokeId,
        cleanupEvent: MotionEvent? = null,
    ) {
        val strokeId = stroke.id
        trackCommittedHandoff(
            stroke = stroke,
            inkId = inkId,
            visibleOwner = FinishedStrokeVisibleOwner.Realtime,
        )
        pendingRealtimeRemovalInkView = inkView
        pendingRealtimeRemovalByStrokeId[strokeId]?.cleanupEvent?.let(::recycleCleanupEvent)
        pendingRealtimeRemovalByStrokeId[strokeId] = PendingRealtimeHistoryRemoval(
            strokeId = strokeId,
            inkId = inkId,
            queuedAtUptimeMillis = android.os.SystemClock.uptimeMillis(),
            cleanupEvent = cleanupEvent,
        )
        pendingRealtimeRemovalInkIds.add(inkId)
        pendingRealtimeRemovalStrokeIdsScheduled.remove(strokeId)
        schedulePendingRealtimeRemovalFailsafe()
        logDiagnostics("queueFinishedInkRemovalAfterHistoryRender: inkId=$inkId strokeId=$strokeId")
        logHandoffDebug("finishedInkCleanup: queued strokeId=$strokeId pending=${pendingRealtimeRemovalByStrokeId.size}")
        logHandoffState("queueFinishedInkRemovalAfterHistoryRender")
    }

    private fun hasPendingOverlayRealtimeCleanup(inkId: InProgressStrokeId): Boolean {
        return pendingRealtimeCleanupByStrokeId.values.any { it.inkId == inkId }
    }

    private fun trackCommittedHandoff(
        stroke: Stroke,
        inkId: InProgressStrokeId,
        visibleOwner: FinishedStrokeVisibleOwner,
    ) {
        val realtimeOwned = FinishedStrokeHandoffRecord(
            stroke = stroke,
            strokeId = stroke.id,
            noteId = noteId,
            branchId = currentBranchIdProvider(),
            committedContentRevision = drawingData.contentRevision,
            sceneGeneration = currentSceneGenerationProvider(),
            inkId = inkId,
            committedAtUptimeMillis = android.os.SystemClock.uptimeMillis(),
            state = FinishedStrokeVisibilityState.RealtimeOwned,
            visibleOwner = FinishedStrokeVisibleOwner.Realtime,
        )
        handoffRecordsByStrokeId[stroke.id] = realtimeOwned.copy(
            state = FinishedStrokeVisibilityState.CommittedAwaitingHistory,
            visibleOwner = visibleOwner,
        )
    }

    private fun isValidHistoryConfirmation(
        record: FinishedStrokeHandoffRecord?,
        confirmation: RenderedStrokeConfirmation,
    ): Boolean {
        if (record == null) return false
        return confirmation.noteId == record.noteId &&
            confirmation.branchId == record.branchId &&
            currentBranchIdProvider() == record.branchId &&
            confirmation.contentRevision >= record.committedContentRevision &&
            confirmation.sceneGeneration >= record.sceneGeneration &&
            confirmation.sceneGeneration >= currentSceneGenerationProvider() &&
            confirmation.viewportGeneration >= currentViewportGenerationProvider()
    }

    private fun updateHandoffRecordState(
        strokeIds: Set<Int>,
        state: FinishedStrokeVisibilityState,
        visibleOwner: FinishedStrokeVisibleOwner,
    ) {
        strokeIds.forEach { strokeId ->
            val record = handoffRecordsByStrokeId[strokeId] ?: return@forEach
            handoffRecordsByStrokeId[strokeId] = record.copy(
                state = state,
                visibleOwner = visibleOwner,
            )
        }
    }

    private fun completeHandoffRecords(strokeIds: Set<Int>) {
        strokeIds.forEach { strokeId ->
            val record = handoffRecordsByStrokeId[strokeId] ?: return@forEach
            handoffRecordsByStrokeId[strokeId] = record.copy(
                state = FinishedStrokeVisibilityState.Completed,
                visibleOwner = FinishedStrokeVisibleOwner.History,
            )
            handoffRecordsByStrokeId.remove(strokeId)
        }
    }

    private fun isRealtimeCleanupQueued(inkId: InProgressStrokeId): Boolean {
        return pendingRealtimeRemovalInkIds.contains(inkId) || hasPendingOverlayRealtimeCleanup(inkId)
    }

    private fun queueRealtimeCleanupAfterOverlayDraw(
        inkView: InProgressStrokesView,
        stroke: Stroke,
        inkId: InProgressStrokeId,
        cleanupEvent: MotionEvent? = null,
    ) {
        val strokeId = stroke.id
        trackCommittedHandoff(
            stroke = stroke,
            inkId = inkId,
            visibleOwner = FinishedStrokeVisibleOwner.RealtimeAndHandoffOverlay,
        )
        pendingRealtimeCleanupInkView = inkView
        pendingRealtimeCleanupByStrokeId[strokeId]?.cleanupEvent?.let(::recycleCleanupEvent)
        pendingRealtimeCleanupByStrokeId[strokeId] = PendingRealtimeCleanupAfterOverlay(
            strokeId = strokeId,
            inkId = inkId,
            queuedAtUptimeMillis = android.os.SystemClock.uptimeMillis(),
            cleanupEvent = cleanupEvent,
        )
        warnPendingRealtimeCleanupOverflow()
        scheduleRealtimeCleanupFailsafe()
        logDiagnostics("queueRealtimeCleanupAfterOverlayDraw: inkId=$inkId strokeId=$strokeId pending=${pendingRealtimeCleanupByStrokeId.size}")
        logHandoffState("queueRealtimeCleanupAfterOverlayDraw", inkView)
    }

    private fun addStrokeToHandoffOverlay(stroke: Stroke, inkId: InProgressStrokeId): Boolean {
        if (!handoffOverlayEnabled) {
            return false
        }
        return runCatching {
            onHandoffStrokeAdded(stroke)
        }.getOrElse { error ->
            Log.w("CanvasScreen", "addStrokeToHandoffOverlay: failed inkId=$inkId strokeId=${stroke.id}", error)
            false
        }.also { added ->
            if (added) {
                logHandoffDebug("handoffOverlay: add strokeId=${stroke.id} inkId=$inkId pendingHandoff=${pendingHandoffByStrokeId.size}")
            } else if (!loggedMissingHandoffOverlay) {
                loggedMissingHandoffOverlay = true
                Log.w("CanvasScreen", "addStrokeToHandoffOverlay: overlay unavailable; falling back to history-rendered realtime cleanup")
            }
        }
    }

    private fun queueHandoff(stroke: Stroke, inkId: InProgressStrokeId) {
        val strokeId = stroke.id
        pendingHandoffByStrokeId[strokeId] = PendingHandoffStroke(
            strokeId = strokeId,
            inkId = inkId,
            committedAtUptimeMillis = android.os.SystemClock.uptimeMillis(),
        )
        pendingHandoffByInkId[inkId] = strokeId
        warnPendingHandoffOverflow()
        logHandoffDebug("queueHandoff: inkId=$inkId strokeId=$strokeId pending=${pendingHandoffByStrokeId.size}")
    }

    private fun clearHandoffTracking(strokeIds: Set<Int>) {
        strokeIds.forEach { strokeId ->
            val pending = pendingHandoffByStrokeId.remove(strokeId)
            if (pending != null) {
                pendingHandoffByInkId.remove(pending.inkId)
            }
            handoffRemovalScheduledStrokeIds.remove(strokeId)
        }
    }

    private fun removeFinishedInkStrokeNow(
        inkView: InProgressStrokesView,
        inkId: InProgressStrokeId,
        strokeId: Int?,
        reason: String,
    ) {
        removeOrCancelRealtimeInkStroke(
            inkView = inkView,
            inkId = inkId,
            strokeId = strokeId,
            cleanupEvent = null,
            reason = reason,
        )
    }

    private fun clearPendingRealtimeTracking(
        strokeId: Int,
        inkId: InProgressStrokeId,
        recycleEvents: Boolean = true,
    ) {
        val removalStrokeIds = pendingRealtimeRemovalByStrokeId.entries
            .filter { (_, pendingRemoval) -> pendingRemoval.inkId == inkId }
            .map { it.key }
        removalStrokeIds.forEach { removalStrokeId ->
            val removed = pendingRealtimeRemovalByStrokeId.remove(removalStrokeId)
            pendingRealtimeRemovalStrokeIdsScheduled.remove(removalStrokeId)
            if (recycleEvents) {
                removed?.cleanupEvent?.let(::recycleCleanupEvent)
            }
        }
        pendingRealtimeRemovalInkIds.remove(inkId)
        if (pendingRealtimeRemovalByStrokeId.isEmpty()) {
            pendingRealtimeRemovalInkView = null
            mainHandler.removeCallbacks(pendingRealtimeRemovalFailsafeRunnable)
        } else {
            schedulePendingRealtimeRemovalFailsafe()
        }

        val cleanupStrokeIds = pendingRealtimeCleanupByStrokeId.values
            .filter { it.strokeId == strokeId || it.inkId == inkId }
            .mapTo(linkedSetOf()) { it.strokeId }
        cleanupStrokeIds.forEach { cleanupStrokeId ->
            val removed = pendingRealtimeCleanupByStrokeId.remove(cleanupStrokeId)
            if (recycleEvents) {
                removed?.cleanupEvent?.let(::recycleCleanupEvent)
            }
            pendingRealtimeCleanupStrokeIdsScheduled.remove(cleanupStrokeId)
        }
        if (pendingRealtimeCleanupByStrokeId.isEmpty()) {
            mainHandler.removeCallbacks(realtimeCleanupFailsafeRunnable)
        } else {
            scheduleRealtimeCleanupFailsafe()
        }
    }

    private fun schedulePendingRealtimeRemovalFailsafe() {
        mainHandler.removeCallbacks(pendingRealtimeRemovalFailsafeRunnable)
        val oldestQueuedAt = pendingRealtimeRemovalByStrokeId.values.minOfOrNull { it.queuedAtUptimeMillis } ?: return
        val delayMs = (FINISHED_INK_HISTORY_REPAIR_DELAY_MS - (android.os.SystemClock.uptimeMillis() - oldestQueuedAt))
            .coerceAtLeast(0L)
        mainHandler.postDelayed(pendingRealtimeRemovalFailsafeRunnable, delayMs)
    }

    private fun removeExpiredPendingRealtimeRemovals() {
        if (pendingRealtimeRemovalByStrokeId.isEmpty()) {
            pendingRealtimeRemovalInkView = null
            return
        }

        val now = android.os.SystemClock.uptimeMillis()
        val expiredRemovals = pendingRealtimeRemovalByStrokeId.values
            .filter { now - it.queuedAtUptimeMillis >= FINISHED_INK_HISTORY_REPAIR_DELAY_MS }
        if (expiredRemovals.isEmpty()) {
            schedulePendingRealtimeRemovalFailsafe()
            return
        }

        val pendingOverlayCount = pendingRealtimeCleanupByStrokeId.size
        val pendingHistoryRemovalCount = pendingRealtimeRemovalByStrokeId.size
        val expiredStrokeIds = expiredRemovals.mapTo(linkedSetOf()) { it.strokeId }
        val inkView = pendingRealtimeRemovalInkView
        expiredRemovals.forEach { cleanup ->
            val record = handoffRecordsByStrokeId[cleanup.strokeId]
            val repairedRecord = record?.copy(repairAttempts = record.repairAttempts + 1)
            if (repairedRecord != null) {
                handoffRecordsByStrokeId[cleanup.strokeId] = repairedRecord
                historyRedrawScheduler.flushNow(
                    reason = "finished-stroke-history-timeout-repair",
                    invalidationScope = HistoryInvalidationScope.strokeAdded(repairedRecord.stroke),
                )
            }
            pendingRealtimeRemovalByStrokeId[cleanup.strokeId] = cleanup.copy(
                queuedAtUptimeMillis = now,
            )
            Log.w(
                "CanvasStrokeHandoff",
                "event=history-confirmation-timeout action=retain-and-redraw strokeId=${cleanup.strokeId} noteId=${record?.noteId} branchId=${record?.branchId} committedRevision=${record?.committedContentRevision} sceneGeneration=${record?.sceneGeneration} repairAttempt=${repairedRecord?.repairAttempts ?: 0} owner=${record?.visibleOwner} pendingOverlay=$pendingOverlayCount pendingHistoryRemoval=$pendingHistoryRemovalCount inkViewAvailable=${inkView != null}"
            )
        }
        logHandoffState("repairExpiredPendingRealtimeRemovals", inkView)
        if (pendingRealtimeRemovalByStrokeId.isNotEmpty()) {
            schedulePendingRealtimeRemovalFailsafe()
        }
    }

    private fun removePendingRealtimeCleanups(
        inkView: InProgressStrokesView?,
        strokeIds: Set<Int>,
        reason: String,
    ) {
        if (strokeIds.isEmpty()) {
            return
        }
        val pending = strokeIds.mapNotNull { strokeId -> pendingRealtimeCleanupByStrokeId[strokeId] }
        if (pending.isEmpty()) {
            strokeIds.forEach { pendingRealtimeCleanupStrokeIdsScheduled.remove(it) }
            return
        }
        if (inkView == null) {
            Log.w("CanvasScreen", "removePendingRealtimeCleanups: inkView unavailable reason=$reason strokeIds=$strokeIds")
            strokeIds.forEach { pendingRealtimeCleanupStrokeIdsScheduled.remove(it) }
            scheduleRealtimeCleanupFailsafe()
            return
        }

        pending.forEach { cleanup ->
            removeOrCancelRealtimeInkStroke(
                inkView = inkView,
                inkId = cleanup.inkId,
                strokeId = cleanup.strokeId,
                cleanupEvent = cleanup.cleanupEvent,
                reason = reason,
            )
            pendingRealtimeCleanupByStrokeId.remove(cleanup.strokeId)
            pendingRealtimeCleanupStrokeIdsScheduled.remove(cleanup.strokeId)
            logDiagnostics("removePendingRealtimeCleanups: removed inkId=${cleanup.inkId} strokeId=${cleanup.strokeId} reason=$reason")
        }
        val removedStrokeIds = pending.mapTo(linkedSetOf()) { it.strokeId }
        logHandoffDebug(
            "finishedInkCleanup: overlayConfirmed strokeIds=$removedStrokeIds removed=${pending.size} pendingAfter=${pendingRealtimeCleanupByStrokeId.size}"
        )
        logHandoffState("removePendingRealtimeCleanups:$reason", inkView)
        onLowLatencyHostRender()
        scheduleHideOverlayAfterHandoff()
        if (pendingRealtimeCleanupByStrokeId.isEmpty()) {
            mainHandler.removeCallbacks(realtimeCleanupFailsafeRunnable)
        } else {
            scheduleRealtimeCleanupFailsafe()
        }
    }

    private fun removeOrCancelRealtimeInkStroke(
        inkView: InProgressStrokesView,
        inkId: InProgressStrokeId,
        strokeId: Int?,
        cleanupEvent: MotionEvent?,
        reason: String,
    ) {
        var finishedContainsInkId = false
        var removedFinished = false
        var canceledRealtime = false
        runCatching {
            inkBackend.getFinishedInkStrokes(inkView).containsKey(inkId)
        }.onSuccess { containsInkId ->
            finishedContainsInkId = containsInkId
        }.onFailure { error ->
            Log.w("CanvasScreen", "removeOrCancelRealtimeInkStroke: read finished failed inkId=$inkId reason=$reason", error)
        }

        if (finishedContainsInkId) {
            runCatching {
                inkBackend.removeFinishedInkStrokes(inkView, setOf(inkId))
                removedFinished = true
            }.onFailure { error ->
                Log.w("CanvasScreen", "removeOrCancelRealtimeInkStroke: remove failed inkId=$inkId reason=$reason", error)
            }
        }

        if (!removedFinished && cleanupEvent != null) {
            runCatching {
                inkBackend.cancelInkStroke(inkView, inkId, cleanupEvent)
                canceledRealtime = true
            }.onFailure { error ->
                Log.w("CanvasScreen", "removeOrCancelRealtimeInkStroke: cancel failed inkId=$inkId reason=$reason", error)
            }
        }

        if (!removedFinished && !canceledRealtime && cleanupEvent == null) {
            runCatching {
                inkBackend.removeFinishedInkStrokes(inkView, setOf(inkId))
                removedFinished = true
            }.onFailure { error ->
                Log.w("CanvasScreen", "removeOrCancelRealtimeInkStroke: fallback remove failed inkId=$inkId reason=$reason", error)
            }
        }

        logHandoffDebug(
            "finishedInkCleanup: reason=$reason inkId=$inkId strokeId=$strokeId finishedContains=$finishedContainsInkId removedFinished=$removedFinished canceledRealtime=$canceledRealtime trackingCleared=true"
        )
        clearFinishedInkTrackingAfterRemove(inkId)
        recycleCleanupEvent(cleanupEvent)
        onLowLatencyHostRender()
        scheduleHideOverlayAfterHandoff()
    }

    private fun recycleCleanupEvent(event: MotionEvent?) {
        runCatching { event?.recycle() }
    }

    private fun scheduleRealtimeCleanupFailsafe() {
        mainHandler.removeCallbacks(realtimeCleanupFailsafeRunnable)
        if (pendingRealtimeCleanupByStrokeId.isNotEmpty()) {
            mainHandler.postDelayed(realtimeCleanupFailsafeRunnable, MAX_PENDING_REALTIME_CLEANUP_AGE_MS)
        }
    }

    private fun removeExpiredPendingRealtimeCleanups() {
        if (pendingRealtimeCleanupByStrokeId.isEmpty()) {
            return
        }
        val now = android.os.SystemClock.uptimeMillis()
        val expiredStrokeIds = pendingRealtimeCleanupByStrokeId.values
            .filter { now - it.queuedAtUptimeMillis >= MAX_PENDING_REALTIME_CLEANUP_AGE_MS }
            .mapTo(linkedSetOf()) { it.strokeId }
        if (expiredStrokeIds.isNotEmpty()) {
            val inkView = pendingRealtimeCleanupInkView
            Log.w(
                "CanvasStrokeHandoff",
                "event=handoff-overlay-timeout action=retain-and-redraw strokeIds=$expiredStrokeIds inkViewAvailable=${inkView != null}"
            )
            expiredStrokeIds.forEach { strokeId ->
                val record = handoffRecordsByStrokeId[strokeId] ?: return@forEach
                runCatching { onHandoffStrokeAdded(record.stroke) }
                historyRedrawScheduler.flushNow(
                    reason = "finished-stroke-overlay-timeout-repair",
                    invalidationScope = HistoryInvalidationScope.strokeAdded(record.stroke),
                )
                handoffRecordsByStrokeId[strokeId] = record.copy(
                    repairAttempts = record.repairAttempts + 1,
                    state = FinishedStrokeVisibilityState.CommittedAwaitingHistory,
                    visibleOwner = FinishedStrokeVisibleOwner.RealtimeAndHandoffOverlay,
                )
                pendingRealtimeCleanupStrokeIdsScheduled.remove(strokeId)
                pendingRealtimeCleanupByStrokeId[strokeId]?.let { cleanup ->
                    pendingRealtimeCleanupByStrokeId[strokeId] = cleanup.copy(
                        queuedAtUptimeMillis = now,
                    )
                }
            }
        }
        if (pendingRealtimeCleanupByStrokeId.isNotEmpty()) {
            mainHandler.removeCallbacks(realtimeCleanupFailsafeRunnable)
            mainHandler.postDelayed(realtimeCleanupFailsafeRunnable, PENDING_REALTIME_CLEANUP_RECHECK_DELAY_MS)
        }
    }

    private fun warnPendingRealtimeCleanupOverflow() {
        if (pendingRealtimeCleanupByStrokeId.size > MAX_PENDING_HANDOFF_STROKES_WARNING_THRESHOLD) {
            Log.w(
                "CanvasScreen",
                "pending overlay realtime cleanup backlog exceeded soft limit size=${pendingRealtimeCleanupByStrokeId.size}; retaining until handoff-overlay-rendered"
            )
        }
    }

    private fun warnPendingHandoffOverflow() {
        if (pendingHandoffByStrokeId.size > MAX_PENDING_HANDOFF_STROKES_WARNING_THRESHOLD) {
            Log.w(
                "CanvasScreen",
                "handoff backlog exceeded soft limit size=${pendingHandoffByStrokeId.size}; retaining strokes until history-confirmed"
            )
        }
    }

    private fun scheduleHideOverlayAfterHandoff() {
        mainHandler.removeCallbacks(hideOverlayAfterHandoffRunnable)
        mainHandler.postDelayed(hideOverlayAfterHandoffRunnable, HIDE_OVERLAY_AFTER_HANDOFF_DELAY_MS)
    }

    private fun hideOverlayAfterHandoffIfIdle() {
        if (
            state.inProgressInkId != null ||
            pendingFinishedInkIds.isNotEmpty() ||
            pendingRealtimeRemovalInkIds.isNotEmpty() ||
            pendingRealtimeCleanupByStrokeId.isNotEmpty() ||
            pendingHandoffByStrokeId.isNotEmpty()
        ) {
            logDiagnostics(
                "hideOverlayAfterHandoffIfIdle: keep visible activeInk=${state.inProgressInkId} pending=${pendingFinishedInkIds.size} queuedRemovals=${pendingRealtimeRemovalInkIds.size} overlayCleanups=${pendingRealtimeCleanupByStrokeId.size} pendingHandoff=${pendingHandoffByStrokeId.size}"
            )
            return
        }
        if (!state.inProgressOverlayVisible) {
            return
        }
        state.inProgressStrokeClipBounds = null
        state.inProgressOverlayVisible = false
        onRefreshInProgressOverlayVisibility()
        onLowLatencyHostRender()
        logDiagnostics("hideOverlayAfterHandoffIfIdle: hidden")
    }

    private fun logCommit(inkId: InProgressStrokeId, strokeId: Int, source: StrokeCommitSource) {
        logDiagnostics(commitLogMessage(inkId, strokeId, source))
    }

    private fun commitLogMessage(inkId: InProgressStrokeId, strokeId: Int, source: StrokeCommitSource): String {
        return "stroke commit: inkId=$inkId strokeId=$strokeId source=$source"
    }

    private fun logDiagnostics(message: String) {
        if (ENABLE_STROKE_HANDOFF_OVERLAY_DIAGNOSTICS) {
            Log.d("CanvasScreen", message)
        }
    }

    private fun logHandoffState(
        event: String,
        inkView: InProgressStrokesView? = pendingRealtimeCleanupInkView ?: pendingRealtimeRemovalInkView,
        finishedCountOverride: Int? = null,
    ) {
        if (!LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
            return
        }
        val finishedCount = finishedCountOverride ?: inkView?.let { view ->
            runCatching { inkBackend.getFinishedInkStrokes(view).size }.getOrNull()
        } ?: -1
        Log.d(
            LONG_NOTE_INK_EXPERIMENT_TAG,
            "handoffState: event=$event finishedCount=$finishedCount pendingStrokes=${pendingStrokesByInkId.size} pendingFinished=${pendingFinishedInkIds.size} committedTombstones=${committedInkIds.size} pendingOverlayCleanup=${pendingRealtimeCleanupByStrokeId.size} pendingHistoryRemoval=${pendingRealtimeRemovalByStrokeId.size} pendingHandoff=${pendingHandoffByStrokeId.size}"
        )
    }

    private fun logHandoffDebug(message: String) {
        if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
            Log.d("LongNoteInk", message)
        }
    }

    private fun logCommittedPageLocalStroke(
        stroke: Stroke,
        pendingBounds: android.graphics.RectF?,
        sdkBounds: android.graphics.RectF?,
    ) {
        if ((!LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) || stroke.coordinateSpace != StrokeCoordinateSpace.PageLocal) {
            return
        }
        Log.d(
            LONG_NOTE_INK_EXPERIMENT_TAG,
            "pageLocalStrokeCommit: strokeId=${stroke.id} pageIndex=${stroke.pageIndex} coordinateSpace=${stroke.coordinateSpace} pointCount=${stroke.points.size} committedBounds=${stroke.bounds} pendingBounds=$pendingBounds sdkBounds=$sdkBounds viewportScale=${state.scale} viewportOrigin=(${state.preciseScreenOriginDocumentX},${state.preciseScreenOriginDocumentY})"
        )
    }

    private fun logSdkPendingBounds(
        inkId: InProgressStrokeId,
        inkStroke: InkStroke,
        pendingStroke: Stroke?,
    ) {
        if (!LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
            return
        }
        val sdkBounds = runCatching {
            inkStroke.shape.computeBoundingBox()?.let { box ->
                android.graphics.RectF(box.xMin, box.yMin, box.xMax, box.yMax)
            }
        }.getOrNull()
        val pendingBounds = pendingStroke?.bounds
        val bottomDelta = if (sdkBounds != null && pendingBounds != null) {
            sdkBounds.bottom - pendingBounds.bottom
        } else {
            null
        }
        val heightDelta = if (sdkBounds != null && pendingBounds != null) {
            sdkBounds.height() - pendingBounds.height()
        } else {
            null
        }
        Log.d(
            LONG_NOTE_INK_EXPERIMENT_TAG,
            "sdkPendingBounds: inkId=$inkId strokeId=${pendingStroke?.id} sdkBounds=$sdkBounds pendingBounds=$pendingBounds bottomDelta=$bottomDelta heightDelta=$heightDelta",
        )
    }

    private companion object {
        const val MAX_COMMITTED_INK_TOMBSTONES = 512
        const val HIDE_OVERLAY_AFTER_HANDOFF_DELAY_MS = 48L
        const val MAX_PENDING_HANDOFF_STROKES_WARNING_THRESHOLD = 64
        const val MAX_PENDING_REALTIME_CLEANUP_AGE_MS = 3_000L
        const val PENDING_REALTIME_REMOVAL_RECHECK_DELAY_MS = 1_000L
        const val PENDING_REALTIME_CLEANUP_RECHECK_DELAY_MS = 1_000L
    }
}

internal fun canonicalCommittedStroke(
    pendingStroke: Stroke?,
    sdkStroke: Stroke,
): Stroke {
    if (pendingStroke?.coordinateSpace == StrokeCoordinateSpace.PageLocal) {
        return if (pendingStroke.bounds == null && sdkStroke.bounds != null) {
            pendingStroke.copy(bounds = sdkStroke.bounds)
        } else {
            pendingStroke
        }
    }

    val resolvedBounds = pendingStroke?.bounds ?: sdkStroke.bounds
    return if (resolvedBounds != sdkStroke.bounds) {
        sdkStroke.copy(bounds = resolvedBounds)
    } else {
        sdkStroke
    }
}
