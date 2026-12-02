// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.math.compute.MathFunctionStatus
import com.lavacrafter.notes.math.compute.MathGraphQuery
import com.lavacrafter.notes.math.compute.MathInputClient
import kotlin.math.abs
import kotlin.math.floor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** P7-A: adaptive samples through the production client, same count as requested (any host accepts them). */
@RunWith(AndroidJUnit4::class)
class MathAdaptiveSamplingDeviceTest {
    private val client = MathInputClient(InstrumentationRegistry.getInstrumentation().targetContext)
    private suspend fun samples(input: String, min: Double = -5.0, max: Double = 5.0, count: Int = 401) =
        client.evaluateGraph(MathGraphQuery(input, minAxis = min, maxAxis = max, minValue = min, maxValue = max, sampleCount = count)).also {
            assertEquals(input, MathFunctionStatus.READY, it.status)
            assertEquals(count, it.samples.size)
            assertTrue(it.samples.zipWithNext().all { (a, b) -> b.axis > a.axis })
        }.samples

    @Test fun jumpsAreBrokenEndpointsReachedAndPiecesUndefinedOutside() = runBlocking<Unit> {
        // No vertical riser at any integer: a connected segment never spans a step.
        val steps = samples("y=floor(x)")
        assertTrue(steps.zipWithNext().none { (a, b) -> b.connected && floor(a.axis) != floor(b.axis) })
        assertTrue("steps are drawn up to the jump", steps.any { it.connected && it.axis > 2.999 && it.axis < 3 })
        // A piecewise jump at 1.5; undefined where no condition holds.
        val jump = samples("y=\\begin{cases} x & -4 \\le x<1.5 \\\\ x+2 & 1.5 \\le x \\le 4 \\end{cases}")
        val after = jump.indexOfFirst { it.axis >= 1.5 }
        assertTrue(!jump[after].connected && abs(jump[after].value - 3.5) < 1e-9)
        assertTrue(jump.filter { abs(it.axis) > 4.01 }.all { it.value.isNaN() })
        // sqrt(x) starts at the origin although 0 is not on the uniform grid.
        val root = samples("y=\\sqrt{x}", -4.97, 5.03)
        val first = root.first { it.value.isFinite() }
        assertTrue("first finite sample at ${first.axis}", first.axis < 1e-4 && first.value < 1e-2)
    }
}
