package com.lavacrafter.notes.canvas.selection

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

import android.graphics.RectF
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.SelectionHandle
import com.lavacrafter.notes.SelectionBounds
import com.lavacrafter.notes.SelectionController
import com.lavacrafter.notes.SelectionMode
import com.lavacrafter.notes.SelectionTransform
import com.lavacrafter.notes.StrokeSelectionState
import com.lavacrafter.notes.computeSelectionTransform
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.HistoryAction
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.manager.Stroke

internal data class FinalizedLassoSelection(
    val selectedIds: List<Int>,
    val bounds: SelectionBounds,
)

internal data class PastedSelectionResult(
    val pastedStrokes: List<Stroke> = emptyList(),
    val pastedImageObject: ImageObjectData? = null,
    val bounds: SelectionBounds,
)

internal data class DeletedStrokeSelectionResult(
    val removedStrokes: List<Stroke>,
)

internal data class StrokeTransformCommitResult(
    val removedIds: List<Int>,
    val removedStrokes: List<Stroke>,
    val transformedStrokes: List<Stroke>,
    val bounds: SelectionBounds,
)

internal class SelectionSessionController(
    private val drawingData: DrawingData,
    private val imageObjects: MutableList<ImageObjectData>,
    private val selectionController: SelectionController,
    private val strokeSelectionState: StrokeSelectionState,
    private val historyController: CanvasHistoryController,
) {
    fun selectedStrokesSnapshot(): List<Stroke> {
        val selectedIds = strokeSelectionState.selectedStrokeIds.toSet()
        if (selectedIds.isEmpty()) {
            return emptyList()
        }
        return synchronized(drawingData.lock) {
            drawingData.strokes.filter { it.id in selectedIds }
        }
    }

    fun copySelection(selectedImageObject: ImageObjectData?, toStrokeData: (Stroke) -> StrokeData): Boolean {
        if (selectedImageObject != null) {
            strokeSelectionState.clipboardImageObject = selectedImageObject.copy()
            strokeSelectionState.clipboardStrokeData = emptyList()
            strokeSelectionState.clipboardCopiedAtMillis = System.currentTimeMillis()
            return true
        }
        val selectedStrokes = selectedStrokesSnapshot()
        if (selectedStrokes.isEmpty()) {
            return false
        }
        strokeSelectionState.clipboardStrokeData = selectedStrokes.map(toStrokeData)
        strokeSelectionState.clipboardImageObject = null
        strokeSelectionState.clipboardCopiedAtMillis = System.currentTimeMillis()
        return true
    }

    fun clearClipboard() {
        strokeSelectionState.clipboardStrokeData = emptyList()
        strokeSelectionState.clipboardImageObject = null
        strokeSelectionState.clipboardCopiedAtMillis = 0L
    }

    fun pasteSelectionAt(
        anchorDocument: Offset,
        targetPageIndex: Int,
        targetPageId: Long,
        targetPageRect: RectF,
        selectionBoundsFromStrokeData: (List<StrokeData>) -> SelectionBounds?,
        selectionBoundsFromStrokes: (List<Stroke>) -> SelectionBounds?,
        buildStrokeFromData: (StrokeData, Float, Float) -> Stroke?,
    ): PastedSelectionResult? {
        val clipboardImageObject = strokeSelectionState.clipboardImageObject
        if (clipboardImageObject != null) {
            val pageRect = targetPageRect
            val width = clipboardImageObject.width
            val height = clipboardImageObject.height
            val pastedImage = clipboardImageObject.copy(
                id = nextImageObjectId(imageObjects),
                pageIndex = targetPageIndex,
                pageId = targetPageId,
                xOnPage = (anchorDocument.x - pageRect.left - width / 2f)
                    .coerceIn(0f, (pageRect.width() - width).coerceAtLeast(0f)),
                yOnPage = (anchorDocument.y - pageRect.top - height / 2f)
                    .coerceIn(0f, (pageRect.height() - height).coerceAtLeast(0f)),
            )
            imageObjects.add(pastedImage)
            synchronized(historyController) {
                historyController.addUndoAction(HistoryAction.AddImageObject(pastedImage))
                historyController.clearRedo()
            }
            val bounds = SelectionBounds(
                left = pageRect.left + pastedImage.xOnPage,
                top = pageRect.top + pastedImage.yOnPage,
                right = pageRect.left + pastedImage.xOnPage + pastedImage.width,
                bottom = pageRect.top + pastedImage.yOnPage + pastedImage.height,
            )
            selectionController.setSelection(bounds)
            return PastedSelectionResult(
                pastedImageObject = pastedImage,
                bounds = bounds,
            )
        }

        val clipboardStrokeData = strokeSelectionState.clipboardStrokeData
        if (clipboardStrokeData.isEmpty()) {
            return null
        }
        val sourceBounds = selectionBoundsFromStrokeData(clipboardStrokeData) ?: return null
        val translationX = anchorDocument.x - sourceBounds.centerX
        val translationY = anchorDocument.y - sourceBounds.centerY
        val pastedStrokes = clipboardStrokeData.mapNotNull { strokeData ->
            buildStrokeFromData(
                strokeData.copy(pageIndex = targetPageIndex, pageId = targetPageId),
                translationX,
                translationY,
            )
        }
        if (pastedStrokes.isEmpty()) {
            return null
        }

        synchronized(drawingData.lock) {
            drawingData.strokes.addAll(pastedStrokes)
            historyController.addUndoAction(HistoryAction.ReplaceStrokes(emptyList(), pastedStrokes))
            historyController.clearRedo()
        }
        strokeSelectionState.setSelectedStrokeIds(pastedStrokes.map { it.id })
        val bounds = selectionBoundsFromStrokes(pastedStrokes) ?: return null
        selectionController.setSelection(bounds)
        return PastedSelectionResult(
            pastedStrokes = pastedStrokes,
            bounds = bounds,
        )
    }

    fun deleteSelectedStrokes(keepClipboard: Boolean): DeletedStrokeSelectionResult? {
        val selectedStrokes = selectedStrokesSnapshot()
        if (selectedStrokes.isEmpty()) {
            return null
        }
        if (!keepClipboard) {
            clearClipboard()
        }
        synchronized(drawingData.lock) {
            historyController.removeStrokesById(selectedStrokes)
            historyController.addUndoAction(HistoryAction.RemoveStrokes(selectedStrokes))
            historyController.clearRedo()
        }
        return DeletedStrokeSelectionResult(removedStrokes = selectedStrokes)
    }

    fun beginSelectionMoveOrTransform(handle: SelectionHandle, pointerCanvas: Offset) {
        selectionController.beginTransform(handle, pointerCanvas)
    }

    fun commitStrokeTransform(
        transformStroke: (Stroke, SelectionTransform) -> Stroke?,
        selectionBoundsFromStrokes: (List<Stroke>) -> SelectionBounds?,
    ): StrokeTransformCommitResult? {
        val currentBounds = selectionController.selectionBounds ?: return null
        val selectedIds = strokeSelectionState.selectedStrokeIds.toList()
        if (selectedIds.isEmpty()) {
            return null
        }

        val sourceStrokes = synchronized(drawingData.lock) {
            drawingData.strokes.filter { it.id in selectedIds }
        }
        if (sourceStrokes.isEmpty()) {
            return null
        }

        val selectionTransform = selectionController.transform
        val transformedStrokes = sourceStrokes.mapNotNull { stroke -> transformStroke(stroke, selectionTransform) }
        if (transformedStrokes.isEmpty()) {
            return null
        }

        val bounds = selectionBoundsFromStrokes(transformedStrokes) ?: return null
        synchronized(drawingData.lock) {
            historyController.removeStrokesById(sourceStrokes)
            drawingData.strokes.addAll(transformedStrokes)
            historyController.addUndoAction(HistoryAction.ReplaceStrokes(sourceStrokes, transformedStrokes))
            historyController.clearRedo()
        }
        strokeSelectionState.setSelectedStrokeIds(selectedIds)
        selectionController.setSelection(bounds)
        return StrokeTransformCommitResult(
            removedIds = sourceStrokes.map { it.id },
            removedStrokes = sourceStrokes,
            transformedStrokes = transformedStrokes,
            bounds = bounds,
        )
    }

    fun cancelSelectionTransform() {
        selectionController.cancelTransform()
    }

    fun isAllowedLassoInput(
        event: MotionEvent,
        pointerIndex: Int,
        selectedToolIsLasso: Boolean,
        palmRejectionEnabled: Boolean,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
    ): Boolean {
        if (!selectedToolIsLasso || pointerIndex == -1) {
            return false
        }
        if (!palmRejectionEnabled) {
            return true
        }

        val toolType = event.getToolType(pointerIndex)
        return toolType == MotionEvent.TOOL_TYPE_STYLUS ||
            toolType == MotionEvent.TOOL_TYPE_ERASER ||
            event.isFromSource(InputDevice.SOURCE_STYLUS) ||
            isSamsungSpenLike(event)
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
        val actionIndex = event.actionIndex
        val pointerId = event.getPointerId(actionIndex)

        val toolCheckIndex = when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (activePointerId != -1) event.findPointerIndex(activePointerId) else actionIndex
            else -> actionIndex
        }

        if (activePointerId != -1 && event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            // Keep the validated stylus gesture active when a palm or another pointer touches
            // the screen. Switching to the new pointer leaves the lasso at its initial point.
            return true
        }

        val continuingActiveGesture = shouldContinueActiveLassoGesture(
            actionMasked = event.actionMasked,
            activePointerId = activePointerId,
            activePointerIndex = event.findPointerIndex(activePointerId),
        )
        if (!continuingActiveGesture &&
            !isAllowedLassoInput(event, toolCheckIndex, selectedToolIsLasso, palmRejectionEnabled, isSamsungSpenLike)
        ) {
            return false
        }

        val currentPoint = screenToDocument(Offset(event.getX(actionIndex), event.getY(actionIndex)))
        val pageIndex = resolvePageIndexForPoint(currentPoint)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                onRequestDisallowIntercept(true)
                onSetActivePointerId(pointerId)
                val bounds = selectionController.selectionBounds
                if (bounds != null && selectionController.hasSelection()) {
                    val handle = hitSelectionHandle(
                        currentPoint,
                        bounds,
                        selectionController.transform,
                        selectionHandleTouchRadiusPx / currentScale,
                        (selectionHandleTouchRadiusPx * 0.58f) / currentScale,
                        (selectionHandleTouchRadiusPx * 0.48f) / currentScale,
                        34f / currentScale,
                    )
                    if (handle != SelectionHandle.NONE) {
                        onBeginSelectionMoveOrTransform(handle, currentPoint)
                        return true
                    }
                }

                val hitImageObject = hitImageObject(currentPoint)
                if (hitImageObject != null) {
                    onSelectImageObject(hitImageObject)
                    return true
                }

                if (pageIndex == null) {
                    onSetActivePointerId(-1)
                    onRequestDisallowIntercept(false)
                    return false
                }

                onBeginNewLasso(currentPoint, pageIndex)
            }

            MotionEvent.ACTION_MOVE -> {
                if (activePointerId != -1) {
                    val pointerIndex = event.findPointerIndex(activePointerId)
                    if (pointerIndex != -1) {
                        val movePoint = screenToDocument(Offset(event.getX(pointerIndex), event.getY(pointerIndex)))
                        when (selectionController.mode) {
                            SelectionMode.LASSOING -> onAppendLassoPoint(movePoint)
                            SelectionMode.TRANSFORMING -> {
                                val gestureStart = selectionController.gestureStart
                                if (gestureStart != null) {
                                    onTransformingMove(movePoint)
                                }
                            }

                            else -> Unit
                        }
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (pointerId == activePointerId) {
                    when (selectionController.mode) {
                        SelectionMode.LASSOING -> onFinalizeLassoSelection()
                        SelectionMode.TRANSFORMING -> onCommitSelectionTransform()
                        else -> Unit
                    }
                    onSetActivePointerId(-1)
                }
                onRequestDisallowIntercept(false)
            }

            MotionEvent.ACTION_CANCEL -> {
                when (selectionController.mode) {
                    SelectionMode.LASSOING -> onClearSelectionUi()
                    SelectionMode.TRANSFORMING -> onCancelSelectionTransform()
                    else -> Unit
                }
                onSetActivePointerId(-1)
                onClearActiveLassoPageIndex()
                onRequestDisallowIntercept(false)
            }
        }

        return true
    }

    fun beginNewLasso(pointerCanvas: Offset): Unit {
        selectionController.beginLasso()
        selectionController.lassoPoints.add(pointerCanvas)
    }

    fun appendLassoPoint(pointerCanvas: Offset): Boolean {
        if (selectionController.lassoPoints.isEmpty()) {
            selectionController.lassoPoints.add(pointerCanvas)
            return true
        }

        val lastPoint = selectionController.lassoPoints.last()
        val deltaX = pointerCanvas.x - lastPoint.x
        val deltaY = pointerCanvas.y - lastPoint.y
        return if (deltaX * deltaX + deltaY * deltaY >= 9f) {
            selectionController.lassoPoints.add(pointerCanvas)
            true
        } else {
            false
        }
    }

    fun finalizeLassoSelection(
        activeLassoPageIndex: Int?,
        strokeIntersectsLasso: (Stroke, List<Offset>) -> Boolean,
        selectionBoundsFromStrokes: (List<Stroke>) -> SelectionBounds?,
    ): FinalizedLassoSelection? {
        val lassoPoints = selectionController.lassoPoints.toList()
        selectionController.finishLasso()
        if (lassoPoints.isEmpty()) {
            return null
        }

        val selectedStrokes = synchronized(drawingData.lock) {
            if (activeLassoPageIndex == null) {
                emptyList()
            } else {
                drawingData.strokesInPage(activeLassoPageIndex).filter { strokeIntersectsLasso(it, lassoPoints) }
            }
        }
        if (selectedStrokes.isEmpty()) {
            return null
        }

        val selectedIds = selectedStrokes.map { it.id }
        val bounds = selectionBoundsFromStrokes(selectedStrokes) ?: return null
        strokeSelectionState.setSelectedStrokeIds(selectedIds)
        selectionController.setSelection(bounds)
        return FinalizedLassoSelection(
            selectedIds = selectedIds,
            bounds = bounds,
        )
    }
}

private fun nextImageObjectId(imageObjects: List<ImageObjectData>): Long {
    val maximumId = imageObjects.maxOfOrNull(ImageObjectData::id) ?: 0L
    return if (maximumId == Long.MAX_VALUE) {
        generateSequence(1L) { it + 1L }.first { candidate -> imageObjects.none { it.id == candidate } }
    } else {
        maximumId + 1L
    }
}

internal fun shouldContinueActiveLassoGesture(
    actionMasked: Int,
    activePointerId: Int,
    activePointerIndex: Int,
): Boolean {
    if (activePointerId == -1) {
        return false
    }
    return actionMasked == MotionEvent.ACTION_CANCEL || activePointerIndex != -1
}
