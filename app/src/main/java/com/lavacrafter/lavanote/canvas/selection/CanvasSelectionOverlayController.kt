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
        event: android.view.MotionEvent,
        activePointerId: Int,
        selectedToolIsLasso: Boolean,
        palmRejectionEnabled: Boolean,
        isSamsungSpenLike: (android.view.MotionEvent) -> Boolean,
        currentScale: Float,
        screenToDocument: (Offset) -> Offset,
        resolvePageIndexForPoint: (Offset) -> Int?,
        hitSelectionHandle: (Offset, com.lavacrafter.notes.SelectionBounds, SelectionTransform, Float, Float, Float, Float) -> com.lavacrafter.notes.SelectionHandle,
        hitImageObject: (Offset) -> ImageObjectData?,
        onRequestDisallowIntercept: (Boolean) -> Unit,
        onSetActivePointerId: (Int) -> Unit,
        onClearActiveLassoPageIndex: () -> Unit,
        selectedImageObjectId: Long?,
        selectedImageObjectProvider: () -> ImageObjectData?,
        isImageTransformHandle: (com.lavacrafter.notes.SelectionHandle) -> Boolean,
        imageTransformStartObject: ImageObjectData?,
        imageTransformStartObjectSetter: (ImageObjectData?) -> Unit,
        replaceImageObject: (ImageObjectData) -> Unit,
        rebuildHistory: () -> Unit,
        currentPageLayoutProvider: () -> PageLayout?,
        transformStroke: (Stroke, android.graphics.Matrix) -> Stroke?,
        activeLassoPageIndexSetter: (Int?) -> Unit,
        selectionHandleTouchRadiusPx: Float,
        onSelectionOverlayRawEvent: (android.view.MotionEvent) -> Unit = {},
    ): Boolean {
        val actionIndex = event.actionIndex
        val pointerId = event.getPointerId(actionIndex)
        val pointerIndex = when (event.actionMasked) {
            android.view.MotionEvent.ACTION_MOVE -> if (activePointerId != -1) event.findPointerIndex(activePointerId) else actionIndex
            else -> actionIndex
        }
        if (!selectedToolIsLasso || pointerIndex == -1) {
            return false
        }
        if (palmRejectionEnabled) {
            val toolType = event.getToolType(pointerIndex)
            val allowed = toolType == android.view.MotionEvent.TOOL_TYPE_STYLUS ||
                toolType == android.view.MotionEvent.TOOL_TYPE_ERASER ||
                event.isFromSource(android.view.InputDevice.SOURCE_STYLUS) ||
                isSamsungSpenLike(event)
            if (!allowed) {
                return false
            }
        }
        if (!selectedToolIsLasso || pointerIndex == -1) {
            return false
        }
        onSelectionOverlayRawEvent(event)

        val currentPoint = screenToDocument(Offset(event.getX(actionIndex), event.getY(actionIndex)))
        val pageIndex = resolvePageIndexForPoint(currentPoint)

        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_POINTER_DOWN -> {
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
                    if (handle != com.lavacrafter.notes.SelectionHandle.NONE) {
                        beginSelectionMoveOrTransform(
                            handle = handle,
                            pointerCanvas = currentPoint,
                            selectedImageObjectId = selectedImageObjectId,
                            selectedImageObjectProvider = selectedImageObjectProvider,
                            isImageTransformHandle = isImageTransformHandle,
                            imageTransformStartObjectSetter = imageTransformStartObjectSetter,
                        )
                        return true
                    }
                }

                val imageObject = hitImageObject(currentPoint)
                if (imageObject != null) {
                    selectImageObject(imageObject, showMenu = true)
                    return true
                }

                if (pageIndex == null) {
                    onSetActivePointerId(-1)
                    onRequestDisallowIntercept(false)
                    return false
                }

                beginNewLasso(currentPoint, pageIndex)
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (activePointerId != -1) {
                    val pointerPosition = event.findPointerIndex(activePointerId)
                    if (pointerPosition != -1) {
                        val movePoint = screenToDocument(Offset(event.getX(pointerPosition), event.getY(pointerPosition)))
                        when (selectionController.mode) {
                            SelectionMode.LASSOING -> {
                                appendLassoPoint(movePoint)
                            }
                            SelectionMode.TRANSFORMING -> updateTransformingMove(
                                movePoint = movePoint,
                                selectedImageObjectId = selectedImageObjectId,
                                imageTransformStartObject = imageTransformStartObject,
                                replaceImageObject = replaceImageObject,
                                rebuildHistory = rebuildHistory,
                                currentPageLayoutProvider = currentPageLayoutProvider,
                            )
                            else -> Unit
                        }
                    }
                }
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_POINTER_UP -> {
                if (pointerId == activePointerId) {
                    when (selectionController.mode) {
                        SelectionMode.LASSOING -> {
                            if (!finalizeLassoSelection()) {
                                clearSelectionUi()
                            }
                        }
                        SelectionMode.TRANSFORMING -> {
                            val currentBounds = selectionController.selectionBounds
                            if (currentBounds != null) {
                                commitSelectionTransform(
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
                        }
                        else -> Unit
                    }
                    onSetActivePointerId(-1)
                }
                onRequestDisallowIntercept(false)
            }
            android.view.MotionEvent.ACTION_CANCEL -> {
                when (selectionController.mode) {
                    SelectionMode.LASSOING -> clearSelectionUi()
                    SelectionMode.TRANSFORMING -> cancelSelectionTransform(
                        selectedImageObjectId = selectedImageObjectId,
                        startImage = imageTransformStartObject,
                        replaceImageObject = replaceImageObject,
                        rebuildHistory = rebuildHistory,
                        imageTransformStartObjectSetter = imageTransformStartObjectSetter,
                    )
                    else -> Unit
                }
                onSetActivePointerId(-1)
                onClearActiveLassoPageIndex()
                onRequestDisallowIntercept(false)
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
