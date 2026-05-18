package com.lavacrafter.notes.shape

import android.graphics.RectF
import com.lavacrafter.notes.manager.StrokePoint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

enum class RecognizedShapeType {
    LINE,
    ARROW,
    DOUBLE_ARROW,
    RECTANGLE,
    SQUARE,
    CIRCLE,
    TRIANGLE,
    RIGHT_TRIANGLE,
    ISOSCELES_TRIANGLE,
    EQUILATERAL_TRIANGLE,
    PENTAGON,
    HEXAGON,
}

enum class ShapeToolMode {
    AUTO,
    LINE,
    ARROW,
    DOUBLE_ARROW,
    RECTANGLE,
    SQUARE,
    CIRCLE,
    TRIANGLE,
    RIGHT_TRIANGLE,
    ISOSCELES_TRIANGLE,
    EQUILATERAL_TRIANGLE,
    PENTAGON,
    HEXAGON,
}

data class ShapeRecognitionResult(
    val type: RecognizedShapeType,
    val points: List<StrokePoint>,
)

object ShapeRecognizer {
    private const val MIN_POINTS = 8
    private const val MIN_SIZE_PX = 18f
    private const val POLYGON_CORNER_HOLD_STEPS = 2

    fun recognize(
        points: List<StrokePoint>,
        preferredMode: ShapeToolMode = ShapeToolMode.AUTO,
    ): ShapeRecognitionResult {
        val normalized = normalize(points)
        if (normalized.isEmpty()) {
            return ShapeRecognitionResult(RecognizedShapeType.LINE, emptyList())
        }

        val bounds = boundsOf(normalized) ?: return ShapeRecognitionResult(RecognizedShapeType.LINE, normalized)
        if (preferredMode != ShapeToolMode.AUTO) {
            return generateForcedShape(normalized, bounds, preferredMode)
        }

        if (normalized.size < MIN_POINTS) {
            return generateBestEffortShape(normalized, bounds)
        }

        val width = bounds.width()
        val height = bounds.height()
        val maxDim = max(width, height)
        val minDim = min(width, height)
        if (maxDim < MIN_SIZE_PX) {
            return generateBestEffortShape(normalized, bounds)
        }

        val pathLength = pathLength(normalized)
        if (pathLength <= 0f) {
            return generateBestEffortShape(normalized, bounds)
        }

        val first = normalized.first()
        val last = normalized.last()
        val endDistance = distance(first, last)
        val closureTolerance = max(44f, max(pathLength * 0.18f, maxDim * 0.28f))
        val closed = endDistance <= closureTolerance
        val simplified = simplify(normalized, max(6f, maxDim * 0.045f)).withoutClosingDuplicate()
        val corners = simplified.cornerCandidates(maxDim)

        if (!closed) {
            recognizeArrow(normalized, bounds)?.let { return it }
            recognizeLine(normalized, pathLength, bounds)?.let { return it }
            return generateForcedShape(normalized, bounds, ShapeToolMode.LINE)
        }

        when (corners.size) {
            3 -> recognizeTriangle(corners, normalized)?.let { return it }
            4 -> recognizeRectangle(corners, normalized)?.let { return it }
            5 -> recognizeRegularPolygon(corners, normalized, 5)?.let { return it }
            6 -> recognizeRegularPolygon(corners, normalized, 6)?.let { return it }
        }
        recognizeCircle(normalized, bounds, minDim, maxDim, corners.size)?.let { return it }
        return generateBestEffortClosedShape(normalized, bounds)
    }

    private fun generateBestEffortShape(points: List<StrokePoint>, bounds: RectF): ShapeRecognitionResult {
        val closed = distance(points.first(), points.last()) <= max(40f, bounds.diagonal() * 0.22f)
        return if (closed) generateBestEffortClosedShape(points, bounds) else generateForcedShape(points, bounds, ShapeToolMode.LINE)
    }

    private fun generateBestEffortClosedShape(points: List<StrokePoint>, bounds: RectF): ShapeRecognitionResult {
        val width = bounds.width().coerceAtLeast(1f)
        val height = bounds.height().coerceAtLeast(1f)
        val ratio = min(width, height) / max(width, height)
        return if (ratio > 0.82f) {
            generateForcedShape(points, bounds, ShapeToolMode.CIRCLE)
        } else {
            generateForcedShape(points, bounds, ShapeToolMode.RECTANGLE)
        }
    }

    private fun generateForcedShape(points: List<StrokePoint>, bounds: RectF, mode: ShapeToolMode): ShapeRecognitionResult {
        val template = points.first()
        val lineStart = points.first()
        val lineEnd = furthestPointFrom(lineStart, points)
        return when (mode) {
            ShapeToolMode.AUTO -> generateBestEffortShape(points, bounds)
            ShapeToolMode.LINE -> ShapeRecognitionResult(
                RecognizedShapeType.LINE,
                linePoints(lineStart, lineEnd, samplesForLength(distance(lineStart, lineEnd)))
            )
            ShapeToolMode.ARROW -> ShapeRecognitionResult(
                RecognizedShapeType.ARROW,
                arrowPoints(lineStart, lineEnd, template, doubleEnded = false)
            )
            ShapeToolMode.DOUBLE_ARROW -> ShapeRecognitionResult(
                RecognizedShapeType.DOUBLE_ARROW,
                arrowPoints(lineStart, lineEnd, template, doubleEnded = true)
            )
            ShapeToolMode.RECTANGLE -> ShapeRecognitionResult(RecognizedShapeType.RECTANGLE, polygonPoints(rectCorners(bounds, template), template))
            ShapeToolMode.SQUARE -> ShapeRecognitionResult(RecognizedShapeType.SQUARE, polygonPoints(squareCorners(bounds, template), template))
            ShapeToolMode.CIRCLE -> ShapeRecognitionResult(
                RecognizedShapeType.CIRCLE,
                ellipsePoints(bounds.centerX(), bounds.centerY(), bounds.width() * 0.5f, bounds.height() * 0.5f, 96, template)
            )
            ShapeToolMode.TRIANGLE -> ShapeRecognitionResult(RecognizedShapeType.TRIANGLE, polygonPoints(triangleCorners(bounds, template), template))
            ShapeToolMode.RIGHT_TRIANGLE -> ShapeRecognitionResult(RecognizedShapeType.RIGHT_TRIANGLE, polygonPoints(rightTriangleCorners(bounds, template), template))
            ShapeToolMode.ISOSCELES_TRIANGLE -> ShapeRecognitionResult(RecognizedShapeType.ISOSCELES_TRIANGLE, polygonPoints(isoscelesTriangleCorners(bounds, template), template))
            ShapeToolMode.EQUILATERAL_TRIANGLE -> ShapeRecognitionResult(RecognizedShapeType.EQUILATERAL_TRIANGLE, polygonPoints(equilateralTriangleCorners(bounds, template), template))
            ShapeToolMode.PENTAGON -> ShapeRecognitionResult(RecognizedShapeType.PENTAGON, polygonPoints(regularPolygonCorners(bounds, template, 5), template))
            ShapeToolMode.HEXAGON -> ShapeRecognitionResult(RecognizedShapeType.HEXAGON, polygonPoints(regularPolygonCorners(bounds, template, 6), template))
        }
    }

    private fun recognizeLine(points: List<StrokePoint>, pathLength: Float, bounds: RectF): ShapeRecognitionResult? {
        val start = points.first()
        val end = points.last()
        val directDistance = distance(start, end)
        if (directDistance < MIN_SIZE_PX || directDistance / pathLength < 0.72f) return null
        val error = averageLineError(points, start, end)
        if (error > max(8f, directDistance * 0.08f)) return null
        return ShapeRecognitionResult(RecognizedShapeType.LINE, linePoints(start, end, samplesForLength(bounds.diagonal())))
    }

    private fun recognizeArrow(points: List<StrokePoint>, bounds: RectF): ShapeRecognitionResult? {
        val simplified = simplify(points, max(8f, bounds.diagonal() * 0.05f))
        if (simplified.size !in 4..6) return null
        val tail = simplified.first()
        val tip = simplified.maxByOrNull { distance(it, tail) } ?: return null
        val tipIndex = simplified.indexOf(tip)
        if (tipIndex <= 0 || tipIndex >= simplified.lastIndex) return null
        val beforeTip = simplified[tipIndex - 1]
        val afterTip = simplified.getOrNull(tipIndex + 1) ?: return null
        val shaftStart = tail
        val shaftEnd = tip
        val shaftAngle = atan2(shaftEnd.y - shaftStart.y, shaftEnd.x - shaftStart.x)
        val head1 = atan2(beforeTip.y - tip.y, beforeTip.x - tip.x)
        val head2 = atan2(afterTip.y - tip.y, afterTip.x - tip.x)
        val angle1 = normalizedAngleDifference(shaftAngle + PI.toFloat(), head1)
        val angle2 = normalizedAngleDifference(shaftAngle + PI.toFloat(), head2)
        if (angle1 !in 0.28f..1.35f || angle2 !in 0.28f..1.35f) return null
        return ShapeRecognitionResult(RecognizedShapeType.ARROW, arrowPoints(shaftStart, shaftEnd, points.first(), doubleEnded = false))
    }

    private fun recognizeCircle(points: List<StrokePoint>, bounds: RectF, minDim: Float, maxDim: Float, cornerCount: Int): ShapeRecognitionResult? {
        if (minDim <= 0f || minDim / maxDim < 0.78f) return null
        if (cornerCount in 3..6) return null
        val centerX = bounds.centerX()
        val centerY = bounds.centerY()
        val radii = points.map { hypot(it.x - centerX, it.y - centerY) }
        val mean = radii.average().toFloat()
        if (mean <= 0f) return null
        val variance = sqrt(radii.map { (it - mean) * (it - mean) }.average()).toFloat()
        if (variance / mean > 0.16f) return null
        val perimeter = pathLength(points)
        val expectedPerimeter = 2f * PI.toFloat() * mean
        val perimeterRatio = perimeter / expectedPerimeter.coerceAtLeast(1f)
        if (perimeterRatio !in 0.82f..1.18f) return null
        return ShapeRecognitionResult(
            RecognizedShapeType.CIRCLE,
            ellipsePoints(centerX, centerY, bounds.width() * 0.5f, bounds.height() * 0.5f, 96, points.first())
        )
    }

    private fun recognizeTriangle(corners: List<StrokePoint>, source: List<StrokePoint>): ShapeRecognitionResult? {
        val sides = polygonSideLengths(corners)
        if (sides.any { it < MIN_SIZE_PX }) return null
        if (!fitsPolygon(source, corners, 0.11f)) return null
        val sorted = sides.sorted()
        val maxSide = sorted.last()
        val isEquilateral = sorted.first() / maxSide > 0.82f
        val isIsosceles = sides.anyIndexedPair { a, b -> abs(a - b) / max(a, b) < 0.16f }
        val isRight = isRightTriangle(sorted)
        val type = when {
            isEquilateral -> RecognizedShapeType.EQUILATERAL_TRIANGLE
            isRight -> RecognizedShapeType.RIGHT_TRIANGLE
            isIsosceles -> RecognizedShapeType.ISOSCELES_TRIANGLE
            else -> RecognizedShapeType.TRIANGLE
        }
        return ShapeRecognitionResult(type, polygonPoints(corners, source.first()))
    }

    private fun recognizeRectangle(corners: List<StrokePoint>, source: List<StrokePoint>): ShapeRecognitionResult? {
        val angles = cornerAngles(corners)
        if (angles.any { abs(it - 90f) > 35f }) return null
        if (!fitsPolygon(source, corners, 0.095f)) return null
        val bounds = boundsOf(corners) ?: return null
        val ratio = min(bounds.width(), bounds.height()) / max(bounds.width(), bounds.height()).coerceAtLeast(1f)
        val type = if (ratio > 0.82f) RecognizedShapeType.SQUARE else RecognizedShapeType.RECTANGLE
        val cornersOut = if (type == RecognizedShapeType.SQUARE) squareCorners(bounds, source.first()) else rectCorners(bounds, source.first())
        return ShapeRecognitionResult(type, polygonPoints(cornersOut, source.first()))
    }

    private fun recognizeRegularPolygon(corners: List<StrokePoint>, source: List<StrokePoint>, sides: Int): ShapeRecognitionResult? {
        val lengths = polygonSideLengths(corners)
        val average = lengths.average().toFloat().coerceAtLeast(1f)
        if (lengths.any { abs(it - average) / average > 0.22f }) return null
        val expectedAngle = ((sides - 2f) * 180f) / sides
        val angles = cornerAngles(corners)
        if (angles.any { abs(it - expectedAngle) > 18f }) return null
        if (!fitsPolygon(source, corners, 0.07f)) return null
        val bounds = boundsOf(corners) ?: return null
        val generated = regularPolygonCorners(bounds, source.first(), sides)
        val type = if (sides == 5) RecognizedShapeType.PENTAGON else RecognizedShapeType.HEXAGON
        return ShapeRecognitionResult(type, polygonPoints(generated, source.first()))
    }

    private fun normalize(points: List<StrokePoint>): List<StrokePoint> {
        val result = ArrayList<StrokePoint>(points.size)
        for (point in points) {
            val last = result.lastOrNull()
            if (last == null || distance(last, point) >= 1.5f) {
                result.add(point.copy(pressure = point.pressure.coerceAtLeast(0.5f)))
            }
        }
        return result
    }

    private fun simplify(points: List<StrokePoint>, epsilon: Float): List<StrokePoint> {
        if (points.size < 3) return points
        var maxDistance = 0f
        var index = 0
        val start = points.first()
        val end = points.last()
        for (i in 1 until points.lastIndex) {
            val distance = pointLineDistance(points[i], start, end)
            if (distance > maxDistance) {
                index = i
                maxDistance = distance
            }
        }
        return if (maxDistance > epsilon) {
            simplify(points.subList(0, index + 1), epsilon).dropLast(1) + simplify(points.subList(index, points.size), epsilon)
        } else {
            listOf(start, end)
        }
    }

    private fun List<StrokePoint>.withoutClosingDuplicate(): List<StrokePoint> {
        if (size > 1 && distance(first(), last()) < 20f) return dropLast(1)
        return this
    }

    private fun List<StrokePoint>.cornerCandidates(maxDim: Float): List<StrokePoint> {
        if (size <= 6) return this
        return simplify(this + first(), max(8f, maxDim * 0.07f)).withoutClosingDuplicate()
    }

    private fun linePoints(start: StrokePoint, end: StrokePoint, samples: Int): List<StrokePoint> {
        return (0 until samples).map { index ->
            val t = index.toFloat() / (samples - 1).coerceAtLeast(1)
            interpolate(start, end, t, index)
        }
    }

    private fun polygonPoints(corners: List<StrokePoint>, template: StrokePoint): List<StrokePoint> {
        val output = ArrayList<StrokePoint>()
        val closed = corners + corners.first()
        for (i in 0 until closed.lastIndex) {
            val start = closed[i]
            val end = closed[i + 1]
            val segment = linePoints(start, end, samplesForLength(distance(start, end)))
            if (output.isNotEmpty()) output.removeAt(output.lastIndex)
            output.addAll(segment)
            repeat(POLYGON_CORNER_HOLD_STEPS) {
                output.add(end.copy(elapsedTimeMillis = output.size.toLong() * 8L))
            }
        }
        return output.mapIndexed { index, strokePoint ->
            strokePoint.copy(pressure = template.pressure.coerceAtLeast(0.5f), elapsedTimeMillis = index.toLong() * 8L)
        }
    }

    private fun arrowPoints(start: StrokePoint, end: StrokePoint, template: StrokePoint, doubleEnded: Boolean): List<StrokePoint> {
        val shaftLength = distance(start, end).coerceAtLeast(1f)
        val headLength = (shaftLength * 0.18f).coerceIn(18f, 48f)
        val headAngle = Math.toRadians(28.0)
        val shaftAngle = atan2(end.y - start.y, end.x - start.x).toDouble()
        val endLeft = point(
            x = end.x - cos(shaftAngle - headAngle).toFloat() * headLength,
            y = end.y - sin(shaftAngle - headAngle).toFloat() * headLength,
            template = template,
        )
        val endRight = point(
            x = end.x - cos(shaftAngle + headAngle).toFloat() * headLength,
            y = end.y - sin(shaftAngle + headAngle).toFloat() * headLength,
            template = template,
        )
        val points = mutableListOf<StrokePoint>()
        points += linePoints(start, end, samplesForLength(shaftLength))
        points += linePoints(end, endLeft, samplesForLength(headLength)).drop(1)
        points += linePoints(end, endRight, samplesForLength(headLength)).drop(1)
        if (doubleEnded) {
            val startLeft = point(
                x = start.x + cos(shaftAngle - headAngle).toFloat() * headLength,
                y = start.y + sin(shaftAngle - headAngle).toFloat() * headLength,
                template = template,
            )
            val startRight = point(
                x = start.x + cos(shaftAngle + headAngle).toFloat() * headLength,
                y = start.y + sin(shaftAngle + headAngle).toFloat() * headLength,
                template = template,
            )
            points += linePoints(start, startLeft, samplesForLength(headLength)).drop(1)
            points += linePoints(start, startRight, samplesForLength(headLength)).drop(1)
        }
        return points.mapIndexed { index, strokePoint ->
            strokePoint.copy(pressure = template.pressure.coerceAtLeast(0.5f), elapsedTimeMillis = index.toLong() * 8L)
        }
    }

    private fun ellipsePoints(centerX: Float, centerY: Float, radiusX: Float, radiusY: Float, samples: Int, template: StrokePoint): List<StrokePoint> {
        return (0..samples).map { index ->
            val angle = 2.0 * PI * index / samples
            point(
                x = centerX + cos(angle).toFloat() * radiusX,
                y = centerY + sin(angle).toFloat() * radiusY,
                template = template,
                elapsedTimeMillis = index.toLong() * 8L,
            )
        }
    }

    private fun rectCorners(bounds: RectF, template: StrokePoint): List<StrokePoint> {
        return listOf(
            point(bounds.left, bounds.top, template),
            point(bounds.right, bounds.top, template),
            point(bounds.right, bounds.bottom, template),
            point(bounds.left, bounds.bottom, template),
        )
    }

    private fun squareCorners(bounds: RectF, template: StrokePoint): List<StrokePoint> {
        val side = min(bounds.width(), bounds.height())
        val left = bounds.centerX() - side * 0.5f
        val top = bounds.centerY() - side * 0.5f
        val squareBounds = RectF(left, top, left + side, top + side)
        return rectCorners(squareBounds, template)
    }

    private fun triangleCorners(bounds: RectF, template: StrokePoint): List<StrokePoint> {
        return isoscelesTriangleCorners(bounds, template)
    }

    private fun rightTriangleCorners(bounds: RectF, template: StrokePoint): List<StrokePoint> {
        return listOf(
            point(bounds.left, bounds.bottom, template),
            point(bounds.left, bounds.top, template),
            point(bounds.right, bounds.bottom, template),
        )
    }

    private fun isoscelesTriangleCorners(bounds: RectF, template: StrokePoint): List<StrokePoint> {
        return listOf(
            point(bounds.centerX(), bounds.top, template),
            point(bounds.right, bounds.bottom, template),
            point(bounds.left, bounds.bottom, template),
        )
    }

    private fun equilateralTriangleCorners(bounds: RectF, template: StrokePoint): List<StrokePoint> {
        val side = min(bounds.width(), bounds.height() * 2f / sqrt(3f))
        val height = side * sqrt(3f) * 0.5f
        val centerX = bounds.centerX()
        val centerY = bounds.centerY()
        val top = centerY - height * 0.5f
        val bottom = centerY + height * 0.5f
        return listOf(
            point(centerX, top, template),
            point(centerX + side * 0.5f, bottom, template),
            point(centerX - side * 0.5f, bottom, template),
        )
    }

    private fun regularPolygonCorners(bounds: RectF, template: StrokePoint, sides: Int): List<StrokePoint> {
        val radius = min(bounds.width(), bounds.height()) * 0.5f
        val centerX = bounds.centerX()
        val centerY = bounds.centerY()
        val startAngle = -PI.toFloat() / 2f
        return (0 until sides).map { index ->
            val angle = startAngle + (2f * PI.toFloat() * index / sides)
            point(centerX + cos(angle) * radius, centerY + sin(angle) * radius, template)
        }
    }

    private fun interpolate(start: StrokePoint, end: StrokePoint, t: Float, index: Int): StrokePoint {
        return StrokePoint(
            x = start.x + (end.x - start.x) * t,
            y = start.y + (end.y - start.y) * t,
            pressure = max(start.pressure, end.pressure).coerceAtLeast(0.5f),
            elapsedTimeMillis = index.toLong() * 8L,
            tiltRadians = start.tiltRadians,
            orientationRadians = start.orientationRadians,
        )
    }

    private fun point(x: Float, y: Float, template: StrokePoint, elapsedTimeMillis: Long = 0L): StrokePoint {
        return StrokePoint(x, y, template.pressure.coerceAtLeast(0.5f), elapsedTimeMillis, template.tiltRadians, template.orientationRadians)
    }

    private fun boundsOf(points: List<StrokePoint>): RectF? {
        if (points.isEmpty()) return null
        var left = points.first().x
        var top = points.first().y
        var right = left
        var bottom = top
        for (point in points) {
            left = min(left, point.x)
            top = min(top, point.y)
            right = max(right, point.x)
            bottom = max(bottom, point.y)
        }
        return RectF(left, top, right, bottom)
    }

    private fun pathLength(points: List<StrokePoint>): Float = points.zipWithNext().sumOf { distance(it.first, it.second).toDouble() }.toFloat()

    private fun distance(a: StrokePoint, b: StrokePoint): Float = hypot(a.x - b.x, a.y - b.y)

    private fun RectF.diagonal(): Float = hypot(width(), height())

    private fun samplesForLength(length: Float): Int = (length / 12f).toInt().coerceIn(2, 96)

    private fun averageLineError(points: List<StrokePoint>, start: StrokePoint, end: StrokePoint): Float {
        return points.map { pointLineDistance(it, start, end) }.average().toFloat()
    }

    private fun pointLineDistance(point: StrokePoint, start: StrokePoint, end: StrokePoint): Float {
        val dx = end.x - start.x
        val dy = end.y - start.y
        val denominator = hypot(dx, dy)
        if (denominator == 0f) return distance(point, start)
        return abs(dy * point.x - dx * point.y + end.x * start.y - end.y * start.x) / denominator
    }

    private fun polygonSideLengths(corners: List<StrokePoint>): List<Float> {
        return corners.indices.map { index -> distance(corners[index], corners[(index + 1) % corners.size]) }
    }

    private fun fitsPolygon(points: List<StrokePoint>, corners: List<StrokePoint>, toleranceRatio: Float): Boolean {
        val bounds = boundsOf(points) ?: return false
        val tolerance = max(6f, bounds.diagonal() * toleranceRatio)
        val closed = corners + corners.first()
        val averageError = points.map { point ->
            var best = Float.MAX_VALUE
            for (index in 0 until closed.lastIndex) {
                best = min(best, pointLineDistance(point, closed[index], closed[index + 1]))
            }
            best
        }.average().toFloat()
        return averageError <= tolerance
    }

    private fun cornerAngles(corners: List<StrokePoint>): List<Float> {
        return corners.indices.map { index ->
            val previous = corners[(index - 1 + corners.size) % corners.size]
            val current = corners[index]
            val next = corners[(index + 1) % corners.size]
            angleBetween(previous, current, next)
        }
    }

    private fun angleBetween(a: StrokePoint, b: StrokePoint, c: StrokePoint): Float {
        val abx = a.x - b.x
        val aby = a.y - b.y
        val cbx = c.x - b.x
        val cby = c.y - b.y
        val dot = abx * cbx + aby * cby
        val denom = hypot(abx, aby) * hypot(cbx, cby)
        if (denom == 0f) return 0f
        return Math.toDegrees(acos((dot / denom).coerceIn(-1f, 1f)).toDouble()).toFloat()
    }

    private fun isRightTriangle(sortedSides: List<Float>): Boolean {
        val a = sortedSides[0]
        val b = sortedSides[1]
        val c = sortedSides[2]
        return abs(a * a + b * b - c * c) / (c * c).coerceAtLeast(1f) < 0.18f
    }

    private fun furthestPointFrom(anchor: StrokePoint, points: List<StrokePoint>): StrokePoint {
        return points.maxByOrNull { distance(anchor, it) } ?: anchor
    }

    private fun normalizedAngleDifference(angleA: Float, angleB: Float): Float {
        var delta = abs(angleA - angleB)
        while (delta > PI) {
            delta = abs(delta - (2f * PI.toFloat()))
        }
        return delta
    }

    private fun List<Float>.anyIndexedPair(predicate: (Float, Float) -> Boolean): Boolean {
        for (i in indices) {
            for (j in i + 1 until size) {
                if (predicate(this[i], this[j])) return true
            }
        }
        return false
    }
}
