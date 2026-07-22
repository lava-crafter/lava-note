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
import com.lavacrafter.notes.SelectionBounds
import com.lavacrafter.notes.SelectionHandle
import com.lavacrafter.notes.SelectionTransform
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.selection.SelectionSessionController
import com.lavacrafter.notes.canvas.viewport.PreciseViewportPosition
import com.lavacrafter.notes.data.ImageObjectData

internal data class CanvasSelectionOverlayInput(
    val event: MotionEvent,
    val activePointerId: Int,
    val selectedToolIsLasso: Boolean,
    val palmRejectionEnabled: Boolean,
    val isSamsungSpenLike: (MotionEvent) -> Boolean,
    val currentScale: Float,
    val screenToDocument: (Offset) -> Offset,
    val resolvePageIndexForPoint: (Offset) -> Int?,
    val hitSelectionHandle: (Offset, SelectionBounds, SelectionTransform, Float, Float, Float, Float) -> SelectionHandle,
    val hitImageObject: (Offset) -> ImageObjectData?,
    val onRequestDisallowIntercept: (Boolean) -> Unit,
    val onSetActivePointerId: (Int) -> Unit,
    val onBeginSelectionMoveOrTransform: (SelectionHandle, Offset) -> Unit,
    val onSelectImageObject: (ImageObjectData) -> Unit,
    val onBeginNewLasso: (Offset, Int) -> Unit,
    val onAppendLassoPoint: (Offset) -> Unit,
    val onTransformingMove: (Offset) -> Unit,
    val onFinalizeLassoSelection: () -> Unit,
    val onCommitSelectionTransform: () -> Unit,
    val onClearSelectionUi: () -> Unit,
    val onCancelSelectionTransform: () -> Unit,
    val onClearActiveLassoPageIndex: () -> Unit,
    val selectionHandleTouchRadiusPx: Float,
    val onSelectionOverlayRawEvent: (MotionEvent) -> Unit = {},
)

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
        onAppendLassoPoint: (Offset) -> Unit,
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
            onAppendLassoPoint = onAppendLassoPoint,
            onTransformingMove = onTransformingMove,
            onFinalizeLassoSelection = onFinalizeLassoSelection,
            onCommitSelectionTransform = onCommitSelectionTransform,
            onClearSelectionUi = onClearSelectionUi,
            onCancelSelectionTransform = onCancelSelectionTransform,
            onClearActiveLassoPageIndex = onClearActiveLassoPageIndex,
            selectionHandleTouchRadiusPx = selectionHandleTouchRadiusPx,
        )
    }

    fun handleSelectionOverlayInput(input: CanvasSelectionOverlayInput): Boolean {
        val pointerIndex = when (input.event.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (input.activePointerId != -1) input.event.findPointerIndex(input.activePointerId) else input.event.actionIndex
            else -> input.event.actionIndex
        }
        if (!isAllowedLassoInput(
                event = input.event,
                pointerIndex = pointerIndex,
                selectedToolIsLasso = input.selectedToolIsLasso,
                palmRejectionEnabled = input.palmRejectionEnabled,
                isSamsungSpenLike = input.isSamsungSpenLike,
            )
        ) {
            return false
        }
        input.onSelectionOverlayRawEvent(input.event)
        return handleLassoTouchEvent(
            event = input.event,
            activePointerId = input.activePointerId,
            selectedToolIsLasso = input.selectedToolIsLasso,
            palmRejectionEnabled = input.palmRejectionEnabled,
            isSamsungSpenLike = input.isSamsungSpenLike,
            currentScale = input.currentScale,
            screenToDocument = input.screenToDocument,
            resolvePageIndexForPoint = input.resolvePageIndexForPoint,
            hitSelectionHandle = input.hitSelectionHandle,
            hitImageObject = input.hitImageObject,
            onRequestDisallowIntercept = input.onRequestDisallowIntercept,
            onSetActivePointerId = input.onSetActivePointerId,
            onBeginSelectionMoveOrTransform = input.onBeginSelectionMoveOrTransform,
            onSelectImageObject = input.onSelectImageObject,
            onBeginNewLasso = input.onBeginNewLasso,
            onAppendLassoPoint = input.onAppendLassoPoint,
            onTransformingMove = input.onTransformingMove,
            onFinalizeLassoSelection = input.onFinalizeLassoSelection,
            onCommitSelectionTransform = input.onCommitSelectionTransform,
            onClearSelectionUi = input.onClearSelectionUi,
            onCancelSelectionTransform = input.onCancelSelectionTransform,
            onClearActiveLassoPageIndex = input.onClearActiveLassoPageIndex,
            selectionHandleTouchRadiusPx = input.selectionHandleTouchRadiusPx,
        )
    }

    fun handleSelectionOverlayTouchEvent(
        event: MotionEvent,
        activePointerId: Int,
        selectedToolIsLasso: Boolean,
        palmRejectionEnabled: Boolean,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
        currentScale: Float,
        screenToDocument: (Offset) -> Offset,
        resolvePageIndexForPoint: (Offset) -> Int?,
        hitSelectionHandle: (Offset, SelectionBounds, SelectionTransform, Float, Float, Float, Float) -> SelectionHandle,
        hitImageObject: (Offset) -> ImageObjectData?,
        onRequestDisallowIntercept: (Boolean) -> Unit,
        onSetActivePointerId: (Int) -> Unit,
        onBeginSelectionMoveOrTransform: (SelectionHandle, Offset) -> Unit,
        onSelectImageObject: (ImageObjectData) -> Unit,
        onBeginNewLasso: (Offset, Int) -> Unit,
        onAppendLassoPoint: (Offset) -> Unit,
        onTransformingMove: (Offset) -> Unit,
        onFinalizeLassoSelection: () -> Unit,
        onCommitSelectionTransform: () -> Unit,
        onClearSelectionUi: () -> Unit,
        onCancelSelectionTransform: () -> Unit,
        onClearActiveLassoPageIndex: () -> Unit,
        selectionHandleTouchRadiusPx: Float,
        onSelectionOverlayRawEvent: (MotionEvent) -> Unit = {},
    ): Boolean {
        return handleSelectionOverlayInput(
            CanvasSelectionOverlayInput(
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
                onAppendLassoPoint = onAppendLassoPoint,
                onTransformingMove = onTransformingMove,
                onFinalizeLassoSelection = onFinalizeLassoSelection,
                onCommitSelectionTransform = onCommitSelectionTransform,
                onClearSelectionUi = onClearSelectionUi,
                onCancelSelectionTransform = onCancelSelectionTransform,
                onClearActiveLassoPageIndex = onClearActiveLassoPageIndex,
                selectionHandleTouchRadiusPx = selectionHandleTouchRadiusPx,
                onSelectionOverlayRawEvent = onSelectionOverlayRawEvent,
            )
        )
    }

    fun applyTouchNavigationGesture(
        event: MotionEvent,
        currentViewportPosition: PreciseViewportPosition,
        minCanvasScale: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        normalizeViewportOffsets: (Float, Float, Float, Float, Float) -> Offset,
        normalizeViewportPosition: (Double, Double, Float, Float, Float) -> PreciseViewportPosition,
        applyViewportPosition: (PreciseViewportPosition) -> Unit,
    ): Boolean {
        return touchNavigationHandler.applyTouchNavigationGesture(
            event = event,
            currentViewportPosition = currentViewportPosition,
            minCanvasScale = minCanvasScale,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            normalizeViewportOffsets = normalizeViewportOffsets,
            normalizeViewportPosition = normalizeViewportPosition,
            applyViewportPosition = applyViewportPosition,
        )
    }
}
