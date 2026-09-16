package com.lavacrafter.notes.math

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
    fun coordinateParserPreservesDoubleAndRejectsUnrenderableValues() {
        assertEquals(1.0 / 3.0, parseMathCoordinate("\\frac{1}{3}")!!.doubleValue, 1e-14)
        assertEquals(kotlin.math.sqrt(2.0), parseMathCoordinate("\\sqrt{2}")!!.doubleValue, 1e-14)
        assertEquals(Math.PI, parseMathCoordinate("\\pi")!!.doubleValue, 1e-14)
        assertEquals(16_777_217.125, parseMathCoordinate("16777217.125")!!.doubleValue, 0.0)
        assertNull(parseMathCoordinate("10^100"))
        assertNull(parseMathCoordinate("100000001"))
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
    fun renderConfigCoversAllPrecisionCheckpointsWithoutChangingTheValue() {
        val value = 1.23456789123
        val expected = mapOf(
            0 to "1",
            2 to "1.23",
            5 to "1.23457",
            10 to "1.2345678912",
        )

        expected.forEach { (places, formatted) ->
            val config = MathRenderConfig.fromDecimalPlaces(places)
            assertEquals(formatted, MathNumberFormatter.format(value, config.decimalPlaces))
        }
        assertEquals(0, MathRenderConfig.fromDecimalPlaces(-1).decimalPlaces)
        assertEquals(10, MathRenderConfig.fromDecimalPlaces(11).decimalPlaces)
        assertEquals(1.23456789123, value, 0.0)
    }

    @Test
    fun editorCoordinatesDoNotRoundTripThroughFloat() {
        val exactX = evaluateMathConstant("\\frac{1}{3}")!!
        val exactY = evaluateMathConstant("16777217.125")!!
        val request = MathEditorRequest(
            operation = MathEditorOperation.POINT,
            center = MathPoint(0.0, 0.0),
            point = MathPoint(exactX, exactY),
        )

        val widget = buildMathWidgetsFromRequest(request, emptyList()).single()
        val point = widget.geoObjects.single() as GeoObject.Point
        assertEquals(exactX, point.x, 0.0)
        assertEquals(exactY, point.y, 0.0)
        assertEquals(exactX, widget.dependency!!.pointX!!, 0.0)
        assertEquals(exactY, widget.dependency!!.pointY!!, 0.0)
    }

    @Test
    fun intersectionsUseDoubleIntermediates() {
        val first = MathLine(
            start = MathPoint(0.0, 0.0),
            end = MathPoint(1.0, 1.0),
        )
        val second = MathLine(
            start = MathPoint(0.0, 1e-8),
            end = MathPoint(1.0, 1.0 + 2e-8),
        )
        val intersection = lineIntersection(first, second)
        assertEquals(-1.0, intersection!!.x, 1e-7)
        assertEquals(-1.0, intersection.y, 1e-7)

        val base = 16_777_217.125
        val largeIntersection = lineIntersection(
            MathLine(MathPoint(base, base), MathPoint(base + 1.0, base)),
            MathLine(MathPoint(base + 0.25, base - 1.0), MathPoint(base + 0.25, base + 1.0)),
        )!!
        assertEquals(base + 0.25, largeIntersection.x, 0.0)
        assertEquals(base, largeIntersection.y, 0.0)
    }

    @Test
    fun crossingRootUsesSignWithoutResidualTolerance() {
        val roots = rootPointsInRangeDouble(
            start = -1.0,
            end = 1.0,
            valueTolerance = 1e-14,
            rootTolerance = 1e-12,
            minSamples = 32,
            maxSamples = 128,
            residual = { x -> x - 0.125 },
            pointAt = { x -> MathPoint(x, 0.0) },
        )
        assertTrue(roots.any { kotlin.math.abs(it.x - 0.125) < 1e-10 })
    }

    @Test
    fun tangentRootUsesResidualTolerance() {
        val roots = rootPointsInRangeDouble(
            start = -2.0,
            end = 2.0,
            valueTolerance = 1e-12,
            rootTolerance = 1e-14,
            minSamples = 64,
            maxSamples = 256,
            residual = { x -> (x - 1.0 / 3.0) * (x - 1.0 / 3.0) },
            pointAt = { x -> MathPoint(x, 0.0) },
        )
        assertTrue(roots.any { kotlin.math.abs(it.x - 1.0 / 3.0) < 1e-6 })
    }

    @Test
    fun verySmallScaledResidualStillBracketsCrossingRoot() {
        val roots = rootPointsInRangeDouble(
            start = -1.0,
            end = 1.0,
            valueTolerance = 1e-18,
            rootTolerance = 1e-12,
            minSamples = 8,
            maxSamples = 64,
            residual = { x -> 1e-12 * (x - 0.2) },
            pointAt = { x -> MathPoint(x, 0.0) },
        )
        assertTrue(roots.any { kotlin.math.abs(it.x - 0.2) < 1e-10 })
    }

    @Test
    fun largeCoordinatesSurviveMidpointAndRotation() {
        val base = 16_777_217.125
        val middle = midpoint(MathPoint(base, -base), MathPoint(base + 0.5, -base + 0.25))
        assertEquals(base + 0.25, middle.x, 0.0)
        assertEquals(-base + 0.125, middle.y, 0.0)

        val projected = projectPointToLine(
            MathPoint(base + 0.25, -base + 2.0),
            MathLine(MathPoint(base, -base), MathPoint(base + 1.0, -base)),
        )
        assertEquals(base + 0.25, projected.x, 0.0)
        assertEquals(-base, projected.y, 0.0)

        val circle = circleThroughThreePoints(
            MathPoint(base + 1.0, -base),
            MathPoint(base, -base + 1.0),
            MathPoint(base - 1.0, -base),
        )!!
        assertEquals(base, circle.center.x, 0.0)
        assertEquals(-base, circle.center.y, 0.0)
        assertEquals(1.0, circle.radius, 0.0)

        val rotated = rotateObject(
            GeoObject.Point(base, -base),
            pivot = MathPoint(base, -base - 1.0),
            degrees = 90.0,
        ) as GeoObject.Point
        assertEquals(base - 1.0, rotated.x, 1e-9)
        assertEquals(-base - 1.0, rotated.y, 1e-9)
    }

    @Test
    fun selectedColorAppliesToBasicAndDerivedObjects() {
        val color = 0xFF1565C0.toInt()
        val point = buildMathWidgetsFromRequest(
            MathEditorRequest(
                operation = MathEditorOperation.POINT,
                center = MathPoint(0.0, 0.0),
                point = MathPoint(12.0, 24.0),
                colorArgb = color,
            ),
            emptyList(),
        ).single()
        assertTrue(point.geoObjects.all { it.primaryColor() == color })

        val function = buildMathWidgetsFromRequest(
            MathEditorRequest(
                operation = MathEditorOperation.FUNCTION,
                center = MathPoint(0.0, 0.0),
                expression = "x^2",
                colorArgb = color,
            ),
            emptyList(),
        ).single()
        assertTrue(function.geoObjects.all { it.primaryColor() == color })
        assertEquals(color, function.dependency?.colorArgb)
    }
}
