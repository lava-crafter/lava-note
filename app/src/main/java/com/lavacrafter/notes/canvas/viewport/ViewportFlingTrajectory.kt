package com.lavacrafter.notes.canvas.viewport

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

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

internal data class ViewportFlingOffsetBounds(
    val minX: Float,
    val maxX: Float,
    val minY: Float,
    val maxY: Float,
)

internal data class ViewportFlingSample(
    val position: PreciseViewportPosition,
    val deltaX: Int,
    val deltaY: Int,
)

/**
 * Maps platform scroller deltas onto the geometry snapshot captured at release. Samples are kept
 * monotonic in the release direction so a stale or out-of-order frame cannot reverse a fling.
 */
internal class ViewportFlingTrajectory(
    private val startPosition: PreciseViewportPosition,
    private val bounds: ViewportFlingOffsetBounds,
    velocityX: Float,
    velocityY: Float,
) {
    init {
        require(bounds.minX.isFinite() && bounds.maxX.isFinite() && bounds.minX <= bounds.maxX)
        require(bounds.minY.isFinite() && bounds.maxY.isFinite() && bounds.minY <= bounds.maxY)
        require(startPosition.scale.isFinite() && startPosition.scale > 0f)
        require(startPosition.screenOriginDocumentX.isFinite())
        require(startPosition.screenOriginDocumentY.isFinite())
    }

    val deltaXRange: IntRange = relativeScrollRange(
        currentOffset = PreciseViewport.offsetX(startPosition),
        minOffset = bounds.minX,
        maxOffset = bounds.maxX,
    )
    val deltaYRange: IntRange = relativeScrollRange(
        currentOffset = PreciseViewport.offsetY(startPosition),
        minOffset = bounds.minY,
        maxOffset = bounds.maxY,
    )

    private val xDirection = velocityX.direction()
    private val yDirection = velocityY.direction()
    private var lastDeltaX = 0.coerceIn(deltaXRange.first, deltaXRange.last)
    private var lastDeltaY = 0.coerceIn(deltaYRange.first, deltaYRange.last)

    fun sample(rawDeltaX: Int, rawDeltaY: Int): ViewportFlingSample {
        lastDeltaX = monotonicDelta(rawDeltaX, lastDeltaX, deltaXRange, xDirection)
        lastDeltaY = monotonicDelta(rawDeltaY, lastDeltaY, deltaYRange, yDirection)
        val proposed = PreciseViewport.translateByScreenDelta(
            current = startPosition,
            deltaX = lastDeltaX.toFloat(),
            deltaY = lastDeltaY.toFloat(),
        )
        val scale = startPosition.scale.toDouble()
        return ViewportFlingSample(
            position = proposed.copy(
                screenOriginDocumentX = proposed.screenOriginDocumentX.coerceIn(
                    -bounds.maxX.toDouble() / scale,
                    -bounds.minX.toDouble() / scale,
                ),
                screenOriginDocumentY = proposed.screenOriginDocumentY.coerceIn(
                    -bounds.maxY.toDouble() / scale,
                    -bounds.minY.toDouble() / scale,
                ),
            ),
            deltaX = lastDeltaX,
            deltaY = lastDeltaY,
        )
    }

    private fun monotonicDelta(
        rawDelta: Int,
        previousDelta: Int,
        range: IntRange,
        direction: Int,
    ): Int {
        val bounded = rawDelta.coerceIn(range.first, range.last)
        return when (direction) {
            1 -> max(previousDelta, bounded)
            -1 -> min(previousDelta, bounded)
            else -> previousDelta
        }
    }

    private fun relativeScrollRange(currentOffset: Float, minOffset: Float, maxOffset: Float): IntRange {
        val minDelta = floor(minOffset.toDouble() - currentOffset.toDouble()).toBoundedInt()
        val maxDelta = ceil(maxOffset.toDouble() - currentOffset.toDouble()).toBoundedInt()
        return if (minDelta <= maxDelta) minDelta..maxDelta else maxDelta..minDelta
    }

    private fun Double.toBoundedInt(): Int = coerceIn(Int.MIN_VALUE.toDouble(), Int.MAX_VALUE.toDouble()).toInt()

    private fun Float.direction(): Int = when {
        this > 0f -> 1
        this < 0f -> -1
        else -> 0
    }
}
