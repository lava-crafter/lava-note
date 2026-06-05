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
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.manager.Stroke
import java.util.concurrent.atomic.AtomicInteger

internal class CanvasEraserController(
    private val state: StrokeInputState,
    private val eraseStrokesAt: (Float, Float, Float, Int) -> List<Stroke>,
    private val eraserSizeProvider: () -> Float,
    private val historyRedrawScheduler: HistoryRedrawScheduler,
    private val persistChanges: (String, suspend () -> Unit) -> kotlinx.coroutines.Job,
    private val recordPendingOperation: () -> Unit,
    private val compactNow: () -> kotlinx.coroutines.Job?,
    private val currentBranchIdProvider: () -> String,
    private val noteId: Long,
    private val contentRepository: DocumentSource,
    private val pendingOperationCount: AtomicInteger,
) {
    fun updateCursorState(
        event: MotionEvent,
        rawEvent: MotionEvent,
        activePointerId: Int,
        documentEvent: MotionEvent,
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
                val rawIdx = if (activePointerId != -1) rawEvent.findPointerIndex(activePointerId).takeIf { it != -1 } ?: rawEvent.actionIndex else rawEvent.actionIndex
                if (rawIdx != -1) state.cursorPosition = Offset(documentEvent.getX(rawIdx), documentEvent.getY(rawIdx))
                state.isEraserActive = true
            }
        }
    }

    fun handleDown(
        actionIndex: Int,
        pointerId: Int,
        eventToDocumentMatrix: Matrix,
        currentScale: Float,
        pageGeometry: PageGeometry,
        documentEvent: MotionEvent,
    ): Boolean {
        state.activePointerId = pointerId
        state.activeStrokeEventToDocumentMatrix = Matrix().apply { set(eventToDocumentMatrix) }
        state.activeStrokePageIndex = pageGeometry.pageIndex
        state.activeStrokePageBounds = RectF(pageGeometry.visualPageRect)
        state.activeStrokeInputBounds = RectF(pageGeometry.inputAcceptRect)
        val removedStrokes = eraseStrokesAt(
            documentEvent.getX(actionIndex),
            documentEvent.getY(actionIndex),
            EraserRadius.documentRadius(eraserSizeProvider(), currentScale),
            pageGeometry.pageIndex,
        )
        handleRemovedStrokes(removedStrokes)
        return true
    }

    fun handleMove(
        pointerIndex: Int,
        eraserPageIndex: Int,
        currentScale: Float,
        documentEvent: MotionEvent,
    ): Boolean {
        val removedStrokes = eraseStrokesAt(
            documentEvent.getX(pointerIndex),
            documentEvent.getY(pointerIndex),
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
        val branchId = currentBranchIdProvider()
        persistChanges("appendRemoveMany noteId=$noteId ids=${removedIds.size}") {
            contentRepository.appendRemoveMany(noteId, branchId, removedIds)
            recordPendingOperation()
            if (pendingOperationCount.get() >= 50) compactNow()
        }
    }
}
