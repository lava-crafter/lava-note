package com.lavacrafter.notes.shape

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lavacrafter.notes.manager.StrokePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

@RunWith(AndroidJUnit4::class)
class ShapeRecognizerTest {
    @Test
    fun recognizesDoubleArrowWhenShaftFirstInputEndsNearStartingHead() {
        val shaft = stroke(
            20f to 100f,
            100f to 100f,
            180f to 100f,
        )
        val rightHead = stroke(
            160f to 90f,
            180f to 100f,
            160f to 110f,
        )
        val leftHead = stroke(
            30f to 110f,
            20f to 100f,
            30f to 90f,
        )

        val result = ShapeRecognizer.recognizeStrokes(listOf(shaft, rightHead, leftHead))

        assertEquals(RecognizedShapeType.DOUBLE_ARROW, result.type)
    }

    @Test
    fun keepsTriangleRecognitionForClosedNonArrowStroke() {
        val triangle = sampledClosedStroke(
            20f to 20f,
            100f to 180f,
            180f to 20f,
        )

        val result = ShapeRecognizer.recognize(triangle)

        assertEquals(RecognizedShapeType.TRIANGLE, result.type)
    }

    @Test
    fun normalizesBorderlineEquilateralTriangleToEquilateralTemplate() {
        val triangle = sampledClosedStroke(
            20f to 140f,
            80f to 62.5f,
            140f to 140f,
        )

        val result = ShapeRecognizer.recognize(triangle)
        val metrics = triangleMetrics(result.points)

        assertEquals(RecognizedShapeType.TRIANGLE, result.type)
        assertTrue("ratio=${metrics.shortToLongRatio} rightErr=${metrics.rightError}", metrics.shortToLongRatio > 0.95f)
        assertTrue("ratio=${metrics.shortToLongRatio} rightErr=${metrics.rightError}", metrics.rightError > 0.25f)
    }

    @Test
    fun keepsRightTriangleTemplateForClearlyRightInput() {
        val triangle = sampledClosedStroke(
            20f to 140f,
            20f to 40f,
            140f to 140f,
        )

        val result = ShapeRecognizer.recognize(triangle)
        val metrics = triangleMetrics(result.points)

        assertEquals(RecognizedShapeType.TRIANGLE, result.type)
        assertTrue("ratio=${metrics.shortToLongRatio} rightErr=${metrics.rightError}", metrics.rightError < 0.05f)
        assertTrue("ratio=${metrics.shortToLongRatio} rightErr=${metrics.rightError}", metrics.shortToLongRatio < 0.75f)
    }

    private fun stroke(vararg coordinates: Pair<Float, Float>): List<StrokePoint> {
        return coordinates.mapIndexed { index, (x, y) ->
            StrokePoint(
                x = x,
                y = y,
                pressure = 0.5f,
                elapsedTimeMillis = index.toLong() * 8L,
            )
        }
    }

    private fun sampledClosedStroke(vararg corners: Pair<Float, Float>): List<StrokePoint> {
        val sampled = mutableListOf<Pair<Float, Float>>()
        val closedCorners = corners.toList() + corners.first()
        for (index in 0 until closedCorners.lastIndex) {
            val start = closedCorners[index]
            val end = closedCorners[index + 1]
            for (step in 0..3) {
                if (sampled.isNotEmpty() && step == 0) continue
                val t = step / 3f
                sampled += (
                    start.first + (end.first - start.first) * t
                ) to (
                    start.second + (end.second - start.second) * t
                )
            }
        }
        return stroke(*sampled.toTypedArray())
    }

    private fun triangleMetrics(points: List<StrokePoint>): TriangleMetrics {
        val corners = points
            .groupBy { it.x to it.y }
            .entries
            .sortedByDescending { it.value.size }
            .take(3)
            .map { it.key }
        val sides = listOf(
            distance(corners[0], corners[1]),
            distance(corners[1], corners[2]),
            distance(corners[2], corners[0]),
        ).sorted()
        val shortToLongRatio = sides.first() / sides.last().coerceAtLeast(1f)
        val rightError = abs((sides[0] * sides[0] + sides[1] * sides[1]) - (sides[2] * sides[2])) / (sides[2] * sides[2]).coerceAtLeast(1f)
        return TriangleMetrics(shortToLongRatio = shortToLongRatio, rightError = rightError)
    }

    private fun distance(a: Pair<Float, Float>, b: Pair<Float, Float>): Float {
        return hypot(a.first - b.first, a.second - b.second)
    }

    private data class TriangleMetrics(
        val shortToLongRatio: Float,
        val rightError: Float,
    )
}
