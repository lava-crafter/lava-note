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

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import com.lavacrafter.notes.BuildConfig
import androidx.compose.ui.geometry.Offset
import android.util.Log
import kotlin.math.abs
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.Velocity
import com.lavacrafter.notes.canvas.CanvasViewportState
import com.lavacrafter.notes.canvas.viewport.PreciseViewport
import com.lavacrafter.notes.canvas.viewport.PreciseViewportPosition

internal data class ViewportVelocitySample(
    val uptimeMillis: Long,
    val position: Offset,
)

internal fun calculateViewportFlingVelocity(samples: Iterable<ViewportVelocitySample>): Velocity {
    val velocityTracker = VelocityTracker()
    samples.forEach { sample ->
        velocityTracker.addPosition(sample.uptimeMillis, sample.position)
    }
    return velocityTracker.calculateVelocity()
}

internal suspend fun PointerInputScope.handleViewportGestures(
    state: CanvasViewportState,
    touchNavigationActive: () -> Boolean,
    palmRejectionEnabled: () -> Boolean,
    fastScrollDragging: () -> Boolean,
    gesturesEnabled: () -> Boolean = { true },
    currentCanvasScale: () -> Float,
    currentPreciseViewportPosition: () -> PreciseViewportPosition,
    minCanvasScale: () -> Float,
    viewportWidth: () -> Float,
    viewportHeight: () -> Float,
    cancelViewportFling: () -> Unit,
    normalizedViewportOffsets: (Float, Float, Float, Float, Float) -> Offset,
    normalizedViewportPosition: (Double, Double, Float, Float, Float) -> PreciseViewportPosition,
    applyPreciseViewportPosition: (PreciseViewportPosition) -> Unit,
    startViewportFling: (Float, Float, Float, Float) -> Unit,
    cancelHistoryPrefetch: () -> Unit,
    scheduleHistoryPrefetch: () -> Unit,
    setTransforming: (Boolean) -> Unit,
    setHistoryCanvasInteracting: (Boolean) -> Unit,
    onHistoryZoomGestureObserved: () -> Unit,
    canStartViewportFling: () -> Boolean,
    pageIndexProvider: () -> Int,
    shouldIgnoreGestureStart: (Offset) -> Boolean = { false },
) {
    var viewportPanPrecisionGen = 0
    awaitEachGesture {
        if (!gesturesEnabled()) {
            waitForUpOrCancellation()
            return@awaitEachGesture
        }
        cancelViewportFling()
        val firstDown = awaitFirstDown(requireUnconsumed = true)
        if (shouldIgnoreGestureStart(firstDown.position)) {
            waitForUpOrCancellation()
            return@awaitEachGesture
        }
        val velocitySamples = mutableListOf(
            ViewportVelocitySample(firstDown.uptimeMillis, firstDown.position)
        )
        var canvasTransformActive = false
        var gestureHadMultiTouch = false

        do {
            val event = awaitPointerEvent()
            val validChanges = event.changes.filter { !it.isConsumed }
            val hasStylus = validChanges.any { it.type == PointerType.Stylus || it.type == PointerType.Eraser }
            val isMultiTouch = validChanges.size >= 2
            val isSingleFingerTouch = validChanges.size == 1 && validChanges.firstOrNull()?.type == PointerType.Touch
            val isViewportGesture =
                !touchNavigationActive() &&
                    !fastScrollDragging() &&
                    validChanges.isNotEmpty() &&
                    !hasStylus &&
                    (isMultiTouch || (palmRejectionEnabled() && isSingleFingerTouch))

            if (isViewportGesture) {
                if (!canvasTransformActive) {
                    canvasTransformActive = true
                    setTransforming(true)
                    setHistoryCanvasInteracting(true)
                    cancelHistoryPrefetch()
                }
                if (isMultiTouch) {
                    gestureHadMultiTouch = true
                } else {
                    validChanges.forEach { change ->
                        velocitySamples += ViewportVelocitySample(change.uptimeMillis, change.position)
                    }
                }

                val zoom = if (isMultiTouch) event.calculateZoom() else 1f
                val pan = event.calculatePan()

                if (zoom != 1f || pan != Offset.Zero) {
                    if (isMultiTouch && zoom != 1f) {
                        onHistoryZoomGestureObserved()
                    }
                    val oldScale = currentCanvasScale()
                    val newScale = (oldScale * zoom).coerceIn(minCanvasScale(), 10f)
                    val centroid = event.calculateCentroid(useCurrent = false)
                    val currentPosition = currentPreciseViewportPosition()
                    val proposedPosition = PreciseViewport.applyGesture(
                        current = currentPosition,
                        centroid = centroid,
                        pan = pan,
                        nextScale = newScale,
                    )
                    val normalizedPosition = normalizedViewportPosition(
                        proposedPosition.screenOriginDocumentX,
                        proposedPosition.screenOriginDocumentY,
                        newScale,
                        viewportWidth(),
                        viewportHeight(),
                    )
                    val proposedOffsetX = PreciseViewport.offsetX(proposedPosition)
                    val proposedOffsetY = PreciseViewport.offsetY(proposedPosition)
                    val oldOffsetX = state.offsetX
                    val oldOffsetY = state.offsetY
                    val newOffsetX = PreciseViewport.offsetX(normalizedPosition)
                    val newOffsetY = PreciseViewport.offsetY(normalizedPosition)
                    val deltaOffsetX = newOffsetX - oldOffsetX
                    val deltaOffsetY = newOffsetY - oldOffsetY
                    if (BuildConfig.DEBUG) {
                        Log.d("CanvasScreen", "viewportPanPrecision gen=${viewportPanPrecisionGen++} pan=(${pan.x},${pan.y}) zoom=$zoom oldScale=$oldScale newScale=$newScale oldOffset=($oldOffsetX,$oldOffsetY) proposed=($proposedOffsetX,$proposedOffsetY) newOffset=($newOffsetX,$newOffsetY) delta=($deltaOffsetX,$deltaOffsetY) oldOffsetYDouble=${oldOffsetY.toDouble()} newOffsetYDouble=${newOffsetY.toDouble()} absOffsetYMagnitude=${abs(oldOffsetY)} viewportRect=($oldOffsetX,$oldOffsetY,${viewportWidth()},${viewportHeight()}) pageIndex=${pageIndexProvider()} isTransforming=${state.isTransforming} isFastScrolling=${fastScrollDragging()} validChanges=${validChanges.size} hasStylus=$hasStylus isMultiTouch=$isMultiTouch isSingleFingerTouch=$isSingleFingerTouch")
                    }
                    applyPreciseViewportPosition(normalizedPosition)
                    validChanges.forEach { it.consume() }
                }
            }
        } while (event.changes.any { it.pressed })

        if (canvasTransformActive) {
            setTransforming(false)
            setHistoryCanvasInteracting(false)
            scheduleHistoryPrefetch()
            if (!gestureHadMultiTouch && !fastScrollDragging() && canStartViewportFling()) {
                val velocity = calculateViewportFlingVelocity(velocitySamples)
                startViewportFling(velocity.x, velocity.y, viewportWidth(), viewportHeight())
            }
        }
    }
}
