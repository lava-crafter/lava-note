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
import androidx.ink.authoring.InProgressStrokesView
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
import com.lavacrafter.notes.model.ToolType

internal class LowLatencyTouchDispatcher(
    private val state: StrokeInputState,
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
    private val touchNavigationController: TouchNavigationController,
    private val onApplyTouchNavigationGesture: (MotionEvent) -> Boolean,
    private val strokeInputController: CanvasStrokeInputController,
    private val eraserController: CanvasEraserController,
) {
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
                    touchNavigationController.updateTouchNavigationTracking(touchNavigationController.touchNavigationPoints(event, false))
                    return true
                }
                MotionEvent.ACTION_MOVE -> if (state.touchNavigationActive) {
                    onApplyTouchNavigationGesture(event)
                    return true
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_POINTER_UP -> if (state.touchNavigationActive) {
                    touchNavigationController.updateTouchNavigationTracking(touchNavigationController.touchNavigationPoints(event, true))
                    return true
                }
                MotionEvent.ACTION_CANCEL -> if (state.touchNavigationActive) {
                    touchNavigationController.updateTouchNavigationTracking(emptyList())
                    return true
                }
            }
        }

        if (rawEvent.pointerCount >= 2 && !isStylusLikeTool && !isActivePointerStylus) {
            state.activePredictionSession = null
            state.inProgressInkId = null
            state.inProgressStrokeId = null
            state.activeStrokePageIndex = null
            state.activeStrokePageBounds = null
            state.activePointerId = -1
            state.activeStrokeEventToDocumentMatrix = null
            state.inProgressOverlayVisible = false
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

        eraserController.updateCursorState(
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
                            val spec = pageSpec ?: return false
                            eraserController.handleDown(actionIndex, pointerId, eventToDocumentMatrix, currentScale, spec.index, RectF(0f, spec.topPx, spec.widthPx, spec.bottomPx), documentEvent)
                        } else {
                            strokeInputController.handleTouchEvent(inkView, event, rawEvent, activePointerId, actionIndex, pointerId, documentEvent, pageSpec, eventToDocumentMatrix, isStylusLikeTool)
                        }
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (activePointerId != -1) {
                        val pointerIndex = event.findPointerIndex(activePointerId)
                        if (pointerIndex != -1) {
                            if (effectivelyEraser) {
                                val eraserPageIndex = state.activeStrokePageIndex ?: return false
                                eraserController.handleMove(pointerIndex, eraserPageIndex, currentScale, documentEvent)
                            } else {
                                strokeInputController.handleTouchEvent(inkView, event, rawEvent, activePointerId, actionIndex, pointerId, documentEvent, pageSpec, eventToDocumentMatrix, isStylusLikeTool)
                            }
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                    if (pointerId == activePointerId) {
                        strokeInputController.handleTouchEvent(inkView, event, rawEvent, activePointerId, actionIndex, pointerId, documentEvent, pageSpec, eventToDocumentMatrix, isStylusLikeTool)
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    strokeInputController.handleTouchEvent(inkView, event, rawEvent, activePointerId, actionIndex, pointerId, documentEvent, pageSpec, eventToDocumentMatrix, isStylusLikeTool)
                }
            else -> handled = false
        }

        documentEvent.recycle(); return handled
    }
}
