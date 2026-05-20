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

import android.graphics.Matrix
import android.graphics.RectF
import android.view.InputDevice
import android.view.MotionEvent
import android.widget.OverScroller
import androidx.compose.ui.geometry.Offset
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.LowLatencyInProgressStrokesHost
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.manager.StrokePredictionSession
import com.lavacrafter.notes.manager.resolveStrokePredictionProfile
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.math.MathEditorOperation
import com.lavacrafter.notes.math.MathEditorRequest
import com.lavacrafter.notes.math.MathPointDefinitionMode
import com.lavacrafter.notes.math.MathWidgetPickTarget
import com.lavacrafter.notes.math.applyCanvasSelection
import com.lavacrafter.notes.math.asPreview
import com.lavacrafter.notes.math.widgetIndexOrNull
import com.lavacrafter.notes.ink.InkInputBackend
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
import com.lavacrafter.notes.model.ToolType
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

@Suppress("LongParameterList", "TooManyFunctions")
internal class LowLatencyTouchDispatcher(
    private val state: CanvasUiState,
    private val isStylusLikeToolType: (Int) -> Boolean,
    private val isSamsungSpenLike: (MotionEvent) -> Boolean,
    private val viewportTransformProvider: () -> CanvasViewportTransform,
    private val currentCanvasScale: () -> Float,
    private val minCanvasScale: () -> Float,
    private val viewportSizeProvider: () -> Pair<Float, Float>,
    private val currentPageLayout: () -> PageLayout?,
    private val currentDocumentHeightPx: () -> Float?,
    private val canvasConfig: () -> CanvasConfig,
    private val resolvePageSpecForPoint: (Offset) -> PageSpec?,
    private val displayRefreshRate: () -> Float,
    private val currentBrush: () -> Brush,
    private val currentStrokeUnitLengthCm: () -> Float,
    private val currentMathPageWidgets: () -> List<com.lavacrafter.notes.math.MathWidget>,
    private val mathEditorRequest: () -> MathEditorRequest,
    private val mathModeEnabled: () -> Boolean,
    private val showMathEditor: () -> Boolean,
    private val mathTouchRouter: com.lavacrafter.notes.math.MathTouchRouter,
    private val onMathSelectionPreview: (Int?) -> Unit,
    private val onCommitMathSelection: (MathEditorRequest) -> Unit,
    private val onRefreshMathOverlay: () -> Unit,
    private val onMathEditorRequestRequiresCanvasSelection: () -> Boolean,
    private val onMathTouchEvent: (MotionEvent) -> Boolean,
    private val onPickMathTargetAt: (Offset) -> MathWidgetPickTarget?,
    private val onStylusPointPreviewPinnedChanged: (Boolean) -> Unit,
    private val snapIntegerPointForStylus: (Offset, Offset, CanvasViewportTransform, Float) -> Offset,
    private val distance: (Offset, Offset) -> Float,
    private val buildMathWidgetsFromRequest: (MathEditorRequest, List<com.lavacrafter.notes.math.MathWidget>, Int) -> List<com.lavacrafter.notes.math.MathWidget>,
    private val selectedToolTypeProvider: () -> ToolType,
    private val palmRejectionEnabled: () -> Boolean,
    private val selectedImageObjectId: () -> Long?,
    private val imageTransformStartObject: () -> ImageObjectData?,
    private val replaceImageObject: (ImageObjectData) -> Unit,
    private val historyCanvasViewRebuild: () -> Unit,
    private val selectionController: com.lavacrafter.notes.SelectionController,
    private val strokeSelectionState: com.lavacrafter.notes.StrokeSelectionState,
    private val selectionOverlayViewParentDisallowIntercept: (Boolean) -> Unit,
    private val selectionOverlayViewClearSelection: () -> Unit,
    private val selectionOverlayVisible: () -> Boolean,
    private val selectionOverlayLongPressDetector: () -> android.view.GestureDetector?,
    private val onBeginSelectionMoveOrTransform: (com.lavacrafter.notes.SelectionHandle, Offset) -> Unit,
    private val onBeginNewLasso: (Offset, Int) -> Unit,
    private val onTransformingMove: (Offset) -> Unit,
    private val onFinalizeLassoSelection: () -> Unit,
    private val onCommitSelectionTransform: () -> Unit,
    private val onClearSelectionUi: () -> Unit,
    private val onCancelSelectionTransform: () -> Unit,
    private val onRefreshSelectionOverlay: (Boolean, Boolean) -> Unit,
    private val onCurrentPageIndexForPoint: (Offset) -> Int?,
    private val hitSelectionHandle: (Offset, com.lavacrafter.notes.SelectionBounds, com.lavacrafter.notes.SelectionTransform, Float, Float, Float, Float) -> com.lavacrafter.notes.SelectionHandle,
    private val hitImageObject: (Offset) -> ImageObjectData?,
    private val selectionHandleTouchRadiusPx: Float,
    private val activePointerId: () -> Int,
    private val onActivePointerIdChanged: (Int) -> Unit,
    private val onActivePredictionSessionChanged: (StrokePredictionSession?) -> Unit,
    private val onInProgressInkIdChanged: (InProgressStrokeId?) -> Unit,
    private val onInProgressStrokeIdChanged: (Int?) -> Unit,
    private val onActiveStrokePageIndexChanged: (Int?) -> Unit,
    private val onActiveStrokePageBoundsChanged: (RectF?) -> Unit,
    private val onActiveStrokeEventToDocumentMatrixChanged: (Matrix?) -> Unit,
    private val onInProgressOverlayVisibleChanged: (Boolean) -> Unit,
    private val onCursorPositionChanged: (Offset?) -> Unit,
    private val onIsEraserActiveChanged: (Boolean) -> Unit,
    private val onRefreshInProgressOverlayVisibility: () -> Unit,
    private val onLowLatencyHostRender: () -> Unit,
    private val onTouchNavigationPoints: (MotionEvent, Boolean) -> List<Offset>,
    private val onUpdateTouchNavigationTracking: (List<Offset>) -> Unit,
    private val onApplyTouchNavigationGesture: (MotionEvent) -> Boolean,
    private val commitAndDrainFinishedSdkStrokes: (InProgressStrokesView, Map<InProgressStrokeId, InkStroke>?) -> Int,
    private val commitOrQueueFinishedStroke: (Stroke) -> Unit,
    private val eraseStrokesAt: (Float, Float, Float, Int) -> List<Stroke>,
    private val noteId: Long,
    private val drawingData: DrawingData,
    private val contentRepository: DocumentSource,
    private val historyController: CanvasHistoryController,
    private val historyCanvasViewRef: () -> com.lavacrafter.notes.HistoryCanvasView?,
    private val inProgressInkBrushes: MutableMap<InProgressStrokeId, Brush>,
    private val committedInkIds: MutableMap<InProgressStrokeId, Boolean>,
    private val pendingStrokesByInkId: MutableMap<InProgressStrokeId, Stroke>,
    private val pendingFinishedInkIds: MutableMap<InProgressStrokeId, Boolean>,
    private val pendingOperationCount: AtomicInteger,
    private val persistChanges: (String, suspend () -> Unit) -> kotlinx.coroutines.Job,
    private val recordPendingOperation: () -> Unit,
    private val compactNow: () -> kotlinx.coroutines.Job?,
    private val persistImageObjects: () -> Unit,
    private val mathOverlayViewRef: () -> com.lavacrafter.notes.math.MathOverlayView?,
    private val lowLatencyHostRef: () -> LowLatencyInProgressStrokesHost?,
    private val inkBackend: InkInputBackend,
) {
    fun onTouch(inkView: InProgressStrokesView, rawEvent: MotionEvent): Boolean {
        val event = rawEvent
        val actionIndex = event.actionIndex
        val pointerId = event.getPointerId(actionIndex)
        val toolCheckIndex = when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (activePointerId() != -1) event.findPointerIndex(activePointerId()) else actionIndex
            else -> actionIndex
        }
        val toolType = if (toolCheckIndex != -1) event.getToolType(toolCheckIndex) else MotionEvent.TOOL_TYPE_UNKNOWN
        val deviceName = event.device?.name?.orEmpty().orEmpty()
        val isStylusSource = event.isFromSource(InputDevice.SOURCE_STYLUS)
        val isStylusLikeTool = isStylusLikeToolType(toolType) || isStylusSource || isSamsungSpenLike(event)
        val isStylusOnlyNavigationCandidate = palmRejectionEnabled() && selectedToolTypeProvider() != ToolType.LASSO

        val isActivePointerStylus = if (activePointerId() != -1) {
            val idx = event.findPointerIndex(activePointerId())
            if (idx != -1) {
                val type = event.getToolType(idx)
                isStylusLikeToolType(type)
            } else false
        } else false

        if (state.touchNavigationActive && isStylusLikeTool && (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN)) {
            onUpdateTouchNavigationTracking(emptyList())
        }

        if (isStylusOnlyNavigationCandidate && !isStylusLikeTool && !isActivePointerStylus) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN,
                MotionEvent.ACTION_POINTER_DOWN -> {
                    onUpdateTouchNavigationTracking(onTouchNavigationPoints(event, false))
                    return true
                }
                MotionEvent.ACTION_MOVE -> if (state.touchNavigationActive) {
                    onApplyTouchNavigationGesture(event)
                    return true
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_POINTER_UP -> if (state.touchNavigationActive) {
                    onUpdateTouchNavigationTracking(onTouchNavigationPoints(event, true))
                    return true
                }
                MotionEvent.ACTION_CANCEL -> if (state.touchNavigationActive) {
                    onUpdateTouchNavigationTracking(emptyList())
                    return true
                }
            }
        }

        if (rawEvent.pointerCount >= 2 && !isStylusLikeTool && !isActivePointerStylus) {
            val canceledInkId = state.inProgressInkId
            if (canceledInkId != null && activePointerId() != -1) {
                val cancelEvent = MotionEvent.obtain(event)
                cancelEvent.action = MotionEvent.ACTION_CANCEL
                try {
                    inkView.removeCallbacks(null)
                } finally {
                    cancelEvent.recycle()
                }
            }
            onActivePredictionSessionChanged(null)
            onInProgressInkIdChanged(null)
            onInProgressStrokeIdChanged(null)
            onActiveStrokePageIndexChanged(null)
            onActiveStrokePageBoundsChanged(null)
            onActivePointerIdChanged(-1)
            onActiveStrokeEventToDocumentMatrixChanged(null)
            onInProgressOverlayVisibleChanged(false)
            onRefreshInProgressOverlayVisibility()
            return false
        }

        val viewport = viewportTransformProvider()
        val currentScale = viewport.safeScale
        val eventToDocumentMatrix = state.activeStrokeEventToDocumentMatrix ?: viewport.screenToDocumentMatrix()
        val documentEvent = MotionEvent.obtain(event)
        documentEvent.transform(eventToDocumentMatrix)

        val documentPoint = Offset(documentEvent.getX(actionIndex), documentEvent.getY(actionIndex))
        fun touchSummary(): String {
            return "action=${event.actionMasked} actionIndex=$actionIndex pointerCount=${event.pointerCount} toolType=$toolType stylusSource=$isStylusSource device=$deviceName selectedTool=${selectedToolTypeProvider()} mathMode=${mathModeEnabled()} showMathEditor=${showMathEditor()} activePointerId=${activePointerId()} inProgressInkId=${state.inProgressInkId} inProgressStrokeId=${state.inProgressStrokeId} scale=$currentScale docPoint=(${documentPoint.x},${documentPoint.y})"
        }

        if (mathModeEnabled() && toolType == MotionEvent.TOOL_TYPE_FINGER && !isStylusSource) {
            val mathHandled = onMathTouchEvent(documentEvent)
            if (mathHandled) {
                documentEvent.recycle()
                return true
            }
        }

        if (mathModeEnabled() && showMathEditor() && onMathEditorRequestRequiresCanvasSelection() && isStylusLikeTool) {
            val currentRequest = mathEditorRequest()
            val screenPoint = Offset(event.getX(actionIndex), event.getY(actionIndex))
            val target = onPickMathTargetAt(documentPoint)
            val supportsPinnedPointHover =
                currentRequest.operation == MathEditorOperation.POINT &&
                    currentRequest.pointMode in setOf(MathPointDefinitionMode.COORDINATE, MathPointDefinitionMode.INTEGER)

            val selectionPoint = if (isStylusLikeTool && (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN)) {
                snapIntegerPointForStylus(documentPoint, screenPoint, viewport, 18f)
            } else {
                documentPoint
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER,
                MotionEvent.ACTION_HOVER_MOVE -> {
                    val previewRequest = when {
                        supportsPinnedPointHover && !state.stylusPointPreviewPinned -> {
                            val isIntegerPoint = currentRequest.pointMode == MathPointDefinitionMode.INTEGER
                            val hoverPoint = if (target is com.lavacrafter.notes.math.MathWidgetPickTarget.PointOnLine) {
                                target.projectedPoint
                            } else if (isIntegerPoint) {
                                Offset(selectionPoint.x.roundToInt().toFloat(), selectionPoint.y.roundToInt().toFloat())
                            } else {
                                selectionPoint
                            }
                            currentRequest.copy(
                                point = hoverPoint,
                                pointConstraintWidgetId = if (target is com.lavacrafter.notes.math.MathWidgetPickTarget.PointOnLine) target.widgetId else null,
                                pointConstraintLineIndex = if (target is com.lavacrafter.notes.math.MathWidgetPickTarget.PointOnLine) target.lineIndex else null,
                            )
                        }
                        currentRequest.operation == MathEditorOperation.CIRCLE &&
                            currentRequest.circleMode == com.lavacrafter.notes.math.MathCircleDefinitionMode.RADIUS &&
                            currentRequest.circleCenter != null -> {
                            val circleCenter = currentRequest.circleCenter
                            currentRequest.copy(
                                circleRadiusPoint = selectionPoint,
                                circleRadius = distance(circleCenter, selectionPoint),
                            )
                        }
                        else -> null
                    }
                    if (previewRequest != null && previewRequest != currentRequest) {
                        onCommitMathSelection(previewRequest)
                        mathOverlayViewRef()?.previewWidgets = if (showMathEditor()) {
                            buildMathWidgetsFromRequest(previewRequest, currentMathPageWidgets(), state.activeMathPageIndex).map { it.asPreview() }
                        } else {
                            emptyList()
                        }
                        onRefreshMathOverlay()
                    }
                    onMathSelectionPreview(target.widgetIndexOrNull(currentMathPageWidgets()))
                }
                MotionEvent.ACTION_HOVER_EXIT,
                MotionEvent.ACTION_CANCEL -> {
                    onMathSelectionPreview(null)
                }
                MotionEvent.ACTION_DOWN,
                MotionEvent.ACTION_POINTER_DOWN -> {
                    val updatedRequest = currentRequest.applyCanvasSelection(
                        target = target,
                        documentPoint = selectionPoint,
                        widgets = currentMathPageWidgets(),
                    )
                    if (supportsPinnedPointHover) {
                        onStylusPointPreviewPinnedChanged(true)
                    }
                    if (updatedRequest != currentRequest) {
                        onCommitMathSelection(updatedRequest)
                    } else {
                        onMathSelectionPreview(null)
                    }
                }
                else -> Unit
            }
            documentEvent.recycle()
            return true
        }

        if (toolCheckIndex != -1) {
            if (
                palmRejectionEnabled() &&
                    selectedToolTypeProvider() != ToolType.LASSO &&
                    (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) &&
                    !isStylusLikeTool
            ) {
                documentEvent.recycle(); return isActivePointerStylus
            }
        }

        val isSideButtonPressed = (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
        val effectivelyEraser = selectedToolTypeProvider() == ToolType.ERASER || isSideButtonPressed
        val documentHeightPx = currentDocumentHeightPx()
        val layout = currentPageLayout()
        val pageSpec = resolvePageSpecForPoint(documentPoint)
        val pageWidthPx = pageSpec?.widthPx ?: canvasConfig().dimensions?.width?.toFloat()

        if (selectedToolTypeProvider() == ToolType.LASSO) {
            onActivePredictionSessionChanged(null)
            documentEvent.recycle(); return false
        }

        if ((event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) && state.inProgressInkId != null && pointerId != activePointerId()) {
            onActivePredictionSessionChanged(null)
            state.inProgressInkId?.let { staleInkId ->
                committedInkIds.remove(staleInkId)
                pendingStrokesByInkId.remove(staleInkId)
                pendingFinishedInkIds.remove(staleInkId)
                inProgressInkBrushes.remove(staleInkId)
            }
            onInProgressInkIdChanged(null)
            onInProgressStrokeIdChanged(null)
            onActiveStrokePageIndexChanged(null)
            onActiveStrokePageBoundsChanged(null)
            onActivePointerIdChanged(-1)
            onActiveStrokeEventToDocumentMatrixChanged(null)
            onInProgressOverlayVisibleChanged(false)
        }

        if (effectivelyEraser) {
            onActivePredictionSessionChanged(null)
            when (event.actionMasked) {
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                    onCursorPositionChanged(null)
                    onIsEraserActiveChanged(false)
                }
                else -> {
                    val rawIdx = if (activePointerId() != -1) rawEvent.findPointerIndex(activePointerId()).takeIf { it != -1 } ?: rawEvent.actionIndex else rawEvent.actionIndex
                    if (rawIdx != -1) {
                        onCursorPositionChanged(Offset(documentEvent.getX(rawIdx), documentEvent.getY(rawIdx)))
                    }
                    onIsEraserActiveChanged(true)
                }
            }
        } else {
            onCursorPositionChanged(null)
            onIsEraserActiveChanged(false)
        }

        var handled = true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (state.inProgressInkId == null) {
                    if (effectivelyEraser) {
                        val resolvedPageSpec = pageSpec ?: run { documentEvent.recycle(); return false }
                        onActivePointerIdChanged(pointerId)
                        onActiveStrokeEventToDocumentMatrixChanged(Matrix(eventToDocumentMatrix))
                        onActiveStrokePageIndexChanged(resolvedPageSpec.index)
                        onActiveStrokePageBoundsChanged(RectF(0f, resolvedPageSpec.topPx, resolvedPageSpec.widthPx, resolvedPageSpec.bottomPx))
                        val removedStrokes = eraseStrokesAt(documentEvent.getX(actionIndex), documentEvent.getY(actionIndex), (40f / 2f) / currentScale, resolvedPageSpec.index)
                        if (removedStrokes.isNotEmpty()) {
                            val removedIds = removedStrokes.map { it.id }
                            persistChanges("appendRemoveMany noteId=$noteId ids=${removedIds.size}") {
                                contentRepository.appendRemoveMany(noteId, removedIds)
                                recordPendingOperation()
                                if (pendingOperationCount.get() >= 50) {
                                    compactNow()
                                }
                            }
                        }
                        historyCanvasViewRef()?.rebuildHistory()
                    } else {
                        commitAndDrainFinishedSdkStrokes(inkView, null)
                        if (event.findPointerIndex(pointerId) == -1) {
                            documentEvent.recycle(); return false
                        }
                        val resolvedPageSpec = pageSpec ?: run { documentEvent.recycle(); return false }
                        onActivePointerIdChanged(pointerId)
                        onUpdateTouchNavigationTracking(emptyList())
                        val strokeEventToDocumentMatrix = Matrix(eventToDocumentMatrix)
                        onActiveStrokeEventToDocumentMatrixChanged(Matrix().apply { set(strokeEventToDocumentMatrix) })
                        val activeBrush = currentBrush()
                        val predictionProfile = resolveStrokePredictionProfile(
                            refreshRateHz = displayRefreshRate(),
                            isStylusInput = isStylusLikeTool,
                            isSamsungSpenLike = isSamsungSpenLike(event),
                        )
                        onActivePredictionSessionChanged(if (predictionProfile.enabled) StrokePredictionSession(predictionProfile) else null)
                        state.activePredictionSession?.record(event)
                        onActiveStrokePageIndexChanged(resolvedPageSpec.index)
                        val pageBounds = RectF(0f, resolvedPageSpec.topPx, resolvedPageSpec.widthPx, resolvedPageSpec.bottomPx)
                        onActiveStrokePageBoundsChanged(pageBounds)
                        state.inProgressStrokeClipBounds = RectF(pageBounds)
                        state.inProgressStrokeId = inkBackend.startStroke(event, activeBrush, resolvedPageSpec.index, pageBounds, currentStrokeUnitLengthCm())
                        val inkBrush = inkBackend.createInkBrush(activeBrush)
                        val inkInputTransform = viewportTransformProvider().inkInputTransform()
                        state.inProgressInkId = inkBackend.startInkStroke(inkView, event, pointerId, inkBrush, strokeEventToDocumentMatrix, inkInputTransform.strokeToWorldMatrix)
                        onLowLatencyHostRender()
                        state.inProgressInkId?.let { inProgressInkBrushes[it] = activeBrush }
                        onInProgressOverlayVisibleChanged(true)
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (activePointerId() != -1) {
                    val pointerIndex = event.findPointerIndex(activePointerId())
                    if (pointerIndex != -1) {
                        if (effectivelyEraser) {
                            val eraserPageIndex = state.activeStrokePageIndex ?: return false
                            val removedStrokes = eraseStrokesAt(documentEvent.getX(pointerIndex), documentEvent.getY(pointerIndex), (40f / 2f) / currentScale, eraserPageIndex)
                            if (removedStrokes.isNotEmpty()) {
                                val removedIds = removedStrokes.map { it.id }
                                persistChanges("appendRemoveMany noteId=$noteId ids=${removedIds.size}") {
                                    contentRepository.appendRemoveMany(noteId, removedIds)
                                    recordPendingOperation()
                                    if (pendingOperationCount.get() >= 50) compactNow()
                                }
                            }
                            historyCanvasViewRef()?.rebuildHistory()
                        } else {
                            val predictionEvent = state.activePredictionSession?.record(event)
                            state.inProgressInkId?.let { inkId ->
                                if (predictionEvent != null) {
                                    inkBackend.addToInkStroke(inkView, event, activePointerId(), inkId, predictionEvent)
                                } else {
                                    inkBackend.addToInkStroke(inkView, event, activePointerId(), inkId)
                                }
                            }
                            state.inProgressStrokeId?.let { id ->
                                inkBackend.addToStroke(id, documentEvent, pointerIndex)
                            }
                        }
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (pointerId == activePointerId()) {
                    val inkId = state.inProgressInkId
                    if (inkId != null) {
                        val finishedStroke = state.inProgressStrokeId?.let { inkBackend.finishStroke(it, documentEvent) }
                        if (finishedStroke != null) pendingStrokesByInkId[inkId] = finishedStroke
                        state.activePredictionSession?.record(event)
                        inkBackend.finishInkStroke(inkView, event, activePointerId(), inkId)
                        onLowLatencyHostRender()
                        val committedCount = commitAndDrainFinishedSdkStrokes(inkView, null)
                        if (committedCount == 0 && finishedStroke != null) {
                            // wait for SDK callback
                        }
                    }
                    onActivePredictionSessionChanged(null)
                    onInProgressInkIdChanged(null)
                    onInProgressStrokeIdChanged(null)
                    onActiveStrokePageIndexChanged(null)
                    onActiveStrokePageBoundsChanged(null)
                    onActivePointerIdChanged(-1)
                    onActiveStrokeEventToDocumentMatrixChanged(null)
                    onRefreshInProgressOverlayVisibility()
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                val canceledInkId = state.inProgressInkId
                val canceledStrokeId = state.inProgressStrokeId
                val canceledStroke = canceledStrokeId?.let { inkBackend.finishStroke(it, documentEvent) }
                state.activePredictionSession?.record(event)
                if (canceledInkId != null && canceledStroke != null) {
                    pendingStrokesByInkId[canceledInkId] = canceledStroke
                    try {
                        inkBackend.finishInkStroke(inkView, event, activePointerId(), canceledInkId)
                        commitAndDrainFinishedSdkStrokes(inkView, null)
                    } catch (_: Throwable) {
                        commitOrQueueFinishedStroke(canceledStroke)
                    }
                } else if (canceledStroke != null) {
                    commitOrQueueFinishedStroke(canceledStroke)
                } else {
                    canceledInkId?.let { inkBackend.cancelInkStroke(inkView, it, event) }
                    onLowLatencyHostRender()
                    canceledStrokeId?.let { inkBackend.cancelStroke(it) }
                }
                canceledInkId?.let {
                    inProgressInkBrushes.remove(it)
                    committedInkIds.remove(it)
                    pendingStrokesByInkId.remove(it)
                    pendingFinishedInkIds.remove(it)
                }
                onActivePredictionSessionChanged(null)
                onInProgressInkIdChanged(null)
                onInProgressStrokeIdChanged(null)
                onActiveStrokePageIndexChanged(null)
                onActiveStrokePageBoundsChanged(null)
                onActivePointerIdChanged(-1)
                onActiveStrokeEventToDocumentMatrixChanged(null)
                onRefreshInProgressOverlayVisibility()
            }
            else -> handled = false
        }

        documentEvent.recycle(); return handled
    }
}
