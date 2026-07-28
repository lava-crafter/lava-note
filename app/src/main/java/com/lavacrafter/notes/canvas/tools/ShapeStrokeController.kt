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
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.shape.RecognizedShapeType
import com.lavacrafter.notes.shape.ShapeDebugRecorder
import com.lavacrafter.notes.shape.ShapeRecognizer
import com.lavacrafter.notes.shape.ShapeToolMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val SHAPE_RECOGNITION_IDLE_MS = 2_000L

internal data class RegularizedShapeStroke(
    val recognizedType: RecognizedShapeType,
    val stroke: Stroke,
)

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
    private val noteContentFileStoreProvider: () -> NoteContentFileStore?,
    private val commitFinishedStroke: (Stroke, String) -> Unit,
) {
    fun regularizeShapeStrokes(strokes: List<Stroke>, mode: ShapeToolMode): RegularizedShapeStroke? {
        val firstStroke = strokes.firstOrNull() ?: return null
        if (firstStroke.brush.type != ToolType.SHAPES) {
            return null
        }
        val result = ShapeRecognizer.recognizeStrokes(strokes.map { it.points }, mode)
        val regularizedStroke = strokeManager.buildStrokeFromPoints(
            strokeId = firstStroke.id,
            brush = firstStroke.brush.copy(type = ToolType.PEN),
            points = result.points,
            pageIndex = firstStroke.pageIndex,
            strokeUnitLengthCm = firstStroke.strokeUnitLengthCm,
            coordinateSpace = firstStroke.coordinateSpace,
        ) ?: firstStroke.copy(brush = firstStroke.brush.copy(type = ToolType.PEN), points = result.points)
        return RegularizedShapeStroke(
            recognizedType = result.type,
            stroke = regularizedStroke,
        )
    }

    fun flush(reason: String = "manual") {
        if (pendingShapeStrokes.isEmpty()) {
            state.pendingShapeRecognitionJob?.cancel()
            state.pendingShapeRecognitionJob = null
            return
        }

        val strokesToRecognize = pendingShapeStrokes.toList()
        val capturedBranchId = pendingShapeBranchIds[strokesToRecognize.first().id]
            ?: return
        val mode = state.pendingShapeMode ?: selectedShapeModeProvider()
        state.pendingShapeRecognitionJob?.cancel()
        state.pendingShapeRecognitionJob = null
        pendingShapeStrokes.clear()
        strokesToRecognize.forEach { pendingShapeBranchIds.remove(it.id) }
        state.pendingShapeMode = null
        state.pendingShapeBrush = null
        state.pendingShapePageIndex = null

        synchronized(drawingData.lock) {
            historyController.removeStrokesById(strokesToRecognize)
        }
        val recognition = regularizeShapeStrokes(strokesToRecognize, mode)
        val recognizedStroke = recognition?.stroke
        recordShapeDebugSession(
            reason = reason,
            mode = mode,
            inputStrokes = strokesToRecognize,
            recognizedType = recognition?.recognizedType,
            outputStroke = recognizedStroke,
        )
        if (recognizedStroke != null) {
            historyRedrawScheduler.requestRedraw(
                reason = "shape-source-strokes-removed",
                invalidationScope = HistoryInvalidationScope.strokesRemoved(strokesToRecognize),
            )
            commitFinishedStroke(recognizedStroke, capturedBranchId)
        } else {
            historyRedrawScheduler.requestRedraw(
                reason = "shape-recognition-failed",
                invalidationScope = HistoryInvalidationScope.strokesRemoved(strokesToRecognize),
            )
        }
    }

    fun scheduleRecognition() {
        state.pendingShapeRecognitionJob?.cancel()
        state.pendingShapeRecognitionJob = shapeRecognitionScope.launch {
            delay(SHAPE_RECOGNITION_IDLE_MS)
            flush("idle")
        }
    }

    fun queueStroke(stroke: Stroke, branchId: String) {
        if (stroke.brush.type != ToolType.SHAPES) {
            commitFinishedStroke(stroke, branchId)
            return
        }
        if (
            pendingShapeStrokes.isNotEmpty() &&
            (
                state.pendingShapeMode != selectedShapeModeProvider() ||
                    state.pendingShapeBrush != stroke.brush ||
                    state.pendingShapePageIndex != stroke.pageIndex ||
                    pendingShapeBranchIds[pendingShapeStrokes.first().id] != branchId
            )
        ) {
            flush("shape-context-changed")
        }

        state.pendingShapeMode = selectedShapeModeProvider()
        state.pendingShapeBrush = stroke.brush
        state.pendingShapePageIndex = stroke.pageIndex
        pendingShapeStrokes.add(stroke)
        pendingShapeBranchIds[stroke.id] = branchId
        synchronized(drawingData.lock) {
            drawingData.strokes.add(stroke)
        }
        historyRedrawScheduler.requestRedraw(
            reason = "shape-queued-stroke",
            invalidationScope = HistoryInvalidationScope.strokeAdded(stroke),
        )
        scheduleRecognition()
    }

    private fun recordShapeDebugSession(
        reason: String,
        mode: ShapeToolMode,
        inputStrokes: List<Stroke>,
        recognizedType: RecognizedShapeType?,
        outputStroke: Stroke?,
    ) {
        val fileStore = noteContentFileStoreProvider() ?: return
        if (!ShapeDebugRecorder.isEnabled(fileStore)) {
            return
        }
        shapeRecognitionScope.launch(Dispatchers.IO) {
            runCatching {
                ShapeDebugRecorder.appendSession(
                    noteId = noteId,
                    fileStore = fileStore,
                    reason = reason,
                    mode = mode,
                    inputStrokes = inputStrokes,
                    recognizedType = recognizedType,
                    outputStroke = outputStroke,
                )
            }.onFailure { throwable ->
                android.util.Log.w("CanvasScreen", "recordShapeDebugSession failed noteId=$noteId reason=$reason", throwable)
            }
        }
    }
}
