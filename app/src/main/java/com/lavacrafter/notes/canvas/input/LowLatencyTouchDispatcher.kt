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
import androidx.compose.ui.unit.Velocity
import androidx.ink.authoring.InProgressStrokesView
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED
import com.lavacrafter.notes.canvas.WorkspaceInputTrace
import com.lavacrafter.notes.canvas.geometry.PageGeometry
import com.lavacrafter.notes.canvas.viewport.toScreenClipBounds
import com.lavacrafter.notes.model.ToolType

private const val EXPECTED_MOVE_DROP_REASON = "outsideInputBounds"

internal class LowLatencyTouchDispatcher(
    private val state: StrokeInputState,
    private val isSamsungSpenLike: (MotionEvent) -> Boolean,
    private val environment: CanvasInputEnvironment,
    private val touchNavigationController: TouchNavigationController,
    private val stylusPresent: () -> Boolean,
    private val onApplyTouchNavigationGesture: (MotionEvent) -> TouchNavigationMoveResult,
    private val cancelViewportFling: () -> Unit,
    private val beginSpeculativeViewportTransactionCallback: () -> Unit,
    private val commitSpeculativeViewportTransactionCallback: () -> Unit,
    private val rollbackSpeculativeViewportTransactionCallback: () -> Unit,
    private val onTouchNavigationInteractionStart: () -> Unit,
    private val onTouchNavigationInteractionEnd: () -> Unit,
    private val canStartViewportFling: () -> Boolean,
    private val startViewportFling: (Float, Float) -> Unit,
    private val onRealtimeInkInputActivity: () -> Unit,
    private val strokeInputController: CanvasStrokeInputController,
    private val eraserController: CanvasEraserController,
    private val springBackViewportIfNeeded: () -> Boolean = { false },
    private val onViewportSettled: () -> Unit = {},
    private val onTouchNavigationRejected: () -> Unit = {},
    private val clearDirectTouchOverscroll: () -> Unit = {},
) {
    fun onStylusPresenceChanged() {
        if (!stylusPresent() || !touchNavigationController.hasTouchNavigationStream()) return
        if (touchNavigationController.navigationState() == TouchNavigationState.Suppressed) return
        val hadPendingAdmission = touchNavigationController.hasPendingContactAdmission()
        val wasDragging = touchNavigationController.isDragging()
        touchNavigationController.cancelTouchNavigation(suppressUntilAllPointersUp = true)
        if (hadPendingAdmission) rollbackSpeculativeViewportTransaction()
        onTouchNavigationRejected()
        if (wasDragging) onTouchNavigationInteractionEnd()
        onViewportSettled()
    }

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
        val isStylusLikeTool = StylusInputPolicy.isStylusLike(event, toolCheckIndex, isSamsungSpenLike)
        // Fingers always navigate while the lasso tool is active. The selection overlay
        // accepts stylus input only, so routing fingers here avoids creating a zero-length
        // lasso on tap and keeps one/two-finger pan and zoom available.
        val isTouchNavigationCandidate = environment.palmRejectionEnabled() ||
            environment.selectedToolType() == ToolType.LASSO ||
            environment.twoFingerScrollOnlyEnabled()

        logInputClassification(
            event = event,
            toolType = toolType,
            isStylusSource = isStylusSource,
            isStylusLikeTool = isStylusLikeTool,
            palmRejectionEnabled = environment.palmRejectionEnabled(),
            selectedToolType = environment.selectedToolType(),
        )

        val isActivePointerStylus = if (activePointerId != -1) {
            val idx = event.findPointerIndex(activePointerId)
            if (idx != -1) StylusInputPolicy.isStylusLike(event, idx, isSamsungSpenLike) else false
        } else {
            false
        }

        // Stylus identity wins arbitration even when palm rejection is disabled. A finger
        // arriving during hover/contact is consumed rather than being allowed to draw or
        // start a navigation stream.
        if (stylusPresent() && !isStylusLikeTool) {
            onStylusPresenceChanged()
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN,
                MotionEvent.ACTION_POINTER_DOWN -> touchNavigationController.onNavigationPointersChanged(
                    event = event,
                    palmRejectionEnabled = environment.palmRejectionEnabled(),
                    isSamsungSpenLike = isSamsungSpenLike,
                    stylusPresent = true,
                    twoFingerScrollOnly = environment.twoFingerScrollOnlyEnabled(),
                )

                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_POINTER_UP -> if (touchNavigationController.hasTouchNavigationStream()) {
                    touchNavigationController.finishNavigation(
                        event = event,
                        excludeActionIndex = true,
                        palmRejectionEnabled = environment.palmRejectionEnabled(),
                        isSamsungSpenLike = isSamsungSpenLike,
                        stylusPresent = true,
                        twoFingerScrollOnly = environment.twoFingerScrollOnlyEnabled(),
                    )
                }

                MotionEvent.ACTION_CANCEL -> touchNavigationController.cancelTouchNavigation()
            }
            logInputRoute(event, "finger-suppressed-for-stylus")
            return true
        }

        if (isStylusLikeTool && (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN)) {
            cancelViewportFling()
            onStylusPresenceChanged()
        }

        if ((isTouchNavigationCandidate || touchNavigationController.hasTouchNavigationStream()) &&
            !isStylusLikeTool && !isActivePointerStylus
        ) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN,
                MotionEvent.ACTION_POINTER_DOWN -> {
                logInputRoute(event, "touch-navigation")
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    cancelViewportFling()
                    }
                    val hadStream = touchNavigationController.hasTouchNavigationStream()
                    val hadPendingAdmission = touchNavigationController.hasPendingContactAdmission()
                    val wasDragging = touchNavigationController.isDragging()
                    val wasSuppressed = touchNavigationController.navigationState() == TouchNavigationState.Suppressed
                    if (wasDragging && event.pointerCount == 2) {
                        clearDirectTouchOverscroll()
                    }
                    touchNavigationController.onNavigationPointersChanged(
                        event = event,
                        palmRejectionEnabled = environment.palmRejectionEnabled(),
                        isSamsungSpenLike = isSamsungSpenLike,
                        stylusPresent = stylusPresent(),
                        twoFingerScrollOnly = environment.twoFingerScrollOnlyEnabled(),
                    )
                    if (!hadPendingAdmission && touchNavigationController.hasPendingContactAdmission()) {
                        beginSpeculativeViewportTransaction()
                    }
                    if (!wasDragging && touchNavigationController.isDragging()) {
                        onTouchNavigationInteractionStart()
                    } else if (hadStream && !wasSuppressed &&
                        touchNavigationController.navigationState() == TouchNavigationState.Suppressed
                    ) {
                        rejectTouchNavigationInteraction(
                            wasDragging = wasDragging,
                            rollbackPendingInput = hadPendingAdmission,
                        )
                    }
                    return true
                }

                MotionEvent.ACTION_MOVE -> if (touchNavigationController.hasTouchNavigationStream()) {
                    val wasDragging = touchNavigationController.isDragging()
                    val wasSuppressed = touchNavigationController.navigationState() == TouchNavigationState.Suppressed
                    val result = onApplyTouchNavigationGesture(event)
                    if (result.startedDragging) {
                        onTouchNavigationInteractionStart()
                    }
                    if (result.acceptedPendingInput) commitSpeculativeViewportTransaction()
                    if (result.rejectedPendingInput) {
                        rollbackSpeculativeViewportTransaction()
                        if (touchNavigationController.navigationState() != TouchNavigationState.Suppressed) {
                            onTouchNavigationRejected()
                        }
                    }
                    val becameSuppressed = !wasSuppressed &&
                        touchNavigationController.navigationState() == TouchNavigationState.Suppressed
                    if (becameSuppressed) {
                        rejectTouchNavigationInteraction(
                            wasDragging = wasDragging || result.startedDragging,
                            rollbackPendingInput = !result.rejectedPendingInput,
                        )
                    } else if (!result.handled) {
                        touchNavigationController.cancelTouchNavigation()
                        rejectTouchNavigationInteraction(
                            wasDragging = wasDragging || result.startedDragging,
                            rollbackPendingInput = !result.rejectedPendingInput,
                        )
                    }
                    return true
                }

                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_POINTER_UP -> if (touchNavigationController.hasTouchNavigationStream()) {
                    val wasDragging = touchNavigationController.isDragging()
                    val flingVelocity = touchNavigationController.finishNavigation(
                        event = event,
                        excludeActionIndex = true,
                        palmRejectionEnabled = environment.palmRejectionEnabled(),
                        isSamsungSpenLike = isSamsungSpenLike,
                        stylusPresent = stylusPresent(),
                        twoFingerScrollOnly = environment.twoFingerScrollOnlyEnabled(),
                    )
                    val acceptedPendingInput = touchNavigationController.latestFinishAcceptedPendingInput()
                    val deferPendingCommitUntilInteractionStart = acceptedPendingInput && !wasDragging && flingVelocity != null
                    if (acceptedPendingInput && !deferPendingCommitUntilInteractionStart) {
                        commitSpeculativeViewportTransaction()
                    }
                    if (touchNavigationController.latestFinishRejectedPendingInput()) {
                        rollbackSpeculativeViewportTransaction()
                        if (!touchNavigationController.latestNavigationFinishWasRejected()) {
                            onTouchNavigationRejected()
                        }
                        if (touchNavigationController.hasPendingContactAdmission()) {
                            beginSpeculativeViewportTransaction()
                        }
                    }
                    if (touchNavigationController.latestNavigationFinishWasRejected()) {
                        rejectTouchNavigationInteraction(
                            wasDragging = wasDragging,
                            rollbackPendingInput = false,
                        )
                    } else if (!touchNavigationController.hasTouchNavigationStream()) {
                        if (!wasDragging && flingVelocity != null) {
                            // A completed fast swipe may be accepted on UP while still pending.
                            onTouchNavigationInteractionStart()
                        }
                        if (deferPendingCommitUntilInteractionStart) commitSpeculativeViewportTransaction()
                        if (wasDragging || flingVelocity != null) {
                            completeTouchNavigationInteraction(flingVelocity)
                        }
                    } else if (wasDragging && !touchNavigationController.isDragging() &&
                        !touchNavigationController.hasPendingContactAdmission()
                    ) {
                        completeTouchNavigationInteraction(flingVelocity)
                    }
                    return true
                }

                MotionEvent.ACTION_CANCEL -> if (touchNavigationController.hasTouchNavigationStream()) {
                    val hadPendingAdmission = touchNavigationController.hasPendingContactAdmission()
                    val wasDragging = touchNavigationController.isDragging()
                    touchNavigationController.cancelTouchNavigation()
                    if (hadPendingAdmission) rollbackSpeculativeViewportTransaction()
                    onTouchNavigationRejected()
                    if (wasDragging) onTouchNavigationInteractionEnd()
                    onViewportSettled()
                    return true
                }
            }
        }

        if (environment.selectedToolType() == ToolType.LASSO) {
            logInputRoute(event, "lasso")
            clearActiveStrokeState()
            return false
        }

        if (rawEvent.pointerCount >= 2 && !isStylusLikeTool && !isActivePointerStylus) {
            logInputRoute(event, "multi-touch")
            clearActiveStrokeState()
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
        val pageGeometry = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> environment.resolvePageGeometryForDocumentPoint(documentPoint)
            else -> null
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
                    logInputDown(rawEvent, actionIndex, documentPoint, pageGeometry, viewport)
                    logInputRoute(
                        event,
                        if (effectivelyEraser) "eraser" else "ink",
                        "pageIndex=${pageGeometry?.pageIndex}",
                    )
                    if (effectivelyEraser) {
                        val resolvedPageGeometry = pageGeometry ?: return false.also { documentEvent.recycle() }
                        eraserController.handleDown(
                            actionIndex = actionIndex,
                            pointerId = pointerId,
                            eventToDocumentMatrix = eventToDocumentMatrix,
                            currentScale = currentScale,
                            pageGeometry = resolvedPageGeometry,
                            documentEvent = documentEvent,
                        )
                    } else {
                        onRealtimeInkInputActivity()
                        strokeInputController.handleTouchEvent(
                            inkView = inkView,
                            event = event,
                            rawEvent = rawEvent,
                            activePointerId = activePointerId,
                            actionIndex = actionIndex,
                            pointerId = pointerId,
                            documentEvent = documentEvent,
                            pageGeometry = pageGeometry,
                            eventToDocumentMatrix = eventToDocumentMatrix,
                            isStylusLikeTool = isStylusLikeTool,
                        )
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
                            bounds = state.activeStrokeInputBounds,
                        )
                    } else {
                        val activeSampleX = documentEvent.getX(pointerIndex)
                        val activeSampleY = documentEvent.getY(pointerIndex)
                        if (!effectivelyEraser && state.inProgressStrokeId == null) {
                            logInputMoveDropped(
                                reason = "activeStrokeIdNull",
                                strokeId = null,
                                pageIndex = state.activeStrokePageIndex,
                                sampleX = activeSampleX,
                                sampleY = activeSampleY,
                                bounds = state.activeStrokeInputBounds,
                            )
                        }
                        val activeInputBounds = state.activeStrokeInputBounds
                        if (activeInputBounds != null && !activeInputBounds.contains(activeSampleX, activeSampleY)) {
                            logInputMoveDropped(
                                reason = EXPECTED_MOVE_DROP_REASON,
                                strokeId = state.inProgressStrokeId,
                                pageIndex = state.activeStrokePageIndex,
                                sampleX = activeSampleX,
                                sampleY = activeSampleY,
                                bounds = activeInputBounds,
                            )
                            documentEvent.recycle()
                            return true
                        }
                        if (effectivelyEraser) {
                            val eraserPageIndex = state.activeStrokePageIndex ?: return false.also { documentEvent.recycle() }
                            eraserController.handleMove(pointerIndex, eraserPageIndex, currentScale, documentEvent)
                        } else {
                            onRealtimeInkInputActivity()
                            strokeInputController.handleTouchEvent(
                                inkView = inkView,
                                event = event,
                                rawEvent = rawEvent,
                                activePointerId = activePointerId,
                                actionIndex = actionIndex,
                                pointerId = pointerId,
                                documentEvent = documentEvent,
                                pageGeometry = null,
                                eventToDocumentMatrix = eventToDocumentMatrix,
                                isStylusLikeTool = isStylusLikeTool,
                            )
                        }
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (pointerId == activePointerId) {
                    if (effectivelyEraser) {
                        eraserController.handleUpOrCancel()
                    } else {
                        onRealtimeInkInputActivity()
                        strokeInputController.handleTouchEvent(
                            inkView = inkView,
                            event = event,
                            rawEvent = rawEvent,
                            activePointerId = activePointerId,
                            actionIndex = actionIndex,
                            pointerId = pointerId,
                            documentEvent = documentEvent,
                            pageGeometry = null,
                            eventToDocumentMatrix = eventToDocumentMatrix,
                            isStylusLikeTool = isStylusLikeTool,
                        )
                    }
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                if (effectivelyEraser) {
                    eraserController.handleUpOrCancel()
                } else {
                    onRealtimeInkInputActivity()
                    strokeInputController.handleTouchEvent(
                        inkView = inkView,
                        event = event,
                        rawEvent = rawEvent,
                        activePointerId = activePointerId,
                        actionIndex = actionIndex,
                        pointerId = pointerId,
                        documentEvent = documentEvent,
                        pageGeometry = null,
                        eventToDocumentMatrix = eventToDocumentMatrix,
                        isStylusLikeTool = isStylusLikeTool,
                    )
                }
            }

            else -> handled = false
        }

        documentEvent.recycle()
        return handled
    }

    private fun logInputDown(
        rawEvent: MotionEvent,
        actionIndex: Int,
        documentPoint: Offset,
        pageGeometry: PageGeometry?,
        viewport: com.lavacrafter.notes.model.CanvasViewportTransform,
    ) {
        if (!LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
            return
        }
        val visualPageRect = pageGeometry?.visualPageRect
        val inputAcceptRect = pageGeometry?.inputAcceptRect
        val screenClipRect = visualPageRect?.toScreenClipBounds(viewport)
        Log.d(
            LONG_NOTE_INK_EXPERIMENT_TAG,
            "inputDown: raw=(${rawEvent.getX(actionIndex)},${rawEvent.getY(actionIndex)}) doc=(${documentPoint.x},${documentPoint.y}) pageIndex=${pageGeometry?.pageIndex} visualPageRect=$visualPageRect inputAcceptRect=$inputAcceptRect clip=$screenClipRect scale=${viewport.safeScale} offset=(${viewport.offsetX},${viewport.offsetY})"
        )
    }

    private fun logInputClassification(
        event: MotionEvent,
        toolType: Int,
        isStylusSource: Boolean,
        isStylusLikeTool: Boolean,
        palmRejectionEnabled: Boolean,
        selectedToolType: ToolType,
    ) {
        if (!LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED || event.actionMasked != MotionEvent.ACTION_DOWN) {
            return
        }
        Log.d(
            LONG_NOTE_INK_EXPERIMENT_TAG,
            "inputClassification: stream=${WorkspaceInputTrace.streamId(event)} toolType=$toolType source=0x${Integer.toHexString(event.source)} deviceId=${event.deviceId} deviceName=${event.device?.name} stylusSource=$isStylusSource stylusLike=$isStylusLikeTool palmRejection=$palmRejectionEnabled selectedTool=$selectedToolType pointerCount=${event.pointerCount}",
        )
    }

    private fun logInputRoute(event: MotionEvent, route: String, detail: String = "") {
        if (!LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
            return
        }
        val suffix = detail.takeIf(String::isNotEmpty)?.let { " $it" }.orEmpty()
        Log.d(
            LONG_NOTE_INK_EXPERIMENT_TAG,
            "inputRoute: stream=${WorkspaceInputTrace.streamId(event)} route=$route$suffix",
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
        if (!LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
            return
        }
        val sample = if (sampleX != null && sampleY != null) {
            "($sampleX,$sampleY)"
        } else {
            "null"
        }
        if (reason == EXPECTED_MOVE_DROP_REASON) {
            Log.d(
                LONG_NOTE_INK_EXPERIMENT_TAG,
                "inputMoveDropped: reason=$reason strokeId=$strokeId pageIndex=$pageIndex sample=$sample bounds=$bounds"
            )
            return
        }
        Log.w(
            LONG_NOTE_INK_EXPERIMENT_TAG,
            "inputMoveDropped: reason=$reason strokeId=$strokeId pageIndex=$pageIndex sample=$sample bounds=$bounds"
        )
    }

    private fun clearActiveStrokeState() {
        state.activePredictionSession = null
        state.inProgressInkId = null
        state.inProgressStrokeId = null
        state.activeStrokePageIndex = null
        state.activeStrokePageBounds = null
        state.activeStrokeCoordinateSpace = null
        state.activeStrokeInputBounds = null
        state.inProgressStrokeClipBounds = null
        state.activePointerId = -1
        state.activeStrokeEventToDocumentMatrix = null
        state.inProgressOverlayVisible = false
    }

    private fun completeTouchNavigationInteraction(flingVelocity: Velocity?) {
        onTouchNavigationInteractionEnd()
        if (flingVelocity != null && canStartViewportFling()) {
            startViewportFling(flingVelocity.x, flingVelocity.y)
        } else settleTouchNavigation()
    }

    private fun rejectTouchNavigationInteraction(
        wasDragging: Boolean,
        rollbackPendingInput: Boolean,
    ) {
        if (rollbackPendingInput) rollbackSpeculativeViewportTransaction()
        onTouchNavigationRejected()
        if (wasDragging) onTouchNavigationInteractionEnd()
        onViewportSettled()
    }

    private fun beginSpeculativeViewportTransaction() {
        beginSpeculativeViewportTransactionCallback()
    }

    private fun commitSpeculativeViewportTransaction() {
        commitSpeculativeViewportTransactionCallback()
    }

    private fun rollbackSpeculativeViewportTransaction() {
        rollbackSpeculativeViewportTransactionCallback()
    }

    private fun settleTouchNavigation() {
        if (!springBackViewportIfNeeded()) onViewportSettled()
    }
}
