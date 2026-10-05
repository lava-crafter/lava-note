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

import android.view.MotionEvent
import android.view.VelocityTracker
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Velocity
import com.lavacrafter.notes.canvas.viewport.PreciseViewport
import com.lavacrafter.notes.canvas.viewport.PreciseViewportPosition
import kotlin.math.abs
import kotlin.math.sqrt

internal data class TouchNavigationConfiguration(
    val touchSlopPx: Float,
    val pinchSlopPx: Float = touchSlopPx,
    val minimumFlingVelocityPxPerSecond: Float = 0f,
    val maximumFlingVelocityPxPerSecond: Float = Float.MAX_VALUE,
    val releaseIdleTimeoutMs: Long = Long.MAX_VALUE,
    val palmConfirmationTimeMs: Long = 32L,
    val palmInputConfiguration: PalmInputConfiguration? = PalmInputConfiguration(),
)

internal enum class TouchNavigationState {
    Idle,
    Pending,
    Dragging,
    Suppressed,
}

internal enum class TouchContactAdmission {
    Pending,
    Accepted,
    Rejected,
}

internal data class TouchNavigationMoveResult(
    val handled: Boolean,
    val startedDragging: Boolean = false,
    val acceptedPendingInput: Boolean = false,
    val rejectedPendingInput: Boolean = false,
)

internal class TouchNavigationController(
    private val state: StrokeInputState,
    private val configuration: TouchNavigationConfiguration = TouchNavigationConfiguration(touchSlopPx = 0f),
) {
    private var velocityTracker: VelocityTracker? = null
    private var gestureHadMultiTouch = false
    private var navigationState = TouchNavigationState.Idle
    private var initialCentroid: Offset? = null
    private var initialSpan: Float? = null
    private var totalDragDistancePx = 0f
    private var lastMeaningfulMoveUptimeMillis = 0L
    private var latestFinishWasRejected = false
    private val palmNavigationIntent = PalmNavigationIntent(
        confirmationTimeMs = configuration.palmConfirmationTimeMs,
        palmInputConfiguration = configuration.palmInputConfiguration,
    )
    private var pendingMovementWasHeld = false
    private var pendingMotionSince: Long? = null
    private val singleFingerFlickTracker = SingleFingerFlickTracker(configuration.touchSlopPx)
    private val contactAdmissions = arrayOfNulls<TouchContactAdmission>(32)
    private var pendingAdmissionStartedWhileDragging = false
    private var gestureHadUnstableContact = false
    private var latestFinishAcceptedPendingInput = false
    private var latestFinishRejectedPendingInput = false
    internal var profileLastFlingEvidence: Map<String, Any?>? = null
        private set

    private fun evaluateFling(request: ViewportFlingRequest): ViewportFlingDecision {
        val decision = ViewportFlingPolicy.evaluate(request)
        if (com.lavacrafter.notes.BuildConfig.ENABLE_CANVAS_MEASUREMENT_DETAILS) {
            profileLastFlingEvidence = ViewportFlingPolicy.evidence(request, decision)
        }
        return decision
    }

    fun navigationState(): TouchNavigationState = navigationState
    /** Callback ownership outlives dispatcher recreation during Compose viewport updates. */
    internal var interactionCallbackActive = false

    fun hasTouchNavigationStream(): Boolean = navigationState != TouchNavigationState.Idle

    fun isDragging(): Boolean = navigationState == TouchNavigationState.Dragging

    fun hasPendingContactAdmission(): Boolean =
        contactAdmissions.any { it == TouchContactAdmission.Pending }

    fun hasAcceptedContact(): Boolean =
        contactAdmissions.any { it == TouchContactAdmission.Accepted }

    /** Valid only immediately after [finishNavigation] returns. */
    fun latestNavigationFinishWasRejected(): Boolean = latestFinishWasRejected

    /** Valid only immediately after [finishNavigation] returns. */
    fun latestFinishAcceptedPendingInput(): Boolean = latestFinishAcceptedPendingInput

    /** Valid only immediately after [finishNavigation] returns. */
    fun latestFinishRejectedPendingInput(): Boolean = latestFinishRejectedPendingInput

    fun touchNavigationPoints(
        event: MotionEvent,
        excludeActionIndex: Boolean = false,
        strictFingerOnly: Boolean = false,
    ): List<Offset> {
        val points = ArrayList<Offset>(event.pointerCount)
        for (index in 0 until event.pointerCount) {
            if (excludeActionIndex && index == event.actionIndex) continue
            val toolType = event.getToolType(index)
            if (toolType == MotionEvent.TOOL_TYPE_FINGER ||
                (!strictFingerOnly && toolType == MotionEvent.TOOL_TYPE_UNKNOWN)
            ) {
                points += Offset(event.getX(index), event.getY(index))
            }
        }
        return points
    }

    private fun admittedTouchNavigationPoints(
        event: MotionEvent,
        admission: TouchContactAdmission,
        excludeActionIndex: Boolean = false,
    ): List<Offset> {
        val points = ArrayList<Offset>(event.pointerCount)
        for (index in 0 until event.pointerCount) {
            if (excludeActionIndex && index == event.actionIndex) continue
            val pointerId = event.getPointerId(index)
            if (pointerId in contactAdmissions.indices && contactAdmissions[pointerId] == admission) {
                points += Offset(event.getX(index), event.getY(index))
            }
        }
        return points
    }

    private fun activeAdmittedPointerCount(): Int = contactAdmissions.count {
        it == TouchContactAdmission.Pending || it == TouchContactAdmission.Accepted
    }

    private fun setAdmission(pointerId: Int, admission: TouchContactAdmission?) {
        if (pointerId in contactAdmissions.indices) contactAdmissions[pointerId] = admission
    }

    private fun resetAdmissions() {
        contactAdmissions.fill(null)
        pendingAdmissionStartedWhileDragging = false
    }

    private fun updateTouchNavigationTracking(points: List<Offset>, active: Boolean) {
        if (points.isEmpty()) {
            state.touchNavigationActive = false
            state.touchNavigationCentroid = null
            state.touchNavigationSpan = null
            state.touchNavigationPointerCount = 0
            clearGestureTracking()
            return
        }

        val centroid = calculateCentroid(points)
        val span = calculateSpan(points, centroid)

        state.touchNavigationActive = active
        state.touchNavigationCentroid = centroid
        state.touchNavigationSpan = span
        state.touchNavigationPointerCount = points.size
    }

    fun onNavigationPointersChanged(
        event: MotionEvent,
        excludeActionIndex: Boolean = false,
        palmRejectionEnabled: Boolean,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
        stylusPresent: Boolean = false,
        twoFingerScrollOnly: Boolean = false,
    ) {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            reset()
        }
        singleFingerFlickTracker.observe(event)
        if (navigationState == TouchNavigationState.Suppressed) {
            updateTouchNavigationTracking(
                touchNavigationPoints(event, excludeActionIndex),
                active = false,
            )
            return
        }
        if (twoFingerScrollOnly) {
            if (shouldSuppressTwoFingerNavigation(event, palmRejectionEnabled, isSamsungSpenLike)) {
                suppress(event, strictFingerOnly = palmRejectionEnabled)
                return
            }
            onTwoFingerScrollOnlyPointersChanged(event, excludeActionIndex)
            return
        }

        val actionIndex = event.actionIndex
        val pointerId = event.getPointerId(actionIndex)
        val alreadyHadPendingAdmission = hasPendingContactAdmission()
        val invalidPointer = stylusPresent ||
            event.pointerCount > 2 ||
            (palmRejectionEnabled && event.getToolType(actionIndex) != MotionEvent.TOOL_TYPE_FINGER) ||
            (palmRejectionEnabled && configuration.palmInputConfiguration?.let {
                PalmInputPolicy.isPalmLike(event, actionIndex, isSamsungSpenLike, it)
            } == true) ||
            activeAdmittedPointerCount() >= 2
        if (invalidPointer) {
            setAdmission(pointerId, TouchContactAdmission.Rejected)
            latestFinishWasRejected = !hasAcceptedContact()
            if (!hasAcceptedContact() && !hasPendingContactAdmission()) {
                suppress(event, strictFingerOnly = palmRejectionEnabled)
            } else {
                val acceptedPoints = admittedTouchNavigationPoints(event, TouchContactAdmission.Accepted)
                updateTouchNavigationTracking(acceptedPoints, active = isDragging())
            }
            return
        }

        val wasDragging = isDragging()
        setAdmission(pointerId, TouchContactAdmission.Pending)
        if (!alreadyHadPendingAdmission) palmNavigationIntent.reset()
        palmNavigationIntent.observe(event, shouldObservePointer = { index ->
            val id = event.getPointerId(index)
            id in contactAdmissions.indices && contactAdmissions[id] == TouchContactAdmission.Pending
        }, isSamsungSpenLike = isSamsungSpenLike)
        pendingAdmissionStartedWhileDragging = pendingAdmissionStartedWhileDragging || wasDragging
        val pendingPoints = admittedTouchNavigationPoints(event, TouchContactAdmission.Pending, excludeActionIndex)
            .ifEmpty { admittedTouchNavigationPoints(event, TouchContactAdmission.Pending) }
        if (navigationState == TouchNavigationState.Idle) {
            clearGestureTracking()
            navigationState = TouchNavigationState.Pending
            initialCentroid = pendingPoints.takeIf { it.isNotEmpty() }?.let(::calculateCentroid)
            lastMeaningfulMoveUptimeMillis = event.eventTime
            beginVelocityTracking(event)
        } else {
            addVelocityMovement(event)
        }
        if (!wasDragging && activeAdmittedPointerCount() == 2) {
            gestureHadMultiTouch = true
            transitionToPending(
                admittedTouchNavigationPoints(event, TouchContactAdmission.Pending),
                event.eventTime,
                preserveMultiTouch = true,
            )
            return
        }
        val trackedPoints = if (wasDragging) {
            admittedTouchNavigationPoints(event, TouchContactAdmission.Accepted)
        } else {
            admittedTouchNavigationPoints(event, TouchContactAdmission.Pending)
        }
        updateTouchNavigationTracking(trackedPoints, active = wasDragging)
    }

    fun finishNavigation(
        event: MotionEvent,
        excludeActionIndex: Boolean = true,
        palmRejectionEnabled: Boolean,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
        stylusPresent: Boolean = false,
        twoFingerScrollOnly: Boolean = false,
    ): Velocity? {
        singleFingerFlickTracker.observe(event)
        latestFinishWasRejected = navigationState == TouchNavigationState.Suppressed
        latestFinishAcceptedPendingInput = false
        latestFinishRejectedPendingInput = false
        if (twoFingerScrollOnly) {
            if (shouldSuppressTwoFingerNavigation(event, palmRejectionEnabled, isSamsungSpenLike)) {
                suppress(event, strictFingerOnly = palmRejectionEnabled)
            }
            return finishTwoFingerScrollOnlyNavigation(event, excludeActionIndex)
        }
        if (navigationState == TouchNavigationState.Suppressed) {
            val remainingPoints = touchNavigationPoints(
                event,
                excludeActionIndex,
                strictFingerOnly = palmRejectionEnabled,
            )
            if (remainingPoints.isEmpty()) reset()
            else updateTouchNavigationTracking(remainingPoints, active = false)
            return null
        }

        val pointerId = event.getPointerId(event.actionIndex)
        val liftedAdmission = contactAdmissions.getOrNull(pointerId)
        val canceledTermination = event.actionMasked == MotionEvent.ACTION_CANCEL ||
            ((event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_POINTER_UP) &&
                event.flags and MotionEvent.FLAG_CANCELED != 0)
        if (stylusPresent || canceledTermination) {
            latestFinishWasRejected = false
            latestFinishRejectedPendingInput = liftedAdmission == TouchContactAdmission.Pending ||
                event.actionMasked == MotionEvent.ACTION_CANCEL && hasPendingContactAdmission()
            if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
                reset()
                return null
            }
            setAdmission(pointerId, null)
            val remainingAccepted = admittedTouchNavigationPoints(
                event,
                TouchContactAdmission.Accepted,
                excludeActionIndex = true,
            )
            val remainingPending = admittedTouchNavigationPoints(
                event,
                TouchContactAdmission.Pending,
                excludeActionIndex = true,
            )
            when {
                remainingAccepted.isNotEmpty() -> {
                    navigationState = TouchNavigationState.Dragging
                    updateTouchNavigationTracking(remainingAccepted, active = true)
                    beginVelocityTracking(event)
                }
                remainingPending.isNotEmpty() -> transitionToPending(remainingPending, event.eventTime)
                else -> {
                    latestFinishWasRejected = liftedAdmission == TouchContactAdmission.Pending
                    reset()
                }
            }
            return null
        }

        addVelocityMovement(event)
        if (liftedAdmission == TouchContactAdmission.Rejected) {
            setAdmission(pointerId, null)
            val remainingAccepted = admittedTouchNavigationPoints(event, TouchContactAdmission.Accepted, excludeActionIndex = true)
            if (remainingAccepted.isNotEmpty()) {
                navigationState = TouchNavigationState.Dragging
                updateTouchNavigationTracking(remainingAccepted, active = true)
            } else if (event.actionMasked == MotionEvent.ACTION_UP) reset()
            return null
        }
        if (liftedAdmission == TouchContactAdmission.Pending) {
            latestFinishRejectedPendingInput = true
            val pendingContactWasUnstable = palmNavigationIntent.hadUnstableContact
            setAdmission(pointerId, null)
            palmNavigationIntent.removePointer(pointerId)
            val remainingAccepted = admittedTouchNavigationPoints(event, TouchContactAdmission.Accepted, excludeActionIndex = true)
            val remainingPending = admittedTouchNavigationPoints(event, TouchContactAdmission.Pending, excludeActionIndex = true)
            when {
                remainingAccepted.isNotEmpty() -> {
                    pendingAdmissionStartedWhileDragging = false
                    navigationState = TouchNavigationState.Dragging
                    updateTouchNavigationTracking(remainingAccepted, active = true)
                    beginVelocityTracking(event)
                }
                remainingPending.isNotEmpty() -> transitionToPending(remainingPending, event.eventTime)
                else -> {
                    val completedFlick = if (!gestureHadMultiTouch && palmRejectionEnabled &&
                        !pendingContactWasUnstable
                    ) singleFingerFlickTracker.completedFlick(event) else null
                    if (completedFlick != null) latestFinishAcceptedPendingInput = true
                    else latestFinishRejectedPendingInput = false // A stationary accepted tap had no speculative side effect.
                    val decision = completedFlick?.let {
                        evaluateFling(
                            ViewportFlingRequest(
                                gestureActivated = true,
                                gestureHadMultiTouch = false,
                                totalDragDistancePx = it.distancePx,
                                releaseUptimeMs = event.eventTime,
                                lastMeaningfulMoveUptimeMs = it.lastMotionUptimeMs,
                                rawVelocityX = it.velocity.x,
                                rawVelocityY = it.velocity.y,
                                minimumFlingVelocity = configuration.minimumFlingVelocityPxPerSecond,
                                maximumFlingVelocity = configuration.maximumFlingVelocityPxPerSecond,
                                releaseIdleTimeoutMs = configuration.releaseIdleTimeoutMs,
                            ),
                        )
                    }
                    latestFinishAcceptedPendingInput = true
                    latestFinishRejectedPendingInput = false
                    palmNavigationIntent.reset()
                    reset()
                    return (decision as? ViewportFlingDecision.Accepted)?.let { Velocity(it.velocityX, it.velocityY) }
                }
            }
            return null
        }

        val activePoints = admittedTouchNavigationPoints(event, TouchContactAdmission.Accepted)
        if (navigationState == TouchNavigationState.Dragging && activePoints.size >= 2) {
            gestureHadMultiTouch = true
        }
        setAdmission(pointerId, null)
        val remainingPoints = admittedTouchNavigationPoints(
            event,
            TouchContactAdmission.Accepted,
            excludeActionIndex,
        )
        if (navigationState == TouchNavigationState.Dragging && remainingPoints.size >= 2) {
            gestureHadMultiTouch = true
        }
        if (remainingPoints.isNotEmpty()) {
            navigationState = TouchNavigationState.Dragging
            updateTouchNavigationTracking(remainingPoints, active = true)
            beginVelocityTracking(event)
            return null
        }
        val remainingPendingPoints = admittedTouchNavigationPoints(
            event,
            TouchContactAdmission.Pending,
            excludeActionIndex,
        )
        if (remainingPendingPoints.isNotEmpty()) {
            transitionToPending(
                points = remainingPendingPoints,
                eventTime = event.eventTime,
                preserveMultiTouch = true,
            )
            return null
        }
        val completedFlick = if (totalDragDistancePx == 0f && !gestureHadMultiTouch &&
            palmRejectionEnabled && !gestureHadUnstableContact
        ) singleFingerFlickTracker.completedFlick(event) else null
        val rawVelocity = completedFlick?.velocity ?: calculateViewportFlingVelocity(pointerId)
        val decision = evaluateFling(
            ViewportFlingRequest(
                gestureActivated = isDragging() || completedFlick != null,
                gestureHadMultiTouch = gestureHadMultiTouch,
                totalDragDistancePx = completedFlick?.distancePx ?: totalDragDistancePx,
                releaseUptimeMs = event.eventTime,
                lastMeaningfulMoveUptimeMs = completedFlick?.lastMotionUptimeMs ?: lastMeaningfulMoveUptimeMillis,
                rawVelocityX = rawVelocity.x,
                rawVelocityY = rawVelocity.y,
                minimumFlingVelocity = configuration.minimumFlingVelocityPxPerSecond,
                maximumFlingVelocity = configuration.maximumFlingVelocityPxPerSecond,
                releaseIdleTimeoutMs = configuration.releaseIdleTimeoutMs,
            ),
        )
        reset()
        return (decision as? ViewportFlingDecision.Accepted)?.let { Velocity(it.velocityX, it.velocityY) }
    }

    fun cancelTouchNavigation(suppressUntilAllPointersUp: Boolean = false) {
        if (suppressUntilAllPointersUp) {
            latestFinishWasRejected = true
            navigationState = TouchNavigationState.Suppressed
            initialCentroid = null
            initialSpan = null
            totalDragDistancePx = 0f
            lastMeaningfulMoveUptimeMillis = 0L
            updateTouchNavigationTracking(emptyList(), active = false)
        } else {
            reset()
        }
    }

    fun applyTouchNavigationGesture(
        event: MotionEvent,
        currentViewportPosition: PreciseViewportPosition,
        minCanvasScale: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        normalizeViewportOffsets: (Float, Float, Float, Float, Float) -> Offset,
        normalizeViewportPosition: (Double, Double, Float, Float, Float) -> PreciseViewportPosition,
        resolveDirectDragViewportPosition: (Double, Double, Float, Float, Float) -> PreciseViewportPosition,
        applyViewportPosition: (PreciseViewportPosition) -> Unit,
        palmRejectionEnabled: Boolean,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
        stylusPresent: Boolean = false,
        twoFingerScrollOnly: Boolean = false,
    ): TouchNavigationMoveResult {
        if (!hasTouchNavigationStream()) {
            return TouchNavigationMoveResult(handled = false)
        }
        if (navigationState == TouchNavigationState.Suppressed) {
            return TouchNavigationMoveResult(handled = true)
        }
        singleFingerFlickTracker.observe(event)
        if (stylusPresent || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            val rejectedPending = hasPendingContactAdmission()
            cancelTouchNavigation(suppressUntilAllPointersUp = event.actionMasked != MotionEvent.ACTION_CANCEL)
            return TouchNavigationMoveResult(handled = true, rejectedPendingInput = rejectedPending)
        }
        if (hasPendingContactAdmission() && palmRejectionEnabled) {
            val pendingRejected = (0 until event.pointerCount).any { index ->
                val id = event.getPointerId(index)
                id in contactAdmissions.indices && contactAdmissions[id] == TouchContactAdmission.Pending &&
                    (event.getToolType(index) != MotionEvent.TOOL_TYPE_FINGER ||
                        configuration.palmInputConfiguration?.let {
                            PalmInputPolicy.isPalmLike(event, index, isSamsungSpenLike, it)
                        } == true)
            } || palmNavigationIntent.observe(event, shouldObservePointer = { index ->
                val id = event.getPointerId(index)
                id in contactAdmissions.indices && contactAdmissions[id] == TouchContactAdmission.Pending
            }, isSamsungSpenLike = isSamsungSpenLike)
            if (pendingRejected) {
                rejectPendingAdmission(event)
                return TouchNavigationMoveResult(handled = true, rejectedPendingInput = true)
            }
            val points = admittedTouchNavigationPoints(event, TouchContactAdmission.Pending)
            val centroid = calculateCentroid(points)
            val panIntent = pendingAdmissionStartedWhileDragging ||
                initialCentroid?.let { (centroid - it).getDistance() > configuration.touchSlopPx } == true
            val span = calculateSpan(points, centroid)
            val pinchIntent = span != null && initialSpan?.let { abs(span - it) > configuration.pinchSlopPx } == true
            if ((panIntent || pinchIntent) && pendingMotionSince == null) pendingMotionSince = event.eventTime
            val motionConfirmed = pendingMotionSince?.let {
                event.eventTime - it >= configuration.palmConfirmationTimeMs
            } ?: true
            if (!palmNavigationIntent.canNavigate(event.eventTime) || !motionConfirmed) {
                pendingMovementWasHeld = true
                val acceptedPoints = admittedTouchNavigationPoints(event, TouchContactAdmission.Accepted)
                updateTouchNavigationTracking(
                    if (acceptedPoints.isNotEmpty()) acceptedPoints else points,
                    active = acceptedPoints.isNotEmpty() && isDragging(),
                )
                return TouchNavigationMoveResult(handled = true)
            }
        }
        if (twoFingerScrollOnly) {
            if (shouldSuppressTwoFingerNavigation(event, palmRejectionEnabled, isSamsungSpenLike)) {
                suppress(event, strictFingerOnly = palmRejectionEnabled)
                return TouchNavigationMoveResult(handled = true)
            }
            return applyTwoFingerScrollOnlyGesture(
                event = event,
                currentViewportPosition = currentViewportPosition,
                minCanvasScale = minCanvasScale,
                viewportWidth = viewportWidth,
                viewportHeight = viewportHeight,
                normalizeViewportOffsets = normalizeViewportOffsets,
                normalizeViewportPosition = normalizeViewportPosition,
                resolveDirectDragViewportPosition = resolveDirectDragViewportPosition,
                applyViewportPosition = applyViewportPosition,
            )
        }
        addVelocityMovement(event)
        if (hasPendingContactAdmission() && pendingAdmissionStartedWhileDragging) {
            acceptPendingAdmission()
            val points = admittedTouchNavigationPoints(event, TouchContactAdmission.Accepted)
            navigationState = TouchNavigationState.Dragging
            updateTouchNavigationTracking(points, active = true)
            beginVelocityTracking(event)
            return TouchNavigationMoveResult(handled = true, acceptedPendingInput = true)
        }

        val points = if (hasAcceptedContact()) {
            admittedTouchNavigationPoints(event, TouchContactAdmission.Accepted)
        } else {
            admittedTouchNavigationPoints(event, TouchContactAdmission.Pending)
        }

        val centroid = calculateCentroid(points)
        if (navigationState == TouchNavigationState.Pending) {
            if (points.size == 2) {
                gestureHadMultiTouch = true
                val span = calculateSpan(points, centroid)
                val baselineCentroid = initialCentroid ?: centroid.also { initialCentroid = it }
                val baselineSpan = initialSpan ?: span.also { initialSpan = it }
                val panIntent = (centroid - baselineCentroid).getDistance() > configuration.touchSlopPx
                val pinchIntent = span != null && baselineSpan != null &&
                    abs(span - baselineSpan) > configuration.pinchSlopPx
                if (!panIntent && !pinchIntent) {
                    updateTouchNavigationTracking(points, active = false)
                    return TouchNavigationMoveResult(handled = true)
                }
                // Pending movement is evidence only. Establish a fresh active baseline so
                // activation cannot replay the candidate movement as a viewport jump.
                activate(points, event.eventTime)
                return TouchNavigationMoveResult(
                    handled = true,
                    startedDragging = true,
                    acceptedPendingInput = true,
                )
            }

            val initial = initialCentroid ?: centroid.also { initialCentroid = it }
            val rawPan = centroid - initial
            val distance = rawPan.getDistance()
            if (distance <= configuration.touchSlopPx) {
                updateTouchNavigationTracking(points, active = false)
                return TouchNavigationMoveResult(handled = true)
            }
            val adjustedPan = rawPan * ((distance - configuration.touchSlopPx) / distance)
            val held = pendingMovementWasHeld
            activate(points, event.eventTime)
            if (held) {
                // Candidate motion must never be replayed when the contact is accepted.
                beginVelocityTracking(event)
                return TouchNavigationMoveResult(
                    handled = true,
                    startedDragging = true,
                    acceptedPendingInput = true,
                )
            }
            applyGesture(
                centroid = centroid,
                pan = adjustedPan,
                zoom = 1f,
                currentViewportPosition = currentViewportPosition,
                minCanvasScale = minCanvasScale,
                viewportWidth = viewportWidth,
                viewportHeight = viewportHeight,
                normalizeViewportOffsets = normalizeViewportOffsets,
                normalizeViewportPosition = normalizeViewportPosition,
                resolveDirectDragViewportPosition = resolveDirectDragViewportPosition,
                applyViewportPosition = applyViewportPosition,
                directDrag = true,
            )
            recordMeaningfulMotion(adjustedPan, event.eventTime)
            return TouchNavigationMoveResult(
                handled = true,
                startedDragging = true,
                acceptedPendingInput = true,
            )
        }

        val pan = state.touchNavigationCentroid?.let { previousCentroid ->
            Offset(centroid.x - previousCentroid.x, centroid.y - previousCentroid.y)
        } ?: Offset.Zero
        val span = calculateSpan(points, centroid)
        val zoom = if (points.size >= 2 && state.touchNavigationPointerCount >= 2) {
            val previousSpan = state.touchNavigationSpan
            if (previousSpan != null && previousSpan > 0f && span != null && span > 0f) span / previousSpan else 1f
        } else {
            1f
        }

        applyGesture(
            centroid = centroid,
            pan = pan,
            zoom = zoom,
            currentViewportPosition = currentViewportPosition,
            minCanvasScale = minCanvasScale,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            normalizeViewportOffsets = normalizeViewportOffsets,
            normalizeViewportPosition = normalizeViewportPosition,
            resolveDirectDragViewportPosition = resolveDirectDragViewportPosition,
            applyViewportPosition = applyViewportPosition,
            directDrag = points.size == 1 && zoom == 1f,
        )
        recordMeaningfulMotion(pan, event.eventTime)
        updateTouchNavigationTracking(points, active = true)
        return TouchNavigationMoveResult(handled = true)
    }

    private fun shouldSuppressTwoFingerNavigation(
        event: MotionEvent,
        palmRejectionEnabled: Boolean,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
    ): Boolean {
        if (event.pointerCount > 2) return true
        return palmRejectionEnabled && configuration.palmInputConfiguration?.let {
            PalmInputPolicy.eventHasPalmTouch(event, isSamsungSpenLike, it)
        } == true
    }

    private fun onTwoFingerScrollOnlyPointersChanged(
        event: MotionEvent,
        excludeActionIndex: Boolean,
    ) {
        if (navigationState == TouchNavigationState.Suppressed) {
            updateTouchNavigationTracking(
                touchNavigationPoints(event, excludeActionIndex),
                active = false,
            )
            return
        }
        val points = touchNavigationPoints(event, excludeActionIndex)
        if (navigationState == TouchNavigationState.Idle) {
            clearGestureTracking()
            navigationState = TouchNavigationState.Pending
            initialCentroid = points.takeIf { it.isNotEmpty() }?.let(::calculateCentroid)
            lastMeaningfulMoveUptimeMillis = event.eventTime
        }
        if (points.size == 2) {
            gestureHadMultiTouch = true
            transitionToPending(points, event.eventTime, preserveMultiTouch = true)
            return
        }
        updateTouchNavigationTracking(points, active = false)
    }

    private fun finishTwoFingerScrollOnlyNavigation(
        event: MotionEvent,
        excludeActionIndex: Boolean,
    ): Velocity? {
        val remainingPoints = touchNavigationPoints(event, excludeActionIndex)
        if (navigationState == TouchNavigationState.Suppressed) {
            if (remainingPoints.isEmpty()) reset()
            else updateTouchNavigationTracking(remainingPoints, active = false)
            return null
        }
        if (remainingPoints.isEmpty()) {
            reset()
            return null
        }
        if (navigationState == TouchNavigationState.Dragging && remainingPoints.size != 2) {
            transitionToPending(remainingPoints, event.eventTime)
            return null
        }
        updateTouchNavigationTracking(remainingPoints, active = isDragging())
        return null
    }

    private fun applyTwoFingerScrollOnlyGesture(
        event: MotionEvent,
        currentViewportPosition: PreciseViewportPosition,
        minCanvasScale: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        normalizeViewportOffsets: (Float, Float, Float, Float, Float) -> Offset,
        normalizeViewportPosition: (Double, Double, Float, Float, Float) -> PreciseViewportPosition,
        resolveDirectDragViewportPosition: (Double, Double, Float, Float, Float) -> PreciseViewportPosition,
        applyViewportPosition: (PreciseViewportPosition) -> Unit,
    ): TouchNavigationMoveResult {
        if (!hasTouchNavigationStream()) return TouchNavigationMoveResult(handled = false)
        if (navigationState == TouchNavigationState.Suppressed) {
            return TouchNavigationMoveResult(handled = true)
        }
        val points = touchNavigationPoints(event)
        if (points.isEmpty()) {
            reset()
            return TouchNavigationMoveResult(handled = false)
        }
        if (points.size != 2) {
            if (isDragging()) transitionToPending(points, event.eventTime)
            else updateTouchNavigationTracking(points, active = false)
            return TouchNavigationMoveResult(handled = true)
        }
        if (navigationState == TouchNavigationState.Pending) {
            gestureHadMultiTouch = true
            val centroid = calculateCentroid(points)
            val span = calculateSpan(points, centroid)
            val baselineCentroid = initialCentroid ?: centroid.also { initialCentroid = it }
            val baselineSpan = initialSpan ?: span.also { initialSpan = it }
            val panIntent = (centroid - baselineCentroid).getDistance() > configuration.touchSlopPx
            val pinchIntent = span != null && baselineSpan != null &&
                abs(span - baselineSpan) > configuration.pinchSlopPx
            if (!panIntent && !pinchIntent) {
                updateTouchNavigationTracking(points, active = false)
                return TouchNavigationMoveResult(handled = true)
            }
            activate(points, event.eventTime)
            return TouchNavigationMoveResult(handled = true, startedDragging = true)
        }

        val centroid = calculateCentroid(points)
        val pan = state.touchNavigationCentroid?.let { previousCentroid ->
            Offset(centroid.x - previousCentroid.x, centroid.y - previousCentroid.y)
        } ?: Offset.Zero
        applyGesture(
            centroid = centroid,
            pan = pan,
            zoom = 1f,
            currentViewportPosition = currentViewportPosition,
            minCanvasScale = minCanvasScale,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            normalizeViewportOffsets = normalizeViewportOffsets,
            normalizeViewportPosition = normalizeViewportPosition,
            resolveDirectDragViewportPosition = resolveDirectDragViewportPosition,
            applyViewportPosition = applyViewportPosition,
            directDrag = false,
        )
        recordMeaningfulMotion(pan, event.eventTime)
        updateTouchNavigationTracking(points, active = true)
        return TouchNavigationMoveResult(handled = true)
    }

    private fun applyGesture(
        centroid: Offset,
        pan: Offset,
        zoom: Float,
        currentViewportPosition: PreciseViewportPosition,
        minCanvasScale: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        normalizeViewportOffsets: (Float, Float, Float, Float, Float) -> Offset,
        normalizeViewportPosition: (Double, Double, Float, Float, Float) -> PreciseViewportPosition,
        resolveDirectDragViewportPosition: (Double, Double, Float, Float, Float) -> PreciseViewportPosition,
        applyViewportPosition: (PreciseViewportPosition) -> Unit,
        directDrag: Boolean,
    ) {
        if (zoom == 1f && pan == Offset.Zero) return
        val currentScale = currentViewportPosition.scale
        val nextScale = (currentScale * zoom).coerceIn(minCanvasScale, 10f)
        val proposedPosition = PreciseViewport.applyGesture(currentViewportPosition, centroid, pan, nextScale)
        normalizeViewportOffsets(PreciseViewport.offsetX(proposedPosition), PreciseViewport.offsetY(proposedPosition), nextScale, viewportWidth, viewportHeight)
        val normalizedPosition = if (directDrag) {
            resolveDirectDragViewportPosition(
                proposedPosition.screenOriginDocumentX,
                proposedPosition.screenOriginDocumentY,
                nextScale,
                viewportWidth,
                viewportHeight,
            )
        } else {
            normalizeViewportPosition(
                proposedPosition.screenOriginDocumentX,
                proposedPosition.screenOriginDocumentY,
                nextScale,
                viewportWidth,
                viewportHeight,
            )
        }
        applyViewportPosition(normalizedPosition)
    }

    private fun calculateCentroid(points: List<Offset>): Offset {
        return Offset(
            x = points.sumOf { it.x.toDouble() }.toFloat() / points.size,
            y = points.sumOf { it.y.toDouble() }.toFloat() / points.size,
        )
    }

    private fun calculateSpan(points: List<Offset>, centroid: Offset): Float? {
        if (points.size < 2) {
            return null
        }
        val averageSquaredDistance = points.sumOf { point ->
            val dx = (point.x - centroid.x).toDouble()
            val dy = (point.y - centroid.y).toDouble()
            dx * dx + dy * dy
        } / points.size
        return sqrt(averageSquaredDistance).toFloat()
    }

    private fun recordMeaningfulMotion(pan: Offset, eventTime: Long) {
        val distance = pan.getDistance()
        if (distance > 0f) {
            totalDragDistancePx += distance
            lastMeaningfulMoveUptimeMillis = eventTime
        }
    }

    private fun clearGestureTracking() {
        velocityTracker?.recycle()
        velocityTracker = null
        gestureHadMultiTouch = false
        gestureHadUnstableContact = false
    }

    private fun activate(points: List<Offset>, eventTime: Long) {
        if (navigationState == TouchNavigationState.Dragging) return
        acceptPendingAdmission()
        navigationState = TouchNavigationState.Dragging
        updateTouchNavigationTracking(points, active = true)
    }

    private fun acceptPendingAdmission() {
        gestureHadUnstableContact = gestureHadUnstableContact || palmNavigationIntent.hadUnstableContact
        for (id in contactAdmissions.indices) {
            if (contactAdmissions[id] == TouchContactAdmission.Pending) {
                contactAdmissions[id] = TouchContactAdmission.Accepted
            }
        }
        pendingAdmissionStartedWhileDragging = false
        pendingMovementWasHeld = false
        pendingMotionSince = null
        palmNavigationIntent.reset()
    }

    private fun rejectPendingAdmission(event: MotionEvent) {
        for (id in contactAdmissions.indices) {
            if (contactAdmissions[id] == TouchContactAdmission.Pending) {
                contactAdmissions[id] = TouchContactAdmission.Rejected
            }
        }
        pendingAdmissionStartedWhileDragging = false
        pendingMovementWasHeld = false
        pendingMotionSince = null
        palmNavigationIntent.reset()
        val acceptedPoints = admittedTouchNavigationPoints(event, TouchContactAdmission.Accepted)
        if (acceptedPoints.isEmpty()) {
            suppress(event, strictFingerOnly = true)
        } else {
            navigationState = TouchNavigationState.Dragging
            updateTouchNavigationTracking(acceptedPoints, active = true)
            beginVelocityTracking(event)
        }
    }

    private fun beginVelocityTracking(event: MotionEvent) {
        velocityTracker?.recycle()
        velocityTracker = VelocityTracker.obtain().also { tracker ->
            tracker.clear()
            tracker.addMovement(event)
        }
    }

    private fun addVelocityMovement(event: MotionEvent) {
        velocityTracker?.addMovement(event)
    }

    private fun calculateViewportFlingVelocity(pointerId: Int): Velocity {
        val tracker = velocityTracker ?: return Velocity.Zero
        tracker.computeCurrentVelocity(1_000)
        return Velocity(tracker.getXVelocity(pointerId), tracker.getYVelocity(pointerId))
    }

    private fun suppress(event: MotionEvent, strictFingerOnly: Boolean = false) {
        latestFinishWasRejected = true
        navigationState = TouchNavigationState.Suppressed
        clearGestureTracking()
        updateTouchNavigationTracking(
            touchNavigationPoints(event, strictFingerOnly = strictFingerOnly),
            active = false,
        )
    }

    private fun transitionToPending(
        points: List<Offset>,
        eventTime: Long,
        preserveMultiTouch: Boolean = false,
    ) {
        val hadMultiTouch = gestureHadMultiTouch || preserveMultiTouch
        navigationState = TouchNavigationState.Pending
        initialCentroid = points.takeIf { it.isNotEmpty() }?.let(::calculateCentroid)
        initialSpan = initialCentroid?.let { centroid -> calculateSpan(points, centroid) }
        pendingMovementWasHeld = false
        pendingMotionSince = null
        totalDragDistancePx = 0f
        lastMeaningfulMoveUptimeMillis = eventTime
        updateTouchNavigationTracking(points, active = false)
        clearGestureTracking()
        gestureHadMultiTouch = hadMultiTouch
    }

    private fun reset() {
        singleFingerFlickTracker.reset()
        palmNavigationIntent.reset()
        pendingMovementWasHeld = false
        pendingMotionSince = null
        navigationState = TouchNavigationState.Idle
        initialCentroid = null
        initialSpan = null
        totalDragDistancePx = 0f
        lastMeaningfulMoveUptimeMillis = 0L
        resetAdmissions()
        updateTouchNavigationTracking(emptyList(), active = false)
    }
}
