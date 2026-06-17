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
    CIRCLE,
    TRIANGLE,
    PENTAGON,
    HEXAGON,
}

enum class ShapeToolMode {
    AUTO,
    LINE,
    ARROW,
    DOUBLE_ARROW,
    RECTANGLE,
    CIRCLE,
    TRIANGLE,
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
        return recognizeStrokes(listOf(points), preferredMode)
    }

    fun recognizeStrokes(
        strokes: List<List<StrokePoint>>,
        preferredMode: ShapeToolMode = ShapeToolMode.AUTO,
    ): ShapeRecognitionResult {
        val normalizedStrokes = strokes.map { normalize(it) }.filter { it.isNotEmpty() }
        val normalized = normalizedStrokes.flatten()
        if (normalized.isEmpty()) {
            return ShapeRecognitionResult(RecognizedShapeType.LINE, emptyList())
        }

        val bounds = boundsOf(normalized) ?: return ShapeRecognitionResult(RecognizedShapeType.LINE, normalized)
        if (preferredMode != ShapeToolMode.AUTO) {
            return generateForcedShape(normalizedStrokes, bounds, preferredMode)
        }

        val width = bounds.width()
        val height = bounds.height()
        val maxDim = max(width, height)
        val minDim = min(width, height)
        if (maxDim < MIN_SIZE_PX) {
            return generateForcedShape(normalizedStrokes, bounds, ShapeToolMode.LINE)
        }

        if (normalized.size < MIN_POINTS) {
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
        val tightSimplified = simplify(normalized, max(4f, maxDim * 0.028f)).withoutClosingDuplicate()
        val tightCorners = tightSimplified.cornerCandidates(maxDim)
        val corners = chooseClosedCorners(simplified.cornerCandidates(maxDim), tightCorners)

        val arrowCandidate = recognizeArrow(normalizedStrokes, bounds)
        if (arrowCandidate?.type == RecognizedShapeType.DOUBLE_ARROW) {
            return arrowCandidate
        }
        if (!closed) {
            arrowCandidate?.let { return it }
            recognizeLine(normalized, pathLength, bounds)?.let { return it }
            return generateForcedShape(normalizedStrokes, bounds, ShapeToolMode.LINE)
        }

        // Left and double arrows often start and end around the same head, which can look "closed"
        // even though the dominant geometry is still a shaft plus arrowhead(s).
        val arrowClosureOverrideThreshold = max(14f, min(36f, maxDim * 0.12f))
        if (endDistance >= arrowClosureOverrideThreshold) {
            arrowCandidate?.let { return it }
        }

        recognizeTriangle(tightCorners.bestTriangleCorners(normalized), normalized)?.let { return it }
        recognizeRegularPolygon(tightCorners.bestCornerCount(5), normalized, 5)?.let { return it }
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
        return if (closed) generateBestEffortClosedShape(points, bounds) else generateForcedShape(listOf(points), bounds, ShapeToolMode.LINE)
    }

    private fun generateBestEffortClosedShape(points: List<StrokePoint>, bounds: RectF): ShapeRecognitionResult {
        val width = bounds.width().coerceAtLeast(1f)
        val height = bounds.height().coerceAtLeast(1f)
        val ratio = min(width, height) / max(width, height)
        val maxDim = max(width, height)
        val corners = chooseClosedCorners(
            simplify(points, max(6f, maxDim * 0.045f)).withoutClosingDuplicate().cornerCandidates(maxDim),
            simplify(points, max(4f, maxDim * 0.028f)).withoutClosingDuplicate().cornerCandidates(maxDim)
        )
        return when (corners.size) {
            3 -> ShapeRecognitionResult(RecognizedShapeType.TRIANGLE, polygonPoints(corners, points.first()))
            4 -> if (cornerAngles(corners).all { abs(it - 90f) <= 42f }) {
                generateForcedShape(listOf(points), bounds, ShapeToolMode.RECTANGLE)
            } else {
                ShapeRecognitionResult(RecognizedShapeType.TRIANGLE, points)
            }
            5 -> generateForcedShape(listOf(points), bounds, ShapeToolMode.PENTAGON)
            6 -> generateForcedShape(listOf(points), bounds, ShapeToolMode.HEXAGON)
            else -> if (ratio > 0.76f) {
                generateForcedShape(listOf(points), bounds, ShapeToolMode.CIRCLE)
            } else {
                ShapeRecognitionResult(RecognizedShapeType.TRIANGLE, points)
            }
        }
    }

    private fun generateForcedShape(strokes: List<List<StrokePoint>>, bounds: RectF, mode: ShapeToolMode): ShapeRecognitionResult {
        val points = strokes.flatten()
        val template = points.first()
        val lineEndpoints = dominantLineEndpoints(strokes)
        val lineStart = lineEndpoints.first
        val lineEnd = lineEndpoints.second
        val arrowStart = lineStart
        val arrowEnd = lineEnd
        return when (mode) {
            ShapeToolMode.AUTO -> generateBestEffortShape(points, bounds)
            ShapeToolMode.LINE -> ShapeRecognitionResult(
                RecognizedShapeType.LINE,
                linePoints(lineStart, lineEnd, samplesForLength(distance(lineStart, lineEnd)))
            )
            ShapeToolMode.ARROW -> ShapeRecognitionResult(
                RecognizedShapeType.ARROW,
                arrowPoints(arrowStart, arrowEnd, template, doubleEnded = false)
            )
            ShapeToolMode.DOUBLE_ARROW -> ShapeRecognitionResult(
                RecognizedShapeType.DOUBLE_ARROW,
                arrowPoints(arrowStart, arrowEnd, template, doubleEnded = true)
            )
            ShapeToolMode.RECTANGLE -> ShapeRecognitionResult(RecognizedShapeType.RECTANGLE, polygonPoints(rectCorners(bounds, template), template))
            ShapeToolMode.CIRCLE -> ShapeRecognitionResult(
                RecognizedShapeType.CIRCLE,
                circlePoints(bounds, template)
            )
            ShapeToolMode.TRIANGLE -> ShapeRecognitionResult(RecognizedShapeType.TRIANGLE, polygonPoints(triangleCorners(bounds, template), template))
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

    private fun recognizeArrow(strokes: List<List<StrokePoint>>, bounds: RectF): ShapeRecognitionResult? {
        val points = strokes.flatten()
        if (strokes.size > 1) {
            recognizeMultiStrokeArrow(strokes, bounds)?.let { return it }
        }
        recognizeAxisArrow(points, bounds)?.let { return it }
        val simplified = simplify(points, max(8f, bounds.diagonal() * 0.05f)).withoutClosingDuplicate()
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
        if (minDim <= 0f || minDim / maxDim < 0.72f) return null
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
            circlePoints(bounds, points.first())
        )
    }

    private fun recognizeTriangle(corners: List<StrokePoint>, source: List<StrokePoint>): ShapeRecognitionResult? {
        if (corners.size != 3) return null
        val sides = polygonSideLengths(corners)
        if (sides.any { it < MIN_SIZE_PX }) return null
        if (!fitsPolygon(source, corners, 0.11f)) return null
        val sorted = sides.sorted()
        val maxSide = sorted.last()
        val isEquilateral = sorted.first() / maxSide > 0.80f
        val isIsosceles = sides.anyIndexedPair { a, b -> abs(a - b) / max(a, b) < 0.16f }
        val isRight = isRightTriangle(sorted)
        val outputCorners = when {
            isEquilateral -> equilateralTriangleFromCorners(corners, source.first())
            isRight -> rightTriangleFromCorners(corners, source.first())
            isIsosceles -> isoscelesTriangleFromCorners(corners, source.first())
            else -> corners
        }
        return ShapeRecognitionResult(RecognizedShapeType.TRIANGLE, polygonPoints(outputCorners, source.first()))
    }

    private fun recognizeRectangle(corners: List<StrokePoint>, source: List<StrokePoint>): ShapeRecognitionResult? {
        if (corners.size != 4) return null
        val angles = cornerAngles(corners)
        if (angles.any { abs(it - 90f) > 35f }) return null
        if (!fitsPolygon(source, corners, 0.095f)) return null
        val bounds = boundsOf(corners) ?: return null
        val ratio = min(bounds.width(), bounds.height()) / max(bounds.width(), bounds.height()).coerceAtLeast(1f)
        val cornersOut = if (ratio > 0.82f) squareCorners(bounds, source.first()) else rectCorners(bounds, source.first())
        return ShapeRecognitionResult(RecognizedShapeType.RECTANGLE, polygonPoints(cornersOut, source.first()))
    }

    private fun recognizeRegularPolygon(corners: List<StrokePoint>, source: List<StrokePoint>, sides: Int): ShapeRecognitionResult? {
        if (corners.size != sides) return null
        val lengths = polygonSideLengths(corners)
        val average = lengths.average().toFloat().coerceAtLeast(1f)
        if (lengths.any { abs(it - average) / average > 0.30f }) return null
        val expectedAngle = ((sides - 2f) * 180f) / sides
        val angles = cornerAngles(corners)
        if (angles.any { abs(it - expectedAngle) > 28f }) return null
        if (!fitsPolygon(source, corners, 0.11f)) return null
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

    private fun chooseClosedCorners(primary: List<StrokePoint>, tighter: List<StrokePoint>): List<StrokePoint> {
        return when {
            primary.size in 3..6 -> primary
            tighter.size in 3..6 -> tighter
            else -> primary
        }
    }

    private fun List<StrokePoint>.bestCornerCount(count: Int): List<StrokePoint> {
        if (size == count) return this
        if (size < count || size < 3) return this
        return simplify(this + first(), max(1f, (boundsOf(this)?.diagonal() ?: 1f) * 0.02f))
            .withoutClosingDuplicate()
            .let { if (it.size == count) it else this }
    }

    private fun List<StrokePoint>.bestTriangleCorners(source: List<StrokePoint>): List<StrokePoint> {
        if (size == 3) return this
        if (size !in 4..6) return this
        var bestCorners: List<StrokePoint> = this
        var bestError = Float.MAX_VALUE
        for (a in indices) {
            for (b in a + 1 until size) {
                for (c in b + 1 until size) {
                    val candidate = listOf(this[a], this[b], this[c])
                    val error = polygonFitError(source, candidate)
                    if (error < bestError) {
                        bestError = error
                        bestCorners = candidate
                    }
                }
            }
        }
        val bounds = boundsOf(source) ?: return this
        return if (bestError <= max(8f, bounds.diagonal() * 0.14f)) bestCorners else this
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

    private data class ArrowHead(
        val tip: StrokePoint,
        val baseLeft: StrokePoint,
        val baseRight: StrokePoint,
    )

    private data class AxisSample(
        val point: StrokePoint,
        val projection: Float,
        val lateral: Float,
    )

    private data class AxisArrowHeadEvidence(
        val tip: StrokePoint,
    )

    private fun dominantLineEndpoints(strokes: List<List<StrokePoint>>): Pair<StrokePoint, StrokePoint> {
        val longestStroke = strokes.maxByOrNull { pathLength(it) } ?: strokes.flatten()
        val start = longestStroke.firstOrNull() ?: strokes.flatten().first()
        val end = longestStroke.lastOrNull() ?: furthestPointFrom(start, strokes.flatten())
        return if (distance(start, end) >= MIN_SIZE_PX) {
            start to end
        } else {
            start to furthestPointFrom(start, strokes.flatten())
        }
    }

    private fun recognizeMultiStrokeArrow(strokes: List<List<StrokePoint>>, bounds: RectF): ShapeRecognitionResult? {
        val usableStrokes = strokes.filter { it.size >= 2 }
        if (usableStrokes.size < 2) return null
        val shaftStroke = usableStrokes.maxByOrNull { distance(it.first(), it.last()) } ?: return null
        val shaftStart = shaftStroke.first()
        val shaftEnd = shaftStroke.last()
        val shaftLength = distance(shaftStart, shaftEnd)
        if (shaftLength < MIN_SIZE_PX) return null

        val nearThreshold = max(24f, min(bounds.diagonal() * 0.18f, shaftLength * 0.24f))
        val headStrokes = usableStrokes.filter { it !== shaftStroke }
        val headAtStart = headStrokes.count { strokeTouchesTip(it, shaftStart, nearThreshold) } >= 1
        val headAtEnd = headStrokes.count { strokeTouchesTip(it, shaftEnd, nearThreshold) } >= 1
        if (!headAtStart && !headAtEnd) return null

        return when {
            headAtStart && headAtEnd -> ShapeRecognitionResult(
                RecognizedShapeType.DOUBLE_ARROW,
                arrowPoints(shaftStart, shaftEnd, strokes.flatten().first(), doubleEnded = true)
            )
            headAtStart -> ShapeRecognitionResult(
                RecognizedShapeType.ARROW,
                arrowPoints(shaftEnd, shaftStart, strokes.flatten().first(), doubleEnded = false)
            )
            else -> ShapeRecognitionResult(
                RecognizedShapeType.ARROW,
                arrowPoints(shaftStart, shaftEnd, strokes.flatten().first(), doubleEnded = false)
            )
        }
    }

    private fun strokeTouchesTip(stroke: List<StrokePoint>, tip: StrokePoint, threshold: Float): Boolean {
        return stroke.any { distance(it, tip) <= threshold }
    }

    private fun recognizeAxisArrow(points: List<StrokePoint>, bounds: RectF): ShapeRecognitionResult? {
        val axis = principalAxis(points) ?: return null
        val template = points.first()
        val centerX = points.sumOf { it.x.toDouble() }.toFloat() / points.size
        val centerY = points.sumOf { it.y.toDouble() }.toFloat() / points.size
        val axisX = axis.first
        val axisY = axis.second
        val perpX = -axisY
        val perpY = axisX
        val samples = points.map { point ->
            val dx = point.x - centerX
            val dy = point.y - centerY
            AxisSample(
                point = point,
                projection = dx * axisX + dy * axisY,
                lateral = dx * perpX + dy * perpY,
            )
        }

        val minProjection = samples.minOfOrNull { it.projection } ?: return null
        val maxProjection = samples.maxOfOrNull { it.projection } ?: return null
        val shaftLength = maxProjection - minProjection
        if (shaftLength < MIN_SIZE_PX) return null

        val headBand = (shaftLength * 0.22f).coerceIn(18f, 56f)
        val wingThreshold = max(8f, min(bounds.width(), bounds.height()).coerceAtLeast(shaftLength * 0.12f) * 0.22f)
        val shaftSamples = samples.filter { sample ->
            sample.projection >= minProjection + headBand * 0.7f && sample.projection <= maxProjection - headBand * 0.7f
        }
        if (shaftSamples.size < 4) return null
        if (shaftSamples.map { abs(it.lateral) }.average().toFloat() > max(10f, shaftLength * 0.045f)) return null

        val headAtStart = axisArrowHeadEvidence(
            samples = samples,
            centerX = centerX,
            centerY = centerY,
            axisX = axisX,
            axisY = axisY,
            extremeProjection = minProjection,
            headBand = headBand,
            wingThreshold = wingThreshold,
            template = template,
            useMinProjection = true,
        )
        val headAtEnd = axisArrowHeadEvidence(
            samples = samples,
            centerX = centerX,
            centerY = centerY,
            axisX = axisX,
            axisY = axisY,
            extremeProjection = maxProjection,
            headBand = headBand,
            wingThreshold = wingThreshold,
            template = template,
            useMinProjection = false,
        )
        if (headAtStart == null && headAtEnd == null) return null

        val shaftStart = axisProjectedPoint(centerX, centerY, axisX, axisY, minProjection, template)
        val shaftEnd = axisProjectedPoint(centerX, centerY, axisX, axisY, maxProjection, template)
        return when {
            headAtStart != null && headAtEnd != null -> ShapeRecognitionResult(
                RecognizedShapeType.DOUBLE_ARROW,
                arrowPoints(headAtStart.tip, headAtEnd.tip, template, doubleEnded = true)
            )
            headAtStart != null -> ShapeRecognitionResult(
                RecognizedShapeType.ARROW,
                arrowPoints(shaftEnd, headAtStart.tip, template, doubleEnded = false)
            )
            else -> ShapeRecognitionResult(
                RecognizedShapeType.ARROW,
                arrowPoints(shaftStart, headAtEnd!!.tip, template, doubleEnded = false)
            )
        }
    }

    private fun axisArrowHeadEvidence(
        samples: List<AxisSample>,
        centerX: Float,
        centerY: Float,
        axisX: Float,
        axisY: Float,
        extremeProjection: Float,
        headBand: Float,
        wingThreshold: Float,
        template: StrokePoint,
        useMinProjection: Boolean,
    ): AxisArrowHeadEvidence? {
        val headSamples = samples.filter { sample ->
            if (useMinProjection) {
                sample.projection <= extremeProjection + headBand
            } else {
                sample.projection >= extremeProjection - headBand
            }
        }
        if (headSamples.size < 4) return null

        val maxLateral = headSamples.maxOfOrNull { it.lateral } ?: return null
        val minLateral = headSamples.minOfOrNull { it.lateral } ?: return null
        if (maxLateral < wingThreshold || minLateral > -wingThreshold) return null

        val centerlineCandidates = headSamples.filter { abs(it.lateral) <= wingThreshold * 0.9f }
        val tipProjection = when {
            centerlineCandidates.isNotEmpty() && useMinProjection -> centerlineCandidates.minOf { it.projection }
            centerlineCandidates.isNotEmpty() -> centerlineCandidates.maxOf { it.projection }
            else -> extremeProjection
        }
        val wingSamples = headSamples.count { abs(it.lateral) >= wingThreshold * 0.65f }
        if (wingSamples < 2) return null

        return AxisArrowHeadEvidence(
            tip = axisProjectedPoint(centerX, centerY, axisX, axisY, tipProjection, template)
        )
    }

    private fun axisProjectedPoint(
        centerX: Float,
        centerY: Float,
        axisX: Float,
        axisY: Float,
        projection: Float,
        template: StrokePoint,
    ): StrokePoint {
        return point(centerX + axisX * projection, centerY + axisY * projection, template)
    }

    private fun principalAxis(points: List<StrokePoint>): Pair<Float, Float>? {
        if (points.size < 2) return null
        val centerX = points.sumOf { it.x.toDouble() }.toFloat() / points.size
        val centerY = points.sumOf { it.y.toDouble() }.toFloat() / points.size
        var covarianceXX = 0f
        var covarianceYY = 0f
        var covarianceXY = 0f
        for (point in points) {
            val dx = point.x - centerX
            val dy = point.y - centerY
            covarianceXX += dx * dx
            covarianceYY += dy * dy
            covarianceXY += dx * dy
        }
        if (covarianceXX == 0f && covarianceYY == 0f) return null
        val angle = 0.5 * atan2((2f * covarianceXY).toDouble(), (covarianceXX - covarianceYY).toDouble())
        return cos(angle).toFloat() to sin(angle).toFloat()
    }

    private fun arrowHead(tip: StrokePoint, shaftAngle: Double, headLength: Float, headAngle: Double, template: StrokePoint): ArrowHead {
        val left = point(
            x = tip.x - cos(shaftAngle - headAngle).toFloat() * headLength,
            y = tip.y - sin(shaftAngle - headAngle).toFloat() * headLength,
            template = template,
        )
        val right = point(
            x = tip.x - cos(shaftAngle + headAngle).toFloat() * headLength,
            y = tip.y - sin(shaftAngle + headAngle).toFloat() * headLength,
            template = template,
        )
        return ArrowHead(tip = tip, baseLeft = left, baseRight = right)
    }

    private fun openArrowHeadPoints(head: ArrowHead, template: StrokePoint, tipAtStart: Boolean): List<StrokePoint> {
        val points = mutableListOf<StrokePoint>()
        val wing1 = head.baseLeft
        val wing2 = head.baseRight
        if (tipAtStart) {
            points += head.tip
            points += linePoints(head.tip, wing1, samplesForLength(distance(head.tip, wing1))).drop(1)
            points += linePoints(wing1, head.tip, samplesForLength(distance(head.tip, wing1))).drop(1)
            points += linePoints(head.tip, wing2, samplesForLength(distance(head.tip, wing2))).drop(1)
        } else {
            points += wing1
            points += linePoints(wing1, head.tip, samplesForLength(distance(head.tip, wing1))).drop(1)
            points += linePoints(head.tip, wing2, samplesForLength(distance(head.tip, wing2))).drop(1)
            points += linePoints(wing2, head.tip, samplesForLength(distance(head.tip, wing2))).drop(1)
        }

        return points.mapIndexed { index, strokePoint ->
            strokePoint.copy(pressure = template.pressure.coerceAtLeast(0.5f), elapsedTimeMillis = index.toLong() * 8L)
        }
    }

    private fun arrowPoints(start: StrokePoint, end: StrokePoint, template: StrokePoint, doubleEnded: Boolean): List<StrokePoint> {
        val shaftLength = distance(start, end).coerceAtLeast(1f)
        val headAngle = Math.toRadians(30.0)
        val shaftAngle = atan2(end.y - start.y, end.x - start.x).toDouble()
        val baseHeadLength = (shaftLength * 0.18f).coerceIn(18f, 48f)
        val maxHeadLength = shaftLength * if (doubleEnded) 0.35f else 0.45f
        val headLength = min(baseHeadLength, maxHeadLength)

        val endHead = arrowHead(tip = end, shaftAngle = shaftAngle, headLength = headLength, headAngle = headAngle, template = template)
        val startHead = if (doubleEnded) {
            arrowHead(tip = start, shaftAngle = shaftAngle + PI, headLength = headLength, headAngle = headAngle, template = template)
        } else {
            null
        }

        val points = mutableListOf<StrokePoint>()

        if (startHead != null) {
            points += openArrowHeadPoints(startHead, template, tipAtStart = false)
            points += linePoints(startHead.tip, endHead.tip, samplesForLength(distance(startHead.tip, endHead.tip))).drop(1)
        } else {
            points += linePoints(start, endHead.tip, samplesForLength(distance(start, endHead.tip)))
        }

        points += openArrowHeadPoints(endHead, template, tipAtStart = true).drop(1)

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

    private fun circlePoints(bounds: RectF, template: StrokePoint): List<StrokePoint> {
        val radius = min(bounds.width(), bounds.height()) * 0.5f
        return ellipsePoints(bounds.centerX(), bounds.centerY(), radius, radius, 96, template)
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

    private fun equilateralTriangleFromCorners(corners: List<StrokePoint>, template: StrokePoint): List<StrokePoint> {
        if (corners.size != 3) return corners
        val centerX = corners.map { it.x }.average().toFloat()
        val centerY = corners.map { it.y }.average().toFloat()
        val radius = corners.map { hypot(it.x - centerX, it.y - centerY) }.average().toFloat().coerceAtLeast(1f)
        val startAngle = atan2(corners.first().y - centerY, corners.first().x - centerX)
        return (0 until 3).map { index ->
            val angle = startAngle + 2f * PI.toFloat() * index / 3f
            point(centerX + cos(angle) * radius, centerY + sin(angle) * radius, template)
        }
    }

    private fun isoscelesTriangleFromCorners(corners: List<StrokePoint>, template: StrokePoint): List<StrokePoint> {
        if (corners.size != 3) return corners
        val sides = polygonSideLengths(corners)
        val apexIndex = when {
            abs(sides[0] - sides[2]) / max(sides[0], sides[2]).coerceAtLeast(1f) < 0.16f -> 0
            abs(sides[0] - sides[1]) / max(sides[0], sides[1]).coerceAtLeast(1f) < 0.16f -> 1
            else -> 2
        }
        val apex = corners[apexIndex]
        val baseA = corners[(apexIndex + 1) % 3]
        val baseB = corners[(apexIndex + 2) % 3]
        val baseMidX = (baseA.x + baseB.x) * 0.5f
        val baseMidY = (baseA.y + baseB.y) * 0.5f
        val axisX = baseMidX - apex.x
        val axisY = baseMidY - apex.y
        val axisLength = hypot(axisX, axisY).coerceAtLeast(1f)
        val perpX = -axisY / axisLength
        val perpY = axisX / axisLength
        val halfBase = distance(baseA, baseB) * 0.5f
        val left = point(baseMidX + perpX * halfBase, baseMidY + perpY * halfBase, template)
        val right = point(baseMidX - perpX * halfBase, baseMidY - perpY * halfBase, template)
        return listOf(apex, left, right)
    }

    private fun rightTriangleFromCorners(corners: List<StrokePoint>, template: StrokePoint): List<StrokePoint> {
        if (corners.size != 3) return corners
        val rightIndex = cornerAngles(corners).withIndex().minByOrNull { abs(it.value - 90f) }?.index ?: return corners
        val right = corners[rightIndex]
        val previous = corners[(rightIndex - 1 + 3) % 3]
        val next = corners[(rightIndex + 1) % 3]
        val vx = previous.x - right.x
        val vy = previous.y - right.y
        val vLength = hypot(vx, vy).coerceAtLeast(1f)
        val nextLength = distance(right, next)
        val cross = vx * (next.y - right.y) - vy * (next.x - right.x)
        val sign = if (cross >= 0f) 1f else -1f
        val perpX = -vy / vLength * sign
        val perpY = vx / vLength * sign
        val snappedNext = point(right.x + perpX * nextLength, right.y + perpY * nextLength, template)
        return listOf(previous, right, snappedNext)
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
        return polygonFitError(points, corners) <= tolerance
    }

    private fun polygonFitError(points: List<StrokePoint>, corners: List<StrokePoint>): Float {
        if (points.isEmpty() || corners.size < 2) return Float.MAX_VALUE
        val closed = corners + corners.first()
        return points.map { point ->
            var best = Float.MAX_VALUE
            for (index in 0 until closed.lastIndex) {
                best = min(best, pointLineDistance(point, closed[index], closed[index + 1]))
            }
            best
        }.average().toFloat()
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
        if (sortedSides.size < 3) return false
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
