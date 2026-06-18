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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Velocity
import com.lavacrafter.notes.canvas.viewport.PreciseViewport
import com.lavacrafter.notes.canvas.viewport.PreciseViewportPosition
import kotlin.math.sqrt

internal class TouchNavigationController(
    private val state: StrokeInputState,
) {
    private val velocitySamples = mutableListOf<ViewportVelocitySample>()
    private var gestureHadMultiTouch = false

    fun touchNavigationPoints(event: MotionEvent, excludeActionIndex: Boolean = false): List<Offset> {
        val points = ArrayList<Offset>(event.pointerCount)
        for (index in 0 until event.pointerCount) {
            if (excludeActionIndex && index == event.actionIndex) continue
            val toolType = event.getToolType(index)
            if (toolType == MotionEvent.TOOL_TYPE_FINGER || toolType == MotionEvent.TOOL_TYPE_UNKNOWN) {
                points += Offset(event.getX(index), event.getY(index))
            }
        }
        return points
    }

    fun updateTouchNavigationTracking(points: List<Offset>) {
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

        state.touchNavigationActive = true
        state.touchNavigationCentroid = centroid
        state.touchNavigationSpan = span
        state.touchNavigationPointerCount = points.size
    }

    fun onNavigationPointersChanged(
        event: MotionEvent,
        excludeActionIndex: Boolean = false,
    ) {
        val points = touchNavigationPoints(event, excludeActionIndex)
        if (!state.touchNavigationActive) {
            clearGestureTracking()
        }
        if (points.size >= 2) {
            gestureHadMultiTouch = true
        }
        updateTouchNavigationTracking(points)
        recordVelocitySample(points, event.eventTime)
    }

    fun recordNavigationMotion(event: MotionEvent) {
        val points = touchNavigationPoints(event)
        if (points.size >= 2) {
            gestureHadMultiTouch = true
        }
        recordVelocitySample(points, event.eventTime)
    }

    fun finishNavigation(
        event: MotionEvent,
        excludeActionIndex: Boolean = true,
    ): Velocity? {
        val activePoints = touchNavigationPoints(event)
        if (activePoints.size >= 2) {
            gestureHadMultiTouch = true
        }
        recordVelocitySample(activePoints, event.eventTime)

        val remainingPoints = touchNavigationPoints(event, excludeActionIndex)
        if (remainingPoints.size >= 2) {
            gestureHadMultiTouch = true
        }
        if (remainingPoints.isNotEmpty()) {
            updateTouchNavigationTracking(remainingPoints)
            return null
        }
        val velocity = if (!gestureHadMultiTouch && velocitySamples.size >= 2) {
            calculateViewportFlingVelocity(velocitySamples)
        } else {
            null
        }
        updateTouchNavigationTracking(emptyList())
        return velocity
    }

    fun cancelTouchNavigation() {
        updateTouchNavigationTracking(emptyList())
    }

    fun applyTouchNavigationGesture(
        event: MotionEvent,
        currentViewportPosition: PreciseViewportPosition,
        minCanvasScale: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        normalizeViewportOffsets: (Float, Float, Float, Float, Float) -> Offset,
        normalizeViewportPosition: (Double, Double, Float, Float, Float) -> PreciseViewportPosition,
        applyViewportPosition: (PreciseViewportPosition) -> Unit,
    ): Boolean {
        val points = touchNavigationPoints(event)
        if (points.isEmpty()) {
            updateTouchNavigationTracking(emptyList())
            return false
        }

        val centroid = calculateCentroid(points)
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

        if (zoom != 1f || pan != Offset.Zero) {
            val currentScale = currentViewportPosition.scale
            val nextScale = (currentScale * zoom).coerceIn(minCanvasScale, 10f)
            val proposedPosition = PreciseViewport.applyGesture(
                current = currentViewportPosition,
                centroid = centroid,
                pan = pan,
                nextScale = nextScale,
            )
            normalizeViewportOffsets(
                PreciseViewport.offsetX(proposedPosition),
                PreciseViewport.offsetY(proposedPosition),
                nextScale,
                viewportWidth,
                viewportHeight,
            )
            val normalizedPosition = normalizeViewportPosition(
                proposedPosition.screenOriginDocumentX,
                proposedPosition.screenOriginDocumentY,
                nextScale,
                viewportWidth,
                viewportHeight,
            )
            applyViewportPosition(normalizedPosition)
        }

        updateTouchNavigationTracking(points)
        return true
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

    private fun recordVelocitySample(points: List<Offset>, eventTime: Long) {
        if (points.isEmpty()) {
            return
        }
        velocitySamples += ViewportVelocitySample(
            uptimeMillis = eventTime,
            position = calculateCentroid(points),
        )
    }

    private fun clearGestureTracking() {
        velocitySamples.clear()
        gestureHadMultiTouch = false
    }
}
