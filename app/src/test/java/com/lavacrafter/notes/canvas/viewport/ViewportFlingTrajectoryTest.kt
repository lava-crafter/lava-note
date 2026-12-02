// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.viewport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewportFlingTrajectoryTest {
    @Test
    fun zeroDeltaPreservesExactReleasePosition() {
        val start = PreciseViewportPosition(
            scale = 1.75f,
            screenOriginDocumentX = 123.125,
            screenOriginDocumentY = 4_567.875,
        )
        val trajectory = trajectory(start, velocityX = 1_000f, velocityY = -3_000f)

        val first = trajectory.sample(rawDeltaX = 0, rawDeltaY = 0)

        assertEquals(start, first.position)
        assertEquals(0, first.deltaX)
        assertEquals(0, first.deltaY)
    }

    @Test
    fun staleSamplesCannotReverseFlingDirection() {
        val trajectory = trajectory(
            start = PreciseViewportPosition(1f, 500.0, 5_000.0),
            velocityX = 2_000f,
            velocityY = -4_000f,
        )

        val samples = listOf(
            trajectory.sample(0, 0),
            trajectory.sample(80, -120),
            trajectory.sample(240, -600),
            trajectory.sample(160, -350),
            trajectory.sample(500, -2_000),
        )

        assertEquals(listOf(0, 80, 240, 240, 500), samples.map { it.deltaX })
        assertEquals(listOf(0, -120, -600, -600, -2_000), samples.map { it.deltaY })
        assertTrue(samples.zipWithNext().all { (previous, next) ->
            next.position.screenOriginDocumentX <= previous.position.screenOriginDocumentX &&
                next.position.screenOriginDocumentY >= previous.position.screenOriginDocumentY
        })
    }

    @Test
    fun sparseJankShapedSamplesStayBoundedAndMonotonic() {
        val bounds = ViewportFlingOffsetBounds(
            minX = -2_000f,
            maxX = 100f,
            minY = -20_000f,
            maxY = 100f,
        )
        val trajectory = ViewportFlingTrajectory(
            startPosition = PreciseViewportPosition(1f, 500.0, 5_000.0),
            bounds = bounds,
            velocityX = 0f,
            velocityY = -8_000f,
        )

        val samples = listOf(0, -32, -900, -4_500, Int.MIN_VALUE).map { deltaY ->
            trajectory.sample(rawDeltaX = 700, rawDeltaY = deltaY)
        }

        assertTrue(samples.all { it.deltaX == 0 })
        assertTrue(samples.zipWithNext().all { (previous, next) -> next.deltaY <= previous.deltaY })
        assertTrue(samples.all { sample ->
            val offsetY = PreciseViewport.offsetY(sample.position)
            sample.position.screenOriginDocumentY.isFinite() && offsetY in bounds.minY..bounds.maxY
        })
        assertEquals(bounds.minY, PreciseViewport.offsetY(samples.last().position), 0.001f)
    }

    @Test
    fun relativeRangesReachFractionalBoundsWithoutEscapingThem() {
        val bounds = ViewportFlingOffsetBounds(
            minX = -1_000.25f,
            maxX = 100.75f,
            minY = -9_000.5f,
            maxY = 120.25f,
        )
        val start = PreciseViewport.fromOffsets(scale = 1f, offsetX = -300.5f, offsetY = -4_000.75f)
        val trajectory = ViewportFlingTrajectory(start, bounds, velocityX = -1f, velocityY = 1f)

        val end = trajectory.sample(Int.MIN_VALUE, Int.MAX_VALUE)

        assertEquals(bounds.minX, PreciseViewport.offsetX(end.position), 0.001f)
        assertEquals(bounds.maxY, PreciseViewport.offsetY(end.position), 0.001f)
    }

    private fun trajectory(
        start: PreciseViewportPosition,
        velocityX: Float,
        velocityY: Float,
    ) = ViewportFlingTrajectory(
        startPosition = start,
        bounds = ViewportFlingOffsetBounds(
            minX = -2_000f,
            maxX = 100f,
            minY = -20_000f,
            maxY = 100f,
        ),
        velocityX = velocityX,
        velocityY = velocityY,
    )
}
