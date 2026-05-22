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

import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.HistoryCanvasView
import com.lavacrafter.notes.canvas.page.resolvePageSpecForPoint
import com.lavacrafter.notes.SelectionController
import com.lavacrafter.notes.SelectionMode
import com.lavacrafter.notes.SelectionOverlayView
import com.lavacrafter.notes.SelectionTransform
import com.lavacrafter.notes.StrokePreviewRenderer
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.computeSelectionTransform
import com.lavacrafter.notes.imageObjectSelectionBounds
import com.lavacrafter.notes.selectionMenuAnchorForBounds
import com.lavacrafter.notes.transformImageObject

internal data class CanvasSelectionOverlayTouchInput(
    val event: android.view.MotionEvent,
    val activePointerId: Int,
    val selectedToolIsLasso: Boolean,
    val palmRejectionEnabled: Boolean,
    val isSamsungSpenLike: (android.view.MotionEvent) -> Boolean,
    val currentScale: Float,
    val screenToDocument: (Offset) -> Offset,
    val resolvePageIndexForPoint: (Offset) -> Int?,
    val hitSelectionHandle: (Offset, com.lavacrafter.notes.SelectionBounds, SelectionTransform, Float, Float, Float, Float) -> com.lavacrafter.notes.SelectionHandle,
    val hitImageObject: (Offset) -> ImageObjectData?,
    val onRequestDisallowIntercept: (Boolean) -> Unit,
    val onSetActivePointerId: (Int) -> Unit,
    val onBeginSelectionMoveOrTransform: (com.lavacrafter.notes.SelectionHandle, Offset) -> Unit,
    val onSelectImageObject: (ImageObjectData) -> Unit,
    val onBeginNewLasso: (Offset, Int) -> Unit,
    val onTransformingMove: (Offset) -> Unit,
    val onFinalizeLassoSelection: () -> Boolean,
    val onCommitSelectionTransform: () -> Unit,
    val onClearSelectionUi: () -> Unit,
    val onCancelSelectionTransform: () -> Unit,
    val onClearActiveLassoPageIndex: () -> Unit,
    val selectionHandleTouchRadiusPx: Float,
    val onSelectionOverlayRawEvent: (android.view.MotionEvent) -> Unit = {},
)

internal class CanvasSelectionOverlayController(
    private val selectionController: SelectionController,
    private val selectionUiController: CanvasSelectionController,
    private val historyCanvasViewProvider: () -> HistoryCanvasView?,
    private val selectionOverlayViewProvider: () -> SelectionOverlayView?,
    private val selectedStrokesProvider: () -> List<Stroke>,
    private val selectionMenuVisibleProvider: () -> Boolean,
    private val selectionMenuAnchorSetter: (Offset?) -> Unit,
    private val selectedToolTypeProvider: () -> ToolType,
    private val currentCanvasScaleProvider: () -> Float,
    private val viewportTransformProvider: () -> CanvasViewportTransform,
    private val currentPageLayoutProvider: () -> PageLayout?,
    private val currentDocumentHeightProvider: () -> Float?,
    private val canvasConfigProvider: () -> CanvasConfig,
    private val buildStrokeFromData: (com.lavacrafter.notes.data.StrokeData, Float, Float) -> Stroke?,
    private val selectionBoundsFromStrokeDataProvider: (List<com.lavacrafter.notes.data.StrokeData>) -> com.lavacrafter.notes.SelectionBounds?,
    private val selectionBoundsFromStrokesProvider: (List<Stroke>) -> com.lavacrafter.notes.SelectionBounds?,
) {
    fun refreshSelectionOverlay(
        previewVisible: Boolean = selectionController.mode == SelectionMode.TRANSFORMING,
        isLassoTool: Boolean = false,
    ) {
        val overlayView = selectionOverlayViewProvider() ?: return
        val selectionVisible = selectionController.selectionBounds != null || selectionController.lassoPoints.isNotEmpty() || previewVisible || isLassoTool
        overlayView.visibility = if (selectionVisible) android.view.View.VISIBLE else android.view.View.GONE
        val previewStrokes = if (previewVisible) selectedStrokesProvider() else emptyList()
        overlayView.updateSelection(
            state = selectionController.overlayState(
                previewVisible = previewVisible,
                displayScale = currentCanvasScaleProvider(),
            ),
            previewRenderer = if (previewStrokes.isEmpty()) {
                null
            } else {
                { canvas ->
                    previewStrokes.forEach { stroke ->
                        StrokePreviewRenderer.drawStroke(canvas, stroke, alphaMultiplier = 0.85f)
                    }
                }
            }
        )
        if (selectionMenuVisibleProvider()) {
            selectionMenuAnchorSetter(
                selectionMenuAnchorForBounds(
                    selectionController.selectionBounds,
                    selectionController.transform,
                    viewportTransformProvider(),
                )
            )
        }
    }

    fun beginSelectionMoveOrTransform(
        handle: com.lavacrafter.notes.SelectionHandle,
        pointerCanvas: Offset,
        selectedImageObjectId: Long?,
        selectedImageObjectProvider: () -> ImageObjectData?,
        isImageTransformHandle: (com.lavacrafter.notes.SelectionHandle) -> Boolean,
        imageTransformStartObjectSetter: (ImageObjectData?) -> Unit,
    ) {
        selectionUiController.beginSelectionMoveOrTransform(
            handle = handle,
            pointerCanvas = pointerCanvas,
            selectedImageObjectId = selectedImageObjectId,
            selectedImageObjectProvider = selectedImageObjectProvider,
            isImageTransformHandle = isImageTransformHandle,
            imageTransformStartObjectSetter = imageTransformStartObjectSetter,
        )
    }

    fun updateTransformingMove(
        movePoint: Offset,
        selectedImageObjectId: Long?,
        imageTransformStartObject: ImageObjectData?,
        replaceImageObject: (ImageObjectData) -> Unit,
        rebuildHistory: () -> Unit,
        currentPageLayoutProvider: () -> PageLayout?,
    ) {
        val gestureStart = selectionController.gestureStart ?: return
        if (selectedImageObjectId != null) {
            val startImage = imageTransformStartObject ?: return
            val imageTransform = computeSelectionTransform(gestureStart, movePoint)
            val updatedImage = transformImageObject(
                imageObject = startImage,
                startBounds = gestureStart.bounds,
                transform = imageTransform,
                pageLayout = currentPageLayoutProvider(),
            )
            replaceImageObject(updatedImage)
            selectionController.selectionBounds = imageObjectSelectionBounds(updatedImage, currentPageLayoutProvider())
            selectionController.transform = SelectionTransform()
            rebuildHistory()
        } else {
            selectionController.transform = computeSelectionTransform(gestureStart, movePoint)
        }
        refreshSelectionOverlay(
            previewVisible = selectedImageObjectId == null,
            isLassoTool = selectedToolTypeProvider() == ToolType.LASSO,
        )
    }

    fun beginNewLasso(pointerCanvas: Offset, pageIndex: Int) {
        selectionUiController.beginNewLasso(pointerCanvas, pageIndex)
        refreshSelectionOverlay(false, true)
    }

    fun appendLassoPoint(pointerCanvas: Offset): Boolean {
        return selectionUiController.appendLassoPoint(pointerCanvas)
    }

    fun selectImageObject(imageObject: ImageObjectData, showMenu: Boolean = false) {
        selectionUiController.selectImageObject(imageObject, showMenu = showMenu)
    }

    fun finalizeLassoSelection(): Boolean {
        if (selectionUiController.finalizeLassoSelection() == null) {
            selectionUiController.clearSelectionUi()
            return false
        }
        return true
    }

    fun commitSelectionTransform(
        selectedImageObjectId: Long?,
        currentBounds: com.lavacrafter.notes.SelectionBounds,
        imageTransformStartObject: ImageObjectData?,
        selectedImageObjectProvider: () -> ImageObjectData?,
        replaceImageObject: (ImageObjectData) -> Unit,
        rebuildHistory: () -> Unit,
        currentPageLayoutProvider: () -> PageLayout?,
        transformStroke: (Stroke, android.graphics.Matrix) -> Stroke?,
        imageTransformStartObjectSetter: (ImageObjectData?) -> Unit,
        activeLassoPageIndexSetter: (Int?) -> Unit,
    ) {
        selectionUiController.commitSelectionTransform(
            selectedImageObjectId = selectedImageObjectId,
            currentBounds = currentBounds,
            imageTransformStartObject = imageTransformStartObject,
            selectedImageObjectProvider = selectedImageObjectProvider,
            replaceImageObject = replaceImageObject,
            rebuildHistory = rebuildHistory,
            currentPageLayoutProvider = currentPageLayoutProvider,
            transformStroke = transformStroke,
            imageTransformStartObjectSetter = imageTransformStartObjectSetter,
            activeLassoPageIndexSetter = activeLassoPageIndexSetter,
        )
    }

    fun cancelSelectionTransform(
        selectedImageObjectId: Long?,
        startImage: ImageObjectData?,
        replaceImageObject: (ImageObjectData) -> Unit,
        rebuildHistory: () -> Unit,
        imageTransformStartObjectSetter: (ImageObjectData?) -> Unit,
    ) {
        selectionUiController.cancelSelectionTransform(
            selectedImageObjectId = selectedImageObjectId,
            startImage = startImage,
            replaceImageObject = replaceImageObject,
            rebuildHistory = rebuildHistory,
            imageTransformStartObjectSetter = imageTransformStartObjectSetter,
        )
    }

    fun clearSelectionUi() {
        selectionUiController.clearSelectionUi()
    }

    fun handleTouchEvent(
        input: CanvasSelectionOverlayTouchInput,
    ): Boolean {
        val actionIndex = input.event.actionIndex
        val pointerId = input.event.getPointerId(actionIndex)
        val pointerIndex = when (input.event.actionMasked) {
            android.view.MotionEvent.ACTION_MOVE -> if (input.activePointerId != -1) input.event.findPointerIndex(input.activePointerId) else actionIndex
            else -> actionIndex
        }
        if (!input.selectedToolIsLasso || pointerIndex == -1) {
            return false
        }
        if (input.palmRejectionEnabled) {
            val toolType = input.event.getToolType(pointerIndex)
            val allowed = toolType == android.view.MotionEvent.TOOL_TYPE_STYLUS ||
                toolType == android.view.MotionEvent.TOOL_TYPE_ERASER ||
                input.event.isFromSource(android.view.InputDevice.SOURCE_STYLUS) ||
                input.isSamsungSpenLike(input.event)
            if (!allowed) {
                return false
            }
        }
        input.onSelectionOverlayRawEvent(input.event)

        val currentPoint = input.screenToDocument(Offset(input.event.getX(actionIndex), input.event.getY(actionIndex)))
        val pageIndex = input.resolvePageIndexForPoint(currentPoint)

        when (input.event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_POINTER_DOWN -> {
                input.onRequestDisallowIntercept(true)
                input.onSetActivePointerId(pointerId)
                val bounds = selectionController.selectionBounds
                if (bounds != null && selectionController.hasSelection()) {
                    val handle = input.hitSelectionHandle(
                        currentPoint,
                        bounds,
                        selectionController.transform,
                        input.selectionHandleTouchRadiusPx / input.currentScale,
                        (input.selectionHandleTouchRadiusPx * 0.58f) / input.currentScale,
                        (input.selectionHandleTouchRadiusPx * 0.48f) / input.currentScale,
                        34f / input.currentScale,
                    )
                    if (handle != com.lavacrafter.notes.SelectionHandle.NONE) {
                        input.onBeginSelectionMoveOrTransform(handle, currentPoint)
                        return true
                    }
                }

                val imageObject = input.hitImageObject(currentPoint)
                if (imageObject != null) {
                    input.onSelectImageObject(imageObject)
                    return true
                }

                if (pageIndex == null) {
                    input.onSetActivePointerId(-1)
                    input.onRequestDisallowIntercept(false)
                    return false
                }

                input.onBeginNewLasso(currentPoint, pageIndex)
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (input.activePointerId != -1) {
                    val pointerPosition = input.event.findPointerIndex(input.activePointerId)
                    if (pointerPosition != -1) {
                        val movePoint = input.screenToDocument(Offset(input.event.getX(pointerPosition), input.event.getY(pointerPosition)))
                        input.onTransformingMove(movePoint)
                    }
                }
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_POINTER_UP -> {
                if (pointerId == input.activePointerId) {
                    when (selectionController.mode) {
                        SelectionMode.LASSOING -> {
                            if (!input.onFinalizeLassoSelection()) {
                                input.onClearSelectionUi()
                            }
                        }
                        SelectionMode.TRANSFORMING -> {
                            input.onCommitSelectionTransform()
                        }
                        else -> Unit
                    }
                    input.onSetActivePointerId(-1)
                }
                input.onRequestDisallowIntercept(false)
            }
            android.view.MotionEvent.ACTION_CANCEL -> {
                when (selectionController.mode) {
                    SelectionMode.LASSOING -> input.onClearSelectionUi()
                    SelectionMode.TRANSFORMING -> input.onCancelSelectionTransform()
                    else -> Unit
                }
                input.onSetActivePointerId(-1)
                input.onClearActiveLassoPageIndex()
                input.onRequestDisallowIntercept(false)
            }
        }

        return true
    }

    fun handleLongPressPaste(x: Float, y: Float): Boolean {
        if (selectedToolTypeProvider() != ToolType.LASSO) {
            return false
        }
        if (selectionController.mode == SelectionMode.TRANSFORMING) {
            return false
        }

        val viewportTransform = viewportTransformProvider()
        val anchorDocument = viewportTransform.screenToDocument(Offset(x, y))
        val pageLayout = currentPageLayoutProvider()
        val canvasConfig = canvasConfigProvider()
        val targetPageSpec = resolvePageSpecForPoint(
            pageLayout = pageLayout,
            documentPoint = anchorDocument,
            fallbackPageWidthPx = canvasConfig.dimensions?.width?.toFloat(),
            fallbackPageHeightPx = currentDocumentHeightProvider() ?: canvasConfig.dimensions?.height?.toFloat(),
        ) ?: return false

        return selectionUiController.pasteSelectionAt(
            anchorDocument = anchorDocument,
            targetPageIndex = targetPageSpec.index,
            selectionBoundsFromStrokeData = selectionBoundsFromStrokeDataProvider,
            selectionBoundsFromStrokes = selectionBoundsFromStrokesProvider,
            buildStrokeFromData = buildStrokeFromData,
        )
    }
}
