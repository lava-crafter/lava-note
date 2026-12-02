// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import com.lavacrafter.notes.data.math.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MathExactGeometryTest {
    private val hash = "a".repeat(64)
    private fun exact(value: MathValueNode, approx: Double) =
        MathCalculation(1, hash, "engine", MathCalculationStatus.EXACT, value, approx.toString(), 53)
    private fun int(n: Int) = MathValueNode(MathValueKind.INTEGER, n.toString())
    private fun rat(n: Int, d: Int) = MathValueNode(MathValueKind.RATIONAL, n.toString(), d.toString())
    private fun sqrt(n: Int) = MathValueNode(MathValueKind.APPLY, operator = MathOperator.SQRT, arguments = listOf(int(n)))
    private fun times(vararg nodes: MathValueNode) = MathValueNode(MathValueKind.APPLY, operator = MathOperator.TIMES, arguments = nodes.toList())
    private val pi = MathValueNode(MathValueKind.SYMBOL, "Pi")

    /** A typed scalar input with its exact Core result, as the editor stores it. */
    private fun typed(raw: String, projection: Double, value: MathValueNode) = MathScalarInput(raw, projection,
        MathCalculation(1, MathCalculation.hash(raw), "engine", MathCalculationStatus.EXACT, value, projection.toString(), 53).json().toString())

    private fun typedPoint(id: Long, x: Pair<String, Pair<Double, MathValueNode>>, y: Pair<String, Pair<Double, MathValueNode>>): MathWidget {
        val request = MathEditorRequest(MathEditorOperation.POINT, MathPoint(0.0, 0.0), point = MathPoint(x.second.first, y.second.first),
            scalarInputs = mapOf("pointX" to typed(x.first, x.second.first, x.second.second), "pointY" to typed(y.first, y.second.first, y.second.second)))
        return buildMathWidgetsFromRequest(request, emptyList(), solver = PureGeometryOnly).single().copy(id = id)
    }

    private class FakePlugin(val answer: (MathExactItem) -> MathExactOutcome?) : MathExactSolver {
        val asked = mutableListOf<MathExactItem>()
        override fun solve(item: MathExactItem): MathExactOutcome? { asked += item; return answer(item) }
    }

    private fun labels(widget: MathWidget) = widget.measurements().associate { it.label.substringAfter('.') to it.formattedValue(4) }

    @Test fun typedInputsAreShownExactlyWithoutAskingThePlugin() {
        val point = typedPoint(1, "1/3+1/6" to (0.5 to rat(1, 2)), "9007199254740993+1" to (9007199254740994.0 to MathValueNode(MathValueKind.INTEGER, "9007199254740994")))
        assertEquals("0.5", labels(point)["Point.x"])
        val plugin = FakePlugin { error("typed values need no computation: $it") }
        val enriched = exactGeometryPass(listOf(point), plugin).single()
        assertTrue(plugin.asked.isEmpty())
        assertEquals("1/2", labels(enriched)["Point.x"])
        assertEquals("9007199254740994", labels(enriched)["Point.y"])
    }

    @Test fun midpointOfTypedPointsIsComputedExactlyAndMatchedToTheDrawnPoint() {
        val a = typedPoint(1, "1/3" to (1.0 / 3 to rat(1, 3)), "0" to (0.0 to int(0)))
        val b = typedPoint(2, "1" to (1.0 to int(1)), "0" to (0.0 to int(0)))
        val mid = buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.MIDPOINT, MathPoint(0.0, 0.0),
            guess = MathPoint(0.6, 0.0), selectedWidgetIds = listOf(1L, 2L)), listOf(a, b), solver = PureGeometryOnly).single().copy(id = 3)
        val recipe = (mid.geoObjects.single().metadata!!.exactRecipes.single())
        assertEquals("MIDPOINT", recipe.kind)
        val plugin = FakePlugin { item ->
            assertEquals(MathExactOperand.Exact(rat(1, 3)), item.operands[0])
            MathExactOutcome(MathSolveStatus.READY, listOf(listOf(exact(rat(2, 3), 2.0 / 3), exact(int(0), 0.0))))
        }
        val point = exactGeometryPass(listOf(a, b, mid), plugin)[2]
        assertEquals("2/3", labels(point)["Midpoint.x"])
        // A candidate that is not the drawn point is never attached.
        val wrong = FakePlugin { MathExactOutcome(MathSolveStatus.READY, listOf(listOf(exact(rat(1, 2), 0.5), exact(int(0), 0.0)))) }
        assertEquals("≈0.6667", labels(exactGeometryPass(listOf(a, b, mid), wrong)[2])["Midpoint.x"])
    }

    @Test fun circleMeasurementsChainFromAnExactRadiusAndGoStaleWithTheGeometry() {
        val radius = Math.sqrt(8.0)
        val circle = buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.CIRCLE, MathPoint(0.0, 0.0),
            circleCenter = MathPoint(0.0, 0.0), circleRadius = radius,
            scalarInputs = mapOf("circleRadius" to typed("\\sqrt{8}", radius, times(int(2), sqrt(2))))), emptyList(), solver = PureGeometryOnly).single()
        val plugin = FakePlugin { item ->
            assertEquals(MathExactKind.CIRCLE_MEASURES, item.kind)
            assertEquals(MathExactOperand.Exact(times(int(2), sqrt(2))), item.operands.single())
            MathExactOutcome(MathSolveStatus.READY, listOf(listOf(exact(times(int(4), sqrt(2)), 2 * radius),
                exact(times(int(4), sqrt(2), pi), 2 * Math.PI * radius), exact(times(int(8), pi), Math.PI * radius * radius))))
        }
        val enriched = exactGeometryPass(listOf(circle), plugin).single()
        val shown = labels(enriched)
        assertEquals("2√2", shown["Circle.radius"])
        assertEquals("4√2", shown["Circle.diameter"])
        assertEquals("4√2π", shown["Circle.circumference"])
        assertEquals("8π", shown["Circle.area"])
        // Resizing the circle invalidates every cached exact value: labels fall back to decimals.
        val resized = enriched.copy(geoObjects = enriched.geoObjects.map { (it as GeoObject.Circle).copy(radius = 3.0) })
        assertEquals("3", labels(resized)["Circle.radius"])
        assertEquals("≈28.2743", labels(resized)["Circle.area"])
    }

    @Test fun approximateGeometryNeverReachesThePluginAndEditsAreNotOverwritten() {
        val dragged = createMathPointWidgetAt(MathPoint(0.3, 0.7)).copy(id = 1)
        val plugin = FakePlugin { error("nothing exact to compute") }
        assertEquals(listOf(dragged), exactGeometryPass(listOf(dragged), plugin))
        val point = typedPoint(1, "1/2" to (0.5 to rat(1, 2)), "0" to (0.0 to int(0)))
        val enriched = exactGeometryPass(listOf(point), FakePlugin { null })
        // The user moved the point while values were computed: the old answer is not merged.
        val moved = point.copy(geoObjects = point.geoObjects.map { (it as GeoObject.Point).copy(x = 0.75) })
        assertTrue(mergeExactValues(listOf(moved), enriched).isEmpty())
        assertEquals(enriched.single(), mergeExactValues(listOf(point), enriched)[0])
    }

    @Test fun labelsMarkRoundedAndCoreApproximateDecimals() {
        // Shown digits equal to the stored value stay plain; rounded digits are marked.
        assertEquals("0.5", approximateLabelText(0.5, 4))
        assertEquals("2", approximateLabelText(2.0, 4))
        assertEquals("0", approximateLabelText(-0.0, 4))
        assertEquals("≈0.3333", approximateLabelText(1.0 / 3, 4))
        assertEquals("≈1.4142", approximateLabelText(Math.sqrt(2.0), 4))
        assertEquals("≈0.1", approximateLabelText(0.1, 4, approximate = true))
        // A typed decimal is Core-approximate: the pass carries that onto the field, and labels mark it.
        val approximate = MathCalculation(1, MathCalculation.hash("0.1"), "engine", MathCalculationStatus.APPROXIMATE,
            MathValueNode(MathValueKind.DECIMAL, "0.1"), "0.1", 53)
        val request = MathEditorRequest(MathEditorOperation.POINT, MathPoint(0.0, 0.0), point = MathPoint(0.1, 0.0),
            scalarInputs = mapOf("pointX" to MathScalarInput("0.1", 0.1, approximate.json().toString()), "pointY" to typed("0", 0.0, int(0))))
        val point = buildMathWidgetsFromRequest(request, emptyList(), solver = PureGeometryOnly).single().copy(id = 1)
        assertEquals("0.1", labels(point)["Point.x"])
        val enriched = exactGeometryPass(listOf(point), FakePlugin { error("nothing to compute: $it") }).single()
        assertEquals("≈0.1", labels(enriched)["Point.x"])
        assertEquals("0", labels(enriched)["Point.y"])
        val shape = enriched.geoObjects.single()
        assertEquals("≈0.1", shape.fieldLabelText("x", 0.1, 4))
        assertEquals("0", shape.fieldLabelText("y", 0.0, 4))
        // As an operand it is still approximate: the plugin is never told 0.1 is 1/10.
        assertEquals(MathExactOperand.Approximate(0.1), MathExactIndex(listOf(enriched)).operand(0.1))
    }

    @Test fun exactValuesAreTypesetWithoutSimplifying() {
        assertEquals("2√2", times(int(2), sqrt(2)).displayText())
        assertEquals("√3/2", times(rat(1, 2), sqrt(3)).displayText())
        assertEquals("-3π/4", times(rat(-3, 4), pi).displayText())
        assertEquals("1 − √2", MathValueNode(MathValueKind.APPLY, operator = MathOperator.PLUS,
            arguments = listOf(int(1), times(int(-1), sqrt(2)))).displayText())
        assertEquals("1/√2", MathValueNode(MathValueKind.APPLY, operator = MathOperator.POWER, arguments = listOf(int(2), rat(-1, 2))).displayText())
        val approximate = MathCalculation(1, hash, "engine", MathCalculationStatus.APPROXIMATE,
            MathValueNode(MathValueKind.DECIMAL, "0.5"), "0.5", 53)
        assertNull(approximate.exactDisplayText())
    }
}
