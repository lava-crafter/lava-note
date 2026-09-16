package com.lavacrafter.notes.math

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MathNumericInputTest {
    @Test
    fun latexConstantsEvaluateAsDouble() {
        assertEquals(1.0 / 3.0, evaluateMathConstant("\\frac{1}{3}")!!, 1e-14)
        assertEquals(kotlin.math.sqrt(2.0), evaluateMathConstant("\\sqrt{2}")!!, 1e-14)
        assertEquals(Math.PI, evaluateMathConstant("\\pi")!!, 1e-14)
        assertEquals(2.0 * Math.PI + 0.5, evaluateMathConstant("2\\pi+\\frac{1}{2}")!!, 1e-13)
    }

    @Test
    fun constantInputsRejectVariablesEquationsAndInvalidIntegers() {
        assertNull(evaluateMathConstant("x + 1"))
        assertNull(evaluateMathConstant("x = 1"))
        assertNull(evaluateMathConstant("\\frac{1}"))
        assertNull(evaluateMathInteger("2.5", minimum = 2))
        assertNull(evaluateMathInteger("1", minimum = 2))
        assertEquals(3, evaluateMathInteger("\\sqrt{9}", minimum = 2))
    }

    @Test
    fun numberFormatterUsesMaximumDigitsAndNormalizesNegativeZero() {
        assertEquals("1.23", MathNumberFormatter.format(1.23001, 2))
        assertEquals("1.2", MathNumberFormatter.format(1.2, 6))
        assertEquals("0", MathNumberFormatter.format(-0.00001, 2))
        assertEquals("2", MathNumberFormatter.format(1.6, 0))
        assertEquals("1.23456789", MathNumberFormatter.format(1.23456789, 10))
    }

    @Test
    fun preciseEditorCoordinatesDoNotRoundTripThroughFloat() {
        val exactX = evaluateMathConstant("\\frac{1}{3}")!!
        val exactY = evaluateMathConstant("16777217.125")!!
        val request = MathEditorRequest(
            operation = MathEditorOperation.POINT,
            center = Offset.Zero,
            point = Offset(exactX.toFloat(), exactY.toFloat()),
            precisePoint = MathPoint(exactX, exactY),
        )

        val widget = buildMathWidgetsFromRequest(request, emptyList()).single()
        val point = widget.geoObjects.single() as GeoObject.Point
        assertEquals(exactX, point.preciseX, 0.0)
        assertEquals(exactY, point.preciseY, 0.0)
        assertEquals(exactX, widget.dependency!!.pointX!!, 0.0)
        assertEquals(exactY, widget.dependency!!.pointY!!, 0.0)
    }

    @Test
    fun intersectionsAndTangentRootSearchUseDoubleIntermediates() {
        val first = MathLine(
            start = Offset.Zero,
            end = Offset(1f, 1f),
            preciseStart = MathPoint(0.0, 0.0),
            preciseEnd = MathPoint(1.0, 1.0),
        )
        val second = MathLine(
            start = Offset(0f, 1e-8f),
            end = Offset(1f, 1f),
            preciseStart = MathPoint(0.0, 1e-8),
            preciseEnd = MathPoint(1.0, 1.0 + 2e-8),
        )
        val intersection = lineIntersection(first, second)
        assertEquals(-1.0, intersection!!.x.toDouble(), 1e-5)
        assertEquals(-1.0, intersection.y.toDouble(), 1e-5)

        val tangentRoots = rootPointsInRangeDouble(
            start = -2.0,
            end = 2.0,
            valueTolerance = 1e-12,
            rootTolerance = 1e-14,
            minSamples = 64,
            maxSamples = 256,
            residual = { x -> (x - 1.0 / 3.0) * (x - 1.0 / 3.0) },
            pointAt = { x -> Offset(x.toFloat(), 0f) },
        )
        assertTrue(tangentRoots.any { kotlin.math.abs(it.x.toDouble() - 1.0 / 3.0) < 1e-6 })
    }

    @Test
    fun selectedColorAppliesToBasicAndDerivedObjects() {
        val color = 0xFF1565C0.toInt()
        val point = buildMathWidgetsFromRequest(
            MathEditorRequest(
                operation = MathEditorOperation.POINT,
                center = Offset.Zero,
                point = Offset(12f, 24f),
                colorArgb = color,
            ),
            emptyList(),
        ).single()
        assertTrue(point.geoObjects.all { it.primaryColor() == color })

        val function = buildMathWidgetsFromRequest(
            MathEditorRequest(
                operation = MathEditorOperation.FUNCTION,
                center = Offset.Zero,
                expression = "x^2",
                colorArgb = color,
            ),
            emptyList(),
        ).single()
        assertTrue(function.geoObjects.all { it.primaryColor() == color })
        assertEquals(color, function.dependency?.colorArgb)
    }
}
