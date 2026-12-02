// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.shape

import com.lavacrafter.notes.manager.StrokePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

class ShapeRecognizerTest {
    @Test
    fun selectedRectanglePreservesRotationAndAspectRatio() {
        val inputCorners = rotatedRectangle(120f, 100f, 140f, 60f, 32f)
        val result = accepted(sampledClosedStroke(inputCorners), ShapeToolMode.RECTANGLE)
        val outputCorners = turningPoints(result.points, 4)

        assertEquals(RecognizedShapeType.RECTANGLE, result.type)
        assertNearInputCorners(inputCorners, outputCorners, 9f)
        val sides = sideLengths(outputCorners).sorted()
        assertTrue("sides=$sides", sides.last() / sides.first() > 1.9f)
    }

    @Test
    fun regularRectangleBecomesRotatedSquare() {
        val inputCorners = rotatedRectangle(120f, 100f, 140f, 60f, 47f)
        val result = accepted(sampledClosedStroke(inputCorners), ShapeToolMode.RECTANGLE, regular = true)
        val sides = sideLengths(turningPoints(result.points, 4))

        assertTrue("sides=$sides", sides.max() / sides.min() < 1.03f)
    }

    @Test
    fun ellipsePreservesAxisRatioAndRotation() {
        val input = sampledEllipse(120f, 130f, 90f, 42f, 38f)
        val result = accepted(input, ShapeToolMode.ELLIPSE)
        val ratio = covarianceAxisRatio(result.points)

        assertEquals(RecognizedShapeType.ELLIPSE, result.type)
        assertTrue("axisRatio=$ratio", ratio in 1.8f..2.5f)
    }

    @Test
    fun regularEllipseBecomesCircle() {
        val input = sampledEllipse(120f, 130f, 90f, 42f, 63f)
        val result = accepted(input, ShapeToolMode.ELLIPSE, regular = true)

        assertTrue("axisRatio=${covarianceAxisRatio(result.points)}", covarianceAxisRatio(result.points) < 1.04f)
    }

    @Test
    fun arbitraryTriangleKeepsItsVertices() {
        val corners = listOf(20f to 20f, 220f to 20f, 70f to 140f)
        val result = accepted(sampledClosedStroke(corners), ShapeToolMode.TRIANGLE)

        assertEquals(TriangleSubtype.GENERAL, result.triangleSubtype)
        assertNearInputCorners(corners, turningPoints(result.points, 3), 6f)
    }

    @Test
    fun regularTriangleSnapsMatchingTemplateAndRejectsGeneralTriangle() {
        val equilateral = listOf(100f to 20f, 180f to 158.56f, 20f to 158.56f)
        val accepted = accepted(sampledClosedStroke(equilateral), ShapeToolMode.TRIANGLE, regular = true)
        val arbitrary = ShapeRecognizer.recognize(
            sampledClosedStroke(listOf(20f to 20f, 220f to 20f, 70f to 140f)),
            ShapeRecognitionOptions(ShapeToolMode.TRIANGLE, regularShapeEnabled = true),
        )

        assertEquals(TriangleSubtype.EQUILATERAL, accepted.triangleSubtype)
        assertTrue("outcome=$arbitrary", arbitrary is ShapeRecognitionOutcome.Rejected)
        assertEquals(
            "no-supported-regular-triangle-template",
            (arbitrary as ShapeRecognitionOutcome.Rejected).reason,
        )
    }

    @Test
    fun regularTriangleNeverFallsBackToGeneralNearTemplateBoundary() {
        val outsideAllTemplates = sampledClosedStroke(
            listOf(20f to 20f, 220f to 20f, 92f to 158f),
        )

        val outcome = ShapeRecognizer.recognize(
            outsideAllTemplates,
            ShapeRecognitionOptions(ShapeToolMode.TRIANGLE, regularShapeEnabled = true),
        )

        assertTrue("outcome=$outcome", outcome is ShapeRecognitionOutcome.Rejected)
    }

    @Test
    fun pentagonAndHexagonOutputRegularPolygonsWithInputPhase() {
        listOf(5 to ShapeToolMode.PENTAGON, 6 to ShapeToolMode.HEXAGON).forEach { (count, mode) ->
            val corners = regularPolygon(120f, 120f, 80f, count, 0.43f)
            val result = accepted(sampledClosedStroke(corners), mode)
            val outputCorners = turningPoints(result.points, count)
            val sides = sideLengths(outputCorners)
            assertTrue("mode=$mode sides=$sides", sides.max() / sides.min() < 1.03f)
            val outputPhase = kotlin.math.atan2(outputCorners.first().second - 120f, outputCorners.first().first - 120f)
            assertTrue("mode=$mode outputPhase=$outputPhase", abs(normalizeAngle(outputPhase - 0.43f)) < 0.15f)
        }
    }

    @Test
    fun invalidSelectedShapeIsRejectedInsteadOfForced() {
        val scribble = stroke(20f to 20f, 160f to 30f, 40f to 170f, 150f to 150f, 70f to 70f, 180f to 80f)
        val result = ShapeRecognizer.recognize(
            scribble,
            ShapeRecognitionOptions(ShapeToolMode.ELLIPSE),
        )

        assertTrue(result is ShapeRecognitionOutcome.Rejected)
    }

    @Test
    fun lineAndArrowPreserveDirection() {
        val line = accepted(stroke(20f to 30f, 70f to 65f, 120f to 100f, 170f to 135f), ShapeToolMode.LINE)
        val arrow = accepted(
            stroke(20f to 100f, 180f to 100f, 145f to 72f, 180f to 100f, 145f to 128f),
            ShapeToolMode.ARROW,
        )

        assertEquals(RecognizedShapeType.LINE, line.type)
        assertEquals(RecognizedShapeType.ARROW, arrow.type)
        assertTrue(abs(line.points.first().y - 30f) < 5f)
        assertTrue(abs(arrow.points.first().y - 100f) < 5f)
    }

    @Test
    fun regularTriangleRecognizesRightTriangleSubtypes() {
        val thirtySixty = accepted(
            sampledClosedStroke(listOf(20f to 20f, 193.20508f to 20f, 20f to 120f)),
            ShapeToolMode.TRIANGLE,
            regular = true,
        )
        val isosceles = accepted(
            sampledClosedStroke(listOf(20f to 20f, 140f to 20f, 20f to 140f)),
            ShapeToolMode.TRIANGLE,
            regular = true,
        )

        assertEquals(TriangleSubtype.RIGHT_30_60_90, thirtySixty.triangleSubtype)
        assertEquals(TriangleSubtype.RIGHT_ISOSCELES, isosceles.triangleSubtype)
    }

    @Test
    fun tenThousandInputPointsAreBoundedAndRecognized() {
        val input = sampledEllipse(120f, 120f, 80f, 55f, 17f, samples = 10_000)
        val started = System.nanoTime()
        val result = ShapeRecognizer.recognize(input, ShapeRecognitionOptions(ShapeToolMode.ELLIPSE))
        val elapsedMs = (System.nanoTime() - started) / 1_000_000

        assertTrue(result is ShapeRecognitionOutcome.Accepted)
        assertTrue("elapsedMs=$elapsedMs", elapsedMs < 1_000)
    }

    @Test
    fun autoSelectsByGeometryInsteadOfForcedOrdering() {
        val triangle = ShapeRecognizer.recognize(
            sampledClosedStroke(listOf(20f to 20f, 210f to 55f, 75f to 180f)),
        ) as ShapeRecognitionOutcome.Accepted
        val ellipse = ShapeRecognizer.recognize(sampledEllipse(120f, 120f, 85f, 48f, 29f)) as ShapeRecognitionOutcome.Accepted
        val line = ShapeRecognizer.recognize(stroke(20f to 30f, 80f to 70f, 150f to 115f)) as ShapeRecognitionOutcome.Accepted

        assertEquals(RecognizedShapeType.TRIANGLE, triangle.type)
        assertEquals(RecognizedShapeType.ELLIPSE, ellipse.type)
        assertEquals(RecognizedShapeType.LINE, line.type)
    }

    private fun accepted(points: List<StrokePoint>, mode: ShapeToolMode, regular: Boolean = false): ShapeRecognitionOutcome.Accepted {
        val outcome = ShapeRecognizer.recognize(points, ShapeRecognitionOptions(mode, regular))
        assertTrue("outcome=$outcome", outcome is ShapeRecognitionOutcome.Accepted)
        return outcome as ShapeRecognitionOutcome.Accepted
    }

    private fun stroke(vararg coordinates: Pair<Float, Float>): List<StrokePoint> = coordinates.mapIndexed { index, (x, y) ->
        StrokePoint(x, y, 0.5f, index * 8L)
    }

    private fun sampledClosedStroke(corners: List<Pair<Float, Float>>, stepsPerEdge: Int = 12): List<StrokePoint> {
        val sampled = mutableListOf<Pair<Float, Float>>()
        (corners + corners.first()).zipWithNext().forEach { (start, end) ->
            for (step in 0..stepsPerEdge) {
                if (sampled.isNotEmpty() && step == 0) continue
                val t = step / stepsPerEdge.toFloat()
                sampled += (start.first + (end.first - start.first) * t) to (start.second + (end.second - start.second) * t)
            }
        }
        return stroke(*sampled.toTypedArray())
    }

    private fun sampledEllipse(
        centerX: Float,
        centerY: Float,
        radiusX: Float,
        radiusY: Float,
        rotationDegrees: Float,
        samples: Int = 96,
    ): List<StrokePoint> {
        val rotation = Math.toRadians(rotationDegrees.toDouble())
        val c = cos(rotation).toFloat()
        val s = sin(rotation).toFloat()
        return stroke(*Array(samples + 1) { index ->
            val angle = 2.0 * PI * index / samples
            val x = cos(angle).toFloat() * radiusX
            val y = sin(angle).toFloat() * radiusY
            (centerX + c * x - s * y) to (centerY + s * x + c * y)
        })
    }

    private fun rotatedRectangle(cx: Float, cy: Float, width: Float, height: Float, degrees: Float): List<Pair<Float, Float>> {
        val angle = Math.toRadians(degrees.toDouble())
        val c = cos(angle).toFloat()
        val s = sin(angle).toFloat()
        return listOf(-1f to -1f, 1f to -1f, 1f to 1f, -1f to 1f).map { (sx, sy) ->
            val x = sx * width * 0.5f
            val y = sy * height * 0.5f
            (cx + c * x - s * y) to (cy + s * x + c * y)
        }
    }

    private fun regularPolygon(cx: Float, cy: Float, radius: Float, sides: Int, phase: Float): List<Pair<Float, Float>> =
        (0 until sides).map { index ->
            val angle = phase + 2f * PI.toFloat() * index / sides
            (cx + cos(angle) * radius) to (cy + sin(angle) * radius)
        }

    private fun turningPoints(points: List<StrokePoint>, expected: Int): List<Pair<Float, Float>> {
        val cyclic = if (points.size > 1 && hypot(points.first().x - points.last().x, points.first().y - points.last().y) < 0.01f) points.dropLast(1) else points
        val candidates = cyclic.indices.mapNotNull { index ->
            val a = cyclic[(index - 1 + cyclic.size) % cyclic.size]
            val b = cyclic[index]
            val c = cyclic[(index + 1) % cyclic.size]
            val ux = a.x - b.x
            val uy = a.y - b.y
            val vx = c.x - b.x
            val vy = c.y - b.y
            val denominator = hypot(ux, uy) * hypot(vx, vy)
            if (denominator <= 0f) null else {
                val angle = Math.toDegrees(kotlin.math.acos(((ux * vx + uy * vy) / denominator).coerceIn(-1f, 1f)).toDouble()).toFloat()
                if (angle < 150f) listOf(index.toFloat(), b.x, b.y, angle) else null
            }
        }.distinctBy { (it[1] * 10).toInt() to (it[2] * 10).toInt() }
        return candidates.sortedBy { it[3] }.take(expected).sortedBy { it[0] }.map { it[1] to it[2] }
    }

    private fun assertNearInputCorners(expected: List<Pair<Float, Float>>, actual: List<Pair<Float, Float>>, tolerance: Float) {
        assertEquals("actual=$actual", expected.size, actual.size)
        expected.forEach { target ->
            assertTrue("target=$target actual=$actual", actual.any { hypot(it.first - target.first, it.second - target.second) <= tolerance })
        }
    }

    private fun sideLengths(corners: List<Pair<Float, Float>>): List<Float> = corners.indices.map { index ->
        val a = corners[index]
        val b = corners[(index + 1) % corners.size]
        hypot(a.first - b.first, a.second - b.second)
    }

    private fun covarianceAxisRatio(points: List<StrokePoint>): Float {
        val cx = points.map { it.x }.average().toFloat()
        val cy = points.map { it.y }.average().toFloat()
        val xx = points.map { (it.x - cx) * (it.x - cx) }.average().toFloat()
        val yy = points.map { (it.y - cy) * (it.y - cy) }.average().toFloat()
        val xy = points.map { (it.x - cx) * (it.y - cy) }.average().toFloat()
        val trace = xx + yy
        val root = sqrt((xx - yy) * (xx - yy) + 4f * xy * xy)
        return sqrt((trace + root) / (trace - root).coerceAtLeast(0.0001f))
    }

    private fun normalizeAngle(value: Float): Float {
        var angle = value
        while (angle > PI) angle -= 2f * PI.toFloat()
        while (angle < -PI) angle += 2f * PI.toFloat()
        return angle
    }
}
