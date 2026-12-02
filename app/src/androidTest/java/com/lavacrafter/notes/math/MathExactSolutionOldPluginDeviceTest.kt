// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.math.compute.MathConstructionSolver
import com.lavacrafter.notes.math.compute.MathInputClient
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * P7-C3 with a plugin from before math2/9 installed (run by hand, see the P7-C3 record): a zero is the
 * numerical candidate, marked as such, and exact solving is remembered as unavailable.
 */
@RunWith(AndroidJUnit4::class)
class MathExactSolutionOldPluginDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun withoutMath29ZerosAreMarkedNumericalCandidates() = runBlocking<Unit> {
        val solver = MathConstructionSolver(MathInputClient(context))
        val f = createMathFunctionWidget(input = "y=x^2-2", label = "f", preparedInput = ParsedGraphInput("x^2-2", "x", GraphOrientation.Y_OF_X)).copy(id = 1)
        val zero = solver.build { s -> buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.ZERO, MathPoint(0.0, 0.0),
            guess = MathPoint(1.3, 0.0), selectedWidgetIds = listOf(1L)), listOf(f), solver = s) }.single()
        val point = zero.geoObjects.single() as GeoObject.Point
        assertTrue(abs(point.x - sqrt(2.0)) < 1e-5)
        assertEquals(MathSolutionStatus.NUMERIC, point.solutionInfo()!!.status)
        assertNull(point.exactValue("x"))
        assertTrue(solver.exactSolvingUnavailable)
    }
}
