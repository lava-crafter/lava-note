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
import android.graphics.Matrix
import android.util.Log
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
import com.lavacrafter.notes.SelectionMenuAnchor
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
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.canvas.input.LassoInputHandler
import com.lavacrafter.notes.selectionMenuAnchorForBounds
import com.lavacrafter.notes.SELECTION_ROTATION_HANDLE_OFFSET_PX
import com.lavacrafter.notes.selectionContentTransform
import com.lavacrafter.notes.transformImageObject
import com.lavacrafter.notes.math.MathWidgetRenderer

internal data class CanvasSelectionOverlayTouchInput(
    val event: MotionEvent,
    val selectedToolIsLasso: Boolean,
    val palmRejectionEnabled: Boolean,
    val isSamsungSpenLike: (MotionEvent) -> Boolean,
    val currentScale: Float,
    val screenToDocument: (Offset) -> Offset,
    val selectionHandleTouchRadiusPx: Float,
    val isPalmLikeTouch: Boolean = false,
)

internal class CanvasSelectionOverlayController(
    private val selectionController: SelectionController,
    private val selectionUiController: CanvasSelectionController,
    private val historyCanvasViewProvider: () -> HistoryCanvasView?,
    private val historyRedrawScheduler: HistoryRedrawScheduler,
    private val selectionOverlayViewProvider: () -> SelectionOverlayView?,
    private val selectedStrokesProvider: () -> List<Stroke>,
    private val selectionMenuVisibleProvider: () -> Boolean,
    private val selectionMenuAnchorSetter: (SelectionMenuAnchor?) -> Unit,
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
    selectionSessionController: SelectionSessionController,
    private val gestureState: CanvasSelectionGestureState = CanvasSelectionGestureState(),
    private val functionGeometryProvider: () -> com.lavacrafter.notes.math.MathPreparedFunctions? = { null },
) {
    private var activePointerId by gestureState::activePointerId
    private var longPressDetector by gestureState::longPressDetector
    private val lassoInputHandler = LassoInputHandler(selectionSessionController)
    private val mathWidgetRenderer = MathWidgetRenderer()

    fun setSelectionOverlayLongPressDetector(detector: GestureDetector?) {
        longPressDetector = detector
    }

    fun resetInputState() {
        activePointerId = -1
        requestDisallowIntercept(false)
    }

    private fun requestDisallowIntercept(disallow: Boolean) {
        selectionOverlayViewProvider()?.parent?.requestDisallowInterceptTouchEvent(disallow)
    }

    private fun hitImageObject(point: Offset): ImageObjectData? {
        return hitTestImageObject(imageObjectsProvider(), currentPageLayoutProvider(), point)
    }

    fun refreshSelectionOverlay(
        previewVisible: Boolean = selectionController.mode == SelectionMode.TRANSFORMING,
        isLassoTool: Boolean = false,
    ) {
        val overlayView = selectionOverlayViewProvider() ?: return
        val selectionVisible = shouldShowSelectionOverlay(
            hasSelectionBounds = selectionController.selectionBounds != null,
            hasLassoPoints = selectionController.lassoPoints.isNotEmpty(),
            previewVisible = previewVisible,
            isLassoTool = isLassoTool,
        )
        overlayView.visibility = if (selectionVisible) android.view.View.VISIBLE else android.view.View.GONE
        val selectedOverlayStrokes = if (previewVisible || selectionController.mode == SelectionMode.SELECTED) {
            selectedStrokesProvider()
        } else {
            emptyList()
        }
        val selectedOverlayMath = if (previewVisible) {
            selectionUiController.mathTransformPreviewWidgets()
        } else {
            emptyList()
        }
        val displayScale = currentCanvasScaleProvider()
        overlayView.updateSelection(
            state = selectionController.overlayState(
                previewVisible = previewVisible,
                displayScale = displayScale,
            ),
            previewRenderer = if (selectedOverlayStrokes.isEmpty() && selectedOverlayMath.isEmpty()) {
                null
            } else {
                { canvas ->
                    selectedOverlayStrokes.forEach { stroke ->
                        canvas.save()
                        try {
                            if (stroke.coordinateSpace == StrokeCoordinateSpace.PageLocal) {
                                currentPageLayoutProvider()?.pageRect(stroke.pageIndex)?.let { pageRect ->
                                    canvas.translate(pageRect.left, pageRect.top)
                                }
                            }
                            if (previewVisible) {
                                StrokePreviewRenderer.drawStroke(canvas, stroke, alphaMultiplier = 0.85f)
                            } else {
                                StrokePreviewRenderer.drawSelectionShadow(canvas, stroke, displayScale)
                            }
                        } finally {
                            canvas.restore()
                        }
                    }
                    selectedOverlayMath.forEach { widget ->
                        mathWidgetRenderer.preparedFunctions = functionGeometryProvider()
                        mathWidgetRenderer.text = com.lavacrafter.notes.math.MathRenderText.of(overlayView.context)
                        mathWidgetRenderer.drawBody(canvas, widget, displayScale)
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
        val elementTransform = computeSelectionTransform(gestureStart, movePoint)
        selectionController.transform = elementTransform
        selectionUiController.previewNonStrokeTransform(
            selectionContentTransform(elementTransform, gestureStart.transform),
            gestureStart.bounds,
        )
        refreshSelectionOverlay(
            previewVisible = true,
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
        if (!isLassoGestureAction(input.event.actionMasked)) return false
        longPressDetector?.onTouchEvent(input.event)
        val modeBefore = selectionController.mode
        val handled = lassoInputHandler.handleLassoTouchEvent(
            event = input.event,
            activePointerId = activePointerId,
            selectedToolIsLasso = input.selectedToolIsLasso,
            palmRejectionEnabled = input.palmRejectionEnabled,
            isSamsungSpenLike = input.isSamsungSpenLike,
            currentScale = input.currentScale,
            screenToDocument = input.screenToDocument,
            resolvePageIndexForPoint = { point ->
                resolvePageSpecForPoint(
                    pageLayout = currentPageLayoutProvider(),
                    documentPoint = point,
                    fallbackPageWidthPx = canvasConfigProvider().dimensions?.width?.toFloat(),
                    fallbackPageHeightPx = currentDocumentHeightProvider()
                        ?: canvasConfigProvider().dimensions?.height?.toFloat(),
                )?.index
            },
            hitSelectionHandle = { point, bounds, transform, cornerRadius, edgeRadius, rotationRadius, rotationOffset ->
                hitTestSelectionTouchHandle(
                    point = point,
                    bounds = bounds,
                    transform = transform,
                    cornerRadius = cornerRadius,
                    edgeRadius = edgeRadius,
                    rotationRadius = rotationRadius,
                    rotationHandleOffset = rotationOffset,
                    edgeResizeEnabled = selectionController.edgeResizeEnabled,
                )
            },
            hitImageObject = ::hitImageObject,
            onRequestDisallowIntercept = ::requestDisallowIntercept,
            onSetActivePointerId = { activePointerId = it },
            onBeginSelectionMoveOrTransform = ::beginSelectionMoveOrTransform,
            onSelectImageObject = { selectImageObject(it, showMenu = true) },
            onBeginNewLasso = ::beginNewLasso,
            onAppendLassoPoint = ::appendLassoPoint,
            onTransformingMove = {
                updateTransformingMove(it, currentPageLayoutProvider)
            },
            onFinalizeLassoSelection = {
                if (!finalizeLassoSelection()) clearSelectionUi()
            },
            onCommitSelectionTransform = {
                selectionController.selectionBounds?.let {
                    commitSelectionTransform(it, currentPageLayoutProvider)
                }
            },
            onClearSelectionUi = ::clearSelectionUi,
            onCancelSelectionTransform = ::cancelSelectionTransform,
            onClearActiveLassoPageIndex = { selectionUiController.clearActiveLassoPageIndex() },
            selectionHandleTouchRadiusPx = input.selectionHandleTouchRadiusPx,
        )
        Log.d(
            LASSO_INPUT_LOG_TAG,
            "action=${input.event.actionMasked} handled=$handled toolLasso=${input.selectedToolIsLasso} " +
                "mode=$modeBefore->${selectionController.mode} pointer=$activePointerId " +
                "points=${selectionController.lassoPoints.size} overlay=${selectionOverlayViewProvider()?.visibility}",
        )
        return handled
    }

    fun handleFingerSelectionTransformEvent(input: CanvasSelectionOverlayTouchInput): Boolean {
        val event = input.event
        if (!input.selectedToolIsLasso || input.isPalmLikeTouch) return false

        if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && activePointerId != -1) {
            cancelSelectionTransform()
            activePointerId = -1
            requestDisallowIntercept(false)
            return false
        }

        return when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val pointerIndex = event.actionIndex
                if (event.getToolType(pointerIndex) != MotionEvent.TOOL_TYPE_FINGER) return false
                val bounds = selectionController.selectionBounds ?: return false
                if (!selectionController.hasSelection()) return false
                val point = input.screenToDocument(Offset(event.getX(pointerIndex), event.getY(pointerIndex)))
                val handle = hitTestSelectionTouchHandle(
                    point = point,
                    bounds = bounds,
                    transform = selectionController.transform,
                    cornerRadius = input.selectionHandleTouchRadiusPx / input.currentScale,
                    edgeRadius = (input.selectionHandleTouchRadiusPx * 0.58f) / input.currentScale,
                    rotationRadius = (input.selectionHandleTouchRadiusPx * 0.48f) / input.currentScale,
                    rotationHandleOffset = SELECTION_ROTATION_HANDLE_OFFSET_PX / input.currentScale,
                    edgeResizeEnabled = selectionController.edgeResizeEnabled,
                )
                if (handle == SelectionHandle.NONE) return false
                activePointerId = event.getPointerId(pointerIndex)
                requestDisallowIntercept(true)
                beginSelectionMoveOrTransform(handle, point)
                true
            }

            MotionEvent.ACTION_MOVE -> {
                val pointerIndex = event.findPointerIndex(activePointerId)
                if (activePointerId == -1 || pointerIndex == -1 || selectionController.mode != SelectionMode.TRANSFORMING) {
                    false
                } else {
                    updateTransformingMove(
                        input.screenToDocument(Offset(event.getX(pointerIndex), event.getY(pointerIndex))),
                        currentPageLayoutProvider,
                    )
                    true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val pointerIndex = event.actionIndex
                if (activePointerId == -1 || event.getPointerId(pointerIndex) != activePointerId) {
                    false
                } else {
                    selectionController.selectionBounds?.let {
                        commitSelectionTransform(it, currentPageLayoutProvider)
                    }
                    activePointerId = -1
                    requestDisallowIntercept(false)
                    true
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                if (activePointerId == -1) {
                    false
                } else {
                    cancelSelectionTransform()
                    activePointerId = -1
                    requestDisallowIntercept(false)
                    true
                }
            }

            else -> activePointerId != -1
        }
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
            targetPageRect = pageLayout?.pageRect(targetPageSpec) ?: RectF(
                0f,
                targetPageSpec.topPx,
                targetPageSpec.widthPx,
                targetPageSpec.bottomPx,
            ),
            sourcePageRectForIndex = { pageIndex -> pageLayout?.pageRect(pageIndex) },
            selectionBoundsFromStrokeData = selectionBoundsFromStrokeDataProvider,
            selectionBoundsFromStrokes = selectionBoundsFromStrokesProvider,
            buildStrokeFromData = buildStrokeFromData,
        )
    }
}

internal fun shouldShowSelectionOverlay(
    hasSelectionBounds: Boolean,
    hasLassoPoints: Boolean,
    previewVisible: Boolean,
    isLassoTool: Boolean,
): Boolean = hasSelectionBounds || hasLassoPoints || previewVisible || isLassoTool

private const val LASSO_INPUT_LOG_TAG = "LassoInput"
