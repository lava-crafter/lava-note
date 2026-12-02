// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.shape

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
    RECTANGLE,
    ELLIPSE,
    TRIANGLE,
    PENTAGON,
    HEXAGON,
}

enum class ShapeToolMode {
    AUTO,
    LINE,
    ARROW,
    RECTANGLE,
    ELLIPSE,
    TRIANGLE,
    PENTAGON,
    HEXAGON,
}

enum class TriangleSubtype {
    GENERAL,
    EQUILATERAL,
    RIGHT_30_60_90,
    RIGHT_ISOSCELES,
}

data class ShapeRecognitionOptions(
    val mode: ShapeToolMode = ShapeToolMode.AUTO,
    val regularShapeEnabled: Boolean = false,
)

data class ShapeRecognitionMetrics(
    val normalizedResidual: Float = 1f,
    val closureRatio: Float = 1f,
    val cornerCount: Int = 0,
    val regularityError: Float = 1f,
)

sealed interface ShapeRecognitionOutcome {
    data class Accepted(
        val type: RecognizedShapeType,
        val points: List<StrokePoint>,
        val confidence: Float,
        val metrics: ShapeRecognitionMetrics,
        val triangleSubtype: TriangleSubtype? = null,
    ) : ShapeRecognitionOutcome

    data class Rejected(
        val reason: String,
        val metrics: ShapeRecognitionMetrics = ShapeRecognitionMetrics(),
    ) : ShapeRecognitionOutcome
}

/** Pure, bounded geometry recognizer. It never silently substitutes another shape on failure. */
object ShapeRecognizer {
    private const val MAX_INPUT_POINTS = 128
    private const val MIN_POINTS = 5
    private const val AUTO_MIN_CONFIDENCE = 0.72f
    private const val AUTO_MIN_MARGIN = 0.04f

    private data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width get() = right - left
        val height get() = bottom - top
        val diagonal get() = hypot(width, height)
        val centerX get() = (left + right) * 0.5f
        val centerY get() = (top + bottom) * 0.5f
    }

    private data class Candidate(
        val type: RecognizedShapeType,
        val points: List<StrokePoint>,
        val confidence: Float,
        val metrics: ShapeRecognitionMetrics,
        val triangleSubtype: TriangleSubtype? = null,
    )

    fun recognize(
        points: List<StrokePoint>,
        options: ShapeRecognitionOptions = ShapeRecognitionOptions(),
    ): ShapeRecognitionOutcome = recognizeStrokes(listOf(points), options)

    fun recognizeStrokes(
        strokes: List<List<StrokePoint>>,
        options: ShapeRecognitionOptions = ShapeRecognitionOptions(),
    ): ShapeRecognitionOutcome {
        val normalizedStrokes = preprocess(strokes)
        val points = normalizedStrokes.flatten()
        val requiredPoints = when (options.mode) {
            ShapeToolMode.LINE, ShapeToolMode.AUTO -> 2
            ShapeToolMode.ARROW -> 4
            else -> MIN_POINTS
        }
        if (points.size < requiredPoints) return ShapeRecognitionOutcome.Rejected("too-few-points")
        val bounds = boundsOf(points) ?: return ShapeRecognitionOutcome.Rejected("empty")
        if (bounds.diagonal <= 1f) return ShapeRecognitionOutcome.Rejected("too-small")

        val candidates = if (options.mode == ShapeToolMode.AUTO) {
            buildList {
                val closed = isClosed(points, bounds)
                val arrow = if (closed) null else arrowCandidate(normalizedStrokes, bounds)
                if (arrow != null) {
                    add(arrow)
                } else {
                    lineCandidate(points, bounds)?.let(::add)
                }
                if (closed) {
                    (3..6).forEach { sides -> polygonCandidate(points, bounds, sides, options)?.let(::add) }
                }
                ellipseCandidate(points, bounds, options)?.let(::add)
            }
        } else {
            listOfNotNull(
                when (options.mode) {
                    ShapeToolMode.AUTO -> null
                    ShapeToolMode.LINE -> lineCandidate(points, bounds)
                    ShapeToolMode.ARROW -> arrowCandidate(normalizedStrokes, bounds)
                    ShapeToolMode.RECTANGLE -> polygonCandidate(points, bounds, 4, options)
                    ShapeToolMode.ELLIPSE -> ellipseCandidate(points, bounds, options)
                    ShapeToolMode.TRIANGLE -> polygonCandidate(points, bounds, 3, options)
                    ShapeToolMode.PENTAGON -> polygonCandidate(points, bounds, 5, options)
                    ShapeToolMode.HEXAGON -> polygonCandidate(points, bounds, 6, options)
                }
            )
        }

        if (candidates.isEmpty()) {
            val rejectionReason = if (
                options.mode == ShapeToolMode.TRIANGLE && options.regularShapeEnabled
            ) {
                "no-supported-regular-triangle-template"
            } else {
                "no-valid-${options.mode.name.lowercase()}-candidate"
            }
            return ShapeRecognitionOutcome.Rejected(
                reason = rejectionReason,
                metrics = ShapeRecognitionMetrics(closureRatio = closureRatio(points, bounds)),
            )
        }
        val ranked = candidates.sortedByDescending { it.confidence }
        val best = ranked.first()
        if (options.mode == ShapeToolMode.AUTO) {
            val runnerUp = ranked.getOrNull(1)?.confidence ?: 0f
            val topologyIsDecisive = best.type in setOf(
                RecognizedShapeType.TRIANGLE,
                RecognizedShapeType.RECTANGLE,
                RecognizedShapeType.PENTAGON,
                RecognizedShapeType.HEXAGON,
            ) && best.metrics.cornerCount in 3..6 && best.metrics.normalizedResidual <= 0.05f
            if (best.confidence < AUTO_MIN_CONFIDENCE ||
                (!topologyIsDecisive && best.confidence - runnerUp < AUTO_MIN_MARGIN)
            ) {
                return ShapeRecognitionOutcome.Rejected("ambiguous", best.metrics)
            }
        }
        return ShapeRecognitionOutcome.Accepted(
            type = best.type,
            points = best.points,
            confidence = best.confidence,
            metrics = best.metrics,
            triangleSubtype = best.triangleSubtype,
        )
    }

    fun isClearlyClosed(points: List<StrokePoint>): Boolean {
        val sampled = preprocess(listOf(points)).firstOrNull().orEmpty()
        val bounds = boundsOf(sampled) ?: return false
        return sampled.size >= MIN_POINTS && isClosed(sampled, bounds)
    }

    private fun preprocess(strokes: List<List<StrokePoint>>): List<List<StrokePoint>> {
        val cleaned = strokes.mapNotNull { stroke ->
            val out = ArrayList<StrokePoint>(min(stroke.size, MAX_INPUT_POINTS))
            stroke.forEach { point ->
                if (out.lastOrNull()?.let { distance(it, point) >= 1f } != false) out += point
            }
            out.takeIf { it.size >= 2 }
        }
        val total = cleaned.sumOf { it.size }
        if (total <= MAX_INPUT_POINTS) return cleaned
        return cleaned.map { stroke ->
            val allocation = max(2, (MAX_INPUT_POINTS.toFloat() * stroke.size / total).toInt())
            resampleByArcLength(stroke, allocation)
        }
    }

    private fun resampleByArcLength(points: List<StrokePoint>, count: Int): List<StrokePoint> {
        if (points.size <= count) return points
        val cumulative = FloatArray(points.size)
        for (i in 1 until points.size) cumulative[i] = cumulative[i - 1] + distance(points[i - 1], points[i])
        val total = cumulative.last()
        if (total <= 0f) return listOf(points.first(), points.last())
        val result = ArrayList<StrokePoint>(count)
        var segment = 1
        repeat(count) { index ->
            val target = total * index / (count - 1).coerceAtLeast(1)
            while (segment < cumulative.lastIndex && cumulative[segment] < target) segment++
            val startDistance = cumulative[segment - 1]
            val span = (cumulative[segment] - startDistance).coerceAtLeast(0.0001f)
            result += interpolate(points[segment - 1], points[segment], (target - startDistance) / span)
        }
        return result
    }

    private fun lineCandidate(points: List<StrokePoint>, bounds: Bounds): Candidate? {
        if (isClosed(points, bounds)) return null
        val axis = principalAxis(points)
        val center = centroid(points)
        val projections = points.map { projection(it, center.first, center.second, axis.first, axis.second) }
        val minProjection = projections.min()
        val maxProjection = projections.max()
        val length = maxProjection - minProjection
        if (length < bounds.diagonal * 0.45f) return null
        val rms = sqrt(points.map { p ->
            val lateral = projection(p, center.first, center.second, -axis.second, axis.first)
            lateral * lateral
        }.average()).toFloat() / bounds.diagonal
        var forward = 0f
        var backward = 0f
        projections.zipWithNext().forEach { (a, b) ->
            val delta = b - a
            if (delta >= 0f) forward += delta else backward -= delta
        }
        val monotonicity = max(forward, backward) / (forward + backward).coerceAtLeast(1f)
        if (rms > 0.08f || monotonicity < 0.62f) return null
        val start = point(center.first + axis.first * minProjection, center.second + axis.second * minProjection, points.first())
        val end = point(center.first + axis.first * maxProjection, center.second + axis.second * maxProjection, points.first())
        val confidence = (0.98f - rms * 2.5f - (1f - monotonicity) * 0.18f).coerceIn(0f, 1f)
        return Candidate(
            RecognizedShapeType.LINE,
            linePoints(start, end),
            confidence,
            ShapeRecognitionMetrics(normalizedResidual = rms, closureRatio = closureRatio(points, bounds)),
        )
    }

    private fun arrowCandidate(strokes: List<List<StrokePoint>>, bounds: Bounds): Candidate? {
        if (strokes.size > 1) return multiStrokeArrowCandidate(strokes, bounds)
        val points = strokes.singleOrNull() ?: return null
        val simplified = simplifyOpen(points, bounds.diagonal * 0.035f)
        if (simplified.size !in 4..7) return null
        val tail = simplified.first()
        val tipIndex = (1 until simplified.size).maxByOrNull { distance(tail, simplified[it]) } ?: return null
        val tip = simplified[tipIndex]
        val shaftX = tip.x - tail.x
        val shaftY = tip.y - tail.y
        val wingCandidates = simplified.drop(1).filter { candidate ->
            val ratio = distance(candidate, tip) / distance(tail, tip).coerceAtLeast(1f)
            ratio in 0.08f..0.55f && dot(candidate.x - tip.x, candidate.y - tip.y, shaftX, shaftY) < 0f
        }
        val wingA = wingCandidates.maxByOrNull { signedSide(it, tail, tip) } ?: return null
        val wingB = wingCandidates.minByOrNull { signedSide(it, tail, tip) } ?: return null
        if (wingA === wingB) return null
        return buildArrowCandidate(tail, tip, wingA, wingB, points.first(), bounds)
    }

    private fun multiStrokeArrowCandidate(strokes: List<List<StrokePoint>>, bounds: Bounds): Candidate? {
        if (strokes.size !in 2..3) return null
        val shaft = strokes.maxByOrNull { distance(it.first(), it.last()) } ?: return null
        var tail = shaft.first()
        var tip = shaft.last()
        val otherPoints = strokes.filter { it !== shaft }.flatten()
        if (otherPoints.isEmpty()) return null
        val nearStart = otherPoints.count { distance(it, tail) < bounds.diagonal * 0.25f }
        val nearEnd = otherPoints.count { distance(it, tip) < bounds.diagonal * 0.25f }
        if (nearStart > nearEnd) {
            val swap = tail
            tail = tip
            tip = swap
        }
        val wings = otherPoints.filter { distance(it, tip) > bounds.diagonal * 0.04f }
            .sortedBy { distance(it, tip) }
        if (wings.size < 2) return null
        val wingA = wings.maxByOrNull { signedSide(it, tail, tip) } ?: return null
        val wingB = wings.minByOrNull { signedSide(it, tail, tip) } ?: return null
        return buildArrowCandidate(tail, tip, wingA, wingB, shaft.first(), bounds)
    }

    private fun buildArrowCandidate(
        tail: StrokePoint,
        tip: StrokePoint,
        wingA: StrokePoint,
        wingB: StrokePoint,
        template: StrokePoint,
        bounds: Bounds,
    ): Candidate? {
        val shaftLength = distance(tail, tip)
        if (shaftLength < bounds.diagonal * 0.45f) return null
        val aLength = distance(tip, wingA)
        val bLength = distance(tip, wingB)
        if (aLength / shaftLength !in 0.08f..0.55f || bLength / shaftLength !in 0.08f..0.55f) return null
        val sideA = signedSide(wingA, tail, tip)
        val sideB = signedSide(wingB, tail, tip)
        if (sideA * sideB >= 0f) return null
        val backwardA = dot(wingA.x - tip.x, wingA.y - tip.y, tip.x - tail.x, tip.y - tail.y)
        val backwardB = dot(wingB.x - tip.x, wingB.y - tip.y, tip.x - tail.x, tip.y - tail.y)
        if (backwardA >= 0f || backwardB >= 0f) return null
        val balance = abs(aLength - bLength) / max(aLength, bLength)
        val output = arrowPoints(tail, tip, wingA, wingB, template)
        return Candidate(
            RecognizedShapeType.ARROW,
            output,
            (0.94f - balance * 0.18f).coerceIn(0f, 1f),
            ShapeRecognitionMetrics(normalizedResidual = balance * 0.1f, closureRatio = 1f),
        )
    }

    private fun polygonCandidate(
        points: List<StrokePoint>,
        bounds: Bounds,
        sides: Int,
        options: ShapeRecognitionOptions,
    ): Candidate? {
        if (!isClosed(points, bounds)) return null
        val corners = bestPolygonCorners(points, bounds, sides) ?: return null
        if (!isConvex(corners) || abs(polygonArea(corners)) < bounds.width * bounds.height * 0.08f) return null
        val residual = polygonFitRms(points, corners) / bounds.diagonal
        val maximumResidual = polygonFitMax(points, corners) / bounds.diagonal
        if (residual > 0.10f || maximumResidual > 0.14f) return null
        val closure = closureRatio(points, bounds)
        return when (sides) {
            3 -> triangleCandidate(points, corners, residual + maximumResidual * 0.18f, closure, options)
            4 -> rectangleCandidate(points, corners, residual + maximumResidual * 0.18f, closure, options)
            5, 6 -> regularPolygonCandidate(points, corners, residual + maximumResidual * 0.18f, closure, sides, options.mode == ShapeToolMode.AUTO)
            else -> null
        }
    }

    private fun triangleCandidate(
        source: List<StrokePoint>,
        corners: List<StrokePoint>,
        residual: Float,
        closure: Float,
        options: ShapeRecognitionOptions,
    ): Candidate? {
        val match = if (options.regularShapeEnabled) triangleTemplateMatch(corners) else null
        // In regular mode a general triangle is not a valid fallback. Accepting the original
        // corners here made the switch appear ineffective and silently violated the selected
        // constraint. A regular triangle must match exactly one supported template or reject.
        if (options.regularShapeEnabled && match == null) return null

        val subtype = match?.first ?: TriangleSubtype.GENERAL
        val outputCorners = match?.let { snapTriangleToTemplate(corners, it.second, source.first()) } ?: corners
        val regularityError = match?.third ?: 0f
        val confidence = (0.95f - residual * 2.2f).coerceIn(0f, 1f)
        return Candidate(
            RecognizedShapeType.TRIANGLE,
            polygonPoints(outputCorners, source.first()),
            confidence,
            ShapeRecognitionMetrics(residual, closure, 3, regularityError),
            subtype,
        )
    }

    private fun rectangleCandidate(
        source: List<StrokePoint>,
        corners: List<StrokePoint>,
        residual: Float,
        closure: Float,
        options: ShapeRecognitionOptions,
    ): Candidate? {
        val angleErrors = cornerAngles(corners).map { abs(it - 90f) }
        val maxAngleError = angleErrors.max()
        if (maxAngleError > 30f) return null
        val theta = rectangleAxisAngle(corners)
        val center = centroid(source)
        val u = cos(theta) to sin(theta)
        val v = -u.second to u.first
        val projectedU = source.map { projection(it, center.first, center.second, u.first, u.second) }
        val projectedV = source.map { projection(it, center.first, center.second, v.first, v.second) }
        var halfWidth = (projectedU.max() - projectedU.min()) * 0.5f
        var halfHeight = (projectedV.max() - projectedV.min()) * 0.5f
        if (min(halfWidth, halfHeight) < boundsOf(source)!!.diagonal * 0.06f) return null
        if (options.regularShapeEnabled) {
            val halfSide = (halfWidth + halfHeight) * 0.5f
            halfWidth = halfSide
            halfHeight = halfSide
        }
        val fitted = orientedRectangleCorners(center, u, v, halfWidth, halfHeight, source.first(), polygonArea(corners) >= 0f)
        val regularity = maxAngleError / 90f
        return Candidate(
            RecognizedShapeType.RECTANGLE,
            polygonPoints(fitted, source.first()),
            (0.95f - residual * 2f - regularity * 0.18f).coerceIn(0f, 1f),
            ShapeRecognitionMetrics(residual, closure, 4, regularity),
        )
    }

    private fun ellipseCandidate(points: List<StrokePoint>, bounds: Bounds, options: ShapeRecognitionOptions): Candidate? {
        if (!isClosed(points, bounds)) return null
        val cornerCount = closedCornerCandidates(points, bounds.diagonal * 0.035f).size
        if (cornerCount in 3..6) return null
        val center = centroid(points)
        val axis = principalAxis(points)
        val perpendicular = -axis.second to axis.first
        val along = points.map { projection(it, center.first, center.second, axis.first, axis.second) }
        val across = points.map { projection(it, center.first, center.second, perpendicular.first, perpendicular.second) }
        var radiusA = sqrt(2f * along.map { it * it }.average().toFloat())
        var radiusB = sqrt(2f * across.map { it * it }.average().toFloat())
        if (radiusA < radiusB) {
            val swap = radiusA
            radiusA = radiusB
            radiusB = swap
        }
        if (radiusB / radiusA < 0.14f) return null
        val radialErrors = points.map { p ->
            val x = projection(p, center.first, center.second, axis.first, axis.second) / radiusA.coerceAtLeast(1f)
            val y = projection(p, center.first, center.second, perpendicular.first, perpendicular.second) / radiusB.coerceAtLeast(1f)
            abs(sqrt(x * x + y * y) - 1f)
        }
        val residual = sqrt(radialErrors.map { it * it }.average()).toFloat()
        if (residual > 0.12f) return null
        if (options.regularShapeEnabled) {
            val radius = (radiusA + radiusB) * 0.5f
            radiusA = radius
            radiusB = radius
        }
        val output = ellipsePoints(center, axis, perpendicular, radiusA, radiusB, points.first())
        return Candidate(
            RecognizedShapeType.ELLIPSE,
            output,
            (0.96f - residual * 1.7f).coerceIn(0f, 1f),
            ShapeRecognitionMetrics(residual, closureRatio(points, bounds), cornerCount),
        )
    }

    private fun regularPolygonCandidate(
        source: List<StrokePoint>,
        corners: List<StrokePoint>,
        residual: Float,
        closure: Float,
        sides: Int,
        auto: Boolean,
    ): Candidate? {
        val center = centroid(corners)
        val radii = corners.map { hypot(it.x - center.first, it.y - center.second) }
        val meanRadius = radii.average().toFloat().coerceAtLeast(1f)
        val radiusError = radii.maxOf { abs(it - meanRadius) } / meanRadius
        val expectedAngle = (sides - 2f) * 180f / sides
        val angleError = cornerAngles(corners).maxOf { abs(it - expectedAngle) } / expectedAngle
        val regularity = max(radiusError, angleError)
        if (regularity > if (auto) 0.28f else 0.45f) return null
        val clockwise = polygonArea(corners) >= 0f
        val phase = atan2(corners.first().y - center.second, corners.first().x - center.first)
        val fitted = regularPolygonCorners(center, meanRadius, phase, sides, clockwise, source.first())
        val type = if (sides == 5) RecognizedShapeType.PENTAGON else RecognizedShapeType.HEXAGON
        return Candidate(
            type,
            polygonPoints(fitted, source.first()),
            (0.96f - residual * 1.8f - regularity * 0.35f).coerceIn(0f, 1f),
            ShapeRecognitionMetrics(residual, closure, sides, regularity),
        )
    }

    private fun bestPolygonCorners(points: List<StrokePoint>, bounds: Bounds, count: Int): List<StrokePoint>? {
        val pools = listOf(0.018f, 0.028f, 0.045f, 0.065f)
            .map { closedCornerCandidates(points, bounds.diagonal * it) }
            .distinctBy { it.map { p -> p.x to p.y } }
        val exact = pools.filter { it.size == count }
        if (exact.isNotEmpty()) return exact.minBy { polygonFitRms(points, it) }

        val rawPool = pools.filter { it.size > count }.minByOrNull { it.size } ?: return null
        val pool = if (rawPool.size > count + 2) strongestCorners(rawPool, count + 2) else rawPool
        var best: List<StrokePoint>? = null
        var bestError = Float.MAX_VALUE
        combinations(pool, count).forEach { candidate ->
            val ordered = candidate.sortedBy { indexAlong(points, it) }
            val error = polygonFitRms(points, ordered)
            if (error < bestError) { best = ordered; bestError = error }
        }
        return best
    }

    private fun closedCornerCandidates(points: List<StrokePoint>, epsilon: Float): List<StrokePoint> {
        val base = if (distance(points.first(), points.last()) <= max(1f, epsilon * 2f)) points.dropLast(1) else points
        if (base.size <= 3) return base
        var firstIndex = 0
        var secondIndex = 1
        var maxDistance = 0f
        for (i in base.indices) for (j in i + 1 until base.size) {
            val d = distance(base[i], base[j])
            if (d > maxDistance) { maxDistance = d; firstIndex = i; secondIndex = j }
        }
        if (firstIndex > secondIndex) { val swap = firstIndex; firstIndex = secondIndex; secondIndex = swap }
        val arcA = base.subList(firstIndex, secondIndex + 1)
        val arcB = base.subList(secondIndex, base.size) + base.subList(0, firstIndex + 1)
        return (simplifyOpen(arcA, epsilon).dropLast(1) + simplifyOpen(arcB, epsilon).dropLast(1))
            .distinctBy { it.x to it.y }
    }

    private fun simplifyOpen(points: List<StrokePoint>, epsilon: Float): List<StrokePoint> {
        if (points.size < 3) return points
        val keep = BooleanArray(points.size)
        keep[0] = true
        keep[points.lastIndex] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(0 to points.lastIndex)
        while (stack.isNotEmpty()) {
            val (start, end) = stack.removeLast()
            var bestIndex = -1
            var bestDistance = epsilon
            for (i in start + 1 until end) {
                val d = pointSegmentDistance(points[i], points[start], points[end])
                if (d > bestDistance) { bestDistance = d; bestIndex = i }
            }
            if (bestIndex >= 0) {
                keep[bestIndex] = true
                stack.addLast(start to bestIndex)
                stack.addLast(bestIndex to end)
            }
        }
        return points.filterIndexed { index, _ -> keep[index] }
    }

    private fun triangleTemplateMatch(corners: List<StrokePoint>): Triple<TriangleSubtype, List<Pair<Float, Float>>, Float>? {
        val sides = sideLengths(corners).sorted()
        val normalizedSides = sides.map { it / sides.last().coerceAtLeast(1f) }
        val angles = cornerAngles(corners).sorted()
        data class Template(val subtype: TriangleSubtype, val sides: List<Float>, val angles: List<Float>, val points: List<Pair<Float, Float>>)
        val templates = listOf(
            Template(TriangleSubtype.EQUILATERAL, listOf(1f, 1f, 1f), listOf(60f, 60f, 60f), listOf(0f to -1f, 0.8660254f to 0.5f, -0.8660254f to 0.5f)),
            Template(TriangleSubtype.RIGHT_30_60_90, listOf(0.5f, 0.8660254f, 1f), listOf(30f, 60f, 90f), listOf(0f to 0f, 1.7320508f to 0f, 0f to 1f)),
            Template(TriangleSubtype.RIGHT_ISOSCELES, listOf(0.7071068f, 0.7071068f, 1f), listOf(45f, 45f, 90f), listOf(0f to 0f, 1f to 0f, 0f to 1f)),
        )
        return templates.mapNotNull { template ->
            val sideError = normalizedSides.zip(template.sides).maxOf { abs(it.first - it.second) }
            val angleError = angles.zip(template.angles).maxOf { abs(it.first - it.second) }
            if (sideError <= 0.15f && angleError <= 10f) Triple(template.subtype, template.points, max(sideError, angleError / 90f)) else null
        }.minByOrNull { it.third }
    }

    private fun snapTriangleToTemplate(
        corners: List<StrokePoint>,
        template: List<Pair<Float, Float>>,
        sample: StrokePoint,
    ): List<StrokePoint> {
        val permutations = listOf(
            listOf(0, 1, 2), listOf(0, 2, 1), listOf(1, 0, 2),
            listOf(1, 2, 0), listOf(2, 0, 1), listOf(2, 1, 0),
        )
        val targetCenter = centroid(corners)
        var best = corners
        var bestError = Float.MAX_VALUE
        permutations.forEach { order ->
            val orderedTemplate = order.map { template[it] }
            val sourceCenterX = orderedTemplate.map { it.first }.average().toFloat()
            val sourceCenterY = orderedTemplate.map { it.second }.average().toFloat()
            var dot = 0f
            var cross = 0f
            var denominator = 0f
            corners.indices.forEach { i ->
                val sx = orderedTemplate[i].first - sourceCenterX
                val sy = orderedTemplate[i].second - sourceCenterY
                val tx = corners[i].x - targetCenter.first
                val ty = corners[i].y - targetCenter.second
                dot += sx * tx + sy * ty
                cross += sx * ty - sy * tx
                denominator += sx * sx + sy * sy
            }
            val scale = hypot(dot, cross) / denominator.coerceAtLeast(0.0001f)
            val angle = atan2(cross, dot)
            val c = cos(angle)
            val s = sin(angle)
            val fitted = orderedTemplate.map { value ->
                val x = value.first - sourceCenterX
                val y = value.second - sourceCenterY
                point(targetCenter.first + scale * (c * x - s * y), targetCenter.second + scale * (s * x + c * y), sample)
            }
            val error = corners.indices.sumOf { distance(corners[it], fitted[it]).toDouble() }.toFloat()
            if (error < bestError) { bestError = error; best = fitted }
        }
        return best
    }

    private fun rectangleAxisAngle(corners: List<StrokePoint>): Float {
        var x = 0f
        var y = 0f
        corners.indices.forEach { i ->
            val a = corners[i]
            val b = corners[(i + 1) % corners.size]
            val angle = atan2(b.y - a.y, b.x - a.x)
            val weight = distance(a, b)
            x += cos(angle * 4f) * weight
            y += sin(angle * 4f) * weight
        }
        return atan2(y, x) * 0.25f
    }

    private fun orientedRectangleCorners(
        center: Pair<Float, Float>,
        u: Pair<Float, Float>,
        v: Pair<Float, Float>,
        halfWidth: Float,
        halfHeight: Float,
        sample: StrokePoint,
        clockwise: Boolean,
    ): List<StrokePoint> {
        val signs = if (clockwise) listOf(-1f to -1f, 1f to -1f, 1f to 1f, -1f to 1f)
        else listOf(-1f to -1f, -1f to 1f, 1f to 1f, 1f to -1f)
        return signs.map { (su, sv) ->
            point(center.first + u.first * halfWidth * su + v.first * halfHeight * sv, center.second + u.second * halfWidth * su + v.second * halfHeight * sv, sample)
        }
    }

    private fun ellipsePoints(
        center: Pair<Float, Float>,
        u: Pair<Float, Float>,
        v: Pair<Float, Float>,
        radiusA: Float,
        radiusB: Float,
        sample: StrokePoint,
    ): List<StrokePoint> = (0..64).map { index ->
        val angle = 2f * PI.toFloat() * index / 64f
        point(
            center.first + u.first * cos(angle) * radiusA + v.first * sin(angle) * radiusB,
            center.second + u.second * cos(angle) * radiusA + v.second * sin(angle) * radiusB,
            sample,
            index,
        )
    }

    private fun regularPolygonCorners(
        center: Pair<Float, Float>, radius: Float, phase: Float, sides: Int, clockwise: Boolean, sample: StrokePoint,
    ): List<StrokePoint> = (0 until sides).map { index ->
        val direction = if (clockwise) 1f else -1f
        val angle = phase + direction * 2f * PI.toFloat() * index / sides
        point(center.first + cos(angle) * radius, center.second + sin(angle) * radius, sample)
    }

    private fun arrowPoints(tail: StrokePoint, tip: StrokePoint, wingA: StrokePoint, wingB: StrokePoint, sample: StrokePoint): List<StrokePoint> {
        val output = ArrayList<StrokePoint>()
        output += linePoints(tail, tip)
        output += linePoints(tip, wingA).drop(1)
        output += linePoints(wingA, tip).drop(1)
        output += linePoints(tip, wingB).drop(1)
        return output.mapIndexed { index, p -> p.copy(pressure = sample.pressure.coerceAtLeast(0.5f), elapsedTimeMillis = index * 8L) }
    }

    private fun polygonPoints(corners: List<StrokePoint>, sample: StrokePoint): List<StrokePoint> {
        val output = ArrayList<StrokePoint>()
        (corners + corners.first()).zipWithNext().forEach { (a, b) ->
            if (output.isNotEmpty()) output.removeAt(output.lastIndex)
            output += linePoints(a, b)
        }
        return output.mapIndexed { index, p -> p.copy(pressure = sample.pressure.coerceAtLeast(0.5f), elapsedTimeMillis = index * 8L) }
    }

    private fun linePoints(a: StrokePoint, b: StrokePoint): List<StrokePoint> {
        val count = (distance(a, b) / 12f).toInt().coerceIn(2, 64)
        return (0 until count).map { index -> interpolate(a, b, index.toFloat() / (count - 1).coerceAtLeast(1)).copy(elapsedTimeMillis = index * 8L) }
    }

    private fun principalAxis(points: List<StrokePoint>): Pair<Float, Float> {
        val center = centroid(points)
        var xx = 0f
        var yy = 0f
        var xy = 0f
        points.forEach { p ->
            val dx = p.x - center.first
            val dy = p.y - center.second
            xx += dx * dx
            yy += dy * dy
            xy += dx * dy
        }
        val angle = 0.5f * atan2(2f * xy, xx - yy)
        return cos(angle) to sin(angle)
    }

    private fun isClosed(points: List<StrokePoint>, bounds: Bounds): Boolean {
        val path = pathLength(points).coerceAtLeast(1f)
        val gap = distance(points.first(), points.last())
        return gap / bounds.diagonal.coerceAtLeast(1f) <= 0.18f && gap / path <= 0.08f && path / bounds.diagonal.coerceAtLeast(1f) >= 2f
    }

    private fun closureRatio(points: List<StrokePoint>, bounds: Bounds): Float = distance(points.first(), points.last()) / bounds.diagonal.coerceAtLeast(1f)

    private fun polygonFitRms(points: List<StrokePoint>, corners: List<StrokePoint>): Float {
        val edges = corners + corners.first()
        return sqrt(points.map { p ->
            val error = (0 until edges.lastIndex).minOf { pointSegmentDistance(p, edges[it], edges[it + 1]) }
            error * error
        }.average()).toFloat()
    }

    private fun polygonFitMax(points: List<StrokePoint>, corners: List<StrokePoint>): Float {
        val edges = corners + corners.first()
        return points.maxOf { p ->
            (0 until edges.lastIndex).minOf { pointSegmentDistance(p, edges[it], edges[it + 1]) }
        }
    }

    private fun pointSegmentDistance(p: StrokePoint, a: StrokePoint, b: StrokePoint): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val lengthSquared = dx * dx + dy * dy
        if (lengthSquared <= 0f) return distance(p, a)
        val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / lengthSquared).coerceIn(0f, 1f)
        return hypot(p.x - (a.x + dx * t), p.y - (a.y + dy * t))
    }

    private fun isConvex(corners: List<StrokePoint>): Boolean {
        var sign = 0f
        corners.indices.forEach { i ->
            val a = corners[i]
            val b = corners[(i + 1) % corners.size]
            val c = corners[(i + 2) % corners.size]
            val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            if (abs(cross) > 0.0001f) {
                if (sign == 0f) sign = cross else if (sign * cross < 0f) return false
            }
        }
        return sign != 0f
    }

    private fun polygonArea(corners: List<StrokePoint>): Float = corners.indices.sumOf { i ->
        val a = corners[i]
        val b = corners[(i + 1) % corners.size]
        (a.x * b.y - b.x * a.y).toDouble()
    }.toFloat() * 0.5f

    private fun sideLengths(corners: List<StrokePoint>) = corners.indices.map { distance(corners[it], corners[(it + 1) % corners.size]) }

    private fun cornerAngles(corners: List<StrokePoint>): List<Float> = corners.indices.map { i ->
        val a = corners[(i - 1 + corners.size) % corners.size]
        val b = corners[i]
        val c = corners[(i + 1) % corners.size]
        val abx = a.x - b.x
        val aby = a.y - b.y
        val cbx = c.x - b.x
        val cby = c.y - b.y
        val denominator = hypot(abx, aby) * hypot(cbx, cby)
        if (denominator <= 0f) 0f else Math.toDegrees(acos(((abx * cbx + aby * cby) / denominator).coerceIn(-1f, 1f)).toDouble()).toFloat()
    }

    private fun strongestCorners(points: List<StrokePoint>, count: Int): List<StrokePoint> = points.indices
        .sortedByDescending { i ->
            val a = points[(i - 1 + points.size) % points.size]
            val b = points[i]
            val c = points[(i + 1) % points.size]
            abs(180f - cornerAngles(listOf(a, b, c))[1])
        }
        .take(count)
        .sorted()
        .map(points::get)

    private fun <T> combinations(values: List<T>, count: Int): List<List<T>> {
        val result = ArrayList<List<T>>()
        fun visit(start: Int, selected: MutableList<T>) {
            if (selected.size == count) { result += selected.toList(); return }
            for (i in start..values.size - (count - selected.size)) {
                selected += values[i]
                visit(i + 1, selected)
                selected.removeAt(selected.lastIndex)
            }
        }
        visit(0, mutableListOf())
        return result
    }

    private fun indexAlong(points: List<StrokePoint>, target: StrokePoint): Int = points.indices.minByOrNull { distance(points[it], target) } ?: 0
    private fun centroid(points: List<StrokePoint>) = points.map { it.x }.average().toFloat() to points.map { it.y }.average().toFloat()
    private fun projection(p: StrokePoint, cx: Float, cy: Float, ux: Float, uy: Float) = (p.x - cx) * ux + (p.y - cy) * uy
    private fun signedSide(p: StrokePoint, a: StrokePoint, b: StrokePoint) = (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x)
    private fun dot(ax: Float, ay: Float, bx: Float, by: Float) = ax * bx + ay * by
    private fun pathLength(points: List<StrokePoint>) = points.zipWithNext().sumOf { distance(it.first, it.second).toDouble() }.toFloat()
    private fun distance(a: StrokePoint, b: StrokePoint) = hypot(a.x - b.x, a.y - b.y)

    private fun boundsOf(points: List<StrokePoint>): Bounds? {
        if (points.isEmpty()) return null
        return Bounds(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y })
    }

    private fun interpolate(a: StrokePoint, b: StrokePoint, t: Float) = StrokePoint(
        x = a.x + (b.x - a.x) * t,
        y = a.y + (b.y - a.y) * t,
        pressure = max(a.pressure, b.pressure).coerceAtLeast(0.5f),
        elapsedTimeMillis = (a.elapsedTimeMillis + (b.elapsedTimeMillis - a.elapsedTimeMillis) * t).toLong(),
        tiltRadians = a.tiltRadians,
        orientationRadians = a.orientationRadians,
    )

    private fun point(x: Float, y: Float, sample: StrokePoint, index: Int = 0) = StrokePoint(
        x, y, sample.pressure.coerceAtLeast(0.5f), index * 8L, sample.tiltRadians, sample.orientationRadians,
    )
}
