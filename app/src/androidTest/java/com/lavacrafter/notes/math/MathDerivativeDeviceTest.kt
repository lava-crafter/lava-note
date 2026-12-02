// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.data.math.MathCalculation
import com.lavacrafter.notes.data.math.MathCalculationStatus
import com.lavacrafter.notes.math.compute.MathConstructionSolver
import com.lavacrafter.notes.math.compute.MathInputClient
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * P7-C2: derivatives and slopes through the production client (math2/8 over Binder) and a tangent
 * built by the production construction solver. Times go to files/e2e/math-p7-derivatives/timings.json.
 */
@RunWith(AndroidJUnit4::class)
class MathDerivativeDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val client = MathInputClient(context)
    private fun problem(input: String, vararg at: Pair<Double, String>) = MathSolveProblem(MathSolveKind.DERIVATIVE, input, "x",
        Double.NaN, Double.NaN, at.map { it.first }, positionInputs = at.map { it.second })
    private fun MathCalculation.shown() = if (status == MathCalculationStatus.EXACT) value!!.displayText() else status.name

    @Test fun derivativesAndExactSlopesComeFromThePlugin() = runBlocking<Unit> {
        val timings = JSONObject()
        suspend fun differentiate(p: MathSolveProblem) = run {
            val started = System.nanoTime()
            client.differentiate(p).also { timings.put(p.input + p.positionInputs, (System.nanoTime() - started) / 1e6) }
        }
        val square = differentiate(problem("y=x^2", 1.0 / 3 to "1/3", -1.5 to "-\\frac{3}{2}"))
        assertEquals(MathSolveStatus.READY, square.status)
        assertEquals("2x", square.derivative)
        assertEquals(listOf("1/9", "9/4"), square.values.map { it.value.shown() })
        assertEquals(listOf("2/3", "-3"), square.values.map { it.slope.shown() })
        assertEquals(2.0 / 3, square.points[0].y, 1e-15)

        val sine = differentiate(problem("y=\\sin(x)", Math.PI / 6 to "\\frac{\\pi}{6}"))
        assertEquals("\\cos\\left(x\\right)", sine.derivative)
        assertEquals(MathCalculationStatus.EXACT, sine.values.single().slope.status)
        assertEquals(Math.sqrt(3.0) / 2, sine.points.single().y, 1e-15)

        // A corner and a vertical tangent: no slope. An approximate position: an approximate slope.
        assertEquals("UNDEFINED", differentiate(problem("y=\\left|x\\right|", 0.0 to "0")).values.single().slope.shown())
        assertEquals("UNDEFINED", differentiate(problem("y=\\sqrt{x}", 0.0 to "0")).values.single().slope.shown())
        val approximate = differentiate(problem("y=x^2", .25 to ""))
        assertEquals(MathCalculationStatus.APPROXIMATE, approximate.values.single().slope.status)
        assertEquals(.5, approximate.points.single().y, 1e-15)
        assertEquals(MathSolveStatus.UNSUPPORTED, differentiate(problem("y=\\max(x,0)", 1.0 to "1")).status)

        // The production construction solver: a tangent with its exact slope, and a derivative function.
        val solver = MathConstructionSolver(client)
        val f = createMathFunctionWidget(input = "y=x^2", label = "f", preparedInput = ParsedGraphInput("x^2", "x", GraphOrientation.Y_OF_X)).copy(id = 1)
        val tangent = solver.build { s -> buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.TANGENT, MathPoint(0.0, 0.0),
            selectedWidgetIds = listOf(1L), guess = MathPoint(1.0 / 3, 0.0), scalarInputs = mapOf("guessX" to MathScalarInput("1/3", 1.0 / 3))),
            listOf(f), solver = s) }.single()
        val line = tangent.geoObjects.single() as GeoObject.LineSegment
        assertEquals("2/3", line.exactValue(FUNCTION_TANGENT_SLOPE_KEY)!!.value!!.displayText())
        assertEquals("1/9", line.exactValue("startY")!!.value!!.displayText())
        val derivative = solver.build { s -> buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.DERIVATIVE, MathPoint(0.0, 0.0),
            selectedWidgetIds = listOf(1L)), listOf(f), solver = s) }.single()
        assertEquals("y=2x", (derivative.geoObjects.single() as GeoObject.FunctionGraph).rawInput)
        assertFalse(solver.derivativesUnavailable)
        assertTrue(timings.length() >= 6)
        File(context.getExternalFilesDir(null), "e2e/math-p7-derivatives").apply { mkdirs() }.resolve("timings.json").writeText(timings.toString(2))
    }
}
