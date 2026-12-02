// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.SelectionBounds
import com.lavacrafter.notes.SelectionHandle
import com.lavacrafter.notes.SelectionTransform
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.canvas.selection.SelectionSessionController

internal class LassoInputHandler(
    private val selectionSessionController: SelectionSessionController,
) {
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
}
