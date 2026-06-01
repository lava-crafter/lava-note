package com.lavacrafter.notes.math
/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/


import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import net.objecthunter.exp4j.Expression
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

private const val LARGE_LINE_LENGTH = 10_000f
private const val NUMERICAL_EPSILON = 1e-4f
private const val FUNCTION_INTERSECTION_MIN_SAMPLES = 512
private const val FUNCTION_INTERSECTION_MAX_SAMPLES = 4096
private const val FUNCTION_ROOT_TOLERANCE = 1e-3f

data class MathLine(val start: Offset, val end: Offset)
data class MathCircle(val center: Offset, val radius: Float)

fun midpoint(first: Offset, second: Offset): Offset {
    return Offset((first.x + second.x) * 0.5f, (first.y + second.y) * 0.5f)
}

fun nDivisionPoints(first: Offset, second: Offset, n: Int): List<Offset> {
    if (n <= 1) {
        return emptyList()
    }
    return (1 until n).map { index ->
        val fraction = index / n.toFloat()
        Offset(
            x = first.x + (second.x - first.x) * fraction,
            y = first.y + (second.y - first.y) * fraction
        )
    }
}

fun lineIntersection(first: MathLine, second: MathLine): Offset? {
    val x1 = first.start.x
    val y1 = first.start.y
    val x2 = first.end.x
    val y2 = first.end.y
    val x3 = second.start.x
    val y3 = second.start.y
    val x4 = second.end.x
    val y4 = second.end.y

    val denominator = (x1 - x2) * (y3 - y4) - (y1 - y2) * (x3 - x4)
    if (abs(denominator) <= NUMERICAL_EPSILON) {
        return null
    }

    val det1 = x1 * y2 - y1 * x2
    val det2 = x3 * y4 - y3 * x4
    val px = (det1 * (x3 - x4) - (x1 - x2) * det2) / denominator
    val py = (det1 * (y3 - y4) - (y1 - y2) * det2) / denominator
    return Offset(px, py)
}

fun circleLineIntersections(circle: MathCircle, line: MathLine): List<Offset> {
    val dx = line.end.x - line.start.x
    val dy = line.end.y - line.start.y
    val fx = line.start.x - circle.center.x
    val fy = line.start.y - circle.center.y

    val a = dx * dx + dy * dy
    if (a <= NUMERICAL_EPSILON) {
        return emptyList()
    }
    val b = 2f * (fx * dx + fy * dy)
    val c = fx * fx + fy * fy - circle.radius * circle.radius
    val discriminant = b * b - 4f * a * c
    if (discriminant < -NUMERICAL_EPSILON) {
        return emptyList()
    }

    val sqrtDiscriminant = sqrt(discriminant.coerceAtLeast(0f))
    val firstT = (-b - sqrtDiscriminant) / (2f * a)
    val secondT = (-b + sqrtDiscriminant) / (2f * a)

    val results = mutableListOf<Offset>()
    results += Offset(line.start.x + firstT * dx, line.start.y + firstT * dy)
    if (abs(secondT - firstT) > NUMERICAL_EPSILON) {
        results += Offset(line.start.x + secondT * dx, line.start.y + secondT * dy)
    }
    return results
}

fun circleCircleIntersections(first: MathCircle, second: MathCircle): List<Offset> {
    val dx = second.center.x - first.center.x
    val dy = second.center.y - first.center.y
    val distanceBetweenCenters = hypot(dx, dy)
    if (distanceBetweenCenters <= NUMERICAL_EPSILON) {
        return emptyList()
    }

    val sumRadius = first.radius + second.radius
    val radiusDelta = abs(first.radius - second.radius)
    if (distanceBetweenCenters > sumRadius + NUMERICAL_EPSILON || distanceBetweenCenters < radiusDelta - NUMERICAL_EPSILON) {
        return emptyList()
    }

    val a = (first.radius * first.radius - second.radius * second.radius + distanceBetweenCenters * distanceBetweenCenters) / (2f * distanceBetweenCenters)
    val heightSquared = first.radius * first.radius - a * a
    if (heightSquared < -NUMERICAL_EPSILON) {
        return emptyList()
    }
    val height = sqrt(heightSquared.coerceAtLeast(0f))
    val xm = first.center.x + a * dx / distanceBetweenCenters
    val ym = first.center.y + a * dy / distanceBetweenCenters
    val rx = -dy * (height / distanceBetweenCenters)
    val ry = dx * (height / distanceBetweenCenters)

    val firstPoint = Offset(xm + rx, ym + ry)
    if (height <= NUMERICAL_EPSILON) {
        return listOf(firstPoint)
    }
    val secondPoint = Offset(xm - rx, ym - ry)
    return listOf(firstPoint, secondPoint)
}

fun circleThroughThreePoints(first: Offset, second: Offset, third: Offset): MathCircle? {
    val ax = first.x
    val ay = first.y
    val bx = second.x
    val by = second.y
    val cx = third.x
    val cy = third.y

    val determinant = 2f * (ax * (by - cy) + bx * (cy - ay) + cx * (ay - by))
    if (abs(determinant) <= NUMERICAL_EPSILON) {
        return null
    }

    val aSquared = ax * ax + ay * ay
    val bSquared = bx * bx + by * by
    val cSquared = cx * cx + cy * cy

    val centerX = (aSquared * (by - cy) + bSquared * (cy - ay) + cSquared * (ay - by)) / determinant
    val centerY = (aSquared * (cx - bx) + bSquared * (ax - cx) + cSquared * (bx - ax)) / determinant
    val center = Offset(centerX, centerY)
    val radius = distance(center, first)
    if (!radius.isFinite() || radius <= NUMERICAL_EPSILON) {
        return null
    }
    return MathCircle(center = center, radius = radius)
}

fun parallelLineThrough(reference: GeoObject.LineSegment, through: Offset, length: Float = LARGE_LINE_LENGTH): GeoObject.LineSegment {
    val direction = normalizedDirection(reference.startX, reference.startY, reference.endX, reference.endY)
    val halfLength = length * 0.5f
    val start = Offset(through.x - direction.x * halfLength, through.y - direction.y * halfLength)
    val end = Offset(through.x + direction.x * halfLength, through.y + direction.y * halfLength)
    return GeoObject.LineSegment(
        startX = start.x,
        startY = start.y,
        endX = end.x,
        endY = end.y,
        strokeWidth = reference.strokeWidth,
        color = reference.color,
        alpha = reference.alpha,
        representation = LineRepresentation.LINE
    )
}

fun perpendicularLineThrough(reference: GeoObject.LineSegment, through: Offset, length: Float = LARGE_LINE_LENGTH): GeoObject.LineSegment {
    val direction = normalizedDirection(reference.startX, reference.startY, reference.endX, reference.endY)
    val perpendicular = Offset(-direction.y, direction.x)
    val halfLength = length * 0.5f
    val start = Offset(through.x - perpendicular.x * halfLength, through.y - perpendicular.y * halfLength)
    val end = Offset(through.x + perpendicular.x * halfLength, through.y + perpendicular.y * halfLength)
    return GeoObject.LineSegment(
        startX = start.x,
        startY = start.y,
        endX = end.x,
        endY = end.y,
        strokeWidth = reference.strokeWidth,
        color = reference.color,
        alpha = reference.alpha,
        representation = LineRepresentation.LINE
    )
}

fun perpendicularBisector(reference: GeoObject.LineSegment, length: Float = LARGE_LINE_LENGTH): GeoObject.LineSegment {
    return perpendicularLineThrough(reference, midpoint(Offset(reference.startX, reference.startY), Offset(reference.endX, reference.endY)), length)
}

fun extendedLine(segment: GeoObject.LineSegment, length: Float = LARGE_LINE_LENGTH): GeoObject.LineSegment {
    val direction = normalizedDirection(segment.startX, segment.startY, segment.endX, segment.endY)
    val halfLength = length * 0.5f
    val center = midpoint(Offset(segment.startX, segment.startY), Offset(segment.endX, segment.endY))
    val start = Offset(center.x - direction.x * halfLength, center.y - direction.y * halfLength)
    val end = Offset(center.x + direction.x * halfLength, center.y + direction.y * halfLength)
    return segment.copy(
        startX = start.x,
        startY = start.y,
        endX = end.x,
        endY = end.y,
        representation = LineRepresentation.LINE
    )
}

fun tangentLine(circle: GeoObject.Circle, through: Offset, length: Float = LARGE_LINE_LENGTH): GeoObject.LineSegment {
    val center = Offset(circle.centerX, circle.centerY)
    val radial = normalizedDirection(center.x, center.y, through.x, through.y)
    val tangentDirection = Offset(-radial.y, radial.x)
    val anchor = if (distance(center, through) <= NUMERICAL_EPSILON) {
        Offset(circle.centerX + circle.radius, circle.centerY)
    } else {
        val direction = normalizedDirection(center.x, center.y, through.x, through.y)
        Offset(center.x + direction.x * circle.radius, center.y + direction.y * circle.radius)
    }
    val halfLength = length * 0.5f
    val start = Offset(anchor.x - tangentDirection.x * halfLength, anchor.y - tangentDirection.y * halfLength)
    val end = Offset(anchor.x + tangentDirection.x * halfLength, anchor.y + tangentDirection.y * halfLength)
    return GeoObject.LineSegment(
        startX = start.x,
        startY = start.y,
        endX = end.x,
        endY = end.y,
        strokeWidth = circle.strokeWidth,
        color = circle.color,
        alpha = circle.alpha,
        representation = LineRepresentation.LINE
    )
}

fun angleBisector(first: Offset, vertex: Offset, second: Offset, length: Float = LARGE_LINE_LENGTH): GeoObject.LineSegment {
    val firstDirection = normalizedDirection(vertex.x, vertex.y, first.x, first.y)
    val secondDirection = normalizedDirection(vertex.x, vertex.y, second.x, second.y)
    var bisector = Offset(firstDirection.x + secondDirection.x, firstDirection.y + secondDirection.y)
    if (abs(bisector.x) <= NUMERICAL_EPSILON && abs(bisector.y) <= NUMERICAL_EPSILON) {
        bisector = Offset(-firstDirection.y, firstDirection.x)
    }
    val direction = normalized(bisector)
    val halfLength = length * 0.5f
    val start = Offset(vertex.x - direction.x * halfLength, vertex.y - direction.y * halfLength)
    val end = Offset(vertex.x + direction.x * halfLength, vertex.y + direction.y * halfLength)
    return GeoObject.LineSegment(
        startX = start.x,
        startY = start.y,
        endX = end.x,
        endY = end.y,
        strokeWidth = 4f,
        color = Color.BLACK,
        alpha = 1f,
        representation = LineRepresentation.LINE
    )
}

fun rotateObject(objectToRotate: GeoObject, pivot: Offset, degrees: Float): GeoObject {
    val radians = Math.toRadians(degrees.toDouble())
    return when (objectToRotate) {
        is GeoObject.Point -> objectToRotate.copy(
            x = rotateX(objectToRotate.x, objectToRotate.y, pivot, radians),
            y = rotateY(objectToRotate.x, objectToRotate.y, pivot, radians)
        )

        is GeoObject.LineSegment -> objectToRotate.copy(
            startX = rotateX(objectToRotate.startX, objectToRotate.startY, pivot, radians),
            startY = rotateY(objectToRotate.startX, objectToRotate.startY, pivot, radians),
            endX = rotateX(objectToRotate.endX, objectToRotate.endY, pivot, radians),
            endY = rotateY(objectToRotate.endX, objectToRotate.endY, pivot, radians)
        )

        is GeoObject.Circle -> {
            val center = rotatePoint(Offset(objectToRotate.centerX, objectToRotate.centerY), pivot, radians)
            objectToRotate.copy(centerX = center.x, centerY = center.y)
        }

        is GeoObject.FunctionGraph -> objectToRotate
    }
}

fun mirrorObjectAcrossPoint(objectToMirror: GeoObject, center: Offset): GeoObject {
    return rotateObject(objectToMirror, center, 180f)
}

fun mirrorObjectAcrossLine(objectToMirror: GeoObject, axisStart: Offset, axisEnd: Offset): GeoObject {
    return when (objectToMirror) {
        is GeoObject.Point -> objectToMirror.copy(pointAcrossLine(Offset(objectToMirror.x, objectToMirror.y), axisStart, axisEnd).let { it.x }, pointAcrossLine(Offset(objectToMirror.x, objectToMirror.y), axisStart, axisEnd).let { it.y })
        is GeoObject.LineSegment -> objectToMirror.copy(
            startX = pointAcrossLine(Offset(objectToMirror.startX, objectToMirror.startY), axisStart, axisEnd).x,
            startY = pointAcrossLine(Offset(objectToMirror.startX, objectToMirror.startY), axisStart, axisEnd).y,
            endX = pointAcrossLine(Offset(objectToMirror.endX, objectToMirror.endY), axisStart, axisEnd).x,
            endY = pointAcrossLine(Offset(objectToMirror.endX, objectToMirror.endY), axisStart, axisEnd).y
        )
        is GeoObject.Circle -> {
            val mirroredCenter = pointAcrossLine(Offset(objectToMirror.centerX, objectToMirror.centerY), axisStart, axisEnd)
            objectToMirror.copy(centerX = mirroredCenter.x, centerY = mirroredCenter.y)
        }
        is GeoObject.FunctionGraph -> objectToMirror
    }
}

fun measureGeoObject(geoObject: GeoObject): List<MathMeasurement> {
    return geoObject.measurements()
}

fun nearestIntersection(
    objects: List<GeoObject>,
    guess: Offset,
    searchRadiusPx: Float? = null,
    searchStartValue: Float? = null,
    searchEndValue: Float? = null,
    viewport: RectF? = null,
    searchOrientation: GraphOrientation = GraphOrientation.Y_OF_X
): Offset? {
    val candidates = mutableListOf<Offset>()
    for (firstIndex in 0 until objects.lastIndex) {
        for (secondIndex in firstIndex + 1 until objects.size) {
            candidates += intersectionsBetween(objects[firstIndex], objects[secondIndex], viewport)
        }
    }
    val limitedCandidates = searchRadiusPx?.let { radius ->
        candidates.filter { candidate -> distance(candidate, guess) <= radius }
    } ?: candidates
    val rangedCandidates = if (searchStartValue != null && searchEndValue != null) {
        val minValue = min(searchStartValue, searchEndValue)
        val maxValue = max(searchStartValue, searchEndValue)
        limitedCandidates.filter { candidate ->
            when (searchOrientation) {
                GraphOrientation.Y_OF_X -> candidate.x in minValue..maxValue
                GraphOrientation.X_OF_Y -> candidate.y in minValue..maxValue
            }
        }
    } else {
        limitedCandidates
    }
    return rangedCandidates.minByOrNull { distance(it, guess) }
}

fun nearestZeroPoint(
    graph: GeoObject.FunctionGraph,
    guess: Offset,
    searchRadiusPx: Float = 250f,
    searchStartValue: Float? = null,
    searchEndValue: Float? = null,
    viewport: RectF? = null
): Offset? {
    val normalized = normalizeMathExpression(graph.expression, graph.variableName)
    val expression = ExpressionWrapper(normalized, graph.variableName)
    val axisValue = if (graph.orientation == GraphOrientation.Y_OF_X) guess.x else guess.y
    val viewportStart = when (graph.orientation) {
        GraphOrientation.Y_OF_X -> viewport?.left
        GraphOrientation.X_OF_Y -> viewport?.top
    }
    val viewportEnd = when (graph.orientation) {
        GraphOrientation.Y_OF_X -> viewport?.right
        GraphOrientation.X_OF_Y -> viewport?.bottom
    }
    val searchStart = searchStartValue ?: (axisValue - searchRadiusPx)
    val searchEnd = searchEndValue ?: (axisValue + searchRadiusPx)
    val boundedStart = searchStart.coerceAtLeast(viewportStart ?: searchStart)
    val boundedEnd = searchEnd.coerceAtMost(viewportEnd ?: searchEnd)
    val minAxis = min(boundedStart, boundedEnd)
    val maxAxis = max(boundedStart, boundedEnd)
    val searchStartAxis = minAxis
    val searchEndAxis = maxAxis
    val samples = sampleZeroCandidates(expression, graph.variableName, searchStartAxis, searchEndAxis, graph.orientation)
    return samples.minByOrNull { distance(it, guess) }
}

fun nearestZeroPointOnObject(
    geoObject: GeoObject,
    guess: Offset,
    searchStartValue: Float? = null,
    searchEndValue: Float? = null,
    viewport: RectF? = null
): Offset? {
    return when (geoObject) {
        is GeoObject.FunctionGraph -> nearestZeroPoint(
            graph = geoObject,
            guess = guess,
            searchStartValue = searchStartValue,
            searchEndValue = searchEndValue,
            viewport = viewport
        )
        is GeoObject.LineSegment -> zeroCandidatesOnLine(geoObject, searchStartValue, searchEndValue).minByOrNull { distance(it, guess) }
        is GeoObject.Circle -> zeroCandidatesOnCircle(geoObject, searchStartValue, searchEndValue).minByOrNull { distance(it, guess) }
        is GeoObject.Point -> null
    }
}

fun nearestExtremumPoint(
    graph: GeoObject.FunctionGraph,
    guess: Offset,
    searchRadiusPx: Float = 250f,
    searchStartValue: Float? = null,
    searchEndValue: Float? = null,
    viewport: RectF? = null,
    findMax: Boolean = false
): Offset? {
    val normalized = normalizeMathExpression(graph.expression, graph.variableName)
    val expression = ExpressionWrapper(normalized, graph.variableName)
    val guessAxis = if (graph.orientation == GraphOrientation.Y_OF_X) guess.x else guess.y
    val viewportStart = when (graph.orientation) {
        GraphOrientation.Y_OF_X -> viewport?.left
        GraphOrientation.X_OF_Y -> viewport?.top
    }
    val viewportEnd = when (graph.orientation) {
        GraphOrientation.Y_OF_X -> viewport?.right
        GraphOrientation.X_OF_Y -> viewport?.bottom
    }
    val searchStart = searchStartValue ?: (guessAxis - searchRadiusPx)
    val searchEnd = searchEndValue ?: (guessAxis + searchRadiusPx)
    val boundedStart = searchStart.coerceAtLeast(viewportStart ?: searchStart)
    val boundedEnd = searchEnd.coerceAtMost(viewportEnd ?: searchEnd)
    val sampled = sampleGraphExtremumCandidates(expression, graph.variableName, min(boundedStart, boundedEnd), max(boundedStart, boundedEnd), graph.orientation, findMax)
    return sampled.minByOrNull { distance(it, guess) }
}

fun nearestExtremumPointOnObject(
    geoObject: GeoObject,
    guess: Offset,
    searchStartValue: Float? = null,
    searchEndValue: Float? = null,
    viewport: RectF? = null,
    findMax: Boolean = false
): Offset? {
    return when (geoObject) {
        is GeoObject.FunctionGraph -> nearestExtremumPoint(
            graph = geoObject,
            guess = guess,
            searchStartValue = searchStartValue,
            searchEndValue = searchEndValue,
            viewport = viewport,
            findMax = findMax
        )
        is GeoObject.LineSegment -> extremumCandidatesOnLine(geoObject, searchStartValue, searchEndValue, guess).let { candidates ->
            val scored = if (candidates.isEmpty()) {
                emptyList()
            } else {
                val bestValue = candidates.maxOfOrNull { if (findMax) it.y else -it.y } ?: return null
                candidates.filter { point -> abs((if (findMax) point.y else -point.y) - bestValue) <= 0.001f }
            }
            scored.minByOrNull { distance(it, guess) }
        }
        is GeoObject.Circle -> extremumCandidatesOnCircle(geoObject, searchStartValue, searchEndValue, findMax).minByOrNull { distance(it, guess) }
        is GeoObject.Point -> null
    }
}

fun sampleFunctionGraph(graph: GeoObject.FunctionGraph, viewport: RectF, zoom: Float = 1f): List<Offset> {
    val normalized = normalizeMathExpression(graph.expression, graph.variableName)
    val expression = buildExpression(normalized, graph.variableName) ?: return emptyList()
    val spacing = (graph.sampleSpacingPx / zoom.coerceAtLeast(0.001f)).coerceIn(0.001f, 24f)
    val points = mutableListOf<Offset>()
    when (graph.orientation) {
        GraphOrientation.Y_OF_X -> {
            val left = graph.domainStart ?: viewport.left
            val right = graph.domainEnd ?: viewport.right
            var x = left
            while (x <= right + NUMERICAL_EPSILON) {
                val y = evaluateExpression(expression, graph.variableName, x)
                if (y != null && y.isFinite()) {
                    points += Offset(x, y)
                } else {
                    points += Offset(Float.NaN, Float.NaN)
                }
                x += spacing
            }
        }
        GraphOrientation.X_OF_Y -> {
            val top = graph.domainStart ?: viewport.top
            val bottom = graph.domainEnd ?: viewport.bottom
            var y = top
            while (y <= bottom + NUMERICAL_EPSILON) {
                val x = evaluateExpression(expression, graph.variableName, y)
                if (x != null && x.isFinite()) {
                    points += Offset(x, y)
                } else {
                    points += Offset(Float.NaN, Float.NaN)
                }
                y += spacing
            }
        }
    }
    return points
}

private fun intersectionsBetween(first: GeoObject, second: GeoObject, viewport: RectF?): List<Offset> {
    return when {
        first is GeoObject.LineSegment && second is GeoObject.LineSegment -> {
            val intersection = lineIntersection(lineFrom(first), lineFrom(second))
            intersection?.let { listOf(it) } ?: emptyList()
        }
        first is GeoObject.Circle && second is GeoObject.LineSegment -> {
            circleLineIntersections(circleFrom(first), lineFrom(second))
        }
        first is GeoObject.LineSegment && second is GeoObject.Circle -> {
            circleLineIntersections(circleFrom(second), lineFrom(first))
        }
        first is GeoObject.Circle && second is GeoObject.Circle -> {
            circleCircleIntersections(circleFrom(first), circleFrom(second))
        }
        first is GeoObject.Point -> pointIntersections(first, second)
        second is GeoObject.Point -> pointIntersections(second, first)
        first is GeoObject.FunctionGraph || second is GeoObject.FunctionGraph -> {
            functionIntersections(first, second, viewport).ifEmpty {
                sampledCurveIntersections(first, second, viewport)
            }
        }
        else -> emptyList()
    }
}

private fun pointIntersections(point: GeoObject.Point, other: GeoObject): List<Offset> {
    val pointOffset = Offset(point.x, point.y)
    return when (other) {
        is GeoObject.Point -> if (distance(pointOffset, Offset(other.x, other.y)) <= NUMERICAL_EPSILON) listOf(pointOffset) else emptyList()
        is GeoObject.LineSegment -> if (distanceToLine(pointOffset, lineFrom(other)) <= other.strokeWidth * 0.75f + NUMERICAL_EPSILON) listOf(pointOffset) else emptyList()
        is GeoObject.Circle -> if (abs(distance(pointOffset, Offset(other.centerX, other.centerY)) - other.radius) <= other.strokeWidth * 0.75f + NUMERICAL_EPSILON) listOf(pointOffset) else emptyList()
        is GeoObject.FunctionGraph -> {
            val axisValue = if (other.orientation == GraphOrientation.Y_OF_X) point.x else point.y
            val sample = evaluateGraphAt(other, axisValue)
            if (sample != null && abs(sample - if (other.orientation == GraphOrientation.Y_OF_X) point.y else point.x) <= other.strokeWidth * 0.75f + NUMERICAL_EPSILON) {
                listOf(pointOffset)
            } else {
                emptyList()
            }
        }
    }
}

private data class GraphEvaluator(
    val graph: GeoObject.FunctionGraph,
    val expression: Expression
)

private data class AxisRange(
    val start: Float,
    val end: Float
)

private data class ScalarSample(
    val axis: Float,
    val value: Float?
)

private fun functionIntersections(first: GeoObject, second: GeoObject, viewport: RectF?): List<Offset> {
    return when {
        first is GeoObject.FunctionGraph && second is GeoObject.FunctionGraph -> functionFunctionIntersections(first, second, viewport)
        first is GeoObject.FunctionGraph && second is GeoObject.LineSegment -> functionLineIntersections(first, second, viewport)
        first is GeoObject.LineSegment && second is GeoObject.FunctionGraph -> functionLineIntersections(second, first, viewport)
        first is GeoObject.FunctionGraph && second is GeoObject.Circle -> functionCircleIntersections(first, second, viewport)
        first is GeoObject.Circle && second is GeoObject.FunctionGraph -> functionCircleIntersections(second, first, viewport)
        else -> emptyList()
    }
}

private fun functionFunctionIntersections(
    first: GeoObject.FunctionGraph,
    second: GeoObject.FunctionGraph,
    viewport: RectF?
): List<Offset> {
    val firstEvaluator = buildGraphEvaluator(first) ?: return emptyList()
    val secondEvaluator = buildGraphEvaluator(second) ?: return emptyList()
    return if (first.orientation == second.orientation) {
        val range = graphAxisRange(first, viewport)
            ?.intersect(graphAxisRange(second, viewport) ?: return emptyList())
            ?: return emptyList()
        rootPointsInRange(
            range = range,
            valueTolerance = FUNCTION_ROOT_TOLERANCE,
            residual = { axis ->
                val firstValue = evaluateGraph(firstEvaluator, axis) ?: return@rootPointsInRange null
                val secondValue = evaluateGraph(secondEvaluator, axis) ?: return@rootPointsInRange null
                firstValue - secondValue
            },
            pointAt = { axis ->
                val value = evaluateGraph(firstEvaluator, axis) ?: return@rootPointsInRange null
                axisValueToPoint(axis, value, first.orientation)
            }
        )
    } else {
        val yGraph = if (first.orientation == GraphOrientation.Y_OF_X) firstEvaluator else secondEvaluator
        val xGraph = if (first.orientation == GraphOrientation.X_OF_Y) firstEvaluator else secondEvaluator
        val range = graphAxisRange(yGraph.graph, viewport) ?: return emptyList()
        rootPointsInRange(
            range = range,
            valueTolerance = FUNCTION_ROOT_TOLERANCE,
            residual = { x ->
                val y = evaluateGraph(yGraph, x) ?: return@rootPointsInRange null
                if (!axisInGraphRange(xGraph.graph, y, viewport)) {
                    return@rootPointsInRange null
                }
                val xFromY = evaluateGraph(xGraph, y) ?: return@rootPointsInRange null
                xFromY - x
            },
            pointAt = { x ->
                val y = evaluateGraph(yGraph, x) ?: return@rootPointsInRange null
                Offset(x, y)
            }
        )
    }
}

private fun functionLineIntersections(
    graph: GeoObject.FunctionGraph,
    line: GeoObject.LineSegment,
    viewport: RectF?
): List<Offset> {
    val evaluator = buildGraphEvaluator(graph) ?: return emptyList()
    val graphRange = graphAxisRange(graph, viewport) ?: return emptyList()
    val lineRange = representedLineAxisRange(line, graph.orientation, viewport) ?: return emptyList()
    val range = graphRange.intersect(lineRange) ?: return emptyList()
    val lineStart = Offset(line.startX, line.startY)
    val lineEnd = Offset(line.endX, line.endY)
    val dx = lineEnd.x - lineStart.x
    val dy = lineEnd.y - lineStart.y

    val directPoint = when (graph.orientation) {
        GraphOrientation.Y_OF_X -> if (abs(dx) <= NUMERICAL_EPSILON && lineStart.x in range.start - NUMERICAL_EPSILON..range.end + NUMERICAL_EPSILON) {
            evaluateGraph(evaluator, lineStart.x)?.let { y -> Offset(lineStart.x, y) }
        } else {
            null
        }
        GraphOrientation.X_OF_Y -> if (abs(dy) <= NUMERICAL_EPSILON && lineStart.y in range.start - NUMERICAL_EPSILON..range.end + NUMERICAL_EPSILON) {
            evaluateGraph(evaluator, lineStart.y)?.let { x -> Offset(x, lineStart.y) }
        } else {
            null
        }
    }
    if (directPoint != null && pointOnRepresentedLine(directPoint, line)) {
        return listOf(directPoint)
    }

    return rootPointsInRange(
        range = range,
        valueTolerance = FUNCTION_ROOT_TOLERANCE,
        residual = { axis ->
            val graphValue = evaluateGraph(evaluator, axis) ?: return@rootPointsInRange null
            when (graph.orientation) {
                GraphOrientation.Y_OF_X -> {
                    if (abs(dx) <= NUMERICAL_EPSILON) null else graphValue - (lineStart.y + ((axis - lineStart.x) / dx) * dy)
                }
                GraphOrientation.X_OF_Y -> {
                    if (abs(dy) <= NUMERICAL_EPSILON) null else graphValue - (lineStart.x + ((axis - lineStart.y) / dy) * dx)
                }
            }
        },
        pointAt = { axis ->
            val graphValue = evaluateGraph(evaluator, axis) ?: return@rootPointsInRange null
            when (graph.orientation) {
                GraphOrientation.Y_OF_X -> Offset(axis, graphValue)
                GraphOrientation.X_OF_Y -> Offset(graphValue, axis)
            }.takeIf { pointOnRepresentedLine(it, line) }
        }
    )
}

private fun functionCircleIntersections(
    graph: GeoObject.FunctionGraph,
    circle: GeoObject.Circle,
    viewport: RectF?
): List<Offset> {
    val evaluator = buildGraphEvaluator(graph) ?: return emptyList()
    val graphRange = graphAxisRange(graph, viewport) ?: return emptyList()
    val circleRange = when (graph.orientation) {
        GraphOrientation.Y_OF_X -> AxisRange(circle.centerX - circle.radius, circle.centerX + circle.radius)
        GraphOrientation.X_OF_Y -> AxisRange(circle.centerY - circle.radius, circle.centerY + circle.radius)
    }
    val range = graphRange.intersect(circleRange) ?: return emptyList()
    val residualTolerance = max(FUNCTION_ROOT_TOLERANCE, circle.radius.coerceAtLeast(1f) * 0.02f)
    return rootPointsInRange(
        range = range,
        valueTolerance = residualTolerance,
        residual = { axis ->
            val graphValue = evaluateGraph(evaluator, axis) ?: return@rootPointsInRange null
            val point = when (graph.orientation) {
                GraphOrientation.Y_OF_X -> Offset(axis, graphValue)
                GraphOrientation.X_OF_Y -> Offset(graphValue, axis)
            }
            val dx = point.x - circle.centerX
            val dy = point.y - circle.centerY
            dx * dx + dy * dy - circle.radius * circle.radius
        },
        pointAt = { axis ->
            val graphValue = evaluateGraph(evaluator, axis) ?: return@rootPointsInRange null
            when (graph.orientation) {
                GraphOrientation.Y_OF_X -> Offset(axis, graphValue)
                GraphOrientation.X_OF_Y -> Offset(graphValue, axis)
            }
        }
    ).filter { point ->
        abs(distance(point, Offset(circle.centerX, circle.centerY)) - circle.radius) <= max(0.05f, circle.radius * 0.001f)
    }
}

private fun rootPointsInRange(
    range: AxisRange,
    valueTolerance: Float,
    residual: (Float) -> Float?,
    pointAt: (Float) -> Offset?
): List<Offset> {
    if (!range.start.isFinite() || !range.end.isFinite() || range.end - range.start <= NUMERICAL_EPSILON) {
        return emptyList()
    }

    val width = abs(range.end - range.start)
    val sampleCount = width.toInt().coerceIn(FUNCTION_INTERSECTION_MIN_SAMPLES, FUNCTION_INTERSECTION_MAX_SAMPLES)
    val step = width / sampleCount.toFloat()
    val samples = List(sampleCount + 1) { index ->
        val axis = if (index == sampleCount) range.end else range.start + step * index
        ScalarSample(axis, residual(axis)?.takeIf { it.isFinite() })
    }
    val roots = mutableListOf<Offset>()

    fun addRoot(axis: Float) {
        val point = pointAt(axis) ?: return
        if (!point.x.isFinite() || !point.y.isFinite()) {
            return
        }
        if (roots.none { existing -> distance(existing, point) <= 0.25f }) {
            roots += point
        }
    }

    samples.forEach { sample ->
        val value = sample.value ?: return@forEach
        if (abs(value) <= valueTolerance) {
            addRoot(sample.axis)
        }
    }

    for (index in 1 until samples.size) {
        val left = samples[index - 1]
        val right = samples[index]
        val leftValue = left.value ?: continue
        val rightValue = right.value ?: continue
        if (leftValue.sign() == 0f || rightValue.sign() == 0f || leftValue.sign() == rightValue.sign()) {
            continue
        }
        bisectScalarRoot(residual, left.axis, right.axis)?.let(::addRoot)
    }

    for (index in 1 until samples.lastIndex) {
        val previous = samples[index - 1]
        val current = samples[index]
        val next = samples[index + 1]
        val previousValue = previous.value ?: continue
        val currentValue = current.value ?: continue
        val nextValue = next.value ?: continue
        if (abs(currentValue) <= abs(previousValue) && abs(currentValue) <= abs(nextValue)) {
            val minimumAxis = minimizeAbsResidual(residual, previous.axis, next.axis)
            val minimumValue = residual(minimumAxis)?.takeIf { it.isFinite() } ?: continue
            if (abs(minimumValue) <= valueTolerance) {
                addRoot(minimumAxis)
            }
        }
    }

    return roots
}

private fun bisectScalarRoot(
    residual: (Float) -> Float?,
    start: Float,
    end: Float
): Float? {
    var left = start
    var right = end
    var leftValue = residual(left)?.takeIf { it.isFinite() } ?: return null
    var rightValue = residual(right)?.takeIf { it.isFinite() } ?: return null
    if (leftValue.sign() == 0f) {
        return left
    }
    if (rightValue.sign() == 0f) {
        return right
    }
    if (leftValue.sign() == rightValue.sign()) {
        return null
    }
    repeat(48) {
        val middle = (left + right) * 0.5f
        val middleValue = residual(middle)?.takeIf { it.isFinite() } ?: return null
        if (abs(middleValue) <= FUNCTION_ROOT_TOLERANCE) {
            return middle
        }
        if (leftValue.sign() != middleValue.sign()) {
            right = middle
            rightValue = middleValue
        } else {
            left = middle
            leftValue = middleValue
        }
    }
    return (left + right) * 0.5f
}

private fun minimizeAbsResidual(
    residual: (Float) -> Float?,
    start: Float,
    end: Float
): Float {
    var left = start
    var right = end
    repeat(40) {
        val first = left + (right - left) / 3f
        val second = right - (right - left) / 3f
        val firstValue = residual(first)?.takeIf { it.isFinite() }?.let { abs(it) } ?: Float.POSITIVE_INFINITY
        val secondValue = residual(second)?.takeIf { it.isFinite() }?.let { abs(it) } ?: Float.POSITIVE_INFINITY
        if (firstValue <= secondValue) {
            right = second
        } else {
            left = first
        }
    }
    return (left + right) * 0.5f
}

private fun buildGraphEvaluator(graph: GeoObject.FunctionGraph): GraphEvaluator? {
    val normalized = normalizeMathExpression(graph.expression, graph.variableName)
    val expression = buildExpression(normalized, graph.variableName) ?: return null
    return GraphEvaluator(graph, expression)
}

private fun evaluateGraph(evaluator: GraphEvaluator, axis: Float): Float? {
    return evaluateExpression(evaluator.expression, evaluator.graph.variableName, axis)?.takeIf { it.isFinite() }
}

private fun graphAxisRange(graph: GeoObject.FunctionGraph, viewport: RectF?): AxisRange? {
    val fallbackViewport = viewport ?: RectF(-1024f, -1024f, 1024f, 1024f)
    val viewportStart = when (graph.orientation) {
        GraphOrientation.Y_OF_X -> fallbackViewport.left
        GraphOrientation.X_OF_Y -> fallbackViewport.top
    }
    val viewportEnd = when (graph.orientation) {
        GraphOrientation.Y_OF_X -> fallbackViewport.right
        GraphOrientation.X_OF_Y -> fallbackViewport.bottom
    }
    val start = graph.domainStart ?: viewportStart
    val end = graph.domainEnd ?: viewportEnd
    return orderedRange(start, end)
}

private fun axisInGraphRange(graph: GeoObject.FunctionGraph, axis: Float, viewport: RectF?): Boolean {
    val range = graphAxisRange(graph, viewport) ?: return false
    return axis in range.start - NUMERICAL_EPSILON..range.end + NUMERICAL_EPSILON
}

private fun representedLineAxisRange(
    line: GeoObject.LineSegment,
    orientation: GraphOrientation,
    viewport: RectF?
): AxisRange? {
    val represented = sampleRepresentedLine(line, viewport)
    if (represented.size < 2) {
        return null
    }
    val values = represented.map { point ->
        when (orientation) {
            GraphOrientation.Y_OF_X -> point.x
            GraphOrientation.X_OF_Y -> point.y
        }
    }
    return orderedRange(values.minOrNull() ?: return null, values.maxOrNull() ?: return null)
}

private fun pointOnRepresentedLine(point: Offset, line: GeoObject.LineSegment): Boolean {
    val start = Offset(line.startX, line.startY)
    val end = Offset(line.endX, line.endY)
    val vector = end - start
    val lengthSquared = vector.x * vector.x + vector.y * vector.y
    if (lengthSquared <= NUMERICAL_EPSILON) {
        return distance(point, start) <= 0.25f
    }
    if (distanceToLine(point, MathLine(start, end)) > 0.25f) {
        return false
    }
    val t = ((point.x - start.x) * vector.x + (point.y - start.y) * vector.y) / lengthSquared
    return when (line.representation) {
        LineRepresentation.SEGMENT -> t in -NUMERICAL_EPSILON..1f + NUMERICAL_EPSILON
        LineRepresentation.RAY -> t >= -NUMERICAL_EPSILON
        LineRepresentation.LINE -> true
    }
}

private fun boundaryPointOnLine(line: GeoObject.LineSegment, xValue: Float): Offset? {
    val start = Offset(line.startX, line.startY)
    val end = Offset(line.endX, line.endY)
    val dx = end.x - start.x
    if (abs(dx) <= NUMERICAL_EPSILON) {
        return if (abs(start.x - xValue) <= 0.001f) {
            when (line.representation) {
                LineRepresentation.SEGMENT -> listOf(start, end).maxByOrNull { abs(it.y) }
                LineRepresentation.RAY -> start
                LineRepresentation.LINE -> null
            }
        } else {
            null
        }
    }
    val t = (xValue - start.x) / dx
    val point = Offset(xValue, start.y + t * (end.y - start.y))
    return if (pointOnRepresentedLine(point, line)) point else null
}

private fun projectGuessToLineRange(guess: Offset, line: GeoObject.LineSegment, xRange: AxisRange): Offset {
    val projected = projectPointToLine(guess, lineFrom(line))
    val clampedX = projected.x.coerceIn(xRange.start, xRange.end)
    return boundaryPointOnLine(line, clampedX) ?: projected
}

private fun verticalCircleIntersections(circle: GeoObject.Circle, xValue: Float): List<Offset> {
    val dx = xValue - circle.centerX
    val inside = circle.radius * circle.radius - dx * dx
    if (inside < -NUMERICAL_EPSILON) {
        return emptyList()
    }
    val offsetY = kotlin.math.sqrt(inside.coerceAtLeast(0f))
    val first = Offset(xValue, circle.centerY + offsetY)
    if (offsetY <= NUMERICAL_EPSILON) {
        return listOf(first)
    }
    return listOf(first, Offset(xValue, circle.centerY - offsetY))
}

private fun orderedRange(start: Float, end: Float): AxisRange? {
    if (!start.isFinite() || !end.isFinite()) {
        return null
    }
    val left = min(start, end)
    val right = max(start, end)
    if (right - left <= NUMERICAL_EPSILON) {
        return null
    }
    return AxisRange(left, right)
}

private fun AxisRange.intersect(other: AxisRange): AxisRange? {
    return orderedRange(max(start, other.start), min(end, other.end))
}

private fun AxisRange.containsX(value: Float): Boolean {
    return value in start - NUMERICAL_EPSILON..end + NUMERICAL_EPSILON
}

private fun sampledCurveIntersections(first: GeoObject, second: GeoObject, viewport: RectF?): List<Offset> {
    val firstPolyline = sampleGeoObject(first, viewport)
    val secondPolyline = sampleGeoObject(second, viewport)
    if (firstPolyline.size < 2 || secondPolyline.size < 2) {
        return emptyList()
    }

    val intersections = mutableListOf<Offset>()
    for (index1 in 1 until firstPolyline.size) {
        val firstStart = firstPolyline[index1 - 1]
        val firstEnd = firstPolyline[index1]
            if (!firstStart.x.isFinite() || !firstStart.y.isFinite() || !firstEnd.x.isFinite() || !firstEnd.y.isFinite()) {
            continue
        }
        for (index2 in 1 until secondPolyline.size) {
            val secondStart = secondPolyline[index2 - 1]
            val secondEnd = secondPolyline[index2]
                if (!secondStart.x.isFinite() || !secondStart.y.isFinite() || !secondEnd.x.isFinite() || !secondEnd.y.isFinite()) {
                continue
            }
            val intersection = segmentIntersection(firstStart, firstEnd, secondStart, secondEnd)
            if (intersection != null) {
                intersections += intersection
            }
        }
    }
    return intersections
}

fun sampleGeoObject(geoObject: GeoObject, viewport: RectF? = null, sampleCount: Int = 96): List<Offset> {
    return when (geoObject) {
        is GeoObject.Point -> listOf(Offset(geoObject.x, geoObject.y))
        is GeoObject.LineSegment -> sampleRepresentedLine(geoObject, viewport)
        is GeoObject.Circle -> sampleCircle(geoObject, sampleCount)
        is GeoObject.FunctionGraph -> {
            val rect = viewport ?: RectF(-240f, -180f, 240f, 180f)
            sampleFunctionGraph(geoObject, rect)
        }
    }
}

private fun sampleRepresentedLine(line: GeoObject.LineSegment, viewport: RectF?): List<Offset> {
    val start = Offset(line.startX, line.startY)
    val end = Offset(line.endX, line.endY)
    if (line.representation == LineRepresentation.SEGMENT) {
        return listOf(start, end)
    }

    val direction = normalizeVector(end - start)
    val extension = viewport?.let { rect ->
        val center = Offset(rect.centerX(), rect.centerY())
        val diagonal = hypot(rect.width(), rect.height()).coerceAtLeast(1f)
        max(distance(start, center), distance(end, center)) + diagonal * 1.5f
    }?.coerceAtLeast(LARGE_LINE_LENGTH) ?: LARGE_LINE_LENGTH

    return when (line.representation) {
        LineRepresentation.SEGMENT -> listOf(start, end)
        LineRepresentation.RAY -> listOf(
            start,
            Offset(start.x + direction.x * extension, start.y + direction.y * extension)
        )
        LineRepresentation.LINE -> listOf(
            Offset(start.x - direction.x * extension, start.y - direction.y * extension),
            Offset(start.x + direction.x * extension, start.y + direction.y * extension)
        )
    }
}

private fun sampleCircle(circle: GeoObject.Circle, sampleCount: Int): List<Offset> {
    val count = sampleCount.coerceAtLeast(12)
    return List(count + 1) { index ->
        val angle = (index / count.toFloat()) * Math.PI * 2.0
        Offset(
            x = circle.centerX + cos(angle).toFloat() * circle.radius,
            y = circle.centerY + sin(angle).toFloat() * circle.radius
        )
    }
}

private fun sampleZeroCandidates(
    expression: ExpressionWrapper,
    variableName: String,
    start: Float,
    end: Float,
    orientation: GraphOrientation
): List<Offset> {
    val sampleCount = 120
    val step = ((end - start) / sampleCount).coerceAtLeast(1e-3f)
    val candidates = mutableListOf<Offset>()
    var previousAxis = start
    var previousValue = evaluateWrappedExpression(expression, variableName, previousAxis, orientation)
    var axis = start + step
    while (axis <= end + NUMERICAL_EPSILON) {
        val value = evaluateWrappedExpression(expression, variableName, axis, orientation)
        if (previousValue != null && value != null) {
            if (abs(value) <= NUMERICAL_EPSILON) {
                candidates += axisValueToPoint(axis, value, orientation)
            } else if (previousValue.sign() != value.sign()) {
                val rootAxis = bisectRoot(expression, variableName, previousAxis, axis, orientation)
                if (rootAxis != null) {
                    val rootValue = evaluateWrappedExpression(expression, variableName, rootAxis, orientation)
                    if (rootValue != null) {
                        candidates += axisValueToPoint(rootAxis, rootValue, orientation)
                    }
                }
            }
        }
        previousAxis = axis
        previousValue = value
        axis += step
    }
    return candidates
}

private fun sampleGraphExtremumCandidates(
    expression: ExpressionWrapper,
    variableName: String,
    start: Float,
    end: Float,
    orientation: GraphOrientation,
    findMax: Boolean
): List<Offset> {
    val sampleCount = 240
    val step = ((end - start) / sampleCount).coerceAtLeast(1e-3f)
    val samples = mutableListOf<Pair<Float, Float>>()
    var axis = start
    while (axis <= end + NUMERICAL_EPSILON) {
        val value = evaluateWrappedExpression(expression, variableName, axis, orientation)
        if (value != null && value.isFinite()) {
            samples += axis to value
        }
        axis += step
    }
    if (samples.isEmpty()) {
        return emptyList()
    }

    val candidates = mutableListOf<Offset>()
    samples.firstOrNull()?.let { (sampleAxis, _) ->
        val refinedAxis = refineExtremum(expression, variableName, sampleAxis, step, orientation, findMax)
        val refinedValue = evaluateWrappedExpression(expression, variableName, refinedAxis, orientation)
        if (refinedValue != null) {
            candidates += axisValueToPoint(refinedAxis, refinedValue, orientation)
        }
    }
    samples.lastOrNull()?.let { (sampleAxis, _) ->
        val refinedAxis = refineExtremum(expression, variableName, sampleAxis, step, orientation, findMax)
        val refinedValue = evaluateWrappedExpression(expression, variableName, refinedAxis, orientation)
        if (refinedValue != null) {
            val point = axisValueToPoint(refinedAxis, refinedValue, orientation)
            if (candidates.none { distance(it, point) <= 0.25f }) {
                candidates += point
            }
        }
    }
    for (index in 1 until samples.lastIndex) {
        val previousValue = samples[index - 1].second
        val currentAxis = samples[index].first
        val currentValue = samples[index].second
        val nextValue = samples[index + 1].second
        val isCandidate = if (findMax) {
            currentValue >= previousValue && currentValue >= nextValue
        } else {
            currentValue <= previousValue && currentValue <= nextValue
        }
        if (!isCandidate) {
            continue
        }
        val refinedAxis = refineExtremum(expression, variableName, currentAxis, step, orientation, findMax)
        val refinedValue = evaluateWrappedExpression(expression, variableName, refinedAxis, orientation)
        if (refinedValue != null) {
            val point = axisValueToPoint(refinedAxis, refinedValue, orientation)
            if (candidates.none { distance(it, point) <= 0.25f }) {
                candidates += point
            }
        }
    }
    return candidates
}

private fun zeroCandidatesOnLine(
    line: GeoObject.LineSegment,
    searchStartValue: Float?,
    searchEndValue: Float?
): List<Offset> {
    val xRange = searchStartValue?.let { start ->
        searchEndValue?.let { end -> orderedRange(start, end) }
    }
    val representedStart = Offset(line.startX, line.startY)
    val representedEnd = Offset(line.endX, line.endY)
    if (abs(line.startY) <= NUMERICAL_EPSILON && abs(line.endY) <= NUMERICAL_EPSILON) {
        val candidateX = when {
            xRange != null -> xRange.start.coerceAtLeast(min(line.startX, line.endX))
            else -> representedStart.x
        }
        val point = Offset(candidateX, 0f)
        return listOf(point).filter { pointOnRepresentedLine(it, line) && xRange?.containsX(it.x) != false }
    }
    val xAxis = GeoObject.LineSegment(-LARGE_LINE_LENGTH, 0f, LARGE_LINE_LENGTH, 0f, representation = LineRepresentation.LINE)
    return intersectionsBetween(line, xAxis, null).filter { point -> xRange?.containsX(point.x) != false && pointOnRepresentedLine(point, line) }
}

private fun zeroCandidatesOnCircle(
    circle: GeoObject.Circle,
    searchStartValue: Float?,
    searchEndValue: Float?
): List<Offset> {
    val xRange = searchStartValue?.let { start ->
        searchEndValue?.let { end -> orderedRange(start, end) }
    }
    val xAxis = GeoObject.LineSegment(-LARGE_LINE_LENGTH, 0f, LARGE_LINE_LENGTH, 0f, representation = LineRepresentation.LINE)
    return intersectionsBetween(circle, xAxis, null).filter { point -> xRange?.containsX(point.x) != false }
}

private fun extremumCandidatesOnLine(
    line: GeoObject.LineSegment,
    searchStartValue: Float?,
    searchEndValue: Float?,
    guess: Offset
): List<Offset> {
    val xRange = searchStartValue?.let { start ->
        searchEndValue?.let { end -> orderedRange(start, end) }
    } ?: return emptyList()
    val candidates = mutableListOf<Offset>()
    boundaryPointOnLine(line, xRange.start)?.let { candidates += it }
    boundaryPointOnLine(line, xRange.end)?.let { point ->
        if (candidates.none { distance(it, point) <= 0.25f }) {
            candidates += point
        }
    }
    if (line.representation == LineRepresentation.SEGMENT || line.representation == LineRepresentation.RAY) {
        val endpoints = listOf(Offset(line.startX, line.startY), Offset(line.endX, line.endY))
        endpoints.filter { point -> xRange.containsX(point.x) && pointOnRepresentedLine(point, line) }.forEach { point ->
            if (candidates.none { distance(it, point) <= 0.25f }) {
                candidates += point
            }
        }
    }
    return candidates.ifEmpty { listOf(projectGuessToLineRange(guess, line, xRange)).filter { pointOnRepresentedLine(it, line) } }
}

private fun extremumCandidatesOnCircle(
    circle: GeoObject.Circle,
    searchStartValue: Float?,
    searchEndValue: Float?,
    findMax: Boolean
): List<Offset> {
    val xRange = searchStartValue?.let { start ->
        searchEndValue?.let { end -> orderedRange(start, end) }
    } ?: return emptyList()
    val candidates = mutableListOf<Offset>()
    val centerX = circle.centerX
    if (xRange.containsX(centerX)) {
        candidates += Offset(centerX, if (findMax) circle.centerY + circle.radius else circle.centerY - circle.radius)
    }
    verticalCircleIntersections(circle, xRange.start).forEach { point ->
        if (candidates.none { distance(it, point) <= 0.25f }) {
            candidates += point
        }
    }
    verticalCircleIntersections(circle, xRange.end).forEach { point ->
        if (candidates.none { distance(it, point) <= 0.25f }) {
            candidates += point
        }
    }
    if (candidates.isEmpty()) {
        return emptyList()
    }
    val bestValue = candidates.maxOfOrNull { if (findMax) it.y else -it.y } ?: return emptyList()
    return candidates.filter { point -> abs((if (findMax) point.y else -point.y) - bestValue) <= 0.001f }
}

private fun refineExtremum(
    expression: ExpressionWrapper,
    variableName: String,
    guessAxis: Float,
    step: Float,
    orientation: GraphOrientation,
    findMax: Boolean
): Float {
    var bestAxis = guessAxis
    var bestValue = evaluateWrappedExpression(expression, variableName, guessAxis, orientation) ?: return guessAxis
    val left = guessAxis - step
    val right = guessAxis + step
    var axis = left
    while (axis <= right + NUMERICAL_EPSILON) {
        val value = evaluateWrappedExpression(expression, variableName, axis, orientation)
        if (value != null) {
            val isBetter = if (findMax) value > bestValue else value < bestValue
            if (isBetter) {
                bestValue = value
                bestAxis = axis
            }
        }
        axis += step / 8f
    }
    return bestAxis
}

private fun bisectRoot(
    expression: ExpressionWrapper,
    variableName: String,
    start: Float,
    end: Float,
    orientation: GraphOrientation
): Float? {
    var left = start
    var right = end
    var leftValue = evaluateWrappedExpression(expression, variableName, left, orientation) ?: return null
    var rightValue = evaluateWrappedExpression(expression, variableName, right, orientation) ?: return null
    if (leftValue.sign() == rightValue.sign()) {
        return null
    }
    repeat(32) {
        val middle = (left + right) * 0.5f
        val middleValue = evaluateWrappedExpression(expression, variableName, middle, orientation) ?: return null
        if (abs(middleValue) <= NUMERICAL_EPSILON) {
            return middle
        }
        if (leftValue.sign() != middleValue.sign()) {
            right = middle
            rightValue = middleValue
        } else {
            left = middle
            leftValue = middleValue
        }
    }
    return (left + right) * 0.5f
}

private data class ExpressionWrapper(
    val expression: String,
    val variableName: String
)

private fun evaluateWrappedExpression(
    wrapper: ExpressionWrapper,
    variableName: String,
    axis: Float,
    orientation: GraphOrientation
): Float? {
    val expression = buildExpression(wrapper.expression, variableName) ?: return null
    return when (orientation) {
        GraphOrientation.Y_OF_X -> evaluateExpression(expression, variableName, axis)
        GraphOrientation.X_OF_Y -> evaluateExpression(expression, variableName, axis)
    }
}

private fun evaluateGraphAt(graph: GeoObject.FunctionGraph, axisValue: Float): Float? {
    val normalized = normalizeMathExpression(graph.expression, graph.variableName)
    val expression = buildExpression(normalized, graph.variableName) ?: return null
    return evaluateExpression(expression, graph.variableName, axisValue)
}

private fun axisValueToPoint(axisValue: Float, dependentValue: Float, orientation: GraphOrientation): Offset {
    return when (orientation) {
        GraphOrientation.Y_OF_X -> Offset(axisValue, dependentValue)
        GraphOrientation.X_OF_Y -> Offset(dependentValue, axisValue)
    }
}

private fun normalizeVector(vector: Offset): Offset {
    val length = hypot(vector.x, vector.y)
    return if (length <= NUMERICAL_EPSILON) Offset(1f, 0f) else Offset(vector.x / length, vector.y / length)
}

private fun normalizedDirection(startX: Float, startY: Float, endX: Float, endY: Float): Offset {
    return normalizeVector(Offset(endX - startX, endY - startY))
}

private fun normalized(vector: Offset): Offset {
    return normalizeVector(vector)
}

fun projectPointToLine(point: Offset, line: MathLine): Offset {
    val lineVector = Offset(line.end.x - line.start.x, line.end.y - line.start.y)
    val lengthSquared = lineVector.x * lineVector.x + lineVector.y * lineVector.y
    if (lengthSquared <= NUMERICAL_EPSILON) {
        return line.start
    }

    val pointVector = Offset(point.x - line.start.x, point.y - line.start.y)
    val t = ((pointVector.x * lineVector.x) + (pointVector.y * lineVector.y)) / lengthSquared
    return Offset(
        x = line.start.x + lineVector.x * t,
        y = line.start.y + lineVector.y * t
    )
}

private fun distanceToLine(point: Offset, line: MathLine): Float {
    val lineVector = Offset(line.end.x - line.start.x, line.end.y - line.start.y)
    val pointVector = Offset(point.x - line.start.x, point.y - line.start.y)
    val area = abs(lineVector.x * pointVector.y - lineVector.y * pointVector.x)
    val length = hypot(lineVector.x, lineVector.y)
    return if (length <= NUMERICAL_EPSILON) distance(point, line.start) else area / length
}

private fun lineFrom(segment: GeoObject.LineSegment): MathLine {
    return MathLine(Offset(segment.startX, segment.startY), Offset(segment.endX, segment.endY))
}

private fun circleFrom(circle: GeoObject.Circle): MathCircle {
    return MathCircle(Offset(circle.centerX, circle.centerY), circle.radius)
}

private fun segmentIntersection(firstStart: Offset, firstEnd: Offset, secondStart: Offset, secondEnd: Offset): Offset? {
    val x1 = firstStart.x
    val y1 = firstStart.y
    val x2 = firstEnd.x
    val y2 = firstEnd.y
    val x3 = secondStart.x
    val y3 = secondStart.y
    val x4 = secondEnd.x
    val y4 = secondEnd.y

    val denominator = (x1 - x2) * (y3 - y4) - (y1 - y2) * (x3 - x4)
    if (abs(denominator) <= NUMERICAL_EPSILON) {
        return null
    }

    val det1 = x1 * y2 - y1 * x2
    val det2 = x3 * y4 - y3 * x4
    val px = (det1 * (x3 - x4) - (x1 - x2) * det2) / denominator
    val py = (det1 * (y3 - y4) - (y1 - y2) * det2) / denominator

    if (!pointWithinBounds(px, py, firstStart, firstEnd) || !pointWithinBounds(px, py, secondStart, secondEnd)) {
        return null
    }

    return Offset(px, py)
}

private fun pointWithinBounds(x: Float, y: Float, start: Offset, end: Offset): Boolean {
    return x in min(start.x, end.x) - NUMERICAL_EPSILON..max(start.x, end.x) + NUMERICAL_EPSILON &&
        y in min(start.y, end.y) - NUMERICAL_EPSILON..max(start.y, end.y) + NUMERICAL_EPSILON
}

private fun pointAcrossLine(point: Offset, axisStart: Offset, axisEnd: Offset): Offset {
    val axisVector = normalizeVector(Offset(axisEnd.x - axisStart.x, axisEnd.y - axisStart.y))
    val pointVector = Offset(point.x - axisStart.x, point.y - axisStart.y)
    val projectionLength = pointVector.x * axisVector.x + pointVector.y * axisVector.y
    val projection = Offset(axisStart.x + axisVector.x * projectionLength, axisStart.y + axisVector.y * projectionLength)
    return Offset(projection.x * 2f - point.x, projection.y * 2f - point.y)
}

private fun rotatePoint(point: Offset, pivot: Offset, radians: Double): Offset {
    val translatedX = point.x - pivot.x
    val translatedY = point.y - pivot.y
    val rotatedX = translatedX * cos(radians) - translatedY * sin(radians)
    val rotatedY = translatedX * sin(radians) + translatedY * cos(radians)
    return Offset((rotatedX + pivot.x).toFloat(), (rotatedY + pivot.y).toFloat())
}

private fun rotateX(x: Float, y: Float, pivot: Offset, radians: Double): Float {
    return rotatePoint(Offset(x, y), pivot, radians).x
}

private fun rotateY(x: Float, y: Float, pivot: Offset, radians: Double): Float {
    return rotatePoint(Offset(x, y), pivot, radians).y
}

private fun Float.sign(): Float {
    return when {
        this > NUMERICAL_EPSILON -> 1f
        this < -NUMERICAL_EPSILON -> -1f
        else -> 0f
    }
}
