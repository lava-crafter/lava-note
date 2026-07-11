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

import android.graphics.Matrix
import android.view.GestureDetector
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.HistoryCanvasView
import com.lavacrafter.notes.SelectionBounds
import com.lavacrafter.notes.SelectionController
import com.lavacrafter.notes.SelectionHandle
import com.lavacrafter.notes.SelectionMode
import com.lavacrafter.notes.SelectionOverlayView
import com.lavacrafter.notes.SelectionTransform
import com.lavacrafter.notes.StrokePreviewRenderer
import com.lavacrafter.notes.hitTestImageObject
import com.lavacrafter.notes.hitTestSelectionTouchHandle
import com.lavacrafter.notes.canvas.page.resolvePageSpecForPoint
import com.lavacrafter.notes.computeSelectionTransform
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.imageObjectSelectionBounds
import com.lavacrafter.notes.isImageTransformHandle
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.selectionMenuAnchorForBounds
import com.lavacrafter.notes.transformImageObject

internal data class CanvasSelectionOverlayTouchInput(
    val event: MotionEvent,
    val selectedToolIsLasso: Boolean,
    val palmRejectionEnabled: Boolean,
    val isSamsungSpenLike: (MotionEvent) -> Boolean,
    val currentScale: Float,
    val screenToDocument: (Offset) -> Offset,
    val selectionHandleTouchRadiusPx: Float,
)

internal class CanvasSelectionOverlayController(
    private val selectionController: SelectionController,
    private val selectionUiController: CanvasSelectionController,
    private val historyCanvasViewProvider: () -> HistoryCanvasView?,
    private val historyRedrawScheduler: HistoryRedrawScheduler,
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
    private val imageObjectsProvider: () -> List<ImageObjectData>,
    private val selectedImageObjectIdProvider: () -> Long?,
    private val selectedImageObjectProvider: () -> ImageObjectData?,
    private val imageTransformStartObjectProvider: () -> ImageObjectData?,
    private val imageTransformStartObjectSetter: (ImageObjectData?) -> Unit,
    private val replaceImageObject: (ImageObjectData) -> Unit,
    private val transformStroke: (Stroke, Matrix) -> Stroke?,
    private val buildStrokeFromData: (StrokeData, Float, Float) -> Stroke?,
    private val selectionBoundsFromStrokeDataProvider: (List<StrokeData>) -> SelectionBounds?,
    private val selectionBoundsFromStrokesProvider: (List<Stroke>) -> SelectionBounds?,
) {
    private var activePointerId: Int = -1
    private var selectionOverlayLongPressDetector: GestureDetector? = null

    fun setSelectionOverlayLongPressDetector(detector: GestureDetector?) {
        selectionOverlayLongPressDetector = detector
    }

    private fun requestDisallowIntercept(disallow: Boolean) {
        selectionOverlayViewProvider()?.parent?.requestDisallowInterceptTouchEvent(disallow)
    }

    private fun hitSelectionHandle(
        point: Offset,
        bounds: SelectionBounds,
        transform: SelectionTransform,
        touchRadiusPx: Float,
    ): SelectionHandle {
        return hitTestSelectionTouchHandle(
            point = point,
            bounds = bounds,
            transform = transform,
            cornerRadius = touchRadiusPx * 0.58f,
            edgeRadius = touchRadiusPx * 0.48f,
            rotationRadius = 34f / currentCanvasScaleProvider().coerceAtLeast(0.001f),
            rotationHandleOffset = 34f / currentCanvasScaleProvider().coerceAtLeast(0.001f),
        )
    }

    private fun hitImageObject(point: Offset): ImageObjectData? {
        return hitTestImageObject(imageObjectsProvider(), currentPageLayoutProvider(), point)
    }

    fun refreshSelectionOverlay(
        previewVisible: Boolean = selectionController.mode == SelectionMode.TRANSFORMING,
        isLassoTool: Boolean = false,
    ) {
        val overlayView = selectionOverlayViewProvider() ?: return
        val selectionVisible =
            selectionController.selectionBounds != null || selectionController.lassoPoints.isNotEmpty() || previewVisible || isLassoTool
        overlayView.visibility = if (selectionVisible) android.view.View.VISIBLE else android.view.View.GONE
        val selectedOverlayStrokes = if (previewVisible || selectionController.mode == SelectionMode.SELECTED) {
            selectedStrokesProvider()
        } else {
            emptyList()
        }
        val displayScale = currentCanvasScaleProvider()
        overlayView.updateSelection(
            state = selectionController.overlayState(
                previewVisible = previewVisible,
                displayScale = displayScale,
            ),
            previewRenderer = if (selectedOverlayStrokes.isEmpty()) {
                null
            } else {
                { canvas ->
                    selectedOverlayStrokes.forEach { stroke ->
                        if (previewVisible) {
                            StrokePreviewRenderer.drawStroke(canvas, stroke, alphaMultiplier = 0.85f)
                        } else {
                            StrokePreviewRenderer.drawSelectionShadow(canvas, stroke, displayScale)
                        }
                    }
                }
            },
        )
        if (selectionMenuVisibleProvider()) {
            selectionMenuAnchorSetter(
                selectionMenuAnchorForBounds(
                    selectionController.selectionBounds,
                    selectionController.transform,
                    viewportTransformProvider(),
                ),
            )
        }
    }

    fun beginSelectionMoveOrTransform(
        handle: SelectionHandle,
        pointerCanvas: Offset,
    ) {
        selectionUiController.beginSelectionMoveOrTransform(
            handle = handle,
            pointerCanvas = pointerCanvas,
            selectedImageObjectId = selectedImageObjectIdProvider(),
            selectedImageObjectProvider = selectedImageObjectProvider,
            isImageTransformHandle = ::isImageTransformHandle,
            imageTransformStartObjectSetter = imageTransformStartObjectSetter,
        )
    }

    fun updateTransformingMove(
        movePoint: Offset,
        currentPageLayoutProvider: () -> PageLayout?,
    ) {
        val gestureStart = selectionController.gestureStart ?: return
        val selectedImageObjectId = selectedImageObjectIdProvider()
        if (selectedImageObjectId != null) {
            val startImage = imageTransformStartObjectProvider() ?: return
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
            historyRedrawScheduler.requestRedraw("selection-mutated")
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
        currentBounds: SelectionBounds,
        currentPageLayoutProvider: () -> PageLayout?,
    ) {
        selectionUiController.commitSelectionTransform(
            selectedImageObjectId = selectedImageObjectIdProvider(),
            currentBounds = currentBounds,
            imageTransformStartObject = imageTransformStartObjectProvider(),
            selectedImageObjectProvider = selectedImageObjectProvider,
            replaceImageObject = replaceImageObject,
            currentPageLayoutProvider = currentPageLayoutProvider,
            transformStroke = transformStroke,
            imageTransformStartObjectSetter = imageTransformStartObjectSetter,
        )
    }

    fun cancelSelectionTransform() {
        selectionUiController.cancelSelectionTransform(
            selectedImageObjectId = selectedImageObjectIdProvider(),
            startImage = imageTransformStartObjectProvider(),
            replaceImageObject = replaceImageObject,
            imageTransformStartObjectSetter = imageTransformStartObjectSetter,
        )
    }

    fun clearSelectionUi() {
        selectionUiController.clearSelectionUi()
    }

    fun handleTouchEvent(
        input: CanvasSelectionOverlayTouchInput,
    ): Boolean {
        selectionOverlayLongPressDetector?.onTouchEvent(input.event)

        val actionIndex = input.event.actionIndex
        val pointerId = input.event.getPointerId(actionIndex)
        val pointerIndex = when (input.event.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (activePointerId != -1) input.event.findPointerIndex(activePointerId) else actionIndex
            else -> actionIndex
        }
        if (!input.selectedToolIsLasso || pointerIndex == -1) {
            return false
        }
        if (input.palmRejectionEnabled) {
            val toolType = input.event.getToolType(pointerIndex)
            val allowed =
                toolType == MotionEvent.TOOL_TYPE_STYLUS ||
                    toolType == MotionEvent.TOOL_TYPE_ERASER ||
                    input.event.isFromSource(android.view.InputDevice.SOURCE_STYLUS) ||
                    input.isSamsungSpenLike(input.event)
            if (!allowed) {
                return false
            }
        }

        val currentPoint = input.screenToDocument(Offset(input.event.getX(actionIndex), input.event.getY(actionIndex)))
        val pageIndex = resolvePageSpecForPoint(
            pageLayout = currentPageLayoutProvider(),
            documentPoint = currentPoint,
            fallbackPageWidthPx = canvasConfigProvider().dimensions?.width?.toFloat(),
            fallbackPageHeightPx = currentDocumentHeightProvider() ?: canvasConfigProvider().dimensions?.height?.toFloat(),
        )?.index

        when (input.event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                requestDisallowIntercept(true)
                activePointerId = pointerId
                val bounds = selectionController.selectionBounds
                if (bounds != null && selectionController.hasSelection()) {
                    val handle = hitSelectionHandle(
                        currentPoint,
                        bounds,
                        selectionController.transform,
                        input.selectionHandleTouchRadiusPx / input.currentScale,
                    )
                    if (handle != SelectionHandle.NONE) {
                        beginSelectionMoveOrTransform(handle, currentPoint)
                        return true
                    }
                }

                val imageObject = hitImageObject(currentPoint)
                if (imageObject != null) {
                    selectImageObject(imageObject, showMenu = true)
                    return true
                }

                if (pageIndex == null) {
                    activePointerId = -1
                    requestDisallowIntercept(false)
                    return false
                }

                beginNewLasso(currentPoint, pageIndex)
            }

            MotionEvent.ACTION_MOVE -> {
                if (activePointerId != -1) {
                    val pointerPosition = input.event.findPointerIndex(activePointerId)
                    if (pointerPosition != -1) {
                        val movePoint = input.screenToDocument(Offset(input.event.getX(pointerPosition), input.event.getY(pointerPosition)))
                        when (selectionController.mode) {
                            SelectionMode.LASSOING -> appendLassoPoint(movePoint)
                            SelectionMode.TRANSFORMING -> updateTransformingMove(
                                movePoint = movePoint,
                                currentPageLayoutProvider = currentPageLayoutProvider,
                            )
                            else -> Unit
                        }
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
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
                                    currentBounds = currentBounds,
                                    currentPageLayoutProvider = currentPageLayoutProvider,
                                )
                            }
                        }

                        else -> Unit
                    }
                    activePointerId = -1
                }
                requestDisallowIntercept(false)
            }

            MotionEvent.ACTION_CANCEL -> {
                when (selectionController.mode) {
                    SelectionMode.LASSOING -> clearSelectionUi()
                    SelectionMode.TRANSFORMING -> cancelSelectionTransform()
                    else -> Unit
                }
                activePointerId = -1
                requestDisallowIntercept(false)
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
            targetPageId = targetPageSpec.pageId,
            selectionBoundsFromStrokeData = selectionBoundsFromStrokeDataProvider,
            selectionBoundsFromStrokes = selectionBoundsFromStrokesProvider,
            buildStrokeFromData = buildStrokeFromData,
        )
    }
}
