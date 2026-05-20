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
import androidx.compose.ui.geometry.Offset
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.ink.InkInputBackend
import com.lavacrafter.notes.manager.StrokePredictionSession
import com.lavacrafter.notes.manager.resolveStrokePredictionProfile
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
import com.lavacrafter.notes.model.ToolType
import java.util.concurrent.atomic.AtomicInteger

internal class LowLatencyTouchDispatcher(
    private val state: CanvasUiState,
    private val isStylusLikeToolType: (Int) -> Boolean,
    private val isSamsungSpenLike: (MotionEvent) -> Boolean,
    private val viewportTransformProvider: () -> CanvasViewportTransform,
    private val currentCanvasScale: () -> Float,
    private val currentPageLayout: () -> PageLayout?,
    private val currentDocumentHeightPx: () -> Float?,
    private val canvasConfig: () -> CanvasConfig,
    private val resolvePageSpecForPoint: (Offset) -> PageSpec?,
    private val displayRefreshRate: () -> Float,
    private val currentBrush: () -> Brush,
    private val currentStrokeUnitLengthCm: () -> Float,
    private val selectedToolType: () -> ToolType,
    private val palmRejectionEnabled: () -> Boolean,
    private val onTouchNavigationPoints: (MotionEvent, Boolean) -> List<Offset>,
    private val onUpdateTouchNavigationTracking: (List<Offset>) -> Unit,
    private val onApplyTouchNavigationGesture: (MotionEvent) -> Boolean,
    private val commitAndDrainFinishedSdkStrokes: (InProgressStrokesView, Map<InProgressStrokeId, InkStroke>?) -> Int,
    private val commitOrQueueFinishedStroke: (Stroke) -> Unit,
    private val eraseStrokesAt: (Float, Float, Float, Int) -> List<Stroke>,
    private val noteId: Long,
    private val contentRepository: DocumentSource,
    private val pendingOperationCount: AtomicInteger,
    private val persistChanges: (String, suspend () -> Unit) -> kotlinx.coroutines.Job,
    private val recordPendingOperation: () -> Unit,
    private val compactNow: () -> kotlinx.coroutines.Job?,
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
    private val inProgressInkBrushes: MutableMap<InProgressStrokeId, Brush>,
    private val committedInkIds: MutableMap<InProgressStrokeId, Boolean>,
    private val pendingStrokesByInkId: MutableMap<InProgressStrokeId, Stroke>,
    private val pendingFinishedInkIds: MutableMap<InProgressStrokeId, Boolean>,
    private val inkBackend: InkInputBackend,
) {
    private val eraserInputHandler = EraserInputHandler(
        state = state,
        eraseStrokesAt = eraseStrokesAt,
        onActivePredictionSessionChanged = onActivePredictionSessionChanged,
        onCursorPositionChanged = onCursorPositionChanged,
        onIsEraserActiveChanged = onIsEraserActiveChanged,
        onActivePointerIdChanged = onActivePointerIdChanged,
        onActiveStrokePageIndexChanged = onActiveStrokePageIndexChanged,
        onActiveStrokePageBoundsChanged = onActiveStrokePageBoundsChanged,
        onActiveStrokeEventToDocumentMatrixChanged = onActiveStrokeEventToDocumentMatrixChanged,
        persistChanges = persistChanges,
        recordPendingOperation = recordPendingOperation,
        compactNow = compactNow,
        noteId = noteId,
        contentRepository = contentRepository,
        pendingOperationCount = pendingOperationCount,
    )
    private val inkStrokeInputHandler = InkStrokeInputHandler(
        state = state,
        currentBrush = currentBrush,
        currentStrokeUnitLengthCm = currentStrokeUnitLengthCm,
        displayRefreshRate = displayRefreshRate,
        isSamsungSpenLike = isSamsungSpenLike,
        commitAndDrainFinishedSdkStrokes = commitAndDrainFinishedSdkStrokes,
        commitOrQueueFinishedStroke = commitOrQueueFinishedStroke,
        onUpdateTouchNavigationTracking = onUpdateTouchNavigationTracking,
        onActivePointerIdChanged = onActivePointerIdChanged,
        onActivePredictionSessionChanged = onActivePredictionSessionChanged,
        onInProgressInkIdChanged = onInProgressInkIdChanged,
        onInProgressStrokeIdChanged = onInProgressStrokeIdChanged,
        onActiveStrokePageIndexChanged = onActiveStrokePageIndexChanged,
        onActiveStrokePageBoundsChanged = onActiveStrokePageBoundsChanged,
        onActiveStrokeEventToDocumentMatrixChanged = onActiveStrokeEventToDocumentMatrixChanged,
        onInProgressOverlayVisibleChanged = onInProgressOverlayVisibleChanged,
        onRefreshInProgressOverlayVisibility = onRefreshInProgressOverlayVisibility,
        onLowLatencyHostRender = onLowLatencyHostRender,
        viewportProvider = viewportTransformProvider,
        inkBackend = inkBackend,
        inProgressInkBrushes = inProgressInkBrushes,
        committedInkIds = committedInkIds,
        pendingStrokesByInkId = pendingStrokesByInkId,
        pendingFinishedInkIds = pendingFinishedInkIds,
    )

    fun onTouch(inkView: InProgressStrokesView, rawEvent: MotionEvent, activePointerId: Int): Boolean {
        val event = rawEvent
        val actionIndex = event.actionIndex
        val pointerId = event.getPointerId(actionIndex)
        val toolCheckIndex = when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (activePointerId != -1) event.findPointerIndex(activePointerId) else actionIndex
            else -> actionIndex
        }
        val toolType = if (toolCheckIndex != -1) event.getToolType(toolCheckIndex) else MotionEvent.TOOL_TYPE_UNKNOWN
        val isStylusSource = event.isFromSource(InputDevice.SOURCE_STYLUS)
        val isStylusLikeTool = isStylusLikeToolType(toolType) || isStylusSource || isSamsungSpenLike(event)
        val isStylusOnlyNavigationCandidate = palmRejectionEnabled() && selectedToolType() != ToolType.LASSO

        val isActivePointerStylus = if (activePointerId != -1) {
            val idx = event.findPointerIndex(activePointerId)
            if (idx != -1) isStylusLikeToolType(event.getToolType(idx)) else false
        } else false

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
        val isSideButtonPressed = (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
        val effectivelyEraser = selectedToolType() == ToolType.ERASER || isSideButtonPressed
        val pageSpec = resolvePageSpecForPoint(documentPoint)

        eraserInputHandler.updateCursorState(
            event = event,
            rawEvent = rawEvent,
            activePointerId = activePointerId,
            documentEvent = documentEvent,
            isEraserActive = effectivelyEraser,
        )

        var handled = true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (state.inProgressInkId == null) {
                    if (effectivelyEraser) {
                        eraserInputHandler.handleDown(actionIndex, pointerId, eventToDocumentMatrix, currentScale, pageSpec, documentEvent)
                    } else {
                        inkStrokeInputHandler.handleTouchEvent(
                            inkView = inkView,
                            event = event,
                            rawEvent = rawEvent,
                            activePointerId = activePointerId,
                            actionIndex = actionIndex,
                            pointerId = pointerId,
                            documentEvent = documentEvent,
                            pageSpec = pageSpec,
                            eventToDocumentMatrix = eventToDocumentMatrix,
                            isStylusLikeTool = isStylusLikeTool,
                        )
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (activePointerId != -1) {
                    val pointerIndex = event.findPointerIndex(activePointerId)
                    if (pointerIndex != -1) {
                        if (effectivelyEraser) {
                            val eraserPageIndex = state.activeStrokePageIndex ?: return false
                            eraserInputHandler.handleMove(pointerIndex, eraserPageIndex, currentScale, documentEvent)
                        } else {
                            inkStrokeInputHandler.handleTouchEvent(
                                inkView = inkView,
                                event = event,
                                rawEvent = rawEvent,
                                activePointerId = activePointerId,
                                actionIndex = actionIndex,
                                pointerId = pointerId,
                                documentEvent = documentEvent,
                                pageSpec = pageSpec,
                                eventToDocumentMatrix = eventToDocumentMatrix,
                                isStylusLikeTool = isStylusLikeTool,
                            )
                        }
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (pointerId == activePointerId) {
                    inkStrokeInputHandler.handleTouchEvent(
                        inkView = inkView,
                        event = event,
                        rawEvent = rawEvent,
                        activePointerId = activePointerId,
                        actionIndex = actionIndex,
                        pointerId = pointerId,
                        documentEvent = documentEvent,
                        pageSpec = pageSpec,
                        eventToDocumentMatrix = eventToDocumentMatrix,
                        isStylusLikeTool = isStylusLikeTool,
                    )
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                inkStrokeInputHandler.handleTouchEvent(
                    inkView = inkView,
                    event = event,
                    rawEvent = rawEvent,
                    activePointerId = activePointerId,
                    actionIndex = actionIndex,
                    pointerId = pointerId,
                    documentEvent = documentEvent,
                    pageSpec = pageSpec,
                    eventToDocumentMatrix = eventToDocumentMatrix,
                    isStylusLikeTool = isStylusLikeTool,
                )
            }
            else -> handled = false
        }

        documentEvent.recycle(); return handled
    }
}
