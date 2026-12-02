// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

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

        assertEquals(MathPoint(5.0, 1.0), nearestIntersection(listOf(point, line), MathPoint(5.0, 1.0), solver = PureGeometryOnly))
    }

    @Test
    fun editableDoubleAndScientificNotationRoundTripWithoutBreakingEulerMultiplication() {
        val large = 16_777_217.125
        val small = 1e-7
        assertEquals("16777217.125", editableMathDouble(large))
        assertEquals("0.0000001", editableMathDouble(small))
        // Editable text is a plain decimal that parses back to the same double.
        assertSameBits(large, editableMathDouble(large).toDouble())
        assertSameBits(small, editableMathDouble(small).toDouble())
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
        val exactX = 1.0 / 3.0
        val exactY = 16_777_217.125
        val request = MathEditorRequest(
            operation = MathEditorOperation.POINT,
            center = MathPoint(0.0, 0.0),
            point = MathPoint(exactX, exactY),
        )

        val widget = buildMathWidgetsFromRequest(request, emptyList(), solver = PureGeometryOnly).single()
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

        val lineWidget = buildMathWidgetsFromRequest(selectedBoth, widgets, solver = PureGeometryOnly).single()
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
        assertSameBits(pointX, pointDraft.xText.toDouble())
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
        assertSameBits(largePoint.x, largeDraft.xText.toDouble())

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
            solver = PureGeometryOnly,
        ).single()
        assertTrue(point.geoObjects.all { it.primaryColor() == color })

        val function = buildMathWidgetsFromRequest(
            MathEditorRequest(
                operation = MathEditorOperation.FUNCTION,
                center = MathPoint(0.0, 0.0),
                expression = "x^2",
                colorArgb = color,
                preparedGraph = PreparedGraphInput("x^2", "x", ParsedGraphInput("x^2", "x", GraphOrientation.Y_OF_X)),
            ),
            emptyList(),
            solver = PureGeometryOnly,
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
