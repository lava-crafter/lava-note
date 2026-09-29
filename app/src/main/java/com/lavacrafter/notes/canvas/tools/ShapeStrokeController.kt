package com.lavacrafter.notes.canvas.tools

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

import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.model.PenMode
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.shape.RecognizedShapeType
import com.lavacrafter.notes.shape.ShapeDebugRecorder
import com.lavacrafter.notes.shape.ShapeRecognitionOptions
import com.lavacrafter.notes.shape.ShapeRecognitionOutcome
import com.lavacrafter.notes.shape.ShapeRecognitionPipeline
import com.lavacrafter.notes.shape.ShapeRecognizer
import com.lavacrafter.notes.shape.ShapeToolMode
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.math.hypot
import kotlin.math.max

private const val MULTI_STROKE_IDLE_MS = 250L
private const val ARROW_FIRST_STROKE_IDLE_MS = 800L
private const val MAX_GROUPED_STROKES = 3

internal class ShapeStrokeController(
    private val noteId: Long,
    private val state: CanvasUiState,
    private val pendingShapeStrokes: MutableList<Stroke>,
    private val pendingShapeBranchIds: MutableMap<Int, String>,
    private val drawingData: DrawingData,
    private val strokeManager: StrokeManager,
    private val historyController: CanvasHistoryController,
    private val historyRedrawScheduler: HistoryRedrawScheduler,
    private val shapeRecognitionScope: CoroutineScope,
    private val selectedShapeModeProvider: () -> ShapeToolMode,
    private val regularShapeEnabledProvider: () -> Boolean,
    private val noteContentFileStoreProvider: () -> NoteContentFileStore?,
    private val commitFinishedStroke: (Stroke, String) -> Unit,
    private val commitFinishedStrokes: (List<Stroke>, String) -> Unit,
    private val discardSupersededSourceStrokes: (Set<Int>) -> Unit,
) {
    private data class ActiveRecognition(
        val strokes: List<Stroke>,
        val branchId: String,
        val job: Job,
    )

    private var nextRecognitionId = 1L
    private val activeRecognitions = mutableMapOf<Long, ActiveRecognition>()
    private val recognitionPermit = Semaphore(1)

    fun flush(reason: String = "manual") {
        debug("flush_requested") { "reason=$reason pending=${pendingShapeStrokes.size} active=${activeRecognitions.size}" }
        if (isSynchronousFlushReason(reason)) {
            debug("flush_as_raw") { "reason=$reason" }
            commitAllCapturedInkAsRaw()
            return
        }
        if (pendingShapeStrokes.isEmpty()) {
            state.pendingShapeRecognitionJob?.cancel()
            state.pendingShapeRecognitionJob = null
            debug("flush_empty") { "reason=$reason" }
            return
        }

        val strokesToRecognize = pendingShapeStrokes.toList()
        val branchId = pendingShapeBranchIds[strokesToRecognize.first().id]
        if (branchId == null) {
            debug("flush_missing_branch") { "reason=$reason firstStrokeId=${strokesToRecognize.first().id}" }
            return
        }
        val options = ShapeRecognitionOptions(
            mode = state.pendingShapeMode ?: selectedShapeModeProvider(),
            regularShapeEnabled = state.pendingShapeRegularEnabled ?: regularShapeEnabledProvider(),
        )
        state.pendingShapeRecognitionJob?.cancel()
        state.pendingShapeRecognitionJob = null
        pendingShapeStrokes.clear()
        strokesToRecognize.forEach { pendingShapeBranchIds.remove(it.id) }
        clearPendingContext()

        val recognitionId = nextRecognitionId++
        val job = shapeRecognitionScope.launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
            var startedNanos = 0L
            val pipelineResult = recognitionPermit.withPermit {
                startedNanos = SystemClock.elapsedRealtimeNanos()
                debug("recognition_started") {
                    "recognitionId=$recognitionId reason=$reason mode=${options.mode} regular=${options.regularShapeEnabled} " +
                    "strokes=${strokesToRecognize.size} points=${strokesToRecognize.sumOf { it.points.size }}"
                }
                ShapeRecognitionPipeline.recognize(
                    strokes = strokesToRecognize.map { it.points },
                    options = options,
                )
            }
            val durationMs = (SystemClock.elapsedRealtimeNanos() - startedNanos) / 1_000_000f
            val acceptedResult = pipelineResult.outcome as? ShapeRecognitionOutcome.Accepted
            val rejectedResult = pipelineResult.outcome as? ShapeRecognitionOutcome.Rejected
            debug("recognition_finished") {
                "recognitionId=$recognitionId durationMs=$durationMs result=${acceptedResult?.type ?: "rejected"} " +
                    "confidence=${acceptedResult?.confidence ?: 0f} rejection=${rejectedResult?.reason ?: "none"} " +
                    "metrics=${acceptedResult?.metrics ?: rejectedResult?.metrics}"
            }
            withContext(Dispatchers.Main.immediate) {
                if (activeRecognitions.remove(recognitionId) == null) {
                    debug("recognition_stale") { "recognitionId=$recognitionId" }
                    return@withContext
                }
                val accepted = pipelineResult.outcome as? ShapeRecognitionOutcome.Accepted
                val outputStroke = accepted?.let { buildRecognizedStroke(strokesToRecognize.first(), it) }
                if (accepted != null && outputStroke == null) {
                    debug("recognized_stroke_build_failed") { "recognitionId=$recognitionId type=${accepted.type} outputPoints=${accepted.points.size}" }
                }
                synchronized(drawingData.lock) {
                    historyController.removeStrokesById(strokesToRecognize)
                }
                historyRedrawScheduler.recordInvalidation(HistoryInvalidationScope.strokesRemoved(strokesToRecognize))

                if (outputStroke != null) {
                    recordShapeDebugSession(recognitionId, reason, options, strokesToRecognize, pipelineResult.outcome, outputStroke, durationMs)
                    debug("commit_recognized") { "recognitionId=$recognitionId strokeId=${outputStroke.id} type=${accepted.type} points=${outputStroke.points.size}" }
                    commitFinishedStroke(outputStroke, branchId)
                    discardSupersededSourceStrokes(strokesToRecognize.mapTo(linkedSetOf(), Stroke::id))
                    debug("source_realtime_released") { "recognitionId=$recognitionId sourceIds=${strokesToRecognize.map(Stroke::id)}" }
                } else {
                    recordShapeDebugSession(recognitionId, reason, options, strokesToRecognize, pipelineResult.outcome, null, durationMs)
                    // Recognition rejection is lossless: commit the captured ink as ordinary pen strokes.
                    debug("commit_raw_fallback") { "recognitionId=$recognitionId strokes=${strokesToRecognize.size}" }
                    commitFinishedStrokes(
                        strokesToRecognize.map { source -> source.copy(brush = source.brush.copy(type = ToolType.PEN)) },
                        branchId,
                    )
                }
                historyRedrawScheduler.requestRedraw(
                    reason = if (outputStroke != null) "shape-recognized" else "shape-recognition-rejected",
                    invalidationScope = HistoryInvalidationScope.None,
                )
            }
        }
        activeRecognitions[recognitionId] = ActiveRecognition(strokesToRecognize, branchId, job)
        debug("recognition_enqueued") { "recognitionId=$recognitionId branch=$branchId mode=${options.mode} strokes=${strokesToRecognize.size}" }
        job.start()
    }

    fun scheduleRecognition(delayMillis: Long = MULTI_STROKE_IDLE_MS) {
        state.pendingShapeRecognitionJob?.cancel()
        debug("recognition_scheduled") { "delayMs=$delayMillis pending=${pendingShapeStrokes.size}" }
        state.pendingShapeRecognitionJob = shapeRecognitionScope.launch {
            delay(delayMillis)
            flush("idle")
        }
    }

    fun queueStroke(stroke: Stroke, branchId: String) {
        debug("stroke_received") {
            "strokeId=${stroke.id} brush=${stroke.brush.type} branch=$branchId page=${stroke.pageIndex} points=${stroke.points.size} bounds=${stroke.bounds}"
        }
        if (stroke.brush.type != ToolType.SHAPES) {
            debug("stroke_bypassed") { "strokeId=${stroke.id} brush=${stroke.brush.type}" }
            commitFinishedStroke(stroke, branchId)
            return
        }
        val currentMode = selectedShapeModeProvider()
        val currentRegular = regularShapeEnabledProvider()
        val contextChanged = pendingShapeStrokes.isNotEmpty() && (
            state.pendingShapeMode != currentMode ||
                state.pendingShapeRegularEnabled != currentRegular ||
                state.pendingShapeBrush != stroke.brush ||
                state.pendingShapePageIndex != stroke.pageIndex ||
                pendingShapeBranchIds[pendingShapeStrokes.first().id] != branchId ||
                pendingShapeStrokes.size >= MAX_GROUPED_STROKES ||
                !isSpatiallyRelated(pendingShapeStrokes, stroke)
            )
        if (contextChanged) {
            debug("context_changed") { "strokeId=${stroke.id} oldMode=${state.pendingShapeMode} newMode=$currentMode" }
            flush("shape-context-changed")
        }

        state.pendingShapeMode = currentMode
        state.pendingShapeRegularEnabled = currentRegular
        state.pendingShapeBrush = stroke.brush
        state.pendingShapePageIndex = stroke.pageIndex
        pendingShapeStrokes.add(stroke)
        pendingShapeBranchIds[stroke.id] = branchId
        synchronized(drawingData.lock) { drawingData.strokes.add(stroke) }
        historyRedrawScheduler.requestRedraw(
            reason = "shape-queued-stroke",
            invalidationScope = HistoryInvalidationScope.handoffStrokeAdded(stroke),
        )

        val immediate = when (currentMode) {
            ShapeToolMode.ARROW -> false
            ShapeToolMode.AUTO -> ShapeRecognizer.isClearlyClosed(stroke.points)
            else -> true
        }
        debug("stroke_queued") { "strokeId=${stroke.id} mode=$currentMode regular=$currentRegular immediate=$immediate pending=${pendingShapeStrokes.size}" }
        if (immediate) {
            flush("stroke-finished")
        } else {
            val delayMillis = if (currentMode == ShapeToolMode.ARROW && pendingShapeStrokes.size == 1) {
                ARROW_FIRST_STROKE_IDLE_MS
            } else {
                MULTI_STROKE_IDLE_MS
            }
            scheduleRecognition(delayMillis)
        }
    }

    private fun buildRecognizedStroke(
        source: Stroke,
        accepted: ShapeRecognitionOutcome.Accepted,
    ): Stroke? = strokeManager.buildStrokeFromPoints(
        // The raw realtime stroke has already been rendered under source.id. Reusing that ID
        // for different geometry is treated as an already-rendered stroke by the incremental
        // history/handoff pipeline, so the recognized replacement disappears after cleanup.
        strokeId = strokeManager.allocateStrokeId(),
        // Persist a dedicated brush mode so recognized geometry keeps sharp joins after a
        // note is reloaded instead of being rebuilt with the rounded handwriting tip.
        brush = source.brush.copy(type = ToolType.PEN, penMode = PenMode.SHARP_SHAPE),
        points = accepted.points,
        pageIndex = source.pageIndex,
        strokeUnitLengthCm = source.strokeUnitLengthCm,
        coordinateSpace = source.coordinateSpace,
    )?.copy(pageId = source.pageId)

    private fun isSpatiallyRelated(existing: List<Stroke>, incoming: Stroke): Boolean {
        val existingBounds = existing.mapNotNull { it.bounds }
        val next = incoming.bounds ?: return false
        if (existingBounds.isEmpty()) return false
        val left = existingBounds.minOf { it.left }
        val top = existingBounds.minOf { it.top }
        val right = existingBounds.maxOf { it.right }
        val bottom = existingBounds.maxOf { it.bottom }
        val dx = max(0f, max(left - next.right, next.left - right))
        val dy = max(0f, max(top - next.bottom, next.top - bottom))
        val diagonal = max(hypot(right - left, bottom - top), hypot(next.width(), next.height())).coerceAtLeast(1f)
        return hypot(dx, dy) <= diagonal * 0.75f + incoming.brush.size * 4f
    }

    private fun clearPendingContext() {
        state.pendingShapeMode = null
        state.pendingShapeRegularEnabled = null
        state.pendingShapeBrush = null
        state.pendingShapePageIndex = null
    }

    private fun isSynchronousFlushReason(reason: String): Boolean =
        reason == "undo" || reason == "redo" || reason == "dispose" || reason.startsWith("lifecycle-")

    private fun commitAllCapturedInkAsRaw() {
        state.pendingShapeRecognitionJob?.cancel()
        state.pendingShapeRecognitionJob = null
        val batches = mutableListOf<Pair<List<Stroke>, String>>()
        if (pendingShapeStrokes.isNotEmpty()) {
            val pending = pendingShapeStrokes.toList()
            val branchId = pendingShapeBranchIds[pending.first().id]
            if (branchId != null) batches += pending to branchId
        }
        activeRecognitions.values.forEach { active ->
            active.job.cancel()
            batches += active.strokes to active.branchId
        }
        activeRecognitions.clear()
        pendingShapeStrokes.clear()
        pendingShapeBranchIds.clear()
        clearPendingContext()

        batches.groupBy { it.second }.forEach { (branchId, branchBatches) ->
            val strokes = branchBatches.flatMap { it.first }.distinctBy(Stroke::id)
            debug("commit_all_raw") { "branch=$branchId strokes=${strokes.size}" }
            synchronized(drawingData.lock) { historyController.removeStrokesById(strokes) }
            historyRedrawScheduler.recordInvalidation(HistoryInvalidationScope.strokesRemoved(strokes))
            commitFinishedStrokes(
                strokes.map { source -> source.copy(brush = source.brush.copy(type = ToolType.PEN)) },
                branchId,
            )
        }
    }

    private fun recordShapeDebugSession(
        recognitionId: Long,
        reason: String,
        options: ShapeRecognitionOptions,
        inputStrokes: List<Stroke>,
        outcome: ShapeRecognitionOutcome,
        outputStroke: Stroke?,
        recognitionDurationMs: Float,
    ) {
        val fileStore = noteContentFileStoreProvider()
        if (fileStore == null) {
            debug("debug_record_skipped") { "recognitionId=$recognitionId reason=no_file_store" }
            return
        }
        if (!ShapeDebugRecorder.isEnabled(fileStore)) return
        shapeRecognitionScope.launch(Dispatchers.IO) {
            runCatching {
                ShapeDebugRecorder.appendSession(
                    noteId,
                    fileStore,
                    recognitionId,
                    reason,
                    options,
                    inputStrokes,
                    outcome,
                    outputStroke,
                    recognitionDurationMs,
                )
            }.onFailure { throwable ->
                android.util.Log.w(ShapeDebugRecorder.LOG_TAG, "event=debug_record_failed noteId=$noteId recognitionId=$recognitionId reason=$reason", throwable)
            }
        }
    }

    private inline fun debug(event: String, crossinline details: () -> String = { "" }) {
        ShapeDebugRecorder.log(event) { "noteId=$noteId ${details()}" }
    }
}
