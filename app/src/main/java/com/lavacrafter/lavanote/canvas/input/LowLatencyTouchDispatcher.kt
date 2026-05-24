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
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.ink.authoring.InProgressStrokesView
import com.lavacrafter.notes.canvas.page.infiniteInputBounds
import com.lavacrafter.notes.model.ToolType

internal class LowLatencyTouchDispatcher(
    private val state: StrokeInputState,
    private val isSamsungSpenLike: (MotionEvent) -> Boolean,
    private val environment: CanvasInputEnvironment,
    private val touchNavigationController: TouchNavigationController,
    private val onApplyTouchNavigationGesture: (MotionEvent) -> Boolean,
    private val strokeInputController: CanvasStrokeInputController,
    private val eraserController: CanvasEraserController,
) {
    private fun clearBlockedNonStylusState() {
        touchNavigationController.updateTouchNavigationTracking(emptyList())
        if (state.inProgressInkId != null) {
            return
        }
        state.activePredictionSession = null
        state.inProgressStrokeId = null
        state.activeStrokePageIndex = null
        state.activeStrokePageBounds = null
        state.activePointerId = -1
        state.activeStrokeEventToDocumentMatrix = null
        state.inProgressOverlayVisible = false
    }

    fun onTouch(inkView: InProgressStrokesView, rawEvent: MotionEvent): Boolean {
        val event = rawEvent
        val activePointerId = state.activePointerId
        val actionIndex = event.actionIndex
        val pointerId = event.getPointerId(actionIndex)
        val activePointerIndex = if (activePointerId != -1) event.findPointerIndex(activePointerId) else -1
        val toolCheckIndex = when (event.actionMasked) {
            MotionEvent.ACTION_MOVE,
            MotionEvent.ACTION_CANCEL -> if (activePointerIndex != -1) activePointerIndex else actionIndex
            else -> actionIndex
        }
        val isActionPointerStylusLike = StylusInputPolicy.isStylusLike(event, actionIndex, isSamsungSpenLike)
        val isTrackedPointerStylusLike = StylusInputPolicy.isStylusLike(event, toolCheckIndex, isSamsungSpenLike)
        val hasAnyStylusPointer = (0 until event.pointerCount).any { pointerIndex ->
            StylusInputPolicy.isStylusLike(event, pointerIndex, isSamsungSpenLike)
        }
        val stylusOnlyInteractionEnabled = environment.palmRejectionEnabled() && environment.selectedToolType() != ToolType.LASSO
        val hasActiveStroke = state.inProgressInkId != null || state.inProgressStrokeId != null

        if (stylusOnlyInteractionEnabled && !hasAnyStylusPointer && !isTrackedPointerStylusLike) {
            if (event.actionMasked != MotionEvent.ACTION_CANCEL || !hasActiveStroke) {
                clearBlockedNonStylusState()
                return true
            }
        }

        if (stylusOnlyInteractionEnabled && !isActionPointerStylusLike && isTrackedPointerStylusLike) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN,
                MotionEvent.ACTION_POINTER_DOWN,
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_POINTER_UP -> {
                    touchNavigationController.updateTouchNavigationTracking(emptyList())
                    return true
                }
            }
        }

        if (rawEvent.pointerCount >= 2 && !isTrackedPointerStylusLike && !hasAnyStylusPointer) {
            state.activePredictionSession = null
            state.inProgressInkId = null
            state.inProgressStrokeId = null
            state.activeStrokePageIndex = null
            state.activeStrokePageBounds = null
            state.activePointerId = -1
            state.activeStrokeEventToDocumentMatrix = null
            state.inProgressOverlayVisible = false
            return stylusOnlyInteractionEnabled
        }

        val viewport = environment.viewportTransformProvider()
        val currentScale = viewport.safeScale
        val eventToDocumentMatrix = state.activeStrokeEventToDocumentMatrix ?: viewport.screenToDocumentMatrix()
        val documentEvent = MotionEvent.obtain(event)
        try {
            documentEvent.transform(eventToDocumentMatrix)
            val documentPoint = Offset(documentEvent.getX(actionIndex), documentEvent.getY(actionIndex))
            val isSideButtonPressed = (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
            val effectivelyEraser = environment.selectedToolType() == ToolType.ERASER || isSideButtonPressed
            val isInfiniteCanvas = environment.canvasConfig().isInfinite
            val pageSpec = environment.resolvePageSpecForPoint(documentPoint)
            val pageBounds = if (isInfiniteCanvas) {
                infiniteInputBounds()
            } else {
                pageSpec?.let { RectF(0f, it.topPx, it.widthPx, it.bottomPx) }
            }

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
                            val bounds = pageBounds ?: return false
                            eraserController.handleDown(actionIndex, pointerId, eventToDocumentMatrix, currentScale, spec.index, bounds, documentEvent)
                        } else {
                            strokeInputController.handleTouchEvent(inkView, event, rawEvent, activePointerId, actionIndex, pointerId, documentEvent, pageSpec, pageBounds, eventToDocumentMatrix, isTrackedPointerStylusLike)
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
                                strokeInputController.handleTouchEvent(inkView, event, rawEvent, activePointerId, actionIndex, pointerId, documentEvent, pageSpec, pageBounds, eventToDocumentMatrix, isTrackedPointerStylusLike)
                            }
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                    if (pointerId == activePointerId) {
                        if (effectivelyEraser) {
                            eraserController.handleUpOrCancel()
                        } else {
                            strokeInputController.handleTouchEvent(inkView, event, rawEvent, activePointerId, actionIndex, pointerId, documentEvent, pageSpec, pageBounds, eventToDocumentMatrix, isTrackedPointerStylusLike)
                        }
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (effectivelyEraser) {
                        eraserController.handleUpOrCancel()
                    } else {
                        strokeInputController.handleTouchEvent(inkView, event, rawEvent, activePointerId, actionIndex, pointerId, documentEvent, pageSpec, pageBounds, eventToDocumentMatrix, isTrackedPointerStylusLike)
                    }
                }
                else -> handled = false
            }

            return handled
        } finally {
            documentEvent.recycle()
        }
    }
}
