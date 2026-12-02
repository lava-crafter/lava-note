// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.math.compute.MathConstructionSolver
import com.lavacrafter.notes.math.compute.MathInputClient
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * P7-C2 with a plugin from before math2/8 installed (run by hand, see the P7-C2 record): no derivative
 * function (reported as needing a newer plugin), and a tangent with a numeric slope from math2/4 values.
 */
@RunWith(AndroidJUnit4::class)
class MathDerivativeOldPluginDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun withoutMath28TangentsAreNumericAndThereIsNoDerivative() = runBlocking<Unit> {
        val solver = MathConstructionSolver(MathInputClient(context))
        val f = createMathFunctionWidget(input = "y=x^2", label = "f", preparedInput = ParsedGraphInput("x^2", "x", GraphOrientation.Y_OF_X)).copy(id = 1)
        val derivative = solver.build { s -> buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.DERIVATIVE, MathPoint(0.0, 0.0),
            selectedWidgetIds = listOf(1L)), listOf(f), solver = s) }
        assertTrue(derivative.isEmpty())
        assertTrue(solver.derivativesUnavailable)
        val tangent = solver.build { s -> buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.TANGENT, MathPoint(0.0, 0.0),
            selectedWidgetIds = listOf(1L), guess = MathPoint(1.0 / 3, 0.0), scalarInputs = mapOf("guessX" to MathScalarInput("1/3", 1.0 / 3))),
            listOf(f), solver = s) }.single()
        val line = tangent.geoObjects.single() as GeoObject.LineSegment
        assertEquals(2.0 / 3, line.functionTangentSlope()!!, 1e-6)
        assertNull("not exact without math2/8", line.exactValue(FUNCTION_TANGENT_SLOPE_KEY))
    }
}
