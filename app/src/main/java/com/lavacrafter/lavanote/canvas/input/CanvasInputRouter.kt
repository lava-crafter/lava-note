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

internal class CanvasInputRouter(
    private val state: CanvasUiState,
    private val selectionSessionController: SelectionSessionController,
) {
    private val touchNavigationHandler = TouchNavigationHandler(state)
    private val lassoInputHandler = LassoInputHandler(selectionSessionController)

    fun isStylusLikeToolType(toolType: Int): Boolean {
        return toolType == MotionEvent.TOOL_TYPE_STYLUS ||
            toolType == MotionEvent.TOOL_TYPE_ERASER ||
            toolType == MotionEvent.TOOL_TYPE_MOUSE
    }

    fun touchNavigationPoints(event: MotionEvent, excludeActionIndex: Boolean = false): List<Offset> {
        return touchNavigationHandler.touchNavigationPoints(event, excludeActionIndex)
    }

    fun updateTouchNavigationTracking(points: List<Offset>) {
        touchNavigationHandler.updateTouchNavigationTracking(points)
    }

    fun isAllowedLassoInput(
        event: MotionEvent,
        pointerIndex: Int,
        selectedToolIsLasso: Boolean,
        palmRejectionEnabled: Boolean,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
    ): Boolean {
        return lassoInputHandler.isAllowedLassoInput(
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
        return lassoInputHandler.handleLassoTouchEvent(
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
        return touchNavigationHandler.applyTouchNavigationGesture(
            event = event,
            currentScale = currentScale,
            minCanvasScale = minCanvasScale,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            normalizeViewportOffsets = normalizeViewportOffsets,
            setScale = setScale,
            setOffsets = setOffsets,
        )
    }
}
