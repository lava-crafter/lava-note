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
import com.lavacrafter.notes.canvas.input.isCanceledTermination
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.SelectionHandle
import com.lavacrafter.notes.SelectionBounds
import com.lavacrafter.notes.SelectionController
import com.lavacrafter.notes.SelectionMode
import com.lavacrafter.notes.SelectionTransform
import com.lavacrafter.notes.CanvasElementSelection
import com.lavacrafter.notes.StrokeSelectionState
import com.lavacrafter.notes.computeSelectionTransform
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.HistoryAction
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.nextMathWidgetId
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import com.lavacrafter.notes.model.StrokeCoordinateSpace

internal data class FinalizedLassoSelection(
    val elements: CanvasElementSelection,
    val bounds: SelectionBounds,
)

internal data class PastedSelectionResult(
    val pastedStrokes: List<Stroke> = emptyList(),
    val pastedImageObject: ImageObjectData? = null,
    val pastedImageObjects: List<ImageObjectData> = emptyList(),
    val pastedMathWidgets: List<MathWidget> = emptyList(),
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
    private val mathWidgets: MutableList<MathWidget> = mutableListOf(),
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
            drawingData.strokes.strokesByIds(selectedIds)
        }
    }

    fun copySelection(selectedImageObject: ImageObjectData?, toStrokeData: (Stroke) -> StrokeData): Boolean {
        if (selectedImageObject != null) {
            strokeSelectionState.clipboardElements = null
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
        strokeSelectionState.clipboardElements = null
        strokeSelectionState.clipboardImageObject = null
        strokeSelectionState.clipboardCopiedAtMillis = System.currentTimeMillis()
        return true
    }

    fun clearClipboard() {
        strokeSelectionState.clipboardStrokeData = emptyList()
        strokeSelectionState.clipboardImageObject = null
        strokeSelectionState.clipboardCopiedAtMillis = 0L
        strokeSelectionState.clipboardElements = null
    }

    fun pasteSelectionAt(
        anchorDocument: Offset,
        targetPageIndex: Int,
        targetPageId: Long,
        targetPageRect: RectF,
        sourcePageRectForIndex: (Int) -> RectF?,
        selectionBoundsFromStrokeData: (List<StrokeData>) -> SelectionBounds?,
        selectionBoundsFromStrokes: (List<Stroke>) -> SelectionBounds?,
        buildStrokeFromData: (StrokeData, Float, Float) -> Stroke?,
    ): PastedSelectionResult? {
        val elementPayload = strokeSelectionState.clipboardElements
        if (elementPayload != null) {
            val requestedDx = anchorDocument.x - elementPayload.sourceBounds.centerX
            val requestedDy = anchorDocument.y - elementPayload.sourceBounds.centerY
            val movedLeft = elementPayload.sourceBounds.left + requestedDx
            val movedTop = elementPayload.sourceBounds.top + requestedDy
            val movedRight = elementPayload.sourceBounds.right + requestedDx
            val movedBottom = elementPayload.sourceBounds.bottom + requestedDy
            val dx = requestedDx + when {
                elementPayload.sourceBounds.width >= targetPageRect.width() -> targetPageRect.left - movedLeft
                movedLeft < targetPageRect.left -> targetPageRect.left - movedLeft
                movedRight > targetPageRect.right -> targetPageRect.right - movedRight
                else -> 0f
            }
            val dy = requestedDy + when {
                elementPayload.sourceBounds.height >= targetPageRect.height() -> targetPageRect.top - movedTop
                movedTop < targetPageRect.top -> targetPageRect.top - movedTop
                movedBottom > targetPageRect.bottom -> targetPageRect.bottom - movedBottom
                else -> 0f
            }
            val pastedStrokes = elementPayload.strokes.mapNotNull { strokeData ->
                val sourcePageRect = sourcePageRectForIndex(strokeData.pageIndex)
                val translationX = if (strokeData.coordinateSpace == StrokeCoordinateSpace.PageLocal && sourcePageRect != null) {
                    dx + sourcePageRect.left - targetPageRect.left
                } else dx
                val translationY = if (strokeData.coordinateSpace == StrokeCoordinateSpace.PageLocal && sourcePageRect != null) {
                    dy + sourcePageRect.top - targetPageRect.top
                } else dy
                buildStrokeFromData(
                    strokeData.copy(pageIndex = targetPageIndex, pageId = targetPageId),
                    translationX,
                    translationY,
                )
            }
            val pastedImages = elementPayload.images.map { source ->
                source.copy(
                    id = nextImageObjectId(imageObjects),
                    pageIndex = targetPageIndex,
                    pageId = targetPageId,
                    xOnPage = (source.xOnPage + dx - targetPageRect.left).coerceIn(
                        0f,
                        (targetPageRect.width() - source.width).coerceAtLeast(0f),
                    ),
                    yOnPage = (source.yOnPage + dy - targetPageRect.top).coerceIn(
                        0f,
                        (targetPageRect.height() - source.height).coerceAtLeast(0f),
                    ),
                ).also { imageObjects.add(it) }
            }
            val pastedMath = elementPayload.mathWidgets.map { source ->
                val movedBounds = RectF(source.bounds).apply { offset(dx, dy) }
                source.copy(
                    id = nextMathWidgetId(),
                    pageIndex = notePageIndexToStoredMathPageIndex(targetPageIndex),
                    notePageId = targetPageId,
                    bounds = movedBounds,
                ).also { mathWidgets.add(it) }
            }
            if (pastedStrokes.isEmpty() && pastedImages.isEmpty() && pastedMath.isEmpty()) return null
            if (pastedStrokes.isNotEmpty()) synchronized(drawingData.lock) { drawingData.strokes.addAll(pastedStrokes) }
            val historyActions = buildList {
                if (pastedStrokes.isNotEmpty()) add(HistoryAction.ReplaceStrokes(emptyList(), pastedStrokes))
                pastedImages.forEach { add(HistoryAction.AddImageObject(it)) }
                if (pastedMath.isNotEmpty()) add(HistoryAction.AddMathWidgets(pastedMath))
            }
            historyController.addUndoAction(
                if (historyActions.size == 1) historyActions.single() else HistoryAction.Composite(historyActions)
            )
            historyController.clearRedo()
            val selected = CanvasElementSelection(
                strokeIds = pastedStrokes.mapTo(linkedSetOf(), Stroke::id),
                imageObjectIds = pastedImages.mapTo(linkedSetOf(), ImageObjectData::id),
                mathWidgetIds = pastedMath.mapTo(linkedSetOf(), MathWidget::id),
            )
            strokeSelectionState.setElementSelection(selected)
            val bounds = SelectionBounds(
                left = elementPayload.sourceBounds.left + dx,
                top = elementPayload.sourceBounds.top + dy,
                right = elementPayload.sourceBounds.right + dx,
                bottom = elementPayload.sourceBounds.bottom + dy,
            )
            selectionController.setSelection(bounds, edgeResizeEnabled = pastedMath.isEmpty())
            return PastedSelectionResult(
                pastedStrokes = pastedStrokes,
                pastedImageObject = pastedImages.singleOrNull()
                    ?.takeIf { pastedStrokes.isEmpty() && pastedMath.isEmpty() },
                pastedImageObjects = pastedImages,
                pastedMathWidgets = pastedMath,
                bounds = bounds,
            )
        }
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
        recordHistory: Boolean = true,
    ): StrokeTransformCommitResult? {
        val currentBounds = selectionController.selectionBounds ?: return null
        val selectedIds = strokeSelectionState.selectedStrokeIds.toList()
        if (selectedIds.isEmpty()) {
            return null
        }

        val sourceStrokes = synchronized(drawingData.lock) {
            drawingData.strokes.strokesByIds(selectedIds)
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
            if (recordHistory) {
                historyController.addUndoAction(HistoryAction.ReplaceStrokes(sourceStrokes, transformedStrokes))
                historyController.clearRedo()
            }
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
        // Hover belongs to Android's hover-target routing, not to a lasso gesture.
        // Claiming it keeps the full-screen overlay as the S Pen hover owner and can
        // make the first DOWN after a tool switch disappear before it reaches ink.
        if (!isLassoGestureAction(event.actionMasked)) return false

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
                        com.lavacrafter.notes.SELECTION_ROTATION_HANDLE_OFFSET_PX / currentScale,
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
                if (event.actionMasked == MotionEvent.ACTION_POINTER_UP && pointerId != activePointerId) {
                    return true
                }
                if (event.isCanceledTermination()) {
                    when (selectionController.mode) {
                        SelectionMode.LASSOING -> onClearSelectionUi()
                        SelectionMode.TRANSFORMING -> onCancelSelectionTransform()
                        else -> Unit
                    }
                    onSetActivePointerId(-1)
                    onClearActiveLassoPageIndex()
                } else if (pointerId == activePointerId) {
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
        selectedImageIds: (Int, List<Offset>) -> List<Long> = { _, _ -> emptyList() },
        selectedMathWidgetIds: (Int, List<Offset>) -> List<Long> = { _, _ -> emptyList() },
        additionalBounds: (Set<Long>, Set<Long>) -> List<SelectionBounds> = { _, _ -> emptyList() },
        pageRectForIndex: (Int) -> RectF? = { null },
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
                val queryRect = RectF(
                    lassoPoints.minOf { it.x },
                    lassoPoints.minOf { it.y },
                    lassoPoints.maxOf { it.x },
                    lassoPoints.maxOf { it.y },
                )
                drawingData.strokesInPage(
                    pageIndex = activeLassoPageIndex,
                    viewportRect = queryRect,
                    pageRect = pageRectForIndex(activeLassoPageIndex),
                ).filter { strokeIntersectsLasso(it, lassoPoints) }
            }
        }
        val imageIds = activeLassoPageIndex?.let { selectedImageIds(it, lassoPoints) }.orEmpty().toSet()
        val mathIds = activeLassoPageIndex?.let { selectedMathWidgetIds(it, lassoPoints) }.orEmpty().toSet()
        if (selectedStrokes.isEmpty() && imageIds.isEmpty() && mathIds.isEmpty()) {
            return null
        }

        val selectedIds = selectedStrokes.map { it.id }.toSet()
        val boundsParts = buildList {
            selectionBoundsFromStrokes(selectedStrokes)?.let(::add)
            addAll(additionalBounds(imageIds, mathIds))
        }
        val bounds = boundsParts.reduceOrNull { a, b ->
            SelectionBounds(
                left = minOf(a.left, b.left),
                top = minOf(a.top, b.top),
                right = maxOf(a.right, b.right),
                bottom = maxOf(a.bottom, b.bottom),
            )
        } ?: return null
        val elements = CanvasElementSelection(selectedIds, imageIds, mathIds)
        strokeSelectionState.setElementSelection(elements)
        selectionController.setSelection(bounds, edgeResizeEnabled = mathIds.isEmpty())
        return FinalizedLassoSelection(
            elements = elements,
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

internal fun isLassoGestureAction(actionMasked: Int): Boolean = when (actionMasked) {
    MotionEvent.ACTION_DOWN,
    MotionEvent.ACTION_POINTER_DOWN,
    MotionEvent.ACTION_MOVE,
    MotionEvent.ACTION_UP,
    MotionEvent.ACTION_POINTER_UP,
    MotionEvent.ACTION_CANCEL -> true
    else -> false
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
