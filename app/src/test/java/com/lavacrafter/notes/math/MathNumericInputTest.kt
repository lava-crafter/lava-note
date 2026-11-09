package com.lavacrafter.notes.math

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
    fun pointNearThickLineIsNotRejectedByIntersectionBroadPhase() {
        val point = GeoObject.Point(5.0, 1.0)
        val line = GeoObject.LineSegment(0.0, 0.0, 10.0, 0.0)

        assertEquals(MathPoint(5.0, 1.0), nearestIntersection(listOf(point, line), MathPoint(5.0, 1.0)))
    }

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
    fun editableDoubleAndScientificNotationRoundTripWithoutBreakingEulerMultiplication() {
        val large = 16_777_217.125
        val small = 1e-7
        assertEquals("16777217.125", editableMathDouble(large))
        assertEquals("0.0000001", editableMathDouble(small))
        assertSameBits(large, parseMathCoordinate(editableMathDouble(large))!!.doubleValue)
        assertSameBits(small, parseMathCoordinate(editableMathDouble(small))!!.doubleValue)
        assertSameBits(small, parseMathCoordinate("1e-7")!!.doubleValue)
        assertEquals(2.0 * Math.E, evaluateMathConstant("2e")!!, 1e-14)
        assertNull(evaluateMathConstant("1e9999999999"))
        assertNull(evaluateMathConstant("1e1000000"))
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
    fun selectingExistingPrecisePointsKeepsLineEndpointsAndDependencyExact() {
        val firstPoint = MathPoint(16_777_217.125, -16_777_217.875)
        val secondPoint = MathPoint(16_777_219.625, -16_777_214.375)
        val widgets = listOf(
            MathWidget(id = 41L, geoObjects = listOf(GeoObject.Point(firstPoint.x, firstPoint.y))),
            MathWidget(id = 42L, geoObjects = listOf(GeoObject.Point(secondPoint.x, secondPoint.y))),
        )
        val initial = MathEditorRequest(MathEditorOperation.LINE, center = MathPoint(0.0, 0.0))
        val selectedFirst = initial.applyCanvasSelection(MathWidgetPickTarget.Widget(41L), Offset.Zero, widgets)
        val selectedBoth = selectedFirst.applyCanvasSelection(MathWidgetPickTarget.Widget(42L), Offset.Zero, widgets)

        val lineWidget = buildMathWidgetsFromRequest(selectedBoth, widgets).single()
        val line = lineWidget.geoObjects.single() as GeoObject.LineSegment
        assertSameBits(firstPoint.x, line.startX)
        assertSameBits(firstPoint.y, line.startY)
        assertSameBits(secondPoint.x, line.endX)
        assertSameBits(secondPoint.y, line.endY)
        assertSameBits(firstPoint.x, lineWidget.dependency!!.lineStartX!!)
        assertSameBits(secondPoint.x, lineWidget.dependency!!.lineEndX!!)
    }

    @Test
    fun selectingPreciseCircleAnchorKeepsCenterBits() {
        val center = MathPoint(16_777_217.125, -16_777_217.875)
        val circle = GeoObject.Circle(center.x, center.y, 3.25)
        val widget = MathWidget(id = 43L, geoObjects = listOf(circle))
        val anchor = circle.anchors().first { it.kind == GeoObjectAnchorKind.CENTER }
        val selected = MathEditorRequest(MathEditorOperation.POINT, center = MathPoint(0.0, 0.0))
            .applyCanvasSelection(
                target = MathWidgetPickTarget.Anchor(
                    MathWidgetAnchorHit(widget.id, objectIndex = 0, anchorIndex = 0, anchor = anchor),
                ),
                documentPoint = Offset.Zero,
                widgets = listOf(widget),
            )

        assertSameBits(center.x, selected.point!!.x)
        assertSameBits(center.y, selected.point!!.y)
    }

    @Test
    fun selectingPointOnLineKeepsProjectedDoubleBits() {
        val projected = MathPoint(16_777_217.125, -16_777_217.875)
        val selected = MathEditorRequest(MathEditorOperation.POINT, center = MathPoint(0.0, 0.0))
            .applyCanvasSelection(
                target = MathWidgetPickTarget.PointOnLine(
                    widgetId = 44L,
                    lineIndex = 0,
                    projectedPoint = projected,
                ),
                documentPoint = Offset.Zero,
                widgets = emptyList(),
            )

        assertSameBits(projected.x, selected.point!!.x)
        assertSameBits(projected.y, selected.point!!.y)
    }

    @Test
    fun graphLineEndpointIntersectionUsesDoubleRange() {
        val base = 16_777_217.125
        val graph = GeoObject.FunctionGraph(
            expression = "0",
            domainStart = base,
            domainEnd = base + 2.0,
        )
        val line = GeoObject.LineSegment(
            startX = base,
            startY = 0.0,
            endX = base + 1.0,
            endY = 1.0,
        )

        val intersection = nearestIntersection(listOf(graph, line), MathPoint(base, 0.0))!!
        assertSameBits(base, intersection.x)
        assertSameBits(0.0, intersection.y)
    }

    @Test
    fun disjointGraphAndLineDomainsDoNotProduceIntersections() {
        val firstGraph = GeoObject.FunctionGraph(
            expression = "0",
            domainStart = 0.0,
            domainEnd = 1.0,
        )
        val secondGraph = GeoObject.FunctionGraph(
            expression = "x - 5",
            domainStart = 10.0,
            domainEnd = 11.0,
        )
        assertNull(nearestIntersection(listOf(firstGraph, secondGraph), MathPoint(5.0, 0.0)))

        listOf(LineRepresentation.SEGMENT, LineRepresentation.RAY).forEach { representation ->
            val verticalLine = GeoObject.LineSegment(
                startX = 10.0,
                startY = -1.0,
                endX = 10.0,
                endY = 1.0,
                representation = representation,
            )
            assertNull(nearestIntersection(listOf(firstGraph, verticalLine), MathPoint(10.0, 0.0)))
        }
    }

    @Test
    fun closedDomainEndpointIntersectionsArePreserved() {
        val graph = GeoObject.FunctionGraph("0", domainStart = 0.0, domainEnd = 1.0)
        val endpointLine = GeoObject.LineSegment(
            startX = 1.0,
            startY = -1.0,
            endX = 1.0,
            endY = 1.0,
        )
        val lineIntersection = nearestIntersection(listOf(graph, endpointLine), MathPoint(1.0, 0.0))
        assertNotNull(lineIntersection)
        assertEquals(1.0, lineIntersection!!.x, 0.0)
        assertEquals(0.0, lineIntersection.y, 0.0)

        val touchingGraph = GeoObject.FunctionGraph("0", domainStart = 1.0, domainEnd = 2.0)
        val graphIntersection = nearestIntersection(listOf(graph, touchingGraph), MathPoint(1.0, 0.0))
        assertNotNull(graphIntersection)
        assertEquals(1.0, graphIntersection!!.x, 0.0)
        assertEquals(0.0, graphIntersection.y, 0.0)

        val endpointCircle = GeoObject.Circle(centerX = 2.0, centerY = 0.0, radius = 1.0)
        val circleIntersection = nearestIntersection(listOf(graph, endpointCircle), MathPoint(1.0, 0.0))
        assertNotNull(circleIntersection)
        assertEquals(1.0, circleIntersection!!.x, 0.0)
        assertEquals(0.0, circleIntersection.y, 0.0)

        val outsideLine = endpointLine.copy(startX = 1.0001, endX = 1.0001)
        assertNull(nearestIntersection(listOf(graph, outsideLine), MathPoint(1.0001, 0.0)))
    }

    @Test
    fun singlePointRootRangeEvaluatesItsEndpointOnce() {
        var evaluations = 0
        val roots = rootPointsInRangeDouble(
            start = 1.0,
            end = 1.0,
            valueTolerance = 1e-9,
            rootTolerance = 1e-12,
            minSamples = 16,
            maxSamples = 64,
            residual = { axis ->
                evaluations += 1
                axis - 1.0
            },
            pointAt = { axis -> MathPoint(axis, 0.0) },
        )

        assertEquals(1, evaluations)
        assertEquals(listOf(MathPoint(1.0, 0.0)), roots)
    }

    @Test
    fun graphZeroAndExtremumStayInDoubleDomain() {
        val exactAxis = 16_777_217.125
        val zero = nearestZeroPoint(
            graph = GeoObject.FunctionGraph("x - 16777217.125"),
            guess = MathPoint(exactAxis, 0.0),
            searchRadiusPx = 2.0,
        )!!
        assertSameBits(exactAxis, zero.x)

        val minimum = nearestExtremumPoint(
            graph = GeoObject.FunctionGraph("(x - 16777217.125)^2"),
            guess = MathPoint(exactAxis, 0.0),
            searchRadiusPx = 2.0,
        )!!
        assertEquals(exactAxis, minimum.x, 0.01)
        assertFalse(minimum.x == minimum.x.toFloat().toDouble())
    }

    @Test
    fun settingsColorOnlyChangePreservesPointAndCircleDoubleBits() {
        val pointX = 1.0 / 3.0
        val pointY = 1.12345678901234
        val pointWidget = MathWidget(
            id = 51L,
            geoObjects = listOf(GeoObject.Point(pointX, pointY)),
            dependency = MathEditorRequest(
                operation = MathEditorOperation.POINT,
                center = MathPoint(0.0, 0.0),
                point = MathPoint(pointX, pointY),
            ).toDependencySpec(510L, emptyList()),
        )
        val pointDraft = MathPointSettingsDraft.fromWidget(
            pointWidget,
            pointWidget.geoObjects.single() as GeoObject.Point,
        ).copy(colorArgb = 0xFF123456.toInt())
        assertSameBits(pointX, parseMathCoordinate(pointDraft.xText)!!.doubleValue)
        val updatedPointWidget = pointWidget.applyPointSettingsDraft(pointDraft, com.lavacrafter.notes.math.compute.MathNumericInputs(emptySet()))!!
        val updatedPoint = updatedPointWidget.geoObjects.single() as GeoObject.Point
        assertSameBits(pointX, updatedPoint.x)
        assertSameBits(pointY, updatedPoint.y)
        assertSameBits(pointX, updatedPointWidget.dependency!!.pointX!!)

        val largePoint = GeoObject.Point(16_777_217.125, pointY)
        val largeDraft = MathPointSettingsDraft.fromWidget(
            MathWidget(geoObjects = listOf(largePoint)),
            largePoint,
        )
        assertSameBits(largePoint.x, parseMathCoordinate(largeDraft.xText)!!.doubleValue)

        val radius = 1.12345678901234
        val circleWidget = MathWidget(
            id = 52L,
            geoObjects = listOf(GeoObject.Circle(2.0, 3.0, radius)),
            dependency = MathEditorRequest(
                operation = MathEditorOperation.CIRCLE,
                center = MathPoint(0.0, 0.0),
                circleCenter = MathPoint(2.0, 3.0),
                circleRadius = radius,
            ).toDependencySpec(520L, emptyList()),
        )
        val circleDraft = MathCircleSettingsDraft.fromWidget(
            circleWidget,
            circleWidget.geoObjects.single() as GeoObject.Circle,
        ).copy(colorArgb = 0xFF654321.toInt())
        val updatedCircleWidget = circleWidget.applyCircleSettingsDraft(circleDraft, com.lavacrafter.notes.math.compute.MathNumericInputs(emptySet()))!!
        val updatedCircle = updatedCircleWidget.geoObjects.single() as GeoObject.Circle
        assertSameBits(radius, updatedCircle.radius)
        assertSameBits(radius, updatedCircleWidget.dependency!!.circleRadius!!)
    }

    @Test
    fun editorValidationIgnoresHiddenFieldsAndRequiresNewPageDimensions() {
        val numbers = com.lavacrafter.notes.math.compute.MathNumericInputs(emptySet(),
            listOf("640", "420", "12", "4", "-10", "10").associateWith { raw ->
                com.lavacrafter.notes.data.math.MathCalculation(0,
                    com.lavacrafter.notes.data.math.MathCalculation.hash(raw), "fixture",
                    com.lavacrafter.notes.data.math.MathCalculationStatus.APPROXIMATE,
                    com.lavacrafter.notes.data.math.MathValueNode(com.lavacrafter.notes.data.math.MathValueKind.DECIMAL, raw), raw, 53)
            }, ready = true)
        val base = MathEditorDraft.fromRequest(
            MathEditorRequest(MathEditorOperation.POINT, center = MathPoint(0.0, 0.0)),
        )
        assertTrue(base.copy(operation = MathEditorOperation.LINE, pointX = "not a number").hasValidNumericInputs(numbers))
        assertFalse(base.copy(operation = MathEditorOperation.NEW_PAGE, frameWidth = "").hasValidNumericInputs(numbers))
        assertFalse(base.copy(operation = MathEditorOperation.NEW_PAGE, frameHeight = "").hasValidNumericInputs(numbers))
        assertTrue(base.copy(operation = MathEditorOperation.NEW_PAGE, frameWidth = "640", frameHeight = "420").hasValidNumericInputs(numbers))
        assertFalse(base.copy(operation = MathEditorOperation.POINT, pointX = "12", pointY = "").hasValidNumericInputs(numbers))
        assertTrue(base.copy(operation = MathEditorOperation.POINT, pointX = "12", pointY = "4").hasValidNumericInputs(numbers))
        assertFalse(
            base.copy(
                operation = MathEditorOperation.ZERO,
                searchStartValue = "-10",
                searchEndValue = "",
            ).hasValidNumericInputs(numbers),
        )
        assertTrue(
            base.copy(
                operation = MathEditorOperation.ZERO,
                searchStartValue = "-10",
                searchEndValue = "10",
            ).hasValidNumericInputs(numbers),
        )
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

    private fun assertSameBits(expected: Double, actual: Double) {
        assertEquals(
            java.lang.Double.doubleToRawLongBits(expected),
            java.lang.Double.doubleToRawLongBits(actual),
        )
    }
}
