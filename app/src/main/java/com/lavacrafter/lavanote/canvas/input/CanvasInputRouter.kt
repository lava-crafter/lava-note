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

import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.selection.SelectionSessionController
import kotlin.math.sqrt

internal class CanvasInputRouter(
    private val state: CanvasUiState,
    private val selectionSessionController: SelectionSessionController,
) {
    fun isStylusLikeToolType(toolType: Int): Boolean {
        return toolType == MotionEvent.TOOL_TYPE_STYLUS ||
            toolType == MotionEvent.TOOL_TYPE_ERASER ||
            toolType == MotionEvent.TOOL_TYPE_MOUSE
    }

    fun touchNavigationPoints(event: MotionEvent, excludeActionIndex: Boolean = false): List<Offset> {
        val points = ArrayList<Offset>(event.pointerCount)
        for (index in 0 until event.pointerCount) {
            if (excludeActionIndex && index == event.actionIndex) {
                continue
            }
            val toolType = event.getToolType(index)
            if (toolType == MotionEvent.TOOL_TYPE_FINGER || toolType == MotionEvent.TOOL_TYPE_UNKNOWN) {
                points += Offset(event.getX(index), event.getY(index))
            }
        }
        return points
    }

    fun updateTouchNavigationTracking(points: List<Offset>) {
        if (points.isEmpty()) {
            state.touchNavigationActive = false
            state.touchNavigationCentroid = null
            state.touchNavigationSpan = null
            state.touchNavigationPointerCount = 0
            return
        }

        val centroid = Offset(
            x = points.sumOf { it.x.toDouble() }.toFloat() / points.size,
            y = points.sumOf { it.y.toDouble() }.toFloat() / points.size,
        )
        val span = if (points.size >= 2) {
            val averageSquaredDistance = points.sumOf { point ->
                val dx = (point.x - centroid.x).toDouble()
                val dy = (point.y - centroid.y).toDouble()
                dx * dx + dy * dy
            } / points.size
            sqrt(averageSquaredDistance).toFloat()
        } else {
            null
        }

        state.touchNavigationActive = true
        state.touchNavigationCentroid = centroid
        state.touchNavigationSpan = span
        state.touchNavigationPointerCount = points.size
    }

    fun isAllowedLassoInput(
        event: MotionEvent,
        pointerIndex: Int,
        selectedToolIsLasso: Boolean,
        palmRejectionEnabled: Boolean,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
    ): Boolean {
        return selectionSessionController.isAllowedLassoInput(
            event = event,
            pointerIndex = pointerIndex,
            selectedToolIsLasso = selectedToolIsLasso,
            palmRejectionEnabled = palmRejectionEnabled,
            isSamsungSpenLike = isSamsungSpenLike,
        )
    }

    fun handleLassoTouchEvent(
        event: MotionEvent,
        activePointerId: Int,
        selectedToolIsLasso: Boolean,
        palmRejectionEnabled: Boolean,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
        currentScale: Float,
        screenToDocument: (Offset) -> Offset,
        resolvePageIndexForPoint: (Offset) -> Int?,
        hitSelectionHandle: (Offset, com.lavacrafter.notes.SelectionBounds, com.lavacrafter.notes.SelectionTransform, Float, Float, Float, Float) -> com.lavacrafter.notes.SelectionHandle,
        hitImageObject: (Offset) -> com.lavacrafter.notes.data.ImageObjectData?,
        onRequestDisallowIntercept: (Boolean) -> Unit,
        onSetActivePointerId: (Int) -> Unit,
        onBeginSelectionMoveOrTransform: (com.lavacrafter.notes.SelectionHandle, Offset) -> Unit,
        onSelectImageObject: (com.lavacrafter.notes.data.ImageObjectData) -> Unit,
        onBeginNewLasso: (Offset, Int) -> Unit,
        onTransformingMove: (Offset) -> Unit,
        onFinalizeLassoSelection: () -> Unit,
        onCommitSelectionTransform: () -> Unit,
        onClearSelectionUi: () -> Unit,
        onCancelSelectionTransform: () -> Unit,
        onClearActiveLassoPageIndex: () -> Unit,
        selectionHandleTouchRadiusPx: Float,
    ): Boolean {
        return selectionSessionController.handleLassoTouchEvent(
            event = event,
            activePointerId = activePointerId,
            selectedToolIsLasso = selectedToolIsLasso,
            palmRejectionEnabled = palmRejectionEnabled,
            isSamsungSpenLike = isSamsungSpenLike,
            currentScale = currentScale,
            screenToDocument = screenToDocument,
            resolvePageIndexForPoint = resolvePageIndexForPoint,
            hitSelectionHandle = hitSelectionHandle,
            hitImageObject = hitImageObject,
            onRequestDisallowIntercept = onRequestDisallowIntercept,
            onSetActivePointerId = onSetActivePointerId,
            onBeginSelectionMoveOrTransform = onBeginSelectionMoveOrTransform,
            onSelectImageObject = onSelectImageObject,
            onBeginNewLasso = onBeginNewLasso,
            onTransformingMove = onTransformingMove,
            onFinalizeLassoSelection = onFinalizeLassoSelection,
            onCommitSelectionTransform = onCommitSelectionTransform,
            onClearSelectionUi = onClearSelectionUi,
            onCancelSelectionTransform = onCancelSelectionTransform,
            onClearActiveLassoPageIndex = onClearActiveLassoPageIndex,
            selectionHandleTouchRadiusPx = selectionHandleTouchRadiusPx,
        )
    }

    fun applyTouchNavigationGesture(
        event: MotionEvent,
        currentScale: Float,
        minCanvasScale: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        normalizeViewportOffsets: (Float, Float, Float, Float, Float) -> Offset,
        setScale: (Float) -> Unit,
        setOffsets: (Float, Float) -> Unit,
    ): Boolean {
        val points = touchNavigationPoints(event)
        if (points.isEmpty()) {
            updateTouchNavigationTracking(emptyList())
            return false
        }

        val centroid = Offset(
            x = points.sumOf { it.x.toDouble() }.toFloat() / points.size,
            y = points.sumOf { it.y.toDouble() }.toFloat() / points.size,
        )
        val pan = state.touchNavigationCentroid?.let { previousCentroid ->
            Offset(centroid.x - previousCentroid.x, centroid.y - previousCentroid.y)
        } ?: Offset.Zero
        val span = if (points.size >= 2) {
            val averageSquaredDistance = points.sumOf { point ->
                val dx = (point.x - centroid.x).toDouble()
                val dy = (point.y - centroid.y).toDouble()
                dx * dx + dy * dy
            } / points.size
            sqrt(averageSquaredDistance).toFloat()
        } else {
            null
        }
        val zoom = if (points.size >= 2 && state.touchNavigationPointerCount >= 2) {
            val previousSpan = state.touchNavigationSpan
            if (previousSpan != null && previousSpan > 0f && span != null && span > 0f) {
                span / previousSpan
            } else {
                1f
            }
        } else {
            1f
        }

        if (zoom != 1f || pan != Offset.Zero) {
            val nextScale = (currentScale * zoom).coerceIn(minCanvasScale, 10f)
            val scaleRatio = nextScale / currentScale
            val proposedOffsetX = (state.offsetX + pan.x - centroid.x) * scaleRatio + centroid.x
            val proposedOffsetY = (state.offsetY + pan.y - centroid.y) * scaleRatio + centroid.y
            val normalizedOffsets = normalizeViewportOffsets(
                proposedOffsetX,
                proposedOffsetY,
                nextScale,
                viewportWidth,
                viewportHeight,
            )
            setScale(nextScale)
            setOffsets(normalizedOffsets.x, normalizedOffsets.y)
        }

        updateTouchNavigationTracking(points)
        return true
    }
}
