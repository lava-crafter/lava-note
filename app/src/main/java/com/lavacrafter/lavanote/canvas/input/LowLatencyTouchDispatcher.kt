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

import android.graphics.RectF
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.ink.authoring.InProgressStrokesView
import com.lavacrafter.notes.canvas.viewport.toScreenClipBounds
import com.lavacrafter.notes.model.PageSpec
import com.lavacrafter.notes.model.ToolType

private const val LONG_NOTE_INK_EXPERIMENT_TAG = "LongNoteInkExperiment"

internal class LowLatencyTouchDispatcher(
    private val state: StrokeInputState,
    private val isStylusLikeToolType: (Int) -> Boolean,
    private val isSamsungSpenLike: (MotionEvent) -> Boolean,
    private val environment: CanvasInputEnvironment,
    private val touchNavigationController: TouchNavigationController,
    private val onApplyTouchNavigationGesture: (MotionEvent) -> Boolean,
    private val strokeInputController: CanvasStrokeInputController,
    private val eraserController: CanvasEraserController,
) {
    fun onTouch(inkView: InProgressStrokesView, rawEvent: MotionEvent): Boolean {
        val event = rawEvent
        val activePointerId = state.activePointerId
        val actionIndex = event.actionIndex
        val pointerId = event.getPointerId(actionIndex)
        val toolCheckIndex = when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (activePointerId != -1) event.findPointerIndex(activePointerId) else actionIndex
            else -> actionIndex
        }
        val toolType = if (toolCheckIndex != -1) event.getToolType(toolCheckIndex) else MotionEvent.TOOL_TYPE_UNKNOWN
        val isStylusSource = event.isFromSource(InputDevice.SOURCE_STYLUS)
        val isStylusLikeTool = isStylusLikeToolType(toolType) || isStylusSource || isSamsungSpenLike(event)
        val isStylusOnlyNavigationCandidate = environment.palmRejectionEnabled() && environment.selectedToolType() != ToolType.LASSO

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

        if (environment.selectedToolType() == ToolType.LASSO) {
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

        val viewport = environment.viewportTransformProvider()
        val currentScale = viewport.safeScale
        val eventToDocumentMatrix = state.activeStrokeEventToDocumentMatrix ?: viewport.screenToDocumentMatrix()
        val documentEvent = MotionEvent.obtain(event)
        documentEvent.transform(eventToDocumentMatrix)
        val documentPoint = Offset(documentEvent.getX(actionIndex), documentEvent.getY(actionIndex))
        val isSideButtonPressed = (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
        val effectivelyEraser = environment.selectedToolType() == ToolType.ERASER || isSideButtonPressed
        val pageSpec = environment.resolvePageSpecForPoint(documentPoint)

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
                    logInputDown(rawEvent, actionIndex, documentPoint, pageSpec, viewport)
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
                    if (pointerIndex == -1) {
                        logInputMoveDropped(
                            reason = "invalidPointerIndex",
                            strokeId = state.inProgressStrokeId,
                            pageIndex = state.activeStrokePageIndex,
                            sampleX = null,
                            sampleY = null,
                            bounds = state.activeStrokePageBounds,
                        )
                    } else {
                        val activeSampleX = documentEvent.getX(pointerIndex)
                        val activeSampleY = documentEvent.getY(pointerIndex)
                        if (pageSpec == null) {
                            logInputMoveDropped(
                                reason = "pageSpecNull",
                                strokeId = state.inProgressStrokeId,
                                pageIndex = state.activeStrokePageIndex,
                                sampleX = activeSampleX,
                                sampleY = activeSampleY,
                                bounds = state.activeStrokePageBounds,
                            )
                        }
                        if (state.inProgressStrokeId == null) {
                            logInputMoveDropped(
                                reason = "activeStrokeIdNull",
                                strokeId = null,
                                pageIndex = state.activeStrokePageIndex,
                                sampleX = activeSampleX,
                                sampleY = activeSampleY,
                                bounds = state.activeStrokePageBounds,
                            )
                        }
                        val activePageBounds = state.activeStrokePageBounds
                        if (activePageBounds != null && !activePageBounds.contains(activeSampleX, activeSampleY)) {
                            logInputMoveDropped(
                                reason = "outsidePageBounds",
                                strokeId = state.inProgressStrokeId,
                                pageIndex = state.activeStrokePageIndex,
                                sampleX = activeSampleX,
                                sampleY = activeSampleY,
                                bounds = activePageBounds,
                            )
                        }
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
                    if (effectivelyEraser) {
                        eraserController.handleUpOrCancel()
                    } else {
                        strokeInputController.handleTouchEvent(inkView, event, rawEvent, activePointerId, actionIndex, pointerId, documentEvent, pageSpec, eventToDocumentMatrix, isStylusLikeTool)
                    }
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                if (effectivelyEraser) {
                    eraserController.handleUpOrCancel()
                } else {
                    strokeInputController.handleTouchEvent(inkView, event, rawEvent, activePointerId, actionIndex, pointerId, documentEvent, pageSpec, eventToDocumentMatrix, isStylusLikeTool)
                }
            }
            else -> handled = false
        }

        documentEvent.recycle(); return handled
    }

    private fun logInputDown(
        rawEvent: MotionEvent,
        actionIndex: Int,
        documentPoint: Offset,
        pageSpec: PageSpec?,
        viewport: com.lavacrafter.notes.model.CanvasViewportTransform,
    ) {
        val activePageBounds = pageSpec?.let { RectF(0f, it.topPx, it.widthPx, it.bottomPx) }
        val screenClipRect = activePageBounds?.toScreenClipBounds(viewport)
        Log.d(
            LONG_NOTE_INK_EXPERIMENT_TAG,
            "inputDown: raw=(${rawEvent.getX(actionIndex)},${rawEvent.getY(actionIndex)}) doc=(${documentPoint.x},${documentPoint.y}) pageIndex=${pageSpec?.index} pageTop=${pageSpec?.topPx} pageBottom=${pageSpec?.bottomPx} pageWidth=${pageSpec?.widthPx} pageHeight=${pageSpec?.heightPx} activePageBounds=$activePageBounds clip=$screenClipRect scale=${viewport.safeScale} offset=(${viewport.offsetX},${viewport.offsetY})"
        )
    }

    private fun logInputMoveDropped(
        reason: String,
        strokeId: Int?,
        pageIndex: Int?,
        sampleX: Float?,
        sampleY: Float?,
        bounds: RectF?,
    ) {
        val sample = if (sampleX != null && sampleY != null) {
            "($sampleX,$sampleY)"
        } else {
            "null"
        }
        Log.w(
            LONG_NOTE_INK_EXPERIMENT_TAG,
            "inputMoveDropped: reason=$reason strokeId=$strokeId pageIndex=$pageIndex sample=$sample bounds=$bounds"
        )
    }
}
