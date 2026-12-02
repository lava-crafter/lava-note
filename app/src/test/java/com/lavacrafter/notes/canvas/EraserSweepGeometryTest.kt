// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Random
import kotlin.math.sqrt

/** Phase 10 W4: the geometry of the eraser sweep (segment ⊕ radius). The ink-mesh part runs on device. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EraserSweepGeometryTest {
    @Test
    fun segmentDistanceCoversCrossingParallelAndPointCases() {
        assertEquals(0f, segmentDistanceSquared(0f, 0f, 10f, 10f, 0f, 10f, 10f, 0f), 1e-6f)
        assertEquals(9f, segmentDistanceSquared(0f, 0f, 10f, 0f, 0f, 3f, 10f, 3f), 1e-4f)
        assertEquals(25f, segmentDistanceSquared(0f, 0f, 10f, 0f, 13f, 4f, 13f, 4f), 1e-4f)
        assertEquals(0f, segmentDistanceSquared(0f, 0f, 10f, 0f, 4f, 0f, 20f, 0f), 1e-6f)
        assertEquals(2f, segmentDistanceSquared(0f, 0f, 0f, 0f, 1f, 1f, 1f, 1f), 1e-6f)
    }

    /** Against a dense sampling of both segments. */
    @Test
    fun segmentDistanceMatchesSampling() {
        val random = Random(10_004L)
        repeat(500) {
            val v = FloatArray(8) { random.nextFloat() * 100f }
            var best = Float.MAX_VALUE
            for (i in 0..200) for (j in 0..200) {
                val s = i / 200f
                val t = j / 200f
                val dx = v[0] + (v[2] - v[0]) * s - (v[4] + (v[6] - v[4]) * t)
                val dy = v[1] + (v[3] - v[1]) * s - (v[5] + (v[7] - v[5]) * t)
                best = minOf(best, dx * dx + dy * dy)
            }
            val exact = segmentDistanceSquared(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7])
            assertTrue("exact=$exact sampled=$best for ${v.toList()}", exact <= best + 1e-3f)
            assertEquals(sqrt(best), sqrt(exact), 0.75f)
        }
    }

    @Test
    fun boundsTestKeepsEveryRectangleTheSweepReaches() {
        val rect = RectF(100f, 100f, 110f, 200f)
        assertTrue("sweep crosses the rectangle between samples", rect.intersectsCapsule(0f, 150f, 300f, 150f, 2f))
        assertFalse("each sample's circle alone misses", rect.intersectsCapsule(0f, 150f, 0f, 150f, 2f) || rect.intersectsCapsule(300f, 150f, 300f, 150f, 2f))
        assertTrue("within the radius of the path", rect.intersectsCapsule(0f, 98f, 300f, 98f, 2.5f))
        assertFalse("beyond the radius of the path", rect.intersectsCapsule(0f, 96f, 300f, 96f, 3f))
        assertTrue("sweep entirely inside", rect.intersectsCapsule(104f, 150f, 106f, 160f, 0f))
    }
}
