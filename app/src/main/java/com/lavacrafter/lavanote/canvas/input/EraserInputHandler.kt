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
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.geometry.PageGeometry
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.manager.StrokePredictionSession
import com.lavacrafter.notes.manager.Stroke
import java.util.concurrent.atomic.AtomicInteger

internal class EraserInputHandler(
    private val state: CanvasUiState,
    private val eraseStrokesAt: (Float, Float, Float, Int) -> List<Stroke>,
    private val eraserSizeProvider: () -> Float,
    private val onActivePredictionSessionChanged: (StrokePredictionSession?) -> Unit,
    private val onCursorPositionChanged: (Offset?) -> Unit,
    private val onIsEraserActiveChanged: (Boolean) -> Unit,
    private val onActivePointerIdChanged: (Int) -> Unit,
    private val onActiveStrokePageIndexChanged: (Int?) -> Unit,
    private val onActiveStrokePageBoundsChanged: (RectF?) -> Unit,
    private val onActiveStrokeEventToDocumentMatrixChanged: (Matrix?) -> Unit,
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
        onActivePredictionSessionChanged(null)
        if (isEraserActive) {
            when (event.actionMasked) {
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                    onCursorPositionChanged(null)
                    onIsEraserActiveChanged(false)
                }
                else -> {
                    val rawIdx = if (activePointerId != -1) rawEvent.findPointerIndex(activePointerId).takeIf { it != -1 } ?: rawEvent.actionIndex else rawEvent.actionIndex
                    if (rawIdx != -1) onCursorPositionChanged(Offset(documentEvent.getX(rawIdx), documentEvent.getY(rawIdx)))
                    onIsEraserActiveChanged(true)
                }
            }
        } else {
            onCursorPositionChanged(null)
            onIsEraserActiveChanged(false)
        }
    }

    fun handleDown(
        actionIndex: Int,
        pointerId: Int,
        eventToDocumentMatrix: Matrix,
        currentScale: Float,
        pageGeometry: PageGeometry?,
        documentEvent: MotionEvent,
    ): Boolean {
        val resolvedPageGeometry = pageGeometry ?: run { documentEvent.recycle(); return false }
        onActivePointerIdChanged(pointerId)
        onActiveStrokeEventToDocumentMatrixChanged(Matrix().apply { set(eventToDocumentMatrix) })
        onActiveStrokePageIndexChanged(resolvedPageGeometry.pageIndex)
        onActiveStrokePageBoundsChanged(RectF(resolvedPageGeometry.visualPageRect))
        val removedStrokes = eraseStrokesAt(
            documentEvent.getX(actionIndex),
            documentEvent.getY(actionIndex),
            EraserRadius.documentRadius(eraserSizeProvider(), currentScale),
            resolvedPageGeometry.pageIndex,
        )
        if (removedStrokes.isNotEmpty()) {
            val removedIds = removedStrokes.map { it.id }
            val branchId = currentBranchIdProvider()
            persistChanges("appendRemoveMany noteId=$noteId ids=${removedIds.size}") {
                contentRepository.appendRemoveMany(noteId, branchId, removedIds)
                recordPendingOperation()
                if (pendingOperationCount.get() >= 50) compactNow()
            }
        }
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
        if (removedStrokes.isNotEmpty()) {
            val removedIds = removedStrokes.map { it.id }
            val branchId = currentBranchIdProvider()
            persistChanges("appendRemoveMany noteId=$noteId ids=${removedIds.size}") {
                contentRepository.appendRemoveMany(noteId, branchId, removedIds)
                recordPendingOperation()
                if (pendingOperationCount.get() >= 50) compactNow()
            }
        }
        return true
    }
}
