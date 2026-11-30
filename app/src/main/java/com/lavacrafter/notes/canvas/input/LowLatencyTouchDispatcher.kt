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
    private val mappedDocumentPoint = FloatArray(2)
    private val realtimeActivityThrottler = RealtimeInputActivityThrottler()
    private var navigationInteractionActive: Boolean
        get() = touchNavigationController.interactionCallbackActive
        set(value) { touchNavigationController.interactionCallbackActive = value }

    fun onStylusPresenceChanged() {
        if (!stylusPresent() || !touchNavigationController.hasTouchNavigationStream()) return
        if (touchNavigationController.navigationState() == TouchNavigationState.Suppressed) return
        val hadPendingAdmission = touchNavigationController.hasPendingContactAdmission()
        val wasDragging = touchNavigationController.isDragging()
        touchNavigationController.cancelTouchNavigation(suppressUntilAllPointersUp = true)
        if (hadPendingAdmission) rollbackSpeculativeViewportTransaction()
        onTouchNavigationRejected()
        if (wasDragging || navigationInteractionActive) endNavigationInteraction()
        onViewportSettled()
    }

    fun onTouch(inkView: InProgressStrokesView, rawEvent: MotionEvent): Boolean {
        val event = rawEvent
        if (shouldCancelActiveInputBeforeDispatch(
                actionMasked = event.actionMasked,
                activePointerId = state.activePointerId,
                hasActiveInkStroke = state.inProgressInkId != null,
            )
        ) {
            cancelActiveInput(inkView, event, "new-primary-down")
        }
        val activePointerId = state.activePointerId
        if (shouldUseActiveStylusMoveHotPath(
                actionMasked = event.actionMasked,
                activePointerId = activePointerId,
                activeStylusStroke = state.activeStylusStroke,
                buttonState = event.buttonState,
            )
        ) {
            return handleActiveStylusMove(inkView, event, activePointerId)
        }
        val actionIndex = event.actionIndex
        val pointerId = event.getPointerId(actionIndex)
        val toolCheckIndex = when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (activePointerId != -1) event.findPointerIndex(activePointerId) else actionIndex
            else -> actionIndex
        }
        val toolType = if (toolCheckIndex != -1) event.getToolType(toolCheckIndex) else MotionEvent.TOOL_TYPE_UNKNOWN
        val isStylusSource = event.isFromSource(InputDevice.SOURCE_STYLUS)
        val isStylusLikeTool = StylusInputPolicy.isStylusLike(event, toolCheckIndex, isSamsungSpenLike)
        val palmRejectionEnabled = environment.palmRejectionEnabled()
        val selectedToolType = environment.selectedToolType()
        val twoFingerScrollOnly = environment.twoFingerScrollOnlyEnabled()
        // Fingers always navigate while the lasso tool is active. The selection overlay
        // accepts stylus input only, so routing fingers here avoids creating a zero-length
        // lasso on tap and keeps one/two-finger pan and zoom available.
        val isTouchNavigationCandidate = palmRejectionEnabled ||
            selectedToolType == ToolType.LASSO ||
            twoFingerScrollOnly

        logInputClassification(
            event = event,
            toolType = toolType,
            isStylusSource = isStylusSource,
            isStylusLikeTool = isStylusLikeTool,
            palmRejectionEnabled = palmRejectionEnabled,
            selectedToolType = selectedToolType,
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
                        palmRejectionEnabled = palmRejectionEnabled,
                        isSamsungSpenLike = isSamsungSpenLike,
                        stylusPresent = stylusPresent(),
                        twoFingerScrollOnly = twoFingerScrollOnly,
                    )
                    if (!hadPendingAdmission && touchNavigationController.hasPendingContactAdmission()) {
                        beginSpeculativeViewportTransaction()
                    }
                    if (!wasDragging && touchNavigationController.isDragging()) {
                        beginNavigationInteraction()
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
                        beginNavigationInteraction()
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
                        palmRejectionEnabled = palmRejectionEnabled,
                        isSamsungSpenLike = isSamsungSpenLike,
                        stylusPresent = stylusPresent(),
                        twoFingerScrollOnly = twoFingerScrollOnly,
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
                            beginNavigationInteraction()
                        }
                        if (deferPendingCommitUntilInteractionStart) commitSpeculativeViewportTransaction()
                        if (wasDragging || navigationInteractionActive || flingVelocity != null) {
                            completeTouchNavigationInteraction(flingVelocity)
                        }
                    }
                    return true
                }

                MotionEvent.ACTION_CANCEL -> if (touchNavigationController.hasTouchNavigationStream()) {
                    val hadPendingAdmission = touchNavigationController.hasPendingContactAdmission()
                    val wasDragging = touchNavigationController.isDragging()
                    touchNavigationController.cancelTouchNavigation()
                    if (hadPendingAdmission) rollbackSpeculativeViewportTransaction()
                    onTouchNavigationRejected()
                    if (wasDragging || navigationInteractionActive) endNavigationInteraction()
                    onViewportSettled()
                    return true
                }
            }
        }

        if (selectedToolType == ToolType.LASSO) {
            logInputRoute(event, "lasso")
            cancelActiveInput(inkView, event, "lasso-route")
            return false
        }

        if (rawEvent.pointerCount >= 2 && !isStylusLikeTool && !isActivePointerStylus) {
            logInputRoute(event, "multi-touch")
            cancelActiveInput(inkView, event, "multi-touch-route")
            return false
        }

        val viewport = environment.viewportTransformProvider()
        val currentScale = viewport.safeScale
        val eventToDocumentMatrix = state.activeStrokeEventToDocumentMatrix ?: viewport.screenToDocumentMatrix()
        val documentPoint = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_POINTER_DOWN,
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_POINTER_UP -> mapMotionEventPointerToDocumentPoint(
                event = event,
                pointerIndex = actionIndex,
                eventToDocumentMatrix = eventToDocumentMatrix,
                outPoint = mappedDocumentPoint,
            )

            MotionEvent.ACTION_MOVE -> mapMotionEventPointerToDocumentPoint(
                event = event,
                pointerIndex = event.findPointerIndex(activePointerId),
                eventToDocumentMatrix = eventToDocumentMatrix,
                outPoint = mappedDocumentPoint,
            )

            MotionEvent.ACTION_CANCEL -> null
            else -> null
        }
        val isSideButtonPressed = (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
        val effectivelyEraser = selectedToolType == ToolType.ERASER || isSideButtonPressed
        val pageGeometry = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_POINTER_DOWN -> documentPoint?.let(environment::resolvePageGeometryForDocumentPoint)
            else -> null
        }

        var handled = true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (shouldStartDrawingInput(event.actionMasked, activePointerId)) {
                    // A page shown as unreadable takes no ink: its stored strokes are not loaded,
                    // so new ones would be saved next to content nobody can see (#141 A3).
                    if (pageGeometry != null && !environment.isPageWritable(pageGeometry.pageId)) {
                        logInputRoute(event, "blocked", "unreadable pageId=${pageGeometry.pageId}")
                        return false
                    }
                    val downDocumentPoint = requireNotNull(documentPoint)
                    logInputDown(rawEvent, actionIndex, downDocumentPoint, pageGeometry, viewport)
                    logInputRoute(
                        event,
                        if (effectivelyEraser) "eraser" else "ink",
                        "pageIndex=${pageGeometry?.pageIndex}",
                    )
                    if (effectivelyEraser) {
                        val resolvedPageGeometry = pageGeometry ?: return false
                        eraserController.handleDown(
                            pointerId = pointerId,
                            eventToDocumentMatrix = eventToDocumentMatrix,
                            currentScale = currentScale,
                            pageGeometry = resolvedPageGeometry,
                            documentPoint = downDocumentPoint,
                        )
                    } else {
                        strokeInputController.handleTouchEvent(
                            inkView = inkView,
                            event = event,
                            rawEvent = rawEvent,
                            activePointerId = activePointerId,
                            actionIndex = actionIndex,
                            pointerId = pointerId,
                            documentPoint = downDocumentPoint,
                            pageGeometry = pageGeometry,
                            eventToDocumentMatrix = eventToDocumentMatrix,
                            isStylusLikeTool = isStylusLikeTool,
                        )
                        notifyRealtimeInkInputActivity(event, force = true)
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
                        val activeDocumentPoint = requireNotNull(documentPoint)
                        val activeSampleX = activeDocumentPoint.x
                        val activeSampleY = activeDocumentPoint.y
                        if (state.inProgressInkId != null && state.inProgressStrokeId == null) {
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
                            if (state.inProgressInkId == null) eraserController.breakSweep()
                            return true
                        }
                        if (state.inProgressInkId == null) {
                            val eraserPageIndex = state.activeStrokePageIndex ?: return false
                            eraserController.handleMove(eraserPageIndex, currentScale, activeDocumentPoint)
                        } else {
                            strokeInputController.handleTouchEvent(
                                inkView = inkView,
                                event = event,
                                rawEvent = rawEvent,
                                activePointerId = activePointerId,
                                actionIndex = actionIndex,
                                pointerId = pointerId,
                                documentPoint = activeDocumentPoint,
                                pageGeometry = null,
                                eventToDocumentMatrix = eventToDocumentMatrix,
                                isStylusLikeTool = isStylusLikeTool,
                            )
                            notifyRealtimeInkInputActivity(event)
                        }
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (pointerId == activePointerId) {
                    if (state.inProgressInkId == null) {
                        eraserController.handleUpOrCancel()
                    } else {
                        strokeInputController.handleTouchEvent(
                            inkView = inkView,
                            event = event,
                            rawEvent = rawEvent,
                            activePointerId = activePointerId,
                            actionIndex = actionIndex,
                            pointerId = pointerId,
                            documentPoint = documentPoint,
                            pageGeometry = null,
                            eventToDocumentMatrix = eventToDocumentMatrix,
                            isStylusLikeTool = isStylusLikeTool,
                        )
                        notifyRealtimeInkInputActivity(event, force = true)
                    }
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                if (state.inProgressInkId == null) {
                    eraserController.handleUpOrCancel()
                } else {
                    strokeInputController.handleTouchEvent(
                        inkView = inkView,
                        event = event,
                        rawEvent = rawEvent,
                        activePointerId = activePointerId,
                        actionIndex = actionIndex,
                        pointerId = pointerId,
                        documentPoint = null,
                        pageGeometry = null,
                        eventToDocumentMatrix = eventToDocumentMatrix,
                        isStylusLikeTool = isStylusLikeTool,
                    )
                    notifyRealtimeInkInputActivity(event, force = true)
                }
            }

            else -> handled = false
        }

        return handled
    }

    private fun cancelActiveInput(
        inkView: InProgressStrokesView,
        event: MotionEvent,
        reason: String,
    ) {
        strokeInputController.cancelActiveStroke(
            inkView = inkView,
            event = event,
            reason = reason,
        )
        eraserController.handleUpOrCancel()
        realtimeActivityThrottler.reset()
    }

    private fun handleActiveStylusMove(
        inkView: InProgressStrokesView,
        event: MotionEvent,
        activePointerId: Int,
    ): Boolean {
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
            return true
        }
        val eventToDocumentMatrix = state.activeStrokeEventToDocumentMatrix
            ?: environment.viewportTransformProvider().screenToDocumentMatrix()
        val documentPoint = requireNotNull(
            mapMotionEventPointerToDocumentPoint(
                event = event,
                pointerIndex = pointerIndex,
                eventToDocumentMatrix = eventToDocumentMatrix,
                outPoint = mappedDocumentPoint,
            ),
        )
        if (state.inProgressStrokeId == null) {
            logInputMoveDropped(
                reason = "activeStrokeIdNull",
                strokeId = null,
                pageIndex = state.activeStrokePageIndex,
                sampleX = documentPoint.x,
                sampleY = documentPoint.y,
                bounds = state.activeStrokeInputBounds,
            )
        }
        val inputBounds = state.activeStrokeInputBounds
        if (inputBounds != null && !inputBounds.contains(documentPoint.x, documentPoint.y)) {
            logInputMoveDropped(
                reason = EXPECTED_MOVE_DROP_REASON,
                strokeId = state.inProgressStrokeId,
                pageIndex = state.activeStrokePageIndex,
                sampleX = documentPoint.x,
                sampleY = documentPoint.y,
                bounds = inputBounds,
            )
            return true
        }
        val handled = strokeInputController.handleTouchEvent(
            inkView = inkView,
            event = event,
            rawEvent = event,
            activePointerId = activePointerId,
            actionIndex = event.actionIndex,
            pointerId = activePointerId,
            documentPoint = documentPoint,
            pageGeometry = null,
            eventToDocumentMatrix = eventToDocumentMatrix,
            isStylusLikeTool = true,
        )
        notifyRealtimeInkInputActivity(event)
        return handled
    }

    private fun notifyRealtimeInkInputActivity(event: MotionEvent, force: Boolean = false) {
        if (realtimeActivityThrottler.shouldNotify(event.eventTime, force)) {
            onRealtimeInkInputActivity()
        }
        if (event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_POINTER_UP ||
            event.actionMasked == MotionEvent.ACTION_CANCEL
        ) {
            realtimeActivityThrottler.reset()
        }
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

    private fun completeTouchNavigationInteraction(flingVelocity: Velocity?) {
        endNavigationInteraction()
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
        if (wasDragging || navigationInteractionActive) endNavigationInteraction()
        onViewportSettled()
    }

    private fun beginSpeculativeViewportTransaction() {
        beginSpeculativeViewportTransactionCallback()
    }

    private fun beginNavigationInteraction() {
        if (navigationInteractionActive) return
        navigationInteractionActive = true
        onTouchNavigationInteractionStart()
    }

    private fun endNavigationInteraction() {
        if (!navigationInteractionActive) return
        navigationInteractionActive = false
        onTouchNavigationInteractionEnd()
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

internal fun mapMotionEventPointerToDocumentPoint(
    event: MotionEvent,
    pointerIndex: Int,
    eventToDocumentMatrix: android.graphics.Matrix,
    outPoint: FloatArray,
): Offset? {
    if (pointerIndex !in 0 until event.pointerCount) {
        return null
    }
    outPoint[0] = event.getX(pointerIndex)
    outPoint[1] = event.getY(pointerIndex)
    eventToDocumentMatrix.mapPoints(outPoint)
    return Offset(outPoint[0], outPoint[1])
}

internal fun shouldUseActiveStylusMoveHotPath(
    actionMasked: Int,
    activePointerId: Int,
    activeStylusStroke: Boolean,
    buttonState: Int,
): Boolean = actionMasked == MotionEvent.ACTION_MOVE &&
    activePointerId != MotionEvent.INVALID_POINTER_ID &&
    activeStylusStroke &&
    (buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) == 0

internal fun shouldCancelActiveInputBeforeDispatch(
    actionMasked: Int,
    activePointerId: Int,
    hasActiveInkStroke: Boolean,
): Boolean = actionMasked == MotionEvent.ACTION_DOWN &&
    (activePointerId != MotionEvent.INVALID_POINTER_ID || hasActiveInkStroke)

internal fun shouldStartDrawingInput(
    actionMasked: Int,
    activePointerId: Int,
): Boolean = (actionMasked == MotionEvent.ACTION_DOWN || actionMasked == MotionEvent.ACTION_POINTER_DOWN) &&
    activePointerId == MotionEvent.INVALID_POINTER_ID

internal class RealtimeInputActivityThrottler(
    private val intervalMs: Long = 48L,
) {
    private var nextNotificationTimeMs = Long.MIN_VALUE

    fun shouldNotify(eventTimeMs: Long, force: Boolean = false): Boolean {
        if (!force && nextNotificationTimeMs != Long.MIN_VALUE && eventTimeMs < nextNotificationTimeMs) {
            return false
        }
        nextNotificationTimeMs = eventTimeMs + intervalMs
        return true
    }

    fun reset() {
        nextNotificationTimeMs = Long.MIN_VALUE
    }
}
