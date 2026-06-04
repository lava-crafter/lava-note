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
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.canvas.ENABLE_LONG_NOTE_INK_EXPERIMENT_LOGS
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.HistoryAction
import com.lavacrafter.notes.ink.InkInputBackend
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicInteger

private const val ENABLE_FINISHED_STROKE_HANDOFF_OVERLAY = false
private const val ENABLE_STROKE_HANDOFF_OVERLAY_DIAGNOSTICS = false
private const val FINISHED_INK_FORCE_REMOVE_DELAY_MS = 1_500L

internal class CanvasStrokeController(
    private val noteId: Long,
    private val state: CanvasUiState,
    private val drawingData: com.lavacrafter.notes.data.DrawingData,
    private val historyController: CanvasHistoryController,
    private val historyRedrawScheduler: HistoryRedrawScheduler,
    private val currentBrushProvider: () -> Brush,
    private val currentStrokeUnitLengthCmProvider: () -> Float,
    private val currentBranchIdProvider: () -> String,
    private val contentRepository: DocumentSource,
    private val pendingOperationCount: AtomicInteger,
    private val persistChanges: (String, suspend () -> Unit) -> kotlinx.coroutines.Job,
    private val recordPendingOperation: () -> Unit,
    private val compactNow: () -> kotlinx.coroutines.Job?,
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
) {
    private data class PendingHandoffStroke(
        val strokeId: Int,
        val inkId: InProgressStrokeId,
        val committedAtUptimeMillis: Long,
    )

    private data class PendingRealtimeCleanupAfterOverlay(
        val strokeId: Int,
        val inkId: InProgressStrokeId,
        val queuedAtUptimeMillis: Long,
    )

    private data class PendingRealtimeHistoryRemoval(
        val strokeId: Int,
        val inkId: InProgressStrokeId,
        val queuedAtUptimeMillis: Long,
    )

    private val committedInkIdOrder = ArrayDeque<InProgressStrokeId>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val hideOverlayAfterHandoffRunnable = Runnable { hideOverlayAfterHandoffIfIdle() }
    private val realtimeCleanupFailsafeRunnable = Runnable { removeExpiredPendingRealtimeCleanups() }
    private val pendingRealtimeRemovalFailsafeRunnable = Runnable { removeExpiredPendingRealtimeRemovals() }
    private val pendingRealtimeRemovalByStrokeId = LinkedHashMap<Int, PendingRealtimeHistoryRemoval>()
    private val pendingRealtimeRemovalInkIds = HashSet<InProgressStrokeId>()
    private val pendingRealtimeCleanupByStrokeId = LinkedHashMap<Int, PendingRealtimeCleanupAfterOverlay>()
    private val pendingRealtimeCleanupStrokeIdsScheduled = HashSet<Int>()
    private val pendingHandoffByStrokeId = LinkedHashMap<Int, PendingHandoffStroke>()
    private val pendingHandoffByInkId = HashMap<InProgressStrokeId, Int>()
    private val handoffRemovalScheduledStrokeIds = HashSet<Int>()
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
                "commitFinishedStroke: stored strokeId=${stroke.id} totalStrokes=${drawingData.strokes.size} contentRevision=${drawingData.contentRevision} undo=${drawingData.undoStack.size} redo=${drawingData.redoStack.size}"
            )
        }
        historyRedrawScheduler.requestRedrawAfterInputIdle("stroke-committed")
        val branchId = currentBranchIdProvider()
        persistChanges("appendAdd noteId=$noteId strokeId=${stroke.id}") {
            contentRepository.appendAdd(noteId, branchId, stroke)
            recordPendingOperation()
            if (pendingOperationCount.get() >= 50) {
                compactNow()
            }
        }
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
            historyRedrawScheduler.requestRedraw("finish-active-stroke-for-compaction")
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
            val shouldCommit = markCommittedOnce(inkId)
            var removedStrokeId: Int? = pendingStroke?.id
            var committedStrokeId: Int? = null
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
                        committedCount += 1
                        committedStrokeId = mergedStroke.id
                        logCommit(inkId, mergedStroke.id, StrokeCommitSource.SdkFinished)
                    } else {
                        onCommitFinishedStroke(mergedStroke)
                        committedCount += 1
                        committedStrokeId = mergedStroke.id
                        Log.w("CanvasScreen", "commitAndDrainFinishedSdkStrokes: missing pending stroke for inkId=$inkId, committed fallback")
                    }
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
                    if (handoffOverlayOwnsStroke) {
                        queueHandoff(committedStrokeId, inkId)
                        queueRealtimeCleanupAfterOverlayDraw(inkView, committedStrokeId, inkId)
                    } else {
                        queueFinishedInkRemovalAfterHistoryRender(inkView, committedStrokeId, inkId)
                    }
                } else if (pendingRealtimeRemovalInkIds.contains(inkId) || hasPendingOverlayRealtimeCleanup(inkId)) {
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
        renderedStrokeIds: Set<Int>,
    ) {
        if (renderedStrokeIds.isEmpty()) {
            return
        }

        if (inkView != null) {
            removeHistoryRenderedFinishedInkStrokes(inkView, renderedStrokeIds)
            logHandoffState("onHistoryStrokeIdsRendered", inkView)
        }

        val readyHandoffStrokeIds = pendingHandoffByStrokeId.keys
            .filterTo(linkedSetOf()) { strokeId ->
                strokeId in renderedStrokeIds && strokeId !in handoffRemovalScheduledStrokeIds
            }
        if (readyHandoffStrokeIds.isEmpty()) {
            return
        }

        handoffRemovalScheduledStrokeIds.addAll(readyHandoffStrokeIds)
        logDiagnostics("onHistoryStrokeIdsRendered: handoff ready strokeIds=$readyHandoffStrokeIds")
        scheduleAfterNextFrame {
            scheduleAfterNextFrame {
                onHandoffStrokeRemoveRequested(readyHandoffStrokeIds)
                clearHandoffTracking(readyHandoffStrokeIds)
                hideOverlayAfterHandoffIfIdle()
                logDiagnostics("onHistoryStrokeIdsRendered: handoff overlay removed strokeIds=$readyHandoffStrokeIds pending=${pendingHandoffByStrokeId.size}")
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
        logDiagnostics("onHandoffOverlayStrokeIdsRendered: realtime cleanup ready strokeIds=$readyCleanupStrokeIds")
        scheduleAfterNextFrame {
            removePendingRealtimeCleanups(
                inkView = pendingRealtimeCleanupInkView ?: inkView,
                strokeIds = readyCleanupStrokeIds,
                reason = "handoff-overlay-rendered",
            )
        }
    }

    fun clearHandoffState() {
        pendingHandoffByStrokeId.clear()
        pendingHandoffByInkId.clear()
        handoffRemovalScheduledStrokeIds.clear()
        pendingRealtimeRemovalByStrokeId.clear()
        pendingRealtimeRemovalInkIds.clear()
        pendingRealtimeRemovalInkView = null
        pendingRealtimeCleanupByStrokeId.clear()
        pendingRealtimeCleanupStrokeIdsScheduled.clear()
        pendingRealtimeCleanupInkView = null
        mainHandler.removeCallbacks(realtimeCleanupFailsafeRunnable)
        mainHandler.removeCallbacks(pendingRealtimeRemovalFailsafeRunnable)
    }

    private fun removeHistoryRenderedFinishedInkStrokes(
        inkView: InProgressStrokesView,
        renderedStrokeIds: Set<Int>,
    ) {
        if (pendingRealtimeRemovalByStrokeId.isEmpty()) {
            return
        }
        val renderedRemovals = pendingRealtimeRemovalByStrokeId.entries
            .filter { (strokeId, _) -> strokeId in renderedStrokeIds }
            .map { it.key to it.value.inkId }
        if (renderedRemovals.isEmpty()) {
            return
        }

        val inkIds = renderedRemovals.mapTo(linkedSetOf()) { it.second }
        runCatching {
            inkBackend.removeFinishedInkStrokes(inkView, inkIds)
        }.onFailure { error ->
            Log.w("CanvasScreen", "removeHistoryRenderedFinishedInkStrokes: remove failed inkIds=$inkIds", error)
            return
        }

        renderedRemovals.forEach { (strokeId, inkId) ->
            clearPendingRealtimeTracking(strokeId, inkId)
            clearFinishedInkTrackingAfterRemove(inkId)
            logDiagnostics("removeHistoryRenderedFinishedInkStrokes: removed inkId=$inkId strokeId=$strokeId")
        }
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
        strokeId: Int,
        inkId: InProgressStrokeId,
    ) {
        pendingRealtimeRemovalInkView = inkView
        pendingRealtimeRemovalByStrokeId[strokeId] = PendingRealtimeHistoryRemoval(
            strokeId = strokeId,
            inkId = inkId,
            queuedAtUptimeMillis = android.os.SystemClock.uptimeMillis(),
        )
        pendingRealtimeRemovalInkIds.add(inkId)
        schedulePendingRealtimeRemovalFailsafe()
        logDiagnostics("queueFinishedInkRemovalAfterHistoryRender: inkId=$inkId strokeId=$strokeId")
        logHandoffDebug("finishedInkCleanup: queued strokeId=$strokeId pending=${pendingRealtimeRemovalByStrokeId.size}")
        logHandoffState("queueFinishedInkRemovalAfterHistoryRender")
    }

    private fun hasPendingOverlayRealtimeCleanup(inkId: InProgressStrokeId): Boolean {
        return pendingRealtimeCleanupByStrokeId.values.any { it.inkId == inkId }
    }

    private fun queueRealtimeCleanupAfterOverlayDraw(
        inkView: InProgressStrokesView,
        strokeId: Int,
        inkId: InProgressStrokeId,
    ) {
        pendingRealtimeCleanupInkView = inkView
        pendingRealtimeCleanupByStrokeId[strokeId] = PendingRealtimeCleanupAfterOverlay(
            strokeId = strokeId,
            inkId = inkId,
            queuedAtUptimeMillis = android.os.SystemClock.uptimeMillis(),
        )
        trimPendingRealtimeCleanupOverflow(inkView)
        scheduleRealtimeCleanupFailsafe()
        logDiagnostics("queueRealtimeCleanupAfterOverlayDraw: inkId=$inkId strokeId=$strokeId pending=${pendingRealtimeCleanupByStrokeId.size}")
        logHandoffState("queueRealtimeCleanupAfterOverlayDraw", inkView)
    }

    private fun addStrokeToHandoffOverlay(stroke: Stroke, inkId: InProgressStrokeId): Boolean {
        if (!ENABLE_FINISHED_STROKE_HANDOFF_OVERLAY) {
            return false
        }
        return runCatching {
            onHandoffStrokeAdded(stroke)
        }.getOrElse { error ->
            Log.w("CanvasScreen", "addStrokeToHandoffOverlay: failed inkId=$inkId strokeId=${stroke.id}", error)
            false
        }.also { added ->
            if (added) {
                logDiagnostics("addStrokeToHandoffOverlay: inkId=$inkId strokeId=${stroke.id}")
            } else if (!loggedMissingHandoffOverlay) {
                loggedMissingHandoffOverlay = true
                Log.w("CanvasScreen", "addStrokeToHandoffOverlay: overlay unavailable; falling back to history-rendered realtime cleanup")
            }
        }
    }

    private fun queueHandoff(strokeId: Int, inkId: InProgressStrokeId) {
        pendingHandoffByStrokeId[strokeId] = PendingHandoffStroke(
            strokeId = strokeId,
            inkId = inkId,
            committedAtUptimeMillis = android.os.SystemClock.uptimeMillis(),
        )
        pendingHandoffByInkId[inkId] = strokeId
        trimPendingHandoffOverflow()
        logDiagnostics("queueHandoff: inkId=$inkId strokeId=$strokeId pending=${pendingHandoffByStrokeId.size}")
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
        runCatching {
            inkBackend.removeFinishedInkStrokes(inkView, setOf(inkId))
            logDiagnostics("removeFinishedInkStrokeNow: removed inkId=$inkId strokeId=$strokeId reason=$reason")
        }.onFailure { removeError ->
            Log.w(
                "CanvasScreen",
                "removeFinishedInkStrokeNow: remove failed inkId=$inkId reason=$reason",
                removeError
            )
        }
        clearFinishedInkTrackingAfterRemove(inkId)
    }

    private fun clearPendingRealtimeTracking(strokeId: Int, inkId: InProgressStrokeId) {
        pendingRealtimeRemovalByStrokeId.entries.removeAll { (_, pendingRemoval) -> pendingRemoval.inkId == inkId }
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
            pendingRealtimeCleanupByStrokeId.remove(cleanupStrokeId)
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
        val delayMs = (FINISHED_INK_FORCE_REMOVE_DELAY_MS - (android.os.SystemClock.uptimeMillis() - oldestQueuedAt))
            .coerceAtLeast(0L)
        mainHandler.postDelayed(pendingRealtimeRemovalFailsafeRunnable, delayMs)
    }

    private fun removeExpiredPendingRealtimeRemovals() {
        if (pendingRealtimeRemovalByStrokeId.isEmpty()) {
            pendingRealtimeRemovalInkView = null
            return
        }
        val inkView = pendingRealtimeRemovalInkView
        if (inkView == null) {
            Log.w("CanvasScreen", "removeExpiredPendingRealtimeRemovals: inkView unavailable")
            schedulePendingRealtimeRemovalFailsafe()
            return
        }

        val now = android.os.SystemClock.uptimeMillis()
        val expiredRemovals = pendingRealtimeRemovalByStrokeId.values
            .filter { now - it.queuedAtUptimeMillis >= FINISHED_INK_FORCE_REMOVE_DELAY_MS }
        if (expiredRemovals.isEmpty()) {
            schedulePendingRealtimeRemovalFailsafe()
            return
        }

        val pendingOverlayCount = pendingRealtimeCleanupByStrokeId.size
        val pendingHistoryRemovalCount = pendingRealtimeRemovalByStrokeId.size
        val finishedBefore = runCatching {
            inkBackend.getFinishedInkStrokes(inkView)
        }.getOrElse { error ->
            Log.w("CanvasScreen", "removeExpiredPendingRealtimeRemovals: read failed", error)
            schedulePendingRealtimeRemovalFailsafe()
            return
        }

        val removableInkIds = expiredRemovals
            .mapTo(linkedSetOf()) { it.inkId }
            .filterTo(linkedSetOf()) { inkId -> finishedBefore.containsKey(inkId) }
        if (removableInkIds.isNotEmpty()) {
            runCatching {
                inkBackend.removeFinishedInkStrokes(inkView, removableInkIds)
            }.onFailure { error ->
                Log.w("CanvasScreen", "removeExpiredPendingRealtimeRemovals: remove failed inkIds=$removableInkIds", error)
                schedulePendingRealtimeRemovalFailsafe()
                return
            }
        }

        expiredRemovals.forEach { pendingRemoval ->
            clearPendingRealtimeTracking(pendingRemoval.strokeId, pendingRemoval.inkId)
            clearFinishedInkTrackingAfterRemove(pendingRemoval.inkId)
        }

        val finishedCountAfter = if (ENABLE_LONG_NOTE_INK_EXPERIMENT_LOGS) {
            runCatching {
                inkBackend.getFinishedInkStrokes(inkView).size
            }.getOrElse { -1 }
        } else {
            -1
        }
        val removedCount = removableInkIds.size
        logExperiment(
            "forceRemoveFinishedInk: removed=$removedCount expired=${expiredRemovals.size} pendingOverlay=$pendingOverlayCount pendingHistoryRemoval=$pendingHistoryRemovalCount finishedCountBefore=${finishedBefore.size} finishedCountAfter=$finishedCountAfter"
        )
        logHandoffDebug(
            "forceRemoveFinishedInk: removed=$removedCount expired=${expiredRemovals.size} pendingHistoryRemoval=$pendingHistoryRemovalCount"
        )
        logHandoffState("forceRemoveFinishedInk", inkView, finishedCountAfter)
        onLowLatencyHostRender()
        scheduleHideOverlayAfterHandoff()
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
            return
        }

        val inkIds = pending.mapTo(linkedSetOf()) { it.inkId }
        runCatching {
            inkBackend.removeFinishedInkStrokes(inkView, inkIds)
        }.onFailure { error ->
            Log.w("CanvasScreen", "removePendingRealtimeCleanups: remove failed reason=$reason inkIds=$inkIds", error)
            return
        }

        pending.forEach { cleanup ->
            pendingRealtimeCleanupByStrokeId.remove(cleanup.strokeId)
            pendingRealtimeCleanupStrokeIdsScheduled.remove(cleanup.strokeId)
            clearFinishedInkTrackingAfterRemove(cleanup.inkId)
            logDiagnostics("removePendingRealtimeCleanups: removed inkId=${cleanup.inkId} strokeId=${cleanup.strokeId} reason=$reason")
        }
        logHandoffState("removePendingRealtimeCleanups:$reason", inkView)
        onLowLatencyHostRender()
        scheduleHideOverlayAfterHandoff()
        if (pendingRealtimeCleanupByStrokeId.isEmpty()) {
            mainHandler.removeCallbacks(realtimeCleanupFailsafeRunnable)
        } else {
            scheduleRealtimeCleanupFailsafe()
        }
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
            Log.w("CanvasScreen", "removeExpiredPendingRealtimeCleanups: removing expired strokeIds=$expiredStrokeIds")
            removePendingRealtimeCleanups(pendingRealtimeCleanupInkView, expiredStrokeIds, "handoff-overlay-timeout")
        }
        if (pendingRealtimeCleanupByStrokeId.isNotEmpty()) {
            scheduleRealtimeCleanupFailsafe()
        }
    }

    private fun trimPendingRealtimeCleanupOverflow(inkView: InProgressStrokesView) {
        while (pendingRealtimeCleanupByStrokeId.size > MAX_PENDING_HANDOFF_STROKES) {
            val oldestStrokeId = pendingRealtimeCleanupByStrokeId.keys.firstOrNull() ?: return
            Log.w("CanvasScreen", "trimPendingRealtimeCleanupOverflow: removing oldest realtime cleanup strokeId=$oldestStrokeId")
            removePendingRealtimeCleanups(inkView, setOf(oldestStrokeId), "handoff-overlay-overflow")
        }
    }

    private fun trimPendingHandoffOverflow() {
        while (pendingHandoffByStrokeId.size > MAX_PENDING_HANDOFF_STROKES) {
            val oldestStrokeId = pendingHandoffByStrokeId.keys.firstOrNull() ?: return
            Log.w("CanvasScreen", "trimPendingHandoffOverflow: clearing oldest handoff strokeId=$oldestStrokeId")
            onHandoffStrokeRemoveRequested(setOf(oldestStrokeId))
            clearHandoffTracking(setOf(oldestStrokeId))
        }
    }

    private fun scheduleHideOverlayAfterHandoff() {
        mainHandler.removeCallbacks(hideOverlayAfterHandoffRunnable)
        mainHandler.postDelayed(hideOverlayAfterHandoffRunnable, HIDE_OVERLAY_AFTER_HANDOFF_DELAY_MS)
    }

    private fun hideOverlayAfterHandoffIfIdle() {
        if (state.inProgressInkId != null || pendingFinishedInkIds.isNotEmpty() || pendingRealtimeRemovalInkIds.isNotEmpty() || pendingRealtimeCleanupByStrokeId.isNotEmpty()) {
            logDiagnostics(
                "hideOverlayAfterHandoffIfIdle: keep visible activeInk=${state.inProgressInkId} pending=${pendingFinishedInkIds.size} queuedRemovals=${pendingRealtimeRemovalInkIds.size} overlayCleanups=${pendingRealtimeCleanupByStrokeId.size}"
            )
            return
        }
        if (!state.inProgressOverlayVisible) {
            return
        }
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
        if (!ENABLE_LONG_NOTE_INK_EXPERIMENT_LOGS) {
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

    private fun logExperiment(message: String) {
        if (ENABLE_LONG_NOTE_INK_EXPERIMENT_LOGS) {
            Log.d(LONG_NOTE_INK_EXPERIMENT_TAG, message)
        }
    }

    private fun logHandoffDebug(message: String) {
        if (BuildConfig.DEBUG || ENABLE_LONG_NOTE_INK_EXPERIMENT_LOGS) {
            Log.d("LongNoteInk", message)
        }
    }

    private companion object {
        const val MAX_COMMITTED_INK_TOMBSTONES = 512
        const val HIDE_OVERLAY_AFTER_HANDOFF_DELAY_MS = 48L
        const val MAX_PENDING_HANDOFF_STROKES = 64
        const val MAX_PENDING_REALTIME_CLEANUP_AGE_MS = 3_000L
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
