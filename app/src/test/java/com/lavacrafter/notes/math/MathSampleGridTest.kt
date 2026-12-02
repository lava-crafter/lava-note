// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import com.lavacrafter.notes.math.compute.alignedSampleGrid
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * P8-4: function samples sit on a grid fixed in content coordinates, so panning keeps them in place;
 * a label anchors on the drawn curve, not at the nearest sample.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MathSampleGridTest {
    private fun samples(grid: Triple<Double, Double, Int>): List<Double> =
        (0..grid.third).map { grid.first + (grid.second - grid.first) * it / grid.third }

    @Test fun theStepIsAPowerOfTwoAndTheRangeWholeDoubleSteps() {
        // 3 is nearer 4 than 2 (in ratio); 2.5 nearer 2.
        assertEquals(2.0, alignedSampleGrid(-123.4, 456.7, 2.5).let { (it.second - it.first) / it.third }, 0.0)
        val (low, high, intervals) = alignedSampleGrid(-123.4, 456.7, 3.0)
        assertEquals(4.0, (high - low) / intervals, 0.0)
        assertEquals(0, intervals % 2)
        assertEquals(0.0, low % 8, 0.0); assertEquals(0.0, high % 8, 0.0)
        assertTrue(low <= -123.4 && high >= 456.7)
    }

    @Test fun aPannedViewSamplesTheSamePoints() {
        val a = alignedSampleGrid(-1000.3, 2000.9, 7.3)
        val b = alignedSampleGrid(-311.7, 2733.2, 7.3)
        fun shared(x: List<Double>, y: Set<Double>) = x.filter { it >= a.first && it <= a.second }.also { assertTrue(it.isNotEmpty()) }.all { it in y }
        assertTrue(shared(samples(b), samples(a).toSet()))
        // The plugin's uniform base grid is every other sample: also shared.
        fun base(g: Triple<Double, Double, Int>) = samples(g).filterIndexed { i, _ -> i % 2 == 0 }
        assertTrue(shared(base(b), base(a).toSet()))
    }

    @Test fun aSmallZoomKeepsTheGridAndTheContractsLimitHolds() {
        fun step(g: Triple<Double, Double, Int>) = (g.second - g.first) / g.third
        assertEquals(step(alignedSampleGrid(0.0, 100.0, 5.0)), step(alignedSampleGrid(0.0, 100.0, 5.5)), 0.0)
        val wide = alignedSampleGrid(-1e8, 1e8, .001)
        assertTrue(wide.third in 2..16_382)
        assertEquals(0, wide.third % 2)
    }

    @Test fun aLabelAnchorsOnTheDrawnCurveNearestTheViewsCentre() {
        val line = MathComputedGeometry(listOf(MathCurvePoint(-10.0, -10.0, false), MathCurvePoint(10.0, 10.0, true)))
        val anchor = line.visiblePoint(android.graphics.RectF(-4f, -6f, 6f, 4f))!!
        // The centre (1, -1) projects onto y = x at (0, 0), between the samples.
        assertEquals(0f, anchor.x, 1e-4f); assertEquals(0f, anchor.y, 1e-4f)
        // Not connected: only the samples, and only those in view.
        assertNull(MathComputedGeometry(listOf(MathCurvePoint(-10.0, -10.0, false), MathCurvePoint(10.0, 10.0, false)))
            .visiblePoint(android.graphics.RectF(-4f, -6f, 6f, 4f)))
    }
}
