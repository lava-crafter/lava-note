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
)

internal enum class TouchNavigationState {
    Idle,
    Pending,
    Dragging,
    Suppressed,
}

internal data class TouchNavigationMoveResult(
    val handled: Boolean,
    val startedDragging: Boolean = false,
    val cancelledDragging: Boolean = false,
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
    private var initialUptimeMillis = 0L
    private var totalDragDistancePx = 0f
    private var lastMeaningfulMoveUptimeMillis = 0L

    fun navigationState(): TouchNavigationState = navigationState

    fun hasTouchNavigationStream(): Boolean = navigationState != TouchNavigationState.Idle

    fun isDragging(): Boolean = navigationState == TouchNavigationState.Dragging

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

    private fun eventHasUnknownPointer(event: MotionEvent, excludeActionIndex: Boolean = false): Boolean {
        return (0 until event.pointerCount).any { index ->
            (!excludeActionIndex || index != event.actionIndex) &&
                event.getToolType(index) == MotionEvent.TOOL_TYPE_UNKNOWN
        }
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
        if (stylusPresent) {
            suppress(event, strictFingerOnly = palmRejectionEnabled)
            return
        }
        if (twoFingerScrollOnly) {
            onTwoFingerScrollOnlyPointersChanged(
                event = event,
                excludeActionIndex = excludeActionIndex,
                palmRejectionEnabled = palmRejectionEnabled,
                isSamsungSpenLike = isSamsungSpenLike,
            )
            return
        }
        if (navigationState == TouchNavigationState.Suppressed) {
            updateTouchNavigationTracking(
                touchNavigationPoints(event, excludeActionIndex, strictFingerOnly = palmRejectionEnabled),
                active = false,
            )
            return
        }
        if (palmRejectionEnabled && eventHasUnknownPointer(event, excludeActionIndex)) {
            suppress(event, strictFingerOnly = true)
            return
        }
        if (palmRejectionEnabled && PalmInputPolicy.eventHasPalmTouch(event, isSamsungSpenLike)) {
            suppress(event, strictFingerOnly = true)
            return
        }
        val points = touchNavigationPoints(event, excludeActionIndex, strictFingerOnly = palmRejectionEnabled)
        if (points.isEmpty() || points.size > 2) {
            suppress(event, strictFingerOnly = palmRejectionEnabled)
            return
        }
        if (navigationState == TouchNavigationState.Idle) {
            clearGestureTracking()
            navigationState = TouchNavigationState.Pending
            initialCentroid = points.takeIf { it.isNotEmpty() }?.let(::calculateCentroid)
            initialUptimeMillis = event.eventTime
            lastMeaningfulMoveUptimeMillis = event.eventTime
            beginVelocityTracking(event)
        } else {
            addVelocityMovement(event)
        }
        if (points.size == 2) {
            gestureHadMultiTouch = true
            transitionToPending(points, event.eventTime, preserveMultiTouch = true)
            return
        }
        updateTouchNavigationTracking(points, active = isDragging())
    }

    fun finishNavigation(
        event: MotionEvent,
        excludeActionIndex: Boolean = true,
        palmRejectionEnabled: Boolean,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
        stylusPresent: Boolean = false,
        twoFingerScrollOnly: Boolean = false,
    ): Velocity? {
        if (stylusPresent) {
            suppress(event, strictFingerOnly = palmRejectionEnabled)
        }
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
            if (event.flags and MotionEvent.FLAG_CANCELED != 0) {
                suppress(event, strictFingerOnly = palmRejectionEnabled)
            }
        }
        if (twoFingerScrollOnly) {
            return finishTwoFingerScrollOnlyNavigation(
                event = event,
                excludeActionIndex = excludeActionIndex,
                palmRejectionEnabled = palmRejectionEnabled,
                isSamsungSpenLike = isSamsungSpenLike,
            )
        }
        if (palmRejectionEnabled && PalmInputPolicy.eventHasPalmTouch(event, isSamsungSpenLike)) {
            suppress(event, strictFingerOnly = true)
        }
        if (palmRejectionEnabled && eventHasUnknownPointer(event)) {
            suppress(event, strictFingerOnly = true)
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
        addVelocityMovement(event)
        val activePoints = touchNavigationPoints(event, strictFingerOnly = palmRejectionEnabled)
        if (activePoints.size > 2) {
            suppress(event, strictFingerOnly = palmRejectionEnabled)
            return null
        }
        if (navigationState == TouchNavigationState.Dragging && activePoints.size >= 2) {
            gestureHadMultiTouch = true
        }
        val remainingPoints = touchNavigationPoints(
            event,
            excludeActionIndex,
            strictFingerOnly = palmRejectionEnabled,
        )
        if (navigationState == TouchNavigationState.Dragging && remainingPoints.size >= 2) {
            gestureHadMultiTouch = true
        }
        if (remainingPoints.isNotEmpty()) {
            if (activePoints.size != remainingPoints.size) {
                transitionToPending(
                    points = remainingPoints,
                    eventTime = event.eventTime,
                    preserveMultiTouch = gestureHadMultiTouch,
                )
            } else {
                updateTouchNavigationTracking(remainingPoints, active = isDragging())
            }
            return null
        }
        val rawVelocity = calculateViewportFlingVelocity(event.getPointerId(event.actionIndex))
        val decision = ViewportFlingPolicy.evaluate(
            ViewportFlingRequest(
                gestureActivated = isDragging(),
                gestureHadMultiTouch = gestureHadMultiTouch,
                totalDragDistancePx = totalDragDistancePx,
                releaseUptimeMs = event.eventTime,
                lastMeaningfulMoveUptimeMs = lastMeaningfulMoveUptimeMillis,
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
        if (suppressUntilAllPointersUp && hasTouchNavigationStream()) {
            navigationState = TouchNavigationState.Suppressed
            initialCentroid = null
            initialSpan = null
            initialUptimeMillis = 0L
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
        if (stylusPresent) {
            val cancelledDragging = isDragging()
            suppress(event, strictFingerOnly = palmRejectionEnabled)
            return TouchNavigationMoveResult(handled = true, cancelledDragging = cancelledDragging)
        }
        if (twoFingerScrollOnly) {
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
                palmRejectionEnabled = palmRejectionEnabled,
                isSamsungSpenLike = isSamsungSpenLike,
            )
        }
        if (!hasTouchNavigationStream()) {
            return TouchNavigationMoveResult(handled = false)
        }
        if (navigationState == TouchNavigationState.Suppressed) {
            return TouchNavigationMoveResult(handled = true)
        }
        if (palmRejectionEnabled && eventHasUnknownPointer(event)) {
            val cancelledDragging = isDragging()
            suppress(event, strictFingerOnly = true)
            return TouchNavigationMoveResult(handled = true, cancelledDragging = cancelledDragging)
        }
        if (palmRejectionEnabled && PalmInputPolicy.eventHasPalmTouch(event, isSamsungSpenLike)) {
            val cancelledDragging = isDragging()
            suppress(event, strictFingerOnly = true)
            return TouchNavigationMoveResult(handled = true, cancelledDragging = cancelledDragging)
        }
        addVelocityMovement(event)
        val points = touchNavigationPoints(event, strictFingerOnly = palmRejectionEnabled)
        if (points.isEmpty()) {
            val cancelledDragging = isDragging()
            suppress(event, strictFingerOnly = palmRejectionEnabled)
            return TouchNavigationMoveResult(handled = true, cancelledDragging = cancelledDragging)
        }
        if (points.size > 2) {
            val cancelledDragging = isDragging()
            suppress(event, strictFingerOnly = palmRejectionEnabled)
            return TouchNavigationMoveResult(handled = true, cancelledDragging = cancelledDragging)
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
                return TouchNavigationMoveResult(handled = true, startedDragging = true)
            }

            val initial = initialCentroid ?: centroid.also { initialCentroid = it }
            val rawPan = centroid - initial
            val distance = rawPan.getDistance()
            if (distance <= configuration.touchSlopPx) {
                updateTouchNavigationTracking(points, active = false)
                return TouchNavigationMoveResult(handled = true)
            }
            val adjustedPan = rawPan * ((distance - configuration.touchSlopPx) / distance)
            activate(points, event.eventTime)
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
            return TouchNavigationMoveResult(handled = true, startedDragging = true)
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

    private fun onTwoFingerScrollOnlyPointersChanged(
        event: MotionEvent,
        excludeActionIndex: Boolean,
        palmRejectionEnabled: Boolean,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
    ) {
        if (navigationState == TouchNavigationState.Suppressed) {
            updateTouchNavigationTracking(
                touchNavigationPoints(event, excludeActionIndex, strictFingerOnly = palmRejectionEnabled),
                active = false,
            )
            return
        }
        if (palmRejectionEnabled && eventHasUnknownPointer(event, excludeActionIndex)) {
            suppress(event, strictFingerOnly = true)
            return
        }
        if (palmRejectionEnabled && PalmInputPolicy.eventHasPalmTouch(event, isSamsungSpenLike)) {
            suppress(event, strictFingerOnly = true)
            return
        }
        val points = touchNavigationPoints(event, excludeActionIndex, strictFingerOnly = palmRejectionEnabled)
        if (points.size > 2) {
            suppress(event, strictFingerOnly = palmRejectionEnabled)
            return
        }
        if (navigationState == TouchNavigationState.Idle) {
            clearGestureTracking()
            navigationState = TouchNavigationState.Pending
            initialCentroid = points.takeIf { it.isNotEmpty() }?.let(::calculateCentroid)
            initialUptimeMillis = event.eventTime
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
        palmRejectionEnabled: Boolean,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
    ): Velocity? {
        if (navigationState != TouchNavigationState.Suppressed &&
            palmRejectionEnabled && eventHasUnknownPointer(event)
        ) {
            suppress(event, strictFingerOnly = true)
        }
        if (navigationState != TouchNavigationState.Suppressed &&
            palmRejectionEnabled && PalmInputPolicy.eventHasPalmTouch(event, isSamsungSpenLike)
        ) {
            suppress(event, strictFingerOnly = true)
        }
        val activePoints = touchNavigationPoints(event, strictFingerOnly = palmRejectionEnabled)
        if (navigationState != TouchNavigationState.Suppressed && activePoints.size > 2) {
            suppress(event, strictFingerOnly = palmRejectionEnabled)
        }
        val remainingPoints = touchNavigationPoints(
            event,
            excludeActionIndex,
            strictFingerOnly = palmRejectionEnabled,
        )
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
        palmRejectionEnabled: Boolean,
        isSamsungSpenLike: (MotionEvent) -> Boolean,
    ): TouchNavigationMoveResult {
        if (!hasTouchNavigationStream()) return TouchNavigationMoveResult(handled = false)
        if (navigationState == TouchNavigationState.Suppressed) {
            return TouchNavigationMoveResult(handled = true)
        }
        if (palmRejectionEnabled && eventHasUnknownPointer(event)) {
            val cancelledDragging = isDragging()
            suppress(event, strictFingerOnly = true)
            return TouchNavigationMoveResult(handled = true, cancelledDragging = cancelledDragging)
        }
        if (palmRejectionEnabled && PalmInputPolicy.eventHasPalmTouch(event, isSamsungSpenLike)) {
            val cancelledDragging = isDragging()
            suppress(event, strictFingerOnly = true)
            return TouchNavigationMoveResult(handled = true, cancelledDragging = cancelledDragging)
        }
        val points = touchNavigationPoints(event, strictFingerOnly = palmRejectionEnabled)
        if (points.size > 2) {
            val cancelledDragging = isDragging()
            suppress(event, strictFingerOnly = palmRejectionEnabled)
            return TouchNavigationMoveResult(handled = true, cancelledDragging = cancelledDragging)
        }
        if (points.isEmpty()) {
            reset()
            return TouchNavigationMoveResult(handled = false)
        }
        if (points.size != 2) {
            val cancelledDragging = isDragging()
            if (cancelledDragging) transitionToPending(points, event.eventTime)
            else updateTouchNavigationTracking(points, active = false)
            return TouchNavigationMoveResult(handled = true, cancelledDragging = cancelledDragging)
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
    }

    private fun activate(points: List<Offset>, eventTime: Long) {
        if (navigationState == TouchNavigationState.Dragging) return
        navigationState = TouchNavigationState.Dragging
        updateTouchNavigationTracking(points, active = true)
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
        initialUptimeMillis = eventTime
        totalDragDistancePx = 0f
        lastMeaningfulMoveUptimeMillis = eventTime
        updateTouchNavigationTracking(points, active = false)
        clearGestureTracking()
        gestureHadMultiTouch = hadMultiTouch
    }

    private fun reset() {
        navigationState = TouchNavigationState.Idle
        initialCentroid = null
        initialSpan = null
        initialUptimeMillis = 0L
        totalDragDistancePx = 0f
        lastMeaningfulMoveUptimeMillis = 0L
        updateTouchNavigationTracking(emptyList(), active = false)
        clearGestureTracking()
    }
}
