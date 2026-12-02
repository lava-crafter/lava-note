// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import com.lavacrafter.notes.data.math.*
import com.lavacrafter.notes.math.compute.MathNumericInputs
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24])
class MathNumericInputsTest {
    private fun result(raw: String, value: Double) = MathCalculation(0, MathCalculation.hash(raw), "fixture",
        MathCalculationStatus.APPROXIMATE, MathValueNode(MathValueKind.DECIMAL, value.toString()), value.toString(), 53)
    private fun numbers(vararg values: Pair<String, Double>) = MathNumericInputs(values.map { it.first }.toSet(),
        values.associate { it.first to result(it.first, it.second) }, ready = true)

    @Test fun projectionsEnforceRangesAndIntegersWithoutEvaluatingInputText() {
        val values = numbers("\\frac{1}{3}" to 1.0/3, "large" to 16777217.125, "count" to 2.5, "edge" to 100000001.0)
        assertEquals(1.0/3, values.coordinate("\\frac{1}{3}")!!.doubleValue, 0.0)
        assertEquals(16777217.125, values.coordinate("large")!!.doubleValue, 0.0)
        assertNull(values.coordinate("edge")); assertNull(values.integer("count")); assertNull(values.scalar("1+2"))
        assertNull(values.copy(ready = false).scalar("large"))
    }
    @Test fun nativePositionsReuseOnlyMatchingFormattedSourceValuesAndPendingRequestsCannotCreate() {
        val known = nativeNumericProjections(mapOf("x" to "2", "y" to "1+1"), mapOf("x" to 2.0, "y" to 2.0))
        assertEquals(mapOf("2" to 2.0), known)
        assertTrue(buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.POINT,
            MathPoint(100.0, 200.0), numericInputsReady = false), emptyList(), solver = PureGeometryOnly).isEmpty())
    }
    @Test fun styleEditsKeepConstraintParametersAndRadiusPointReferences() {
        val source = MathEditorRequest(MathEditorOperation.POINT, MathPoint(0.0, 0.0), point = MathPoint(1.0, 2.0))
        val point = GeoObject.Point(3.0, 4.0)
        val widget = MathWidget(id = 94, geoObjects = listOf(point), dependency = source.toDependencySpec(9, emptyList()))
        val changed = widget.applyPointSettingsDraft(MathPointSettingsDraft.fromWidget(widget, point).copy(colorArgb = 123), MathNumericInputs(emptySet()))!!
        assertEquals(1.0, changed.dependency!!.pointX!!, 0.0)
        val circle = GeoObject.Circle(0.0, 0.0, 5.0)
        val circleWidget = MathWidget(id = 95, geoObjects = listOf(circle), dependency = source.copy(operation = MathEditorOperation.CIRCLE,
            circleRadiusPoint = MathPoint(3.0, 4.0)).toDependencySpec(10, emptyList()))
        val updated = circleWidget.applyCircleSettingsDraft(MathCircleSettingsDraft.fromWidget(circleWidget, circle).copy(colorArgb = 123), MathNumericInputs(emptySet()))!!
        assertEquals(3.0, updated.dependency!!.circleRadiusPointX!!, 0.0)
        assertEquals(4.0, updated.dependency!!.circleRadiusPointY!!, 0.0)
        assertNull(updated.dependency!!.circleRadius)
        assertEquals(circleWidget.bounds, updated.bounds)
    }
    @Test fun batchLimitsDoNotDiscardValidNeighboursOrSplitFieldIdentity() = runBlocking {
        val inputs = (1..18).map { it.toString() }.toSet() + "x".repeat(2049)
        val sizes = mutableListOf<Int>()
        val resolved = MathNumericInputs.resolve(inputs) { part -> sizes += part.size; part.map { result(it, it.toDouble()) } }
        assertEquals(listOf(16, 2), sizes)
        assertEquals(18.0, resolved.scalar("18")!!.doubleValue, 0.0)
        assertNull(resolved.scalar("x".repeat(2049)))
    }
    @Test fun foreignResultCannotBeAdaptedToCurrentField() = runBlocking {
        try {
            MathNumericInputs.resolve(setOf("1/2")) { listOf(result("other", .5)) }
            fail("Input hash must match")
        } catch (_: IllegalArgumentException) { }
    }
    @Test fun rawFieldsAndResultsRoundTripThroughDefinitionWithoutDoubleTextReplacement() {
        val input = MathScalarInput("\\frac{1}{3}", 1.0/3, result("\\frac{1}{3}", 1.0/3).json().toString())
        val request = MathEditorRequest(MathEditorOperation.POINT, MathPoint(0.0, 0.0), point = MathPoint(1.0/3, 4.0),
            scalarInputs = mapOf("pointX" to input))
        val restored = request.toDependencySpec(1, emptyList()).toRequest(null)
        assertEquals("\\frac{1}{3}", MathEditorDraft.fromRequest(restored).pointX)
        assertEquals("2", MathEditorDraft.fromRequest(restored.copy(point = MathPoint(2.0, 4.0))).pointX)
        assertNull(input.normalized(2.0, 3).calculation())
    }
    @Test fun styleOnlyEditsWorkOfflineAndNeverReplaceExistingDoubleCoordinates() {
        val point = GeoObject.Point(1.0/3, 16777217.125)
        val widget = MathWidget(id = 91, geoObjects = listOf(point))
        val draft = MathPointSettingsDraft.fromWidget(widget, point).copy(colorArgb = 123)
        val updated = widget.applyPointSettingsDraft(draft, MathNumericInputs(emptySet(), unavailable = true))!!
        val after = updated.geoObjects.single() as GeoObject.Point
        assertEquals(point.x.toBits(), after.x.toBits()); assertEquals(point.y.toBits(), after.y.toBits())
        assertNull(widget.applyPointSettingsDraft(draft.copy(xText = "1/2"), MathNumericInputs(emptySet())))
    }
    @Test fun exactPointAndCircleTextSurvivesSettingsAndChangedProjectionInvalidatesIt() {
        val widget = MathWidget(id = 92, geoObjects = listOf(GeoObject.Point(0.0, 2.0)))
        val input = "1/3"
        val draft = MathPointSettingsDraft(input, "2", MathMeasurementDisplayMode.OFF)
        val updated = widget.applyPointSettingsDraft(draft, numbers(input to 1.0/3))!!
        val point = updated.geoObjects.single() as GeoObject.Point
        assertEquals(input, MathPointSettingsDraft.fromWidget(updated, point).xText)
        assertEquals("4", MathPointSettingsDraft.fromWidget(updated, point.copy(x = 4.0)).xText)
        val circleWidget = MathWidget(id = 93, geoObjects = listOf(GeoObject.Circle(0.0, 0.0, 1.0)))
        val circleDraft = MathCircleSettingsDraft("sqrt(2)", MathMeasurementDisplayMode.OFF)
        val circle = circleWidget.applyCircleSettingsDraft(circleDraft, numbers("sqrt(2)" to kotlin.math.sqrt(2.0)))!!
        assertEquals("sqrt(2)", MathCircleSettingsDraft.fromWidget(circle, circle.geoObjects.single() as GeoObject.Circle).radiusText)
    }
}
