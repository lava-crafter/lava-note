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
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.canvas.input.PendingInkStrokeMetadata
import com.lavacrafter.notes.canvas.input.AndroidxInkCompletionTracker
import com.lavacrafter.notes.data.HistoryAction
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.ink.InkInputBackend
import com.lavacrafter.notes.ink.RenderedStrokeConfirmation
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import java.util.ArrayDeque

private const val ENABLE_STROKE_HANDOFF_DIAGNOSTICS = false
private const val FINISHED_INK_HISTORY_REPAIR_DELAY_MS = 1_500L

internal class CanvasStrokeController(
    private val state: CanvasUiState,
    private val drawingData: com.lavacrafter.notes.data.DrawingData,
    private val historyController: CanvasHistoryController,
    private val historyRedrawScheduler: HistoryRedrawScheduler,
    private val currentBranchIdProvider: () -> String,
    private val noteId: Long,
    private val currentSceneGenerationProvider: () -> Long,
    private val currentViewportGenerationProvider: () -> Long,
    private val onCommittedContentChanged: () -> Unit,
    private val persistStrokeAdded: (String, Stroke) -> Unit,
    private val inProgressInkBrushes: MutableMap<InProgressStrokeId, Brush>,
    private val committedInkIds: MutableMap<InProgressStrokeId, Boolean>,
    private val pendingInkStrokeMetadataByInkId: MutableMap<InProgressStrokeId, PendingInkStrokeMetadata>,
    private val pendingFinishedInkIds: MutableMap<InProgressStrokeId, Boolean>,
    private val onCommitFinishedStroke: (Stroke, PendingInkStrokeMetadata) -> Unit,
    private val onRefreshInProgressOverlayVisibility: () -> Unit,
    private val onLowLatencyHostRender: () -> Unit,
    private val inkBackend: InkInputBackend,
    private val completionTracker: AndroidxInkCompletionTracker = AndroidxInkCompletionTracker(),
) {
    private data class PendingHistoryHandoff(
        val stroke: Stroke,
        val strokeId: Int,
        val noteId: Long,
        val branchId: String,
        val committedContentRevision: Long,
        val sceneGeneration: Long,
        val inkId: InProgressStrokeId,
        val inkView: InProgressStrokesView,
        val queuedAtUptimeMillis: Long,
        val cleanupEvent: MotionEvent?,
        val repairAttempts: Int = 0,
        val cleanupOnlyReason: String? = null,
    )

    private data class SupersededRealtimeStroke(
        val strokeId: Int,
        val inkId: InProgressStrokeId,
        val cleanupEvent: MotionEvent?,
        val inkView: InProgressStrokesView,
    )

    private val committedInkIdOrder = ArrayDeque<InProgressStrokeId>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val hideRealtimeHostAfterHandoffRunnable = Runnable { hideRealtimeHostAfterHandoffIfIdle() }
    private val historyHandoffRepairRunnable = Runnable { repairExpiredHistoryHandoffs() }
    private val pendingHistoryHandoffsByStrokeId = LinkedHashMap<Int, PendingHistoryHandoff>()
    private var historyHandoffInkView: InProgressStrokesView? = null

    fun commitFinishedStroke(stroke: Stroke, branchId: String = currentBranchIdProvider()) {
        check(currentBranchIdProvider() == branchId) {
            "Refusing to commit stroke ${stroke.id} to inactive branch $branchId"
        }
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
        val invalidationScope = HistoryInvalidationScope.handoffStrokeAdded(stroke)
        // Register the append mutation before Compose can request a history draw for the new
        // content revision. The actual redraw remains input-idle deferred.
        historyRedrawScheduler.recordInvalidation(invalidationScope)
        onCommittedContentChanged()
        historyRedrawScheduler.requestRedrawAfterInputIdle(
            reason = "stroke-committed",
            invalidationScope = HistoryInvalidationScope.None,
        )
        persistStrokeAdded(branchId, stroke)
    }

    fun finishActiveStrokeForCompaction(): Stroke? {
        if (state.inProgressInkId != null) {
            Log.w(
                "CanvasScreen",
                "finishActiveStrokeForCompaction: AndroidX owns the active stroke; deferring compaction until ACTION_UP",
            )
            return null
        }
        return null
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
            val metadata = pendingInkStrokeMetadataByInkId[inkId]
            logSdkFinishedBounds(inkId, inkStroke)
            if (metadata == null) {
                pendingFinishedInkIds[inkId] = true
                completionTracker.markFailed(
                    inkId = inkId,
                    strokeId = null,
                    reason = "missing-pending-ink-metadata",
                )
                Log.w(
                    "CanvasScreen",
                    "commitAndDrainFinishedSdkStrokes: missing authoritative AndroidX metadata for inkId=$inkId; retaining realtime stroke",
                )
                continue
            }
            if (metadata.noteId != noteId || currentBranchIdProvider() != metadata.branchId) {
                pendingFinishedInkIds[inkId] = true
                completionTracker.markFailed(
                    inkId = inkId,
                    strokeId = metadata.strokeId,
                    reason = "captured-stroke-owner-is-not-active",
                )
                Log.w(
                    "CanvasScreen",
                    "commitAndDrainFinishedSdkStrokes: refusing owner mismatch inkId=$inkId strokeId=${metadata.strokeId} capturedNote=${metadata.noteId} currentNote=$noteId capturedBranch=${metadata.branchId} currentBranch=${currentBranchIdProvider()}",
                )
                continue
            }
            completionTracker.markAwaitingFinishedStroke(inkId, metadata.strokeId)
            val shouldCommit = markCommittedOnce(inkId)
            var committedStroke: Stroke? = null
            var commitFailed = false
            try {
                if (shouldCommit) {
                    val sdkStroke = inkBackend.buildStrokeFromInkStroke(
                        strokeId = metadata.strokeId,
                        brush = metadata.brush,
                        inkStroke = inkStroke,
                        pageIndex = metadata.pageIndex,
                        points = emptyList(),
                        strokeUnitLengthCm = metadata.strokeUnitLengthCm,
                        coordinateSpace = metadata.coordinateSpace,
                    ).copy(pageId = metadata.pageId)
                    val sdkBounds = sdkStroke.bounds
                    onCommitFinishedStroke(sdkStroke, metadata)
                    logCommittedPageLocalStroke(sdkStroke, sdkBounds)
                    committedCount += 1
                    committedStroke = sdkStroke
                    logCommit(inkId, sdkStroke.id)
                    completionTracker.markAwaitingHistoryVisibility(inkId, metadata.strokeId)
                }
            } catch (error: Throwable) {
                commitFailed = true
                if (shouldCommit) {
                    committedInkIds.remove(inkId)
                    committedInkIdOrder.remove(inkId)
                }
                Log.w(
                    "CanvasScreen",
                    "commitAndDrainFinishedSdkStrokes: authoritative AndroidX commit failed inkId=$inkId; retaining realtime stroke for retry",
                    error,
                )
                completionTracker.markFailed(
                    inkId = inkId,
                    strokeId = metadata.strokeId,
                    reason = "finished-stroke-commit-failed",
                    cause = error,
                )
            } finally {
                val stroke = committedStroke
                when {
                    stroke != null -> {
                        queueFinishedInkRemovalAfterHistoryRender(inkView, stroke, inkId)
                    }
                    commitFailed -> {
                        pendingFinishedInkIds[inkId] = true
                    }
                    hasPendingHistoryHandoff(inkId) -> {
                        committedCount += 1
                        logDiagnostics("commitAndDrainFinishedSdkStrokes: remove already queued inkId=$inkId")
                    }
                    else -> {
                        committedCount += 1
                        removeFinishedInkStrokeNow(
                            inkView = inkView,
                            inkId = inkId,
                            strokeId = metadata.strokeId,
                            reason = "already-committed",
                        )
                    }
                }
            }
        }
        onLowLatencyHostRender()
        scheduleHideRealtimeHostAfterHandoff()
        logDiagnostics(
            "commitAndDrainFinishedSdkStrokes: handled=${finishedEntries.size} pendingMetadata=${pendingInkStrokeMetadataByInkId.size} committed=${committedInkIds.size} overlayVisible=${state.inProgressOverlayVisible}"
        )
        logHandoffState("commitAndDrainFinishedSdkStrokes:exit", inkView)
        return committedCount
    }

    fun onHistoryStrokeIdsRendered(
        inkView: InProgressStrokesView?,
        confirmation: RenderedStrokeConfirmation,
    ) {
        if (confirmation.strokeIds.isEmpty()) return
        if (inkView != null) historyHandoffInkView = inkView
        val confirmed = pendingHistoryHandoffsByStrokeId.values.filter { pending ->
            pending.strokeId in confirmation.strokeIds && isValidHistoryConfirmation(pending, confirmation)
        }
        val released = confirmed.filter { pending ->
            removeOrCancelRealtimeInkStroke(
                inkView = pending.inkView,
                inkId = pending.inkId,
                strokeId = pending.strokeId,
                cleanupEvent = pending.cleanupEvent,
                reason = "history-vector-tail-drawn",
            )
        }
        released.forEach { pending -> pendingHistoryHandoffsByStrokeId.remove(pending.strokeId) }
        if (pendingHistoryHandoffsByStrokeId.isEmpty()) {
            historyHandoffInkView = null
            mainHandler.removeCallbacks(historyHandoffRepairRunnable)
        } else {
            scheduleHistoryHandoffRepair()
        }
        if (released.isNotEmpty()) {
            logHandoffDebug(
                "finishedInkCleanup: historyTailConfirmed strokeIds=${released.map { it.strokeId }} " +
                    "pendingAfter=${pendingHistoryHandoffsByStrokeId.size}"
            )
            onLowLatencyHostRender()
            scheduleHideRealtimeHostAfterHandoff()
        }
        logHandoffState("onHistoryStrokeIdsRendered", inkView)
    }

    /** Releases source ink after shape recognition replaces it with a new stroke ID. */
    fun discardSupersededShapeSourceStrokes(strokeIds: Set<Int>) {
        discardPendingHistoryHandoffs(strokeIds, reason = "shape-source-superseded")
    }

    /** An erased committed stroke can no longer receive a history visibility confirmation. */
    fun discardErasedStrokes(strokeIds: Set<Int>) {
        discardPendingHistoryHandoffs(strokeIds, reason = "stroke-erased")
    }

    private fun discardPendingHistoryHandoffs(strokeIds: Set<Int>, reason: String) {
        if (strokeIds.isEmpty()) return
        val targets = strokeIds.mapNotNull { strokeId ->
            pendingHistoryHandoffsByStrokeId[strokeId]?.let { pending ->
                SupersededRealtimeStroke(strokeId, pending.inkId, pending.cleanupEvent, pending.inkView)
            }
        }.distinctBy { it.inkId }

        targets.forEach { target ->
            pendingHistoryHandoffsByStrokeId[target.strokeId]?.let { pending ->
                pendingHistoryHandoffsByStrokeId[target.strokeId] = pending.copy(cleanupOnlyReason = reason)
            }
            val released = removeOrCancelRealtimeInkStroke(
                inkView = target.inkView,
                inkId = target.inkId,
                strokeId = target.strokeId,
                cleanupEvent = target.cleanupEvent,
                reason = reason,
            )
            if (released) {
                clearPendingHistoryHandoff(target.strokeId, target.inkId, recycleEvent = false)
            } else {
                completionTracker.markFailed(
                    inkId = target.inkId,
                    strokeId = target.strokeId,
                    reason = "$reason-realtime-cleanup-failed",
                )
            }
        }
        logHandoffDebug("discardPendingHistoryHandoffs: reason=$reason strokeIds=$strokeIds realtimeTargets=${targets.size}")
        logHandoffState("discardPendingHistoryHandoffs")
    }

    private fun clearHandoffState() {
        pendingHistoryHandoffsByStrokeId.values.forEach { it.cleanupEvent?.let(::recycleCleanupEvent) }
        pendingHistoryHandoffsByStrokeId.clear()
        historyHandoffInkView = null
        pendingInkStrokeMetadataByInkId.clear()
        mainHandler.removeCallbacks(historyHandoffRepairRunnable)
    }

    fun discardPendingAndroidxInkCompletion(inkView: InProgressStrokesView?) {
        val inkIds = linkedSetOf<InProgressStrokeId>().apply {
            addAll(pendingFinishedInkIds.keys)
            addAll(pendingHistoryHandoffsByStrokeId.values.map { it.inkId })
        }
        if (inkView != null && inkIds.isNotEmpty()) {
            runCatching { inkBackend.removeFinishedInkStrokes(inkView, inkIds) }
                .onFailure { error ->
                    Log.w("CanvasScreen", "discardPendingAndroidxInkCompletion: failed to remove realtime strokes", error)
                }
        }
        inkIds.forEach { inkId ->
            clearFinishedInkTrackingAfterRemove(inkId)
            completionTracker.complete(inkId)
        }
        pendingFinishedInkIds.clear()
        clearHandoffState()
        state.inProgressStrokeClipBounds = null
        state.inProgressOverlayVisible = false
        onRefreshInProgressOverlayVisibility()
        onLowLatencyHostRender()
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
        pendingInkStrokeMetadataByInkId.remove(inkId)
        pendingFinishedInkIds.remove(inkId)
        completionTracker.complete(inkId)
    }

    private fun queueFinishedInkRemovalAfterHistoryRender(
        inkView: InProgressStrokesView,
        stroke: Stroke,
        inkId: InProgressStrokeId,
        cleanupEvent: MotionEvent? = null,
    ) {
        val strokeId = stroke.id
        historyHandoffInkView = inkView
        pendingHistoryHandoffsByStrokeId[strokeId]?.cleanupEvent?.let(::recycleCleanupEvent)
        pendingHistoryHandoffsByStrokeId[strokeId] = PendingHistoryHandoff(
            stroke = stroke,
            strokeId = strokeId,
            noteId = noteId,
            branchId = pendingInkStrokeMetadataByInkId[inkId]?.branchId ?: currentBranchIdProvider(),
            committedContentRevision = drawingData.contentRevision,
            sceneGeneration = pendingInkStrokeMetadataByInkId[inkId]?.startSceneGeneration
                ?: currentSceneGenerationProvider(),
            inkId = inkId,
            inkView = inkView,
            queuedAtUptimeMillis = android.os.SystemClock.uptimeMillis(),
            cleanupEvent = cleanupEvent,
        )
        scheduleHistoryHandoffRepair()
        logDiagnostics("queueFinishedInkRemovalAfterHistoryRender: inkId=$inkId strokeId=$strokeId")
        logHandoffDebug("finishedInkCleanup: queued strokeId=$strokeId pending=${pendingHistoryHandoffsByStrokeId.size}")
        logHandoffState("queueFinishedInkRemovalAfterHistoryRender")
    }

    private fun isValidHistoryConfirmation(
        record: PendingHistoryHandoff,
        confirmation: RenderedStrokeConfirmation,
    ): Boolean {
        return confirmation.noteId == record.noteId &&
            confirmation.branchId == record.branchId &&
            currentBranchIdProvider() == record.branchId &&
            confirmation.contentRevision >= record.committedContentRevision &&
            confirmation.sceneGeneration >= record.sceneGeneration &&
            confirmation.sceneGeneration >= currentSceneGenerationProvider() &&
            confirmation.viewportGeneration >= currentViewportGenerationProvider()
    }

    private fun hasPendingHistoryHandoff(inkId: InProgressStrokeId): Boolean =
        pendingHistoryHandoffsByStrokeId.values.any { it.inkId == inkId }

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

    private fun clearPendingHistoryHandoff(
        strokeId: Int,
        inkId: InProgressStrokeId,
        recycleEvent: Boolean = true,
    ) {
        val matchingStrokeIds = pendingHistoryHandoffsByStrokeId.entries
            .filter { (id, pending) -> id == strokeId || pending.inkId == inkId }
            .map { it.key }
        matchingStrokeIds.forEach { matchingStrokeId ->
            val removed = pendingHistoryHandoffsByStrokeId.remove(matchingStrokeId)
            if (recycleEvent) {
                removed?.cleanupEvent?.let(::recycleCleanupEvent)
            }
        }
        if (pendingHistoryHandoffsByStrokeId.isEmpty()) {
            historyHandoffInkView = null
            mainHandler.removeCallbacks(historyHandoffRepairRunnable)
        } else {
            scheduleHistoryHandoffRepair()
        }
    }

    private fun scheduleHistoryHandoffRepair() {
        mainHandler.removeCallbacks(historyHandoffRepairRunnable)
        val oldestQueuedAt = pendingHistoryHandoffsByStrokeId.values.minOfOrNull { it.queuedAtUptimeMillis }
            ?: return
        val delayMs = (FINISHED_INK_HISTORY_REPAIR_DELAY_MS - (android.os.SystemClock.uptimeMillis() - oldestQueuedAt))
            .coerceAtLeast(0L)
        mainHandler.postDelayed(historyHandoffRepairRunnable, delayMs)
    }

    private fun repairExpiredHistoryHandoffs() {
        if (pendingHistoryHandoffsByStrokeId.isEmpty()) {
            historyHandoffInkView = null
            return
        }

        val now = android.os.SystemClock.uptimeMillis()
        val expired = pendingHistoryHandoffsByStrokeId.values
            .filter { now - it.queuedAtUptimeMillis >= FINISHED_INK_HISTORY_REPAIR_DELAY_MS }
        if (expired.isEmpty()) {
            scheduleHistoryHandoffRepair()
            return
        }

        expired.forEach { pending ->
            val cleanupOnlyReason = pending.cleanupOnlyReason
            if (cleanupOnlyReason != null) {
                val released = removeOrCancelRealtimeInkStroke(
                    inkView = pending.inkView,
                    inkId = pending.inkId,
                    strokeId = pending.strokeId,
                    cleanupEvent = pending.cleanupEvent,
                    reason = cleanupOnlyReason,
                )
                if (released) {
                    clearPendingHistoryHandoff(pending.strokeId, pending.inkId, recycleEvent = false)
                } else {
                    pendingHistoryHandoffsByStrokeId[pending.strokeId] = pending.copy(
                        queuedAtUptimeMillis = now,
                        repairAttempts = pending.repairAttempts + 1,
                    )
                    completionTracker.markFailed(
                        inkId = pending.inkId,
                        strokeId = pending.strokeId,
                        reason = "$cleanupOnlyReason-realtime-cleanup-failed",
                    )
                }
                return@forEach
            }
            val repaired = pending.copy(
                queuedAtUptimeMillis = now,
                repairAttempts = pending.repairAttempts + 1,
            )
            pendingHistoryHandoffsByStrokeId[pending.strokeId] = repaired
            historyRedrawScheduler.flushNow(
                reason = "finished-stroke-history-timeout-repair",
                invalidationScope = HistoryInvalidationScope.handoffStrokeAdded(pending.stroke),
            )
            Log.w(
                "CanvasStrokeHandoff",
                "event=history-tail-confirmation-timeout action=retain-and-redraw strokeId=${pending.strokeId} " +
                    "noteId=${pending.noteId} branchId=${pending.branchId} " +
                    "committedRevision=${pending.committedContentRevision} sceneGeneration=${pending.sceneGeneration} " +
                    "repairAttempt=${repaired.repairAttempts} pending=${pendingHistoryHandoffsByStrokeId.size} " +
                    "inkViewAvailable=${historyHandoffInkView != null}"
            )
            completionTracker.markFailed(
                inkId = pending.inkId,
                strokeId = pending.strokeId,
                reason = "history-confirmation-timeout",
            )
        }
        logHandoffState("repairExpiredHistoryHandoffs", historyHandoffInkView)
        if (pendingHistoryHandoffsByStrokeId.isNotEmpty()) {
            scheduleHistoryHandoffRepair()
        }
    }

    private fun removeOrCancelRealtimeInkStroke(
        inkView: InProgressStrokesView,
        inkId: InProgressStrokeId,
        strokeId: Int?,
        cleanupEvent: MotionEvent?,
        reason: String,
    ): Boolean {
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
            "finishedInkCleanup: reason=$reason inkId=$inkId strokeId=$strokeId finishedContains=$finishedContainsInkId removedFinished=$removedFinished canceledRealtime=$canceledRealtime trackingCleared=${removedFinished || canceledRealtime}"
        )
        if (!removedFinished && !canceledRealtime) return false
        clearFinishedInkTrackingAfterRemove(inkId)
        recycleCleanupEvent(cleanupEvent)
        onLowLatencyHostRender()
        scheduleHideRealtimeHostAfterHandoff()
        return true
    }

    private fun recycleCleanupEvent(event: MotionEvent?) {
        runCatching { event?.recycle() }
    }

    private fun scheduleHideRealtimeHostAfterHandoff() {
        mainHandler.removeCallbacks(hideRealtimeHostAfterHandoffRunnable)
        mainHandler.postDelayed(hideRealtimeHostAfterHandoffRunnable, HIDE_REALTIME_HOST_AFTER_HANDOFF_DELAY_MS)
    }

    private fun hideRealtimeHostAfterHandoffIfIdle() {
        if (
            state.inProgressInkId != null ||
            pendingFinishedInkIds.isNotEmpty() ||
            pendingHistoryHandoffsByStrokeId.isNotEmpty()
        ) {
            logDiagnostics(
                "hideRealtimeHostAfterHandoffIfIdle: keep visible activeInk=${state.inProgressInkId} " +
                    "pendingFinished=${pendingFinishedInkIds.size} pendingHistory=${pendingHistoryHandoffsByStrokeId.size}"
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
        logDiagnostics("hideRealtimeHostAfterHandoffIfIdle: hidden")
    }

    private fun logCommit(inkId: InProgressStrokeId, strokeId: Int) {
        logDiagnostics("AndroidX finished-stroke commit: inkId=$inkId strokeId=$strokeId")
    }

    private fun logDiagnostics(message: String) {
        if (ENABLE_STROKE_HANDOFF_DIAGNOSTICS) {
            Log.d("CanvasScreen", message)
        }
    }

    private fun logHandoffState(
        event: String,
        inkView: InProgressStrokesView? = historyHandoffInkView,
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
            "handoffState: event=$event finishedCount=$finishedCount pendingFinished=${pendingFinishedInkIds.size} " +
                "committedTombstones=${committedInkIds.size} pendingHistory=${pendingHistoryHandoffsByStrokeId.size}"
        )
    }

    private fun logHandoffDebug(message: String) {
        if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
            Log.d("LongNoteInk", message)
        }
    }

    private fun logCommittedPageLocalStroke(
        stroke: Stroke,
        sdkBounds: android.graphics.RectF?,
    ) {
        if ((!LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) || stroke.coordinateSpace != StrokeCoordinateSpace.PageLocal) {
            return
        }
        Log.d(
            LONG_NOTE_INK_EXPERIMENT_TAG,
            "pageLocalStrokeCommit: strokeId=${stroke.id} pageIndex=${stroke.pageIndex} coordinateSpace=${stroke.coordinateSpace} pointCount=${stroke.points.size} committedBounds=${stroke.bounds} sdkBounds=$sdkBounds viewportScale=${state.scale} viewportOrigin=(${state.preciseScreenOriginDocumentX},${state.preciseScreenOriginDocumentY})"
        )
    }

    private fun logSdkFinishedBounds(
        inkId: InProgressStrokeId,
        inkStroke: InkStroke,
    ) {
        if (!LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
            return
        }
        val sdkBounds = runCatching {
            inkStroke.shape.computeBoundingBox()?.let { box ->
                android.graphics.RectF(box.xMin, box.yMin, box.xMax, box.yMax)
            }
        }.getOrNull()
        Log.d(
            LONG_NOTE_INK_EXPERIMENT_TAG,
            "sdkFinishedBounds: inkId=$inkId sdkBounds=$sdkBounds",
        )
    }

    private companion object {
        const val MAX_COMMITTED_INK_TOMBSTONES = 512
        const val HIDE_REALTIME_HOST_AFTER_HANDOFF_DELAY_MS = 48L
    }
}
