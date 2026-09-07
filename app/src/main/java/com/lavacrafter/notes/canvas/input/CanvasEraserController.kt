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
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.canvas.geometry.PageGeometry
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.manager.Stroke

internal class CanvasEraserController(
    private val state: StrokeInputState,
    private val eraseStrokesAt: (Float, Float, Float, Int) -> List<Stroke>,
    private val eraserSizeProvider: () -> Float,
    private val historyRedrawScheduler: HistoryRedrawScheduler,
    private val currentBranchIdProvider: () -> String,
    private val persistRemovedStrokeIds: (String, List<Int>) -> Unit,
) {
    fun updateCursorState(
        event: MotionEvent,
        documentPoint: Offset?,
        isEraserActive: Boolean,
    ) {
        if (!isEraserActive) {
            clearCursorState()
            return
        }

        state.activePredictionSession = null
        when (event.actionMasked) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                clearActiveEraserState()
            }
            else -> {
                if (documentPoint != null) state.cursorPosition = documentPoint
                state.isEraserActive = true
            }
        }
    }

    fun handleDown(
        pointerId: Int,
        eventToDocumentMatrix: Matrix,
        currentScale: Float,
        pageGeometry: PageGeometry,
        documentPoint: Offset,
    ): Boolean {
        state.activePointerId = pointerId
        state.activeStrokeEventToDocumentMatrix = Matrix().apply { set(eventToDocumentMatrix) }
        state.activeStrokePageIndex = pageGeometry.pageIndex
        state.activeStrokePageBounds = RectF(pageGeometry.visualPageRect)
        state.activeStrokeInputBounds = RectF(pageGeometry.inputAcceptRect)
        val removedStrokes = eraseStrokesAt(
            documentPoint.x,
            documentPoint.y,
            EraserRadius.documentRadius(eraserSizeProvider(), currentScale),
            pageGeometry.pageIndex,
        )
        handleRemovedStrokes(removedStrokes)
        return true
    }

    fun handleMove(
        eraserPageIndex: Int,
        currentScale: Float,
        documentPoint: Offset,
    ): Boolean {
        val removedStrokes = eraseStrokesAt(
            documentPoint.x,
            documentPoint.y,
            EraserRadius.documentRadius(eraserSizeProvider(), currentScale),
            eraserPageIndex,
        )
        handleRemovedStrokes(removedStrokes)
        return true
    }

    fun handleUpOrCancel() {
        clearActiveEraserState()
    }

    private fun clearCursorState() {
        state.cursorPosition = null
        state.isEraserActive = false
    }

    private fun clearActiveEraserState() {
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
        historyRedrawScheduler.flushNow(
            reason = "strokes-erased",
            invalidationScope = HistoryInvalidationScope.strokesRemoved(removedStrokes),
        )
        persistRemovedStrokes(removedStrokes)
    }

    private fun persistRemovedStrokes(removedStrokes: List<Stroke>) {
        val removedIds = removedStrokes.map { it.id }
        persistRemovedStrokeIds(currentBranchIdProvider(), removedIds)
    }
}
