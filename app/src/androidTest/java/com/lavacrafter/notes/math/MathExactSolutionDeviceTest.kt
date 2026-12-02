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
import kotlin.math.sqrt
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * P7-C3: exact solution sets through the production client (math2/9 over Binder) and points built by
 * the production construction solver. Times go to files/e2e/math-p7-solutions/timings.json.
 */
@RunWith(AndroidJUnit4::class)
class MathExactSolutionDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val client = MathInputClient(context)
    private fun problem(kind: MathSolveKind, input: String, min: Double = -5.0, max: Double = 5.0, second: String = "",
        operands: List<MathExactOperand> = emptyList()) =
        MathSolveProblem(kind, input, "x", min, max, secondInput = second, secondVariable = if (second.isEmpty()) "" else "x", exact = true, operands = operands)
    private fun MathCalculation.shown() = if (status == MathCalculationStatus.EXACT) value!!.displayText() else status.name
    private fun raw(vararg values: String) = values.map { MathExactOperand.Raw(it) }

    @Test fun exactSolutionSetsComeFromThePlugin() = runBlocking<Unit> {
        val timings = JSONObject()
        suspend fun solve(p: MathSolveProblem) = run {
            val started = System.nanoTime()
            client.solveExact(p).also { timings.put("${p.kind} ${p.input} ${p.secondInput} ${p.operands.size}", (System.nanoTime() - started) / 1e6) }
        }
        val zeros = solve(problem(MathSolveKind.ZEROS, "y=x^2-2")).solutionSet!!
        assertTrue(zeros.complete)
        assertEquals(listOf("-√2", "√2"), zeros.solutions.map { it.x.shown() })
        assertTrue(zeros.solutions.all { it.residual < 1e-12 })
        // y = x² − 2 and y = x + 1 cross at (1 ± √13)/2.
        val crossing = solve(problem(MathSolveKind.FUNCTION, "y=x^2-2", second = "y=x+1")).solutionSet!!
        assertEquals((1 - sqrt(13.0)) / 2, crossing.solutions[0].point!!.x, 1e-15)
        assertTrue(crossing.solutions.all { it.x.status == MathCalculationStatus.EXACT && it.y.status == MathCalculationStatus.EXACT })
        // A typed line and the unit circle.
        val circle = solve(problem(MathSolveKind.CIRCLE, "y=x^2", operands = raw("0", "0", "1"))).solutionSet!!
        assertEquals(2, circle.solutions.size)
        assertEquals((sqrt(5.0) - 1) / 2, circle.solutions[0].point!!.y, 1e-15)
        val line = solve(problem(MathSolveKind.LINE, "y=x^2", operands = raw("0", "1", "1", "2"))).solutionSet!!
        assertEquals((1 + sqrt(5.0)) / 2, line.solutions[1].point!!.x, 1e-15)
        // Extrema, a hole and roots without a real closed form.
        assertEquals(listOf("1"), solve(problem(MathSolveKind.MINIMA, "y=x^3-3x")).solutionSet!!.solutions.map { it.x.shown() })
        val hole = solve(problem(MathSolveKind.FUNCTION, "y=\\frac{x^2-1}{x-1}", second = "y=2")).solutionSet!!
        assertTrue(hole.solutions.isEmpty() && hole.excluded.single().shown() == "1")
        val cubic = solve(problem(MathSolveKind.ZEROS, "y=x^3-3x+1")).solutionSet!!
        assertTrue(cubic.complete && cubic.solutions.size == 3 && cubic.solutions.all { it.x.status == MathCalculationStatus.APPROXIMATE && it.residual < 1e-12 })
        // What cannot be reduced is unsupported: the numerical candidate stays.
        assertEquals(MathSolveStatus.UNSUPPORTED, solve(problem(MathSolveKind.ZEROS, "y=\\sin(x)")).status)

        // The production construction solver: a zero of x² − 2 near 1.3 is √2, the set complete.
        val solver = MathConstructionSolver(client)
        val f = createMathFunctionWidget(input = "y=x^2-2", label = "f", preparedInput = ParsedGraphInput("x^2-2", "x", GraphOrientation.Y_OF_X)).copy(id = 1)
        val zero = solver.build { s -> buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.ZERO, MathPoint(0.0, 0.0),
            guess = MathPoint(1.3, 0.0), selectedWidgetIds = listOf(1L)), listOf(f), solver = s) }.single()
        val point = zero.geoObjects.single() as GeoObject.Point
        assertEquals(sqrt(2.0), point.x, 0.0)
        assertEquals("√2", point.exactValue("x")!!.value!!.displayText())
        assertEquals(MathSolutionStatus.COMPLETE, point.solutionInfo()!!.status)
        assertFalse(solver.exactSolvingUnavailable)
        File(context.getExternalFilesDir(null), "e2e/math-p7-solutions").apply { mkdirs() }.resolve("timings.json").writeText(timings.toString(2))
    }
}
