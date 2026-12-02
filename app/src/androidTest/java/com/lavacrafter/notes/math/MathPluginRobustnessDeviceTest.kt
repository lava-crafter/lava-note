// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.math.compute.MathFunctionStatus
import com.lavacrafter.notes.math.compute.MathGraphQuery
import com.lavacrafter.notes.math.compute.MathInputClient
import com.lavacrafter.notes.math.compute.curveRecognitionQuery
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Complicated functions on the phone: sampled fast (the plugin's compiled machine-real evaluation),
 * and deep or long inputs answered as unsupported by every call without the plugin dying.
 * Times go to files/e2e/math-plugin-robustness/timings.json.
 */
@RunWith(AndroidJUnit4::class)
class MathPluginRobustnessDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val client = MathInputClient(context)
    private fun nest(open: String, close: String, depth: Int, core: String = "x") = open.repeat(depth) + core + close.repeat(depth)

    @Test fun complicatedFunctionsAreFastAndDeepInputsNeverStopThePlugin() = runBlocking<Unit> {
        val timings = JSONObject()
        suspend fun <T> timed(name: String, call: suspend () -> T): T {
            val started = System.nanoTime()
            return call().also { timings.put(name, (System.nanoTime() - started) / 1e6) }
        }
        client.evaluateGraph(MathGraphQuery("y=x", sampleCount = 11))
        // A view of the math page at a low zoom: about 1100 samples over a wide range.
        for (input in listOf("y=\\frac{\\sin(x^2)}{x}+\\sqrt{\\left|x\\right|}\\cos(3x)-\\ln(x^2+1)",
            "y=\\sin(x)\\cos(x^2)\\tan(x^3)+\\frac{x^5-3x}{x^2-4}+e^{\\sin(x)}", "y=x^{x^{x^{x^{x}}}}")) {
            val result = timed("graph $input") { client.evaluateGraph(MathGraphQuery(input, minAxis = -4320.0, maxAxis = 4320.0,
                minValue = -8000.0, maxValue = 8000.0, sampleCount = 1122)) }
            assertEquals(input, MathFunctionStatus.READY, result.status)
            assertTrue("$input took ${timings.getDouble("graph $input")}ms", timings.getDouble("graph $input") < 250)
        }
        val deep = linkedMapOf(
            "paren600" to "y=" + nest("(", ")", 600), "sin150" to "y=" + nest("\\sin(", ")", 150),
            "frac150" to "y=" + (1..150).fold("x") { a, _ -> "\\frac{1}{1+$a}" }, "sqrt100" to "y=" + nest("\\sqrt{", "}", 100),
            "pow60" to "y=" + nest("x^{", "}", 60, "2"), "abs80" to "y=" + nest("\\left|", "\\right|", 80),
            "terms" to "y=" + (1..300).joinToString("+") { "x^{$it}" }.take(2040),
            "sum" to "y=\\sum_{k=1}^{500}{\\frac{\\sin(kx)}{k}}",
            "cases" to "y=\\begin{cases}" + (1..60).joinToString("\\\\") { "x^{$it} & x<$it" } + "\\end{cases}")
        for ((name, input) in deep) {
            assertEquals(name, MathFunctionStatus.UNSUPPORTED, timed("$name graph") {
                client.evaluateGraph(MathGraphQuery(input, minAxis = -20.0, maxAxis = 20.0, minValue = -40.0, maxValue = 40.0, sampleCount = 541)).status })
            assertEquals(name, MathFunctionStatus.UNSUPPORTED, timed("$name curve") { client.evaluateCurve(curveRecognitionQuery(input)).status })
            timed("$name analyze") { client.analyzeGraph(input, "x") }
            assertEquals(name, MathSolveStatus.UNSUPPORTED, timed("$name derivative") {
                client.differentiate(MathSolveProblem(MathSolveKind.DERIVATIVE, input, "x", Double.NaN, Double.NaN, listOf(1.0), positionInputs = listOf("1"))).status })
        }
        assertTrue(deep.keys.all { name -> listOf("graph", "curve", "analyze", "derivative").all { timings.getDouble("$name $it") < 2_000 } })
        // Still the same plugin process, answering.
        assertEquals(MathFunctionStatus.READY, client.evaluateGraph(MathGraphQuery("y=x^2", sampleCount = 41)).status)
        File(context.getExternalFilesDir(null), "e2e/math-plugin-robustness").apply { mkdirs() }.resolve("timings.json").writeText(timings.toString(2))
    }
}
