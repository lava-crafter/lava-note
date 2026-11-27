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
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.canvas.geometry.PageGeometry
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.performance.MeasurementTrace

internal class CanvasEraserController(
    private val state: StrokeInputState,
    /** Erases what lies within the radius of the segment from the first point to the second, on the page. */
    private val eraseStrokesAlong: (from: Offset, to: Offset, radius: Float, pageIndex: Int) -> List<Stroke>,
    private val eraserSizeProvider: () -> Float,
    private val historyRedrawScheduler: HistoryRedrawScheduler,
    private val currentBranchIdProvider: () -> String,
    private val persistRemovedStrokeIds: (String, List<Int>) -> Unit,
    private val discardErasedStrokeHandoffs: (Set<Int>) -> Unit = {},
    /** A gesture (DOWN to UP or CANCEL) is one undo step, Phase 8C record §3.6. */
    private val onEraseGestureStarted: () -> Unit = {},
    private val onEraseGestureEnded: () -> Unit = {},
) {
    /** The last point hit-tested in this gesture; the next MOVE sweeps from it (Phase 10 W4). */
    private var lastSweepPoint: Offset? = null

    fun handleDown(
        pointerId: Int,
        eventToDocumentMatrix: Matrix,
        currentScale: Float,
        pageGeometry: PageGeometry,
        documentPoint: Offset,
    ): Boolean {
        state.activePredictionSession = null
        state.activePointerId = pointerId
        state.activeStrokeEventToDocumentMatrix = Matrix().apply { set(eventToDocumentMatrix) }
        state.activeStrokePageIndex = pageGeometry.pageIndex
        state.activeStrokePageBounds = RectF(pageGeometry.visualPageRect)
        state.activeStrokeInputBounds = RectF(pageGeometry.inputAcceptRect)
        updateCursor(documentPoint)
        lastSweepPoint = documentPoint
        onEraseGestureStarted()
        val removedStrokes = MeasurementTrace.section("p8c:eraser-down") {
            MeasurementTrace.section("p8b:eraser-hit-test") {
                eraseStrokesAlong(
                    documentPoint,
                    documentPoint,
                    EraserRadius.documentRadius(eraserSizeProvider(), currentScale),
                    pageGeometry.pageIndex,
                )
            }
        }
        handleRemovedStrokes(removedStrokes)
        return true
    }

    fun handleMove(
        eraserPageIndex: Int,
        currentScale: Float,
        documentPoint: Offset,
    ): Boolean {
        updateCursor(documentPoint)
        val from = lastSweepPoint ?: documentPoint
        lastSweepPoint = documentPoint
        val removedStrokes = MeasurementTrace.section("p8c:eraser-move") {
            MeasurementTrace.section("p8b:eraser-hit-test") {
                eraseStrokesAlong(
                    from,
                    documentPoint,
                    EraserRadius.documentRadius(eraserSizeProvider(), currentScale),
                    eraserPageIndex,
                )
            }
        }
        handleRemovedStrokes(removedStrokes)
        return true
    }

    /**
     * A MOVE outside the page's input area was dropped. The next accepted MOVE hit-tests only its own point: sweeping
     * from the last point before the pen left would erase along a line it never crossed (PR #162 review).
     */
    fun breakSweep() {
        lastSweepPoint = null
    }

    fun handleUpOrCancel() {
        onEraseGestureEnded()
        clearActiveEraserState()
    }

    private fun clearCursorState() {
        state.cursorPosition = null
        state.isEraserActive = false
    }

    private fun updateCursor(documentPoint: Offset) {
        state.cursorPosition = documentPoint
        state.isEraserActive = true
    }

    private fun clearActiveEraserState() {
        lastSweepPoint = null
        state.activePointerId = -1
        state.activeStrokePageIndex = null
        state.activeStrokePageBounds = null
        state.activeStrokeInputBounds = null
        state.activeStrokeEventToDocumentMatrix = null
        state.activePredictionSession = null

        clearCursorState()
    }

    private fun handleRemovedStrokes(removedStrokes: List<Stroke>) {
        if (removedStrokes.isEmpty()) {
            return
        }
        MeasurementTrace.section("p8b:eraser-discard-handoffs") {
            discardErasedStrokeHandoffs(removedStrokes.mapTo(linkedSetOf()) { it.id })
        }
        MeasurementTrace.section("p8b:eraser-flush") {
            historyRedrawScheduler.flushNow(
                reason = "strokes-erased",
                invalidationScope = HistoryInvalidationScope.strokesRemoved(removedStrokes),
            )
        }
        MeasurementTrace.section("p8b:eraser-persist") { persistRemovedStrokes(removedStrokes) }
    }

    private fun persistRemovedStrokes(removedStrokes: List<Stroke>) {
        val removedIds = removedStrokes.map { it.id }
        persistRemovedStrokeIds(currentBranchIdProvider(), removedIds)
    }
}
