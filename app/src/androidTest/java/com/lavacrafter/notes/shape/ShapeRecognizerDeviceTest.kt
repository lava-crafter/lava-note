// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.shape

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lavacrafter.notes.manager.StrokePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Physical-device recognition matrix. Randomness is seeded so every failure can be replayed.
 * Jitter is expressed as a fraction of the generated shape's radius (0.5%, 1.5%, or 3%).
 */
@RunWith(AndroidJUnit4::class)
class ShapeRecognizerDeviceTest {
    @Test
    fun selectedModesRecognizeRandomJitterAcrossRotationAndScale() {
        val failures = mutableListOf<String>()
        val casesPerShape = 36
        val modes = listOf(
            ShapeToolMode.LINE,
            ShapeToolMode.ARROW,
            ShapeToolMode.RECTANGLE,
            ShapeToolMode.ELLIPSE,
            ShapeToolMode.TRIANGLE,
            ShapeToolMode.PENTAGON,
            ShapeToolMode.HEXAGON,
        )
        modes.forEachIndexed { modeIndex, mode ->
            repeat(casesPerShape) { caseIndex ->
                val seed = 10_000L + modeIndex * 1_000L + caseIndex
                val random = Random(seed)
                val input = jitteredInput(mode, random, jitterFraction(caseIndex))
                val outcome = recognizeInput(input, ShapeRecognitionOptions(mode))
                val accepted = outcome as? ShapeRecognitionOutcome.Accepted
                val expected = mode.recognizedType()
                if (accepted?.type != expected) {
                    failures += "mode=$mode case=$caseIndex seed=$seed expected=$expected outcome=${describe(outcome)}"
                }
            }
        }
        assertNoFailures("selected mode jitter matrix", failures)
    }

    @Test
    fun autoRecognizesEveryCategoryWithRandomJitter() {
        val failures = mutableListOf<String>()
        val modes = ShapeToolMode.entries.filter { it != ShapeToolMode.AUTO }
        modes.forEachIndexed { modeIndex, mode ->
            repeat(24) { caseIndex ->
                val seed = 50_000L + modeIndex * 1_000L + caseIndex
                val random = Random(seed)
                // AUTO receives slightly cleaner but still visibly perturbed shapes.
                val input = jitteredInput(mode, random, listOf(0.005f, 0.012f, 0.02f)[caseIndex % 3])
                val outcome = recognizeInput(input, ShapeRecognitionOptions(ShapeToolMode.AUTO))
                val accepted = outcome as? ShapeRecognitionOutcome.Accepted
                val expected = mode.recognizedType()
                if (accepted?.type != expected) {
                    failures += "autoSource=$mode case=$caseIndex seed=$seed expected=$expected outcome=${describe(outcome)}"
                }
            }
        }
        assertNoFailures("AUTO jitter matrix", failures)
    }

    @Test
    fun regularModeSnapsSquareCircleAndThreeTriangleStandards() {
        val failures = mutableListOf<String>()
        repeat(30) { caseIndex ->
            val jitter = jitterFraction(caseIndex)
            val rectangleRandom = Random(80_000L + caseIndex)
            val rectangle = jitter(
                sampledPolygon(orientedRectangle(rectangleRandom, aspectRatio = 2.1f)),
                rectangleRandom,
                jitter,
                close = true,
            )
            val rectangleOutcome = recognizeInput(
                ShapeInput(listOf(rectangle)),
                ShapeRecognitionOptions(ShapeToolMode.RECTANGLE, regularShapeEnabled = true),
            ) as? ShapeRecognitionOutcome.Accepted
            if (rectangleOutcome == null || covarianceAxisRatio(rectangleOutcome.points) > 1.08f) {
                failures += "regular rectangle case=$caseIndex outcome=$rectangleOutcome"
            }

            val ellipseRandom = Random(90_000L + caseIndex)
            val ellipse = jitter(sampledEllipse(ellipseRandom, 0.48f), ellipseRandom, jitter, close = true)
            val ellipseOutcome = recognizeInput(
                ShapeInput(listOf(ellipse)),
                ShapeRecognitionOptions(ShapeToolMode.ELLIPSE, regularShapeEnabled = true),
            ) as? ShapeRecognitionOutcome.Accepted
            if (ellipseOutcome == null || covarianceAxisRatio(ellipseOutcome.points) > 1.08f) {
                failures += "regular ellipse case=$caseIndex outcome=$ellipseOutcome"
            }
        }

        val standards = listOf(
            TriangleSubtype.EQUILATERAL to listOf(0f to -1f, 0.8660254f to 0.5f, -0.8660254f to 0.5f),
            TriangleSubtype.RIGHT_30_60_90 to listOf(0f to 0f, 1.7320508f to 0f, 0f to 1f),
            TriangleSubtype.RIGHT_ISOSCELES to listOf(0f to 0f, 1f to 0f, 0f to 1f),
        )
        standards.forEachIndexed { standardIndex, (expectedSubtype, template) ->
            repeat(30) { caseIndex ->
                val seed = 100_000L + standardIndex * 1_000L + caseIndex
                val random = Random(seed)
                val transformed = transform(template, random)
                val points = jitter(sampledPolygon(transformed), random, jitterFraction(caseIndex) * 0.6f, close = true)
                val outcome = recognizeInput(
                    ShapeInput(listOf(points)),
                    ShapeRecognitionOptions(ShapeToolMode.TRIANGLE, regularShapeEnabled = true),
                ) as? ShapeRecognitionOutcome.Accepted
                if (outcome?.triangleSubtype != expectedSubtype) {
                    failures += "triangle=$expectedSubtype case=$caseIndex seed=$seed outcome=$outcome"
                }
            }
        }
        assertNoFailures("regular jitter matrix", failures)
    }

    @Test
    fun invalidJitteredInputsAreRejectedInsteadOfForced() {
        val failures = mutableListOf<String>()
        repeat(48) { caseIndex ->
            val seed = 130_000L + caseIndex
            val random = Random(seed)
            val points = mutableListOf<Pair<Float, Float>>()
            var x = 80f
            var y = 120f
            repeat(40) {
                x += random.nextFloat() * 50f - 25f
                y += random.nextFloat() * 50f - 25f
                points += x to y
            }
            val outcome = recognizeInput(
                ShapeInput(listOf(points.toStrokePoints())),
                ShapeRecognitionOptions(ShapeToolMode.ELLIPSE),
            )
            if (outcome !is ShapeRecognitionOutcome.Rejected) {
                failures += "invalid case=$caseIndex seed=$seed outcome=$outcome"
            }
        }
        assertNoFailures("negative jitter matrix", failures)
    }

    @Test
    fun physicalDeviceRecognitionLatencyStaysBounded() {
        // Warm the runtime before measuring.
        repeat(30) { index ->
            val random = Random(160_000L + index)
            recognizeInput(jitteredInput(ShapeToolMode.ELLIPSE, random, 0.02f), ShapeRecognitionOptions(ShapeToolMode.ELLIPSE))
        }
        val durationsNanos = LongArray(240)
        durationsNanos.indices.forEach { index ->
            val mode = ShapeToolMode.entries.filter { it != ShapeToolMode.AUTO }[index % 7]
            val random = Random(170_000L + index)
            val input = jitteredInput(mode, random, 0.02f)
            val start = System.nanoTime()
            recognizeInput(input, ShapeRecognitionOptions(mode))
            durationsNanos[index] = System.nanoTime() - start
        }
        durationsNanos.sort()
        val p95Millis = durationsNanos[(durationsNanos.size * 0.95f).toInt().coerceAtMost(durationsNanos.lastIndex)] / 1_000_000f
        assertTrue("physical-device recognition p95=${p95Millis}ms", p95Millis <= 25f)
    }

    private data class ShapeInput(val strokes: List<List<StrokePoint>>)

    private fun recognizeInput(input: ShapeInput, options: ShapeRecognitionOptions): ShapeRecognitionOutcome =
        ShapeRecognizer.recognizeStrokes(input.strokes, options)

    private fun describe(outcome: ShapeRecognitionOutcome): String = when (outcome) {
        is ShapeRecognitionOutcome.Accepted ->
            "Accepted(type=${outcome.type}, confidence=${outcome.confidence}, metrics=${outcome.metrics})"
        is ShapeRecognitionOutcome.Rejected ->
            "Rejected(reason=${outcome.reason}, metrics=${outcome.metrics})"
    }

    private fun jitteredInput(mode: ShapeToolMode, random: Random, jitterFraction: Float): ShapeInput {
        return when (mode) {
            ShapeToolMode.LINE -> ShapeInput(listOf(jitter(sampledLine(random), random, jitterFraction)))
            ShapeToolMode.ARROW -> {
                val strokes = sampledArrow(random).map { jitter(it, random, jitterFraction) }
                ShapeInput(strokes)
            }
            ShapeToolMode.RECTANGLE -> ShapeInput(listOf(jitter(sampledPolygon(orientedRectangle(random)), random, jitterFraction, close = true)))
            ShapeToolMode.ELLIPSE -> ShapeInput(listOf(jitter(sampledEllipse(random), random, jitterFraction, close = true)))
            ShapeToolMode.TRIANGLE -> ShapeInput(listOf(jitter(sampledPolygon(arbitraryTriangle(random)), random, jitterFraction, close = true)))
            ShapeToolMode.PENTAGON -> ShapeInput(listOf(jitter(sampledPolygon(regularPolygon(random, 5)), random, jitterFraction, close = true)))
            ShapeToolMode.HEXAGON -> ShapeInput(listOf(jitter(sampledPolygon(regularPolygon(random, 6)), random, jitterFraction, close = true)))
            ShapeToolMode.AUTO -> error("AUTO is an output mode, not a source shape")
        }
    }

    private fun sampledLine(random: Random): List<StrokePoint> {
        val center = randomCenter(random)
        val length = randomScale(random) * 2f
        val angle = randomAngle(random)
        val start = center.first - cos(angle) * length * 0.5f to center.second - sin(angle) * length * 0.5f
        val end = center.first + cos(angle) * length * 0.5f to center.second + sin(angle) * length * 0.5f
        return sampleSegment(start, end, 36).toStrokePoints()
    }

    private fun sampledArrow(random: Random): List<List<StrokePoint>> {
        val center = randomCenter(random)
        val length = randomScale(random) * 2f
        val angle = randomAngle(random)
        val ux = cos(angle)
        val uy = sin(angle)
        val tail = center.first - ux * length * 0.5f to center.second - uy * length * 0.5f
        val tip = center.first + ux * length * 0.5f to center.second + uy * length * 0.5f
        val headLength = length * (0.18f + random.nextFloat() * 0.08f)
        val headAngle = 0.42f + random.nextFloat() * 0.25f
        val wingA = tip.first - cos(angle - headAngle) * headLength to tip.second - sin(angle - headAngle) * headLength
        val wingB = tip.first - cos(angle + headAngle) * headLength to tip.second - sin(angle + headAngle) * headLength
        return listOf(
            sampleSegment(tail, tip, 30).toStrokePoints(),
            sampleSegment(tip, wingA, 10).toStrokePoints(),
            sampleSegment(tip, wingB, 10).toStrokePoints(),
        )
    }

    private fun orientedRectangle(random: Random, aspectRatio: Float? = null): List<Pair<Float, Float>> {
        val center = randomCenter(random)
        val longSide = randomScale(random) * 1.8f
        val ratio = aspectRatio ?: (1.35f + random.nextFloat() * 1.8f)
        val shortSide = longSide / ratio
        val local = listOf(
            -longSide * 0.5f to -shortSide * 0.5f,
            longSide * 0.5f to -shortSide * 0.5f,
            longSide * 0.5f to shortSide * 0.5f,
            -longSide * 0.5f to shortSide * 0.5f,
        )
        return transform(local, random, center = center, extraScale = 1f)
    }

    private fun sampledEllipse(random: Random, fixedAxisRatio: Float? = null): List<StrokePoint> {
        val center = randomCenter(random)
        val radiusA = randomScale(random)
        val radiusB = radiusA * (fixedAxisRatio ?: (0.38f + random.nextFloat() * 0.40f))
        val rotation = randomAngle(random)
        return (0..96).map { index ->
            val angle = 2f * PI.toFloat() * index / 96f
            val x = cos(angle) * radiusA
            val y = sin(angle) * radiusB
            point(
                center.first + cos(rotation) * x - sin(rotation) * y,
                center.second + sin(rotation) * x + cos(rotation) * y,
                index,
            )
        }
    }

    private fun arbitraryTriangle(random: Random): List<Pair<Float, Float>> = transform(
        listOf(-0.95f to 0.55f, 0.95f to 0.72f, -0.15f to -0.9f),
        random,
    )

    private fun regularPolygon(random: Random, sides: Int): List<Pair<Float, Float>> {
        val center = randomCenter(random)
        val radius = randomScale(random)
        val phase = randomAngle(random)
        return (0 until sides).map { index ->
            val angle = phase + 2f * PI.toFloat() * index / sides
            center.first + cos(angle) * radius to center.second + sin(angle) * radius
        }
    }

    private fun transform(
        values: List<Pair<Float, Float>>,
        random: Random,
        center: Pair<Float, Float> = randomCenter(random),
        extraScale: Float = randomScale(random),
    ): List<Pair<Float, Float>> {
        val angle = randomAngle(random)
        val c = cos(angle)
        val s = sin(angle)
        return values.map { (x, y) ->
            center.first + (c * x - s * y) * extraScale to center.second + (s * x + c * y) * extraScale
        }
    }

    private fun sampledPolygon(corners: List<Pair<Float, Float>>): List<StrokePoint> {
        val values = mutableListOf<Pair<Float, Float>>()
        (corners + corners.first()).zipWithNext().forEach { (start, end) ->
            sampleSegment(start, end, 14).forEachIndexed { index, value ->
                if (values.isEmpty() || index > 0) values += value
            }
        }
        return values.toStrokePoints()
    }

    private fun sampleSegment(start: Pair<Float, Float>, end: Pair<Float, Float>, samples: Int): List<Pair<Float, Float>> =
        (0 until samples).map { index ->
            val t = index.toFloat() / (samples - 1).coerceAtLeast(1)
            start.first + (end.first - start.first) * t to start.second + (end.second - start.second) * t
        }

    private fun jitter(points: List<StrokePoint>, random: Random, fraction: Float, close: Boolean = false): List<StrokePoint> {
        val left = points.minOf { it.x }
        val right = points.maxOf { it.x }
        val top = points.minOf { it.y }
        val bottom = points.maxOf { it.y }
        val amplitude = hypot(right - left, bottom - top) * fraction
        val output = points.mapIndexed { index, source ->
            source.copy(
                x = source.x + (random.nextFloat() * 2f - 1f) * amplitude,
                y = source.y + (random.nextFloat() * 2f - 1f) * amplitude,
                elapsedTimeMillis = index * 8L,
            )
        }.toMutableList()
        if (close && output.size > 1) output[output.lastIndex] = output.first().copy(elapsedTimeMillis = output.lastIndex * 8L)
        return output
    }

    private fun List<Pair<Float, Float>>.toStrokePoints(): List<StrokePoint> = mapIndexed { index, value -> point(value.first, value.second, index) }

    private fun point(x: Float, y: Float, index: Int): StrokePoint = StrokePoint(x, y, 0.65f, index * 8L)
    private fun randomCenter(random: Random) = (300f + random.nextFloat() * 500f) to (400f + random.nextFloat() * 900f)
    private fun randomScale(random: Random) = 60f + random.nextFloat() * 150f
    private fun randomAngle(random: Random) = random.nextFloat() * 2f * PI.toFloat()
    private fun jitterFraction(caseIndex: Int) = listOf(0.005f, 0.015f, 0.03f)[caseIndex % 3]

    private fun ShapeToolMode.recognizedType(): RecognizedShapeType = when (this) {
        ShapeToolMode.LINE -> RecognizedShapeType.LINE
        ShapeToolMode.ARROW -> RecognizedShapeType.ARROW
        ShapeToolMode.RECTANGLE -> RecognizedShapeType.RECTANGLE
        ShapeToolMode.ELLIPSE -> RecognizedShapeType.ELLIPSE
        ShapeToolMode.TRIANGLE -> RecognizedShapeType.TRIANGLE
        ShapeToolMode.PENTAGON -> RecognizedShapeType.PENTAGON
        ShapeToolMode.HEXAGON -> RecognizedShapeType.HEXAGON
        ShapeToolMode.AUTO -> error("AUTO has no fixed recognized type")
    }

    private fun covarianceAxisRatio(points: List<StrokePoint>): Float {
        val centerX = points.map { it.x }.average().toFloat()
        val centerY = points.map { it.y }.average().toFloat()
        val xx = points.map { (it.x - centerX) * (it.x - centerX) }.average().toFloat()
        val yy = points.map { (it.y - centerY) * (it.y - centerY) }.average().toFloat()
        val xy = points.map { (it.x - centerX) * (it.y - centerY) }.average().toFloat()
        val trace = xx + yy
        val root = sqrt((xx - yy) * (xx - yy) + 4f * xy * xy)
        return sqrt((trace + root) / max(0.0001f, trace - root))
    }

    private fun assertNoFailures(label: String, failures: List<String>) {
        assertTrue("$label failures=${failures.size}\n${failures.take(30).joinToString("\n")}", failures.isEmpty())
    }
}
