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
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

private const val LARGE_LINE_LENGTH = 10_000.0
private const val GEOMETRY_EPSILON = 1e-9
private const val NUMERICAL_EPSILON = 1e-4f
private const val FUNCTION_ROOT_TOLERANCE = 1e-6
private const val FUNCTION_VIEWPORT_EXPANSION_FRACTION = 0.05f

fun midpoint(first: MathPoint, second: MathPoint): MathPoint {
    return MathPoint((first.x + second.x) * 0.5, (first.y + second.y) * 0.5)
}

fun nDivisionPoints(first: MathPoint, second: MathPoint, n: Int): List<MathPoint> {
    if (n <= 1) {
        return emptyList()
    }
    return (1 until n).map { index ->
        val fraction = index / n.toDouble()
        MathPoint(
            x = first.x + (second.x - first.x) * fraction,
            y = first.y + (second.y - first.y) * fraction
        )
    }
}

fun circleThroughThreePoints(first: MathPoint, second: MathPoint, third: MathPoint): MathCircle? {
    val bx = second.x - first.x
    val by = second.y - first.y
    val cx = third.x - first.x
    val cy = third.y - first.y
    val determinant = 2.0 * (bx * cy - by * cx)
    if (abs(determinant) <= 1e-10) {
        return null
    }

    val bSquared = bx * bx + by * by
    val cSquared = cx * cx + cy * cy
    val centerX = first.x + (bSquared * cy - cSquared * by) / determinant
    val centerY = first.y + (bx * cSquared - cx * bSquared) / determinant
    val center = MathPoint(centerX, centerY)
    val radius = center.distanceTo(first)
    if (!radius.isFinite() || radius <= GEOMETRY_EPSILON) {
        return null
    }
    return MathCircle(
        center = center,
        radius = radius,
    )
}

fun parallelLineThrough(reference: GeoObject.LineSegment, through: MathPoint, length: Double = LARGE_LINE_LENGTH): GeoObject.LineSegment {
    val direction = normalizedDirection(reference.startX, reference.startY, reference.endX, reference.endY)
    val halfLength = length * 0.5
    val start = MathPoint(through.x - direction.x * halfLength, through.y - direction.y * halfLength)
    val end = MathPoint(through.x + direction.x * halfLength, through.y + direction.y * halfLength)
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

fun perpendicularLineThrough(reference: GeoObject.LineSegment, through: MathPoint, length: Double = LARGE_LINE_LENGTH): GeoObject.LineSegment {
    val direction = normalizedDirection(reference.startX, reference.startY, reference.endX, reference.endY)
    val perpendicular = MathPoint(-direction.y, direction.x)
    val halfLength = length * 0.5
    val start = MathPoint(through.x - perpendicular.x * halfLength, through.y - perpendicular.y * halfLength)
    val end = MathPoint(through.x + perpendicular.x * halfLength, through.y + perpendicular.y * halfLength)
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

fun perpendicularBisector(reference: GeoObject.LineSegment, length: Double = LARGE_LINE_LENGTH): GeoObject.LineSegment {
    return perpendicularLineThrough(reference, midpoint(MathPoint(reference.startX, reference.startY), MathPoint(reference.endX, reference.endY)), length)
}

fun extendedLine(segment: GeoObject.LineSegment, length: Double = LARGE_LINE_LENGTH): GeoObject.LineSegment {
    val direction = normalizedDirection(segment.startX, segment.startY, segment.endX, segment.endY)
    val halfLength = length * 0.5
    val center = midpoint(MathPoint(segment.startX, segment.startY), MathPoint(segment.endX, segment.endY))
    val start = MathPoint(center.x - direction.x * halfLength, center.y - direction.y * halfLength)
    val end = MathPoint(center.x + direction.x * halfLength, center.y + direction.y * halfLength)
    return segment.copy(
        startX = start.x,
        startY = start.y,
        endX = end.x,
        endY = end.y,
        representation = LineRepresentation.LINE
    )
}

fun tangentLine(circle: GeoObject.Circle, through: MathPoint, length: Double = LARGE_LINE_LENGTH): GeoObject.LineSegment {
    val center = MathPoint(circle.centerX, circle.centerY)
    val radial = normalizedDirection(center.x, center.y, through.x, through.y)
    val tangentDirection = MathPoint(-radial.y, radial.x)
    val anchor = if (center.distanceTo(through) <= GEOMETRY_EPSILON) {
        MathPoint(circle.centerX + circle.radius, circle.centerY)
    } else {
        val direction = normalizedDirection(center.x, center.y, through.x, through.y)
        MathPoint(center.x + direction.x * circle.radius, center.y + direction.y * circle.radius)
    }
    val halfLength = length * 0.5
    val start = MathPoint(anchor.x - tangentDirection.x * halfLength, anchor.y - tangentDirection.y * halfLength)
    val end = MathPoint(anchor.x + tangentDirection.x * halfLength, anchor.y + tangentDirection.y * halfLength)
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

fun angleBisector(first: MathPoint, vertex: MathPoint, second: MathPoint, length: Double = LARGE_LINE_LENGTH): GeoObject.LineSegment {
    val firstDirection = normalizedDirection(vertex.x, vertex.y, first.x, first.y)
    val secondDirection = normalizedDirection(vertex.x, vertex.y, second.x, second.y)
    var bisector = MathPoint(firstDirection.x + secondDirection.x, firstDirection.y + secondDirection.y)
    if (abs(bisector.x) <= GEOMETRY_EPSILON && abs(bisector.y) <= GEOMETRY_EPSILON) {
        bisector = MathPoint(-firstDirection.y, firstDirection.x)
    }
    val direction = normalized(bisector)
    val halfLength = length * 0.5
    val start = MathPoint(vertex.x - direction.x * halfLength, vertex.y - direction.y * halfLength)
    val end = MathPoint(vertex.x + direction.x * halfLength, vertex.y + direction.y * halfLength)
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

fun rotateObject(objectToRotate: GeoObject, pivot: MathPoint, degrees: Double): GeoObject {
    val radians = Math.toRadians(degrees)
    return when (objectToRotate) {
        is GeoObject.Point -> rotatePoint(MathPoint(objectToRotate.x, objectToRotate.y), pivot, radians).let { point ->
            objectToRotate.copy(x = point.x, y = point.y)
        }

        is GeoObject.LineSegment -> {
            val start = rotatePoint(MathPoint(objectToRotate.startX, objectToRotate.startY), pivot, radians)
            val end = rotatePoint(MathPoint(objectToRotate.endX, objectToRotate.endY), pivot, radians)
            objectToRotate.copy(
                startX = start.x, startY = start.y, endX = end.x, endY = end.y,
            )
        }

        is GeoObject.Circle -> {
            val center = rotatePoint(MathPoint(objectToRotate.centerX, objectToRotate.centerY), pivot, radians)
            objectToRotate.copy(
                centerX = center.x, centerY = center.y,
            )
        }

        is GeoObject.FunctionGraph, is GeoObject.Curve -> objectToRotate
    }
}

fun mirrorObjectAcrossPoint(objectToMirror: GeoObject, center: MathPoint): GeoObject {
    return rotateObject(objectToMirror, center, 180.0)
}

fun mirrorObjectAcrossLine(objectToMirror: GeoObject, axisStart: MathPoint, axisEnd: MathPoint): GeoObject {
    return when (objectToMirror) {
        is GeoObject.Point -> mirrorPoint(MathPoint(objectToMirror.x, objectToMirror.y), axisStart, axisEnd).let { point ->
            objectToMirror.copy(x = point.x, y = point.y)
        }
        is GeoObject.LineSegment -> {
            val start = mirrorPoint(MathPoint(objectToMirror.startX, objectToMirror.startY), axisStart, axisEnd)
            val end = mirrorPoint(MathPoint(objectToMirror.endX, objectToMirror.endY), axisStart, axisEnd)
            objectToMirror.copy(
                startX = start.x, startY = start.y, endX = end.x, endY = end.y,
            )
        }
        is GeoObject.Circle -> {
            val center = mirrorPoint(MathPoint(objectToMirror.centerX, objectToMirror.centerY), axisStart, axisEnd)
            objectToMirror.copy(
                centerX = center.x, centerY = center.y,
            )
        }
        is GeoObject.FunctionGraph, is GeoObject.Curve -> objectToMirror
    }
}

private fun rotatePoint(point: MathPoint, pivot: MathPoint, radians: Double): MathPoint {
    val translatedX = point.x - pivot.x
    val translatedY = point.y - pivot.y
    val cosine = cos(radians)
    val sine = sin(radians)
    return MathPoint(
        x = pivot.x + translatedX * cosine - translatedY * sine,
        y = pivot.y + translatedX * sine + translatedY * cosine,
    )
}

private fun mirrorPoint(point: MathPoint, axisStart: MathPoint, axisEnd: MathPoint): MathPoint {
    val startX = axisStart.x
    val startY = axisStart.y
    val dx = axisEnd.x - startX
    val dy = axisEnd.y - startY
    val lengthSquared = dx * dx + dy * dy
    if (lengthSquared <= 1e-18) return point
    val projection = ((point.x - startX) * dx + (point.y - startY) * dy) / lengthSquared
    val projectedX = startX + projection * dx
    val projectedY = startY + projection * dy
    return MathPoint(2.0 * projectedX - point.x, 2.0 * projectedY - point.y)
}

fun measureGeoObject(geoObject: GeoObject): List<MathMeasurement> {
    return geoObject.measurements()
}

fun nearestIntersection(
    objects: List<GeoObject>,
    guess: MathPoint,
    searchRadiusPx: Double? = null,
    searchStartValue: Double? = null,
    searchEndValue: Double? = null,
    viewport: RectF? = null,
    searchOrientation: GraphOrientation = GraphOrientation.Y_OF_X,
    solver: MathGraphSolver,
): MathPoint? {
    val candidates = mutableListOf<MathPoint>()
    val searchBounds = objects.map { intersectionSearchBounds(it, viewport) }
    for (firstIndex in 0 until objects.lastIndex) {
        for (secondIndex in firstIndex + 1 until objects.size) {
            val firstBounds = searchBounds[firstIndex]
            val secondBounds = searchBounds[secondIndex]
            if (firstBounds != null && secondBounds != null && !RectF.intersects(firstBounds, secondBounds)) {
                continue
            }
            candidates += intersectionsBetween(objects[firstIndex], objects[secondIndex], viewport, solver)
        }
    }
    val limitedCandidates = searchRadiusPx?.let { radius ->
        candidates.filter { candidate -> candidate.distanceTo(guess) <= radius }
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
    return rangedCandidates.minByOrNull { it.distanceTo(guess) }
}

/**
 * P7-C3: [nearestIntersection], with the chosen point refined against the exact solution set of the
 * pair that produced it when a function is involved (line/circle pairs are exact through recipes).
 */
internal fun nearestIntersectionSolved(
    objects: List<GeoObject>,
    guess: MathPoint,
    searchRadiusPx: Double? = null,
    searchStartValue: Double? = null,
    searchEndValue: Double? = null,
    viewport: RectF? = null,
    searchOrientation: GraphOrientation = GraphOrientation.Y_OF_X,
    solver: MathGraphSolver,
): MathConstructedPoint? {
    val candidates = mutableListOf<Pair<MathPoint, FunctionCrossing?>>()
    val searchBounds = objects.map { intersectionSearchBounds(it, viewport) }
    for (firstIndex in 0 until objects.lastIndex) {
        for (secondIndex in firstIndex + 1 until objects.size) {
            val firstBounds = searchBounds[firstIndex]
            val secondBounds = searchBounds[secondIndex]
            if (firstBounds != null && secondBounds != null && !RectF.intersects(firstBounds, secondBounds)) continue
            val first = objects[firstIndex]; val second = objects[secondIndex]
            val crossing = if (first !is GeoObject.Point && second !is GeoObject.Point &&
                (first is GeoObject.FunctionGraph || second is GeoObject.FunctionGraph)) functionCrossing(first, second, viewport, solver) else null
            if (crossing != null) crossing.points.forEach { candidates += it to crossing }
            else intersectionsBetween(first, second, viewport, solver).forEach { candidates += it to null }
        }
    }
    val limited = searchRadiusPx?.let { radius -> candidates.filter { it.first.distanceTo(guess) <= radius } } ?: candidates
    val ranged = if (searchStartValue != null && searchEndValue != null) {
        val minValue = min(searchStartValue, searchEndValue)
        val maxValue = max(searchStartValue, searchEndValue)
        limited.filter { (candidate, _) ->
            when (searchOrientation) {
                GraphOrientation.Y_OF_X -> candidate.x in minValue..maxValue
                GraphOrientation.X_OF_Y -> candidate.y in minValue..maxValue
            }
        }
    } else limited
    val (chosen, crossing) = ranged.minByOrNull { it.first.distanceTo(guess) } ?: return null
    return crossing?.let { solver.refineExact(chosen, it.problem, it.graph, it.operands) } ?: MathConstructedPoint(chosen)
}

/**
 * The exact-geometry recipe for an intersection point the host chose: the line/circle pair whose
 * own intersection set contains exactly [point]. Function crossings are numerical and have none.
 */
internal fun intersectionRecipe(objects: List<GeoObject>, point: MathPoint): MathExactRecipe? {
    val shapes = objects.filter { it is GeoObject.LineSegment || it is GeoObject.Circle }
    val keys = listOf("x", "y")
    for (i in 0 until shapes.lastIndex) for (j in i + 1 until shapes.size) {
        val (first, second) = shapes[i] to shapes[j]
        val hit = intersectionsBetween(first, second, null, PureGeometryOnly).any { it.x.toBits() == point.x.toBits() && it.y.toBits() == point.y.toBits() }
        if (!hit) continue
        fun line(l: GeoObject.LineSegment) = listOf(l.startX, l.startY, l.endX, l.endY)
        fun circle(c: GeoObject.Circle) = listOf(c.centerX, c.centerY, c.radius)
        return when {
            first is GeoObject.LineSegment && second is GeoObject.LineSegment -> recipe(MathExactKind.LINE_LINE, line(first) + line(second), keys)
            first is GeoObject.LineSegment && second is GeoObject.Circle -> recipe(MathExactKind.LINE_CIRCLE, line(first) + circle(second), keys)
            first is GeoObject.Circle && second is GeoObject.LineSegment -> recipe(MathExactKind.LINE_CIRCLE, line(second) + circle(first), keys)
            first is GeoObject.Circle && second is GeoObject.Circle -> recipe(MathExactKind.CIRCLE_CIRCLE, circle(first) + circle(second), keys)
            else -> null
        }
    }
    return null
}

/** Conservative broad-phase bounds; null means the pair must proceed to exact intersection. */
private fun intersectionSearchBounds(geoObject: GeoObject, viewport: RectF?): RectF? = when (geoObject) {
    // Point intersections accept distances up to the *other* object's stroke width. A point's
    // bounds alone cannot conservatively cover that tolerance, so leave these pairs to the
    // exact intersection check.
    // P7-B4: curves have no host intersection yet (P7-C); the exact check returns none.
    is GeoObject.Point, is GeoObject.Curve -> null
    is GeoObject.Circle -> RectF(
        (geoObject.centerX - geoObject.radius).toFloat() - NUMERICAL_EPSILON,
        (geoObject.centerY - geoObject.radius).toFloat() - NUMERICAL_EPSILON,
        (geoObject.centerX + geoObject.radius).toFloat() + NUMERICAL_EPSILON,
        (geoObject.centerY + geoObject.radius).toFloat() + NUMERICAL_EPSILON,
    )
    is GeoObject.LineSegment -> {
        if (geoObject.representation != LineRepresentation.SEGMENT && viewport == null) {
            null
        } else {
            val points = sampleRepresentedLine(geoObject, viewport)
            RectF(
                points.minOf(Offset::x) - NUMERICAL_EPSILON,
                points.minOf(Offset::y) - NUMERICAL_EPSILON,
                points.maxOf(Offset::x) + NUMERICAL_EPSILON,
                points.maxOf(Offset::y) + NUMERICAL_EPSILON,
            )
        }
    }
    is GeoObject.FunctionGraph -> viewport?.let { source ->
        val expanded = RectF(source).apply {
            inset(
                -width() * FUNCTION_VIEWPORT_EXPANSION_FRACTION,
                -height() * FUNCTION_VIEWPORT_EXPANSION_FRACTION,
            )
        }
        val axisRange = graphAxisRange(geoObject, expanded) ?: return@let null
        when (geoObject.orientation) {
            GraphOrientation.Y_OF_X -> RectF(
                axisRange.start.toFloat(), expanded.top, axisRange.end.toFloat(), expanded.bottom,
            )
            GraphOrientation.X_OF_Y -> RectF(
                expanded.left, axisRange.start.toFloat(), expanded.right, axisRange.end.toFloat(),
            )
        }
    }
}

fun nearestZeroPoint(
    graph: GeoObject.FunctionGraph,
    guess: MathPoint,
    searchRadiusPx: Double = 250.0,
    searchStartValue: Double? = null,
    searchEndValue: Double? = null,
    viewport: RectF? = null,
    solver: MathGraphSolver,
): MathPoint? {
    val range = graphSearchRange(graph, guess, searchRadiusPx, searchStartValue, searchEndValue, viewport)
    val problem = MathSolveProblem(MathSolveKind.ZEROS, graph.solveInput(), graph.variableName, range.start, range.end)
    return solver.candidates(problem, graph).minByOrNull { it.distanceTo(guess) }
}

/** The axis interval searched around a guess, clipped to the visible viewport like the former sampler. */
private fun graphSearchRange(
    graph: GeoObject.FunctionGraph,
    guess: MathPoint,
    searchRadiusPx: Double,
    searchStartValue: Double?,
    searchEndValue: Double?,
    viewport: RectF?,
): AxisRange {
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
    val boundedStart = searchStart.coerceAtLeast(viewportStart?.toDouble() ?: searchStart)
    val boundedEnd = searchEnd.coerceAtMost(viewportEnd?.toDouble() ?: searchEnd)
    return AxisRange(min(boundedStart, boundedEnd), max(boundedStart, boundedEnd))
}

/** P7-C3: [nearestZeroPointOnObject] with a function's zero refined against its exact solution set. */
internal fun nearestZeroPointSolved(
    geoObject: GeoObject,
    guess: MathPoint,
    searchStartValue: Double? = null,
    searchEndValue: Double? = null,
    viewport: RectF? = null,
    solver: MathGraphSolver,
): MathConstructedPoint? {
    if (geoObject !is GeoObject.FunctionGraph) return nearestZeroPointOnObject(geoObject, guess, searchStartValue, searchEndValue, viewport, solver)?.let(::MathConstructedPoint)
    val range = graphSearchRange(geoObject, guess, 250.0, searchStartValue, searchEndValue, viewport)
    val problem = MathSolveProblem(MathSolveKind.ZEROS, geoObject.solveInput(), geoObject.variableName, range.start, range.end)
    val chosen = solver.candidates(problem, geoObject).minByOrNull { it.distanceTo(guess) } ?: return null
    return solver.refineExact(chosen, problem, geoObject)
}

/** P7-C3: [nearestExtremumPointOnObject] with a function's extremum refined against its exact solution set. */
internal fun nearestExtremumPointSolved(
    geoObject: GeoObject,
    guess: MathPoint,
    searchStartValue: Double? = null,
    searchEndValue: Double? = null,
    viewport: RectF? = null,
    findMax: Boolean = false,
    solver: MathGraphSolver,
): MathConstructedPoint? {
    if (geoObject !is GeoObject.FunctionGraph) return nearestExtremumPointOnObject(geoObject, guess, searchStartValue, searchEndValue, viewport, findMax, solver)?.let(::MathConstructedPoint)
    val range = graphSearchRange(geoObject, guess, 250.0, searchStartValue, searchEndValue, viewport)
    val problem = MathSolveProblem(if (findMax) MathSolveKind.MAXIMA else MathSolveKind.MINIMA, geoObject.solveInput(), geoObject.variableName, range.start, range.end)
    val chosen = solver.candidates(problem, geoObject).minByOrNull { it.distanceTo(guess) } ?: return null
    return solver.refineExact(chosen, problem, geoObject)
}

fun nearestZeroPointOnObject(
    geoObject: GeoObject,
    guess: MathPoint,
    searchStartValue: Double? = null,
    searchEndValue: Double? = null,
    viewport: RectF? = null,
    solver: MathGraphSolver,
): MathPoint? {
    return when (geoObject) {
        is GeoObject.FunctionGraph -> nearestZeroPoint(
            graph = geoObject,
            guess = guess,
            searchStartValue = searchStartValue,
            searchEndValue = searchEndValue,
            viewport = viewport,
            solver = solver,
        )
        is GeoObject.LineSegment -> zeroCandidatesOnLine(geoObject, searchStartValue, searchEndValue).minByOrNull { it.distanceTo(guess) }
        is GeoObject.Circle -> zeroCandidatesOnCircle(geoObject, searchStartValue, searchEndValue).minByOrNull { it.distanceTo(guess) }
        is GeoObject.Point, is GeoObject.Curve -> null
    }
}

fun nearestExtremumPoint(
    graph: GeoObject.FunctionGraph,
    guess: MathPoint,
    searchRadiusPx: Double = 250.0,
    searchStartValue: Double? = null,
    searchEndValue: Double? = null,
    viewport: RectF? = null,
    findMax: Boolean = false,
    solver: MathGraphSolver,
): MathPoint? {
    val range = graphSearchRange(graph, guess, searchRadiusPx, searchStartValue, searchEndValue, viewport)
    val kind = if (findMax) MathSolveKind.MAXIMA else MathSolveKind.MINIMA
    val problem = MathSolveProblem(kind, graph.solveInput(), graph.variableName, range.start, range.end)
    return solver.candidates(problem, graph).minByOrNull { it.distanceTo(guess) }
}

fun nearestExtremumPointOnObject(
    geoObject: GeoObject,
    guess: MathPoint,
    searchStartValue: Double? = null,
    searchEndValue: Double? = null,
    viewport: RectF? = null,
    findMax: Boolean = false,
    solver: MathGraphSolver,
): MathPoint? {
    return when (geoObject) {
        is GeoObject.FunctionGraph -> nearestExtremumPoint(
            graph = geoObject,
            guess = guess,
            searchStartValue = searchStartValue,
            searchEndValue = searchEndValue,
            viewport = viewport,
            findMax = findMax,
            solver = solver,
        )
        is GeoObject.LineSegment -> extremumCandidatesOnLine(geoObject, searchStartValue, searchEndValue, guess).let { candidates ->
            val scored = if (candidates.isEmpty()) {
                emptyList()
            } else {
                val bestValue = candidates.maxOfOrNull { if (findMax) it.y else -it.y } ?: return null
                candidates.filter { point -> abs((if (findMax) point.y else -point.y) - bestValue) <= 0.001f }
            }
            scored.minByOrNull { it.distanceTo(guess) }
        }
        is GeoObject.Circle -> extremumCandidatesOnCircle(geoObject, searchStartValue, searchEndValue, findMax).minByOrNull { it.distanceTo(guess) }
        is GeoObject.Point, is GeoObject.Curve -> null
    }
}

private fun intersectionsBetween(first: GeoObject, second: GeoObject, viewport: RectF?, solver: MathGraphSolver): List<MathPoint> {
    return when {
        first is GeoObject.LineSegment && second is GeoObject.LineSegment -> {
            val intersection = lineIntersection(lineFrom(first), lineFrom(second))
            intersection?.let(::listOf) ?: emptyList()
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
        first is GeoObject.Point -> pointIntersections(first, second, solver)
        second is GeoObject.Point -> pointIntersections(second, first, solver)
        first is GeoObject.FunctionGraph || second is GeoObject.FunctionGraph -> {
            functionIntersections(first, second, viewport, solver)
        }
        else -> emptyList()
    }
}

private fun pointIntersections(point: GeoObject.Point, other: GeoObject, solver: MathGraphSolver): List<MathPoint> {
    val mathPoint = MathPoint(point.x, point.y)
    return when (other) {
        is GeoObject.Point -> if (mathPoint.distanceTo(MathPoint(other.x, other.y)) <= NUMERICAL_EPSILON) listOf(mathPoint) else emptyList()
        is GeoObject.LineSegment -> if (mathPoint.distanceTo(projectPointToLine(mathPoint, lineFrom(other))) <= other.strokeWidth * 0.75 + NUMERICAL_EPSILON) listOf(mathPoint) else emptyList()
        is GeoObject.Circle -> if (abs(mathPoint.distanceTo(MathPoint(other.centerX, other.centerY)) - other.radius) <= other.strokeWidth * 0.75 + NUMERICAL_EPSILON) listOf(mathPoint) else emptyList()
        is GeoObject.FunctionGraph -> {
            val axisValue = if (other.orientation == GraphOrientation.Y_OF_X) point.x else point.y
            val problem = MathSolveProblem(MathSolveKind.VALUES, other.solveInput(), other.variableName,
                Double.NaN, Double.NaN, listOf(axisValue))
            val sample = solver.candidates(problem, other).singleOrNull()?.y?.takeIf(Double::isFinite)
            if (sample != null && abs(sample - if (other.orientation == GraphOrientation.Y_OF_X) point.y else point.x) <= other.strokeWidth * 0.75f + NUMERICAL_EPSILON) {
                listOf(mathPoint)
            } else {
                emptyList()
            }
        }
        is GeoObject.Curve -> emptyList()
    }
}

private data class AxisRange(
    val start: Double,
    val end: Double
)

/** A function crossing's numerical candidates and the problem (with exact operands) they solve. */
private class FunctionCrossing(val points: List<MathPoint>, val problem: MathSolveProblem, val graph: GeoObject.FunctionGraph,
    val operands: List<MathExactOperand>)

private fun functionIntersections(first: GeoObject, second: GeoObject, viewport: RectF?, solver: MathGraphSolver): List<MathPoint> =
    functionCrossing(first, second, viewport, solver)?.points.orEmpty()

private fun functionCrossing(first: GeoObject, second: GeoObject, viewport: RectF?, solver: MathGraphSolver): FunctionCrossing? {
    return when {
        first is GeoObject.FunctionGraph && second is GeoObject.FunctionGraph -> functionFunctionIntersections(first, second, viewport, solver)
        first is GeoObject.FunctionGraph && second is GeoObject.LineSegment -> functionLineIntersections(first, second, viewport, solver)
        first is GeoObject.LineSegment && second is GeoObject.FunctionGraph -> functionLineIntersections(second, first, viewport, solver)
        first is GeoObject.FunctionGraph && second is GeoObject.Circle -> functionCircleIntersections(first, second, viewport, solver)
        first is GeoObject.Circle && second is GeoObject.FunctionGraph -> functionCircleIntersections(second, first, viewport, solver)
        else -> null
    }
}

private fun functionFunctionIntersections(
    first: GeoObject.FunctionGraph,
    second: GeoObject.FunctionGraph,
    viewport: RectF?,
    solver: MathGraphSolver,
): FunctionCrossing? {
    return if (first.orientation == second.orientation) {
        val range = graphAxisRange(first, viewport)
            ?.intersect(graphAxisRange(second, viewport) ?: return null)
            ?: return null
        val problem = MathSolveProblem(MathSolveKind.FUNCTION, first.solveInput(), first.variableName,
            range.start, range.end, listOf(range.start, range.end), second.solveInput(), second.variableName)
        FunctionCrossing(solver.candidates(problem, first), problem, first, emptyList())
    } else {
        // y(x) is sampled on its own axis; x(y) only answers inside its own axis range.
        val yGraph = if (first.orientation == GraphOrientation.Y_OF_X) first else second
        val xGraph = if (first.orientation == GraphOrientation.X_OF_Y) first else second
        val range = graphAxisRange(yGraph, viewport) ?: return null
        val gate = graphAxisRange(xGraph, viewport) ?: return null
        val problem = MathSolveProblem(MathSolveKind.FUNCTION, yGraph.solveInput(), yGraph.variableName,
            range.start, range.end, listOf(gate.start, gate.end), xGraph.solveInput(), xGraph.variableName)
        FunctionCrossing(solver.candidates(problem, yGraph), problem, yGraph, emptyList())
    }
}

private fun functionLineIntersections(
    graph: GeoObject.FunctionGraph,
    line: GeoObject.LineSegment,
    viewport: RectF?,
    solver: MathGraphSolver,
): FunctionCrossing? {
    val graphRange = graphAxisRange(graph, viewport) ?: return null
    val lineRange = representedLineAxisRange(line, graph.orientation, viewport) ?: return null
    val range = graphRange.intersect(lineRange) ?: return null
    var dx = line.endX - line.startX
    var dy = line.endY - line.startY
    if (abs(dx) <= GEOMETRY_EPSILON && abs(dy) <= GEOMETRY_EPSILON) {
        // A zero-length line behaves like the former direct case: one value at its own axis position.
        if (graph.orientation == GraphOrientation.Y_OF_X) { dx = 0.0; dy = 1.0 } else { dx = 1.0; dy = 0.0 }
    }
    val problem = MathSolveProblem(MathSolveKind.LINE, graph.solveInput(), graph.variableName,
        range.start, range.end, listOf(line.startX, line.startY, dx, dy))
    return FunctionCrossing(solver.candidates(problem, graph).filter { mathPointOnRepresentedLine(it, line) }, problem, graph, line.exactPointOperands())
}

private fun functionCircleIntersections(
    graph: GeoObject.FunctionGraph,
    circle: GeoObject.Circle,
    viewport: RectF?,
    solver: MathGraphSolver,
): FunctionCrossing? {
    if (!(circle.radius > 0.0)) return null
    val graphRange = graphAxisRange(graph, viewport) ?: return null
    val circleRange = when (graph.orientation) {
        GraphOrientation.Y_OF_X -> AxisRange(circle.centerX - circle.radius, circle.centerX + circle.radius)
        GraphOrientation.X_OF_Y -> AxisRange(circle.centerY - circle.radius, circle.centerY + circle.radius)
    }
    val range = graphRange.intersect(circleRange) ?: return null
    val problem = MathSolveProblem(MathSolveKind.CIRCLE, graph.solveInput(), graph.variableName,
        range.start, range.end, listOf(circle.centerX, circle.centerY, circle.radius))
    return FunctionCrossing(solver.candidates(problem, graph), problem, graph, circle.exactCircleOperands())
}

private fun mathPointOnRepresentedLine(point: MathPoint, line: GeoObject.LineSegment): Boolean {
    val start = MathPoint(line.startX, line.startY)
    val end = MathPoint(line.endX, line.endY)
    val dx = end.x - start.x
    val dy = end.y - start.y
    val lengthSquared = dx * dx + dy * dy
    if (lengthSquared <= NUMERICAL_EPSILON.toDouble()) return point.distanceTo(start) <= 0.25
    val distanceToLine = abs((point.x - start.x) * dy - (point.y - start.y) * dx) / kotlin.math.sqrt(lengthSquared)
    if (distanceToLine > 0.25) return false
    val t = ((point.x - start.x) * dx + (point.y - start.y) * dy) / lengthSquared
    return when (line.representation) {
        LineRepresentation.SEGMENT -> t in -NUMERICAL_EPSILON.toDouble()..1.0 + NUMERICAL_EPSILON
        LineRepresentation.RAY -> t >= -NUMERICAL_EPSILON
        LineRepresentation.LINE -> true
    }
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
    val graphRange = orderedRange(
        graph.domainStart ?: viewportStart.toDouble(),
        graph.domainEnd ?: viewportEnd.toDouble(),
    ) ?: return null
    if (viewport == null) return graphRange

    val viewportSpan = (viewportEnd - viewportStart).coerceAtLeast(1f)
    val expansion = viewportSpan * FUNCTION_VIEWPORT_EXPANSION_FRACTION
    val viewportRange = orderedRange(viewportStart - expansion, viewportEnd + expansion) ?: return null
    return graphRange.intersect(viewportRange)
}

private fun representedLineAxisRange(
    line: GeoObject.LineSegment,
    orientation: GraphOrientation,
    viewport: RectF?
): AxisRange? {
    val start = when (orientation) {
        GraphOrientation.Y_OF_X -> line.startX
        GraphOrientation.X_OF_Y -> line.startY
    }
    val end = when (orientation) {
        GraphOrientation.Y_OF_X -> line.endX
        GraphOrientation.X_OF_Y -> line.endY
    }
    val direction = end - start
    fun nonEmptyRange(first: Double, second: Double): AxisRange {
        val left = min(first, second)
        val right = max(first, second)
        return if (right - left <= FUNCTION_ROOT_TOLERANCE) {
            AxisRange(left - FUNCTION_ROOT_TOLERANCE, right + FUNCTION_ROOT_TOLERANCE)
        } else {
            AxisRange(left, right)
        }
    }
    val viewportStart = when (orientation) {
        GraphOrientation.Y_OF_X -> viewport?.left?.toDouble()
        GraphOrientation.X_OF_Y -> viewport?.top?.toDouble()
    } ?: -MAX_MATH_DOCUMENT_COORDINATE
    val viewportEnd = when (orientation) {
        GraphOrientation.Y_OF_X -> viewport?.right?.toDouble()
        GraphOrientation.X_OF_Y -> viewport?.bottom?.toDouble()
    } ?: MAX_MATH_DOCUMENT_COORDINATE
    return when (line.representation) {
        LineRepresentation.SEGMENT -> nonEmptyRange(start, end)
        LineRepresentation.RAY -> when {
            abs(direction) <= GEOMETRY_EPSILON -> nonEmptyRange(start, start)
            direction > 0.0 -> nonEmptyRange(start, max(start, viewportEnd))
            else -> nonEmptyRange(min(start, viewportStart), start)
        }
        LineRepresentation.LINE -> if (abs(direction) <= GEOMETRY_EPSILON) {
            nonEmptyRange(start, start)
        } else {
            nonEmptyRange(viewportStart, viewportEnd)
        }
    }
}

private fun pointOnRepresentedLine(point: Offset, line: GeoObject.LineSegment): Boolean {
    val start = MathPoint(line.startX, line.startY).toOffset()
    val end = MathPoint(line.endX, line.endY).toOffset()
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

private fun boundaryPointOnLine(line: GeoObject.LineSegment, xValue: Double): MathPoint? {
    val start = MathPoint(line.startX, line.startY)
    val end = MathPoint(line.endX, line.endY)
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
    val point = MathPoint(xValue, start.y + t * (end.y - start.y))
    return if (mathPointOnRepresentedLine(point, line)) point else null
}

private fun projectGuessToLineRange(guess: MathPoint, line: GeoObject.LineSegment, xRange: AxisRange): MathPoint {
    val projected = projectPointToLine(guess, lineFrom(line))
    val clampedX = projected.x.coerceIn(xRange.start, xRange.end)
    return boundaryPointOnLine(line, clampedX) ?: projected
}

private fun verticalCircleIntersections(circle: GeoObject.Circle, xValue: Double): List<MathPoint> {
    val dx = xValue - circle.centerX
    val inside = circle.radius * circle.radius - dx * dx
    if (inside < -NUMERICAL_EPSILON) {
        return emptyList()
    }
    val offsetY = kotlin.math.sqrt(inside.coerceAtLeast(0.0))
    val first = MathPoint(xValue, circle.centerY + offsetY)
    if (offsetY <= NUMERICAL_EPSILON) {
        return listOf(first)
    }
    return listOf(first, MathPoint(xValue, circle.centerY - offsetY))
}

private fun orderedRange(start: Double, end: Double): AxisRange? {
    if (!start.isFinite() || !end.isFinite()) {
        return null
    }
    val left = min(start, end)
    val right = max(start, end)
    if (right - left <= FUNCTION_ROOT_TOLERANCE) {
        return null
    }
    return AxisRange(left, right)
}

private fun orderedRange(start: Float, end: Float): AxisRange? =
    orderedRange(start.toDouble(), end.toDouble())

private fun AxisRange.intersect(other: AxisRange): AxisRange? {
    val left = max(start, other.start)
    val right = min(end, other.end)
    return if (right < left) null else AxisRange(left, right)
}

private fun AxisRange.containsX(value: Float): Boolean {
    return value.toDouble() in start - FUNCTION_ROOT_TOLERANCE..end + FUNCTION_ROOT_TOLERANCE
}

private fun AxisRange.containsX(value: Double): Boolean {
    return value in start - FUNCTION_ROOT_TOLERANCE..end + FUNCTION_ROOT_TOLERANCE
}

private fun sampleRepresentedLine(line: GeoObject.LineSegment, viewport: RectF?): List<Offset> {
    val start = MathPoint(line.startX, line.startY).toOffset()
    val end = MathPoint(line.endX, line.endY).toOffset()
    if (line.representation == LineRepresentation.SEGMENT) {
        return listOf(start, end)
    }

    val direction = normalizeVector(end - start)
    val extension = viewport?.let { rect ->
        val center = Offset(rect.centerX(), rect.centerY())
        val diagonal = hypot(rect.width(), rect.height()).coerceAtLeast(1f)
        max(distance(start, center), distance(end, center)) + diagonal * 1.5f
    }?.coerceAtLeast(LARGE_LINE_LENGTH.toFloat()) ?: LARGE_LINE_LENGTH.toFloat()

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

private fun zeroCandidatesOnLine(
    line: GeoObject.LineSegment,
    searchStartValue: Double?,
    searchEndValue: Double?
): List<MathPoint> {
    val xRange = searchStartValue?.let { start ->
        searchEndValue?.let { end -> orderedRange(start, end) }
    }
    val representedStart = MathPoint(line.startX, line.startY)
    if (abs(line.startY) <= NUMERICAL_EPSILON && abs(line.endY) <= NUMERICAL_EPSILON) {
        val candidateX = when {
            xRange != null -> xRange.start.coerceAtLeast(min(line.startX, line.endX))
            else -> representedStart.x
        }
        val point = MathPoint(candidateX, 0.0)
        return listOf(point).filter { mathPointOnRepresentedLine(it, line) && xRange?.containsX(it.x) != false }
    }
    val xAxis = GeoObject.LineSegment(-LARGE_LINE_LENGTH, 0.0, LARGE_LINE_LENGTH, 0.0, representation = LineRepresentation.LINE)
    return intersectionsBetween(line, xAxis, null, PureGeometryOnly)
        .filter { point -> xRange?.containsX(point.x) != false && mathPointOnRepresentedLine(point, line) }
}

private fun zeroCandidatesOnCircle(
    circle: GeoObject.Circle,
    searchStartValue: Double?,
    searchEndValue: Double?
): List<MathPoint> {
    val xRange = searchStartValue?.let { start ->
        searchEndValue?.let { end -> orderedRange(start, end) }
    }
    val xAxis = GeoObject.LineSegment(-LARGE_LINE_LENGTH, 0.0, LARGE_LINE_LENGTH, 0.0, representation = LineRepresentation.LINE)
    return intersectionsBetween(circle, xAxis, null, PureGeometryOnly)
        .filter { point -> xRange?.containsX(point.x) != false }
}

private fun extremumCandidatesOnLine(
    line: GeoObject.LineSegment,
    searchStartValue: Double?,
    searchEndValue: Double?,
    guess: MathPoint
): List<MathPoint> {
    val xRange = searchStartValue?.let { start ->
        searchEndValue?.let { end -> orderedRange(start, end) }
    } ?: return emptyList()
    val candidates = mutableListOf<MathPoint>()
    boundaryPointOnLine(line, xRange.start)?.let { candidates += it }
    boundaryPointOnLine(line, xRange.end)?.let { point ->
        if (candidates.none { it.distanceTo(point) <= 0.25 }) {
            candidates += point
        }
    }
    if (line.representation == LineRepresentation.SEGMENT || line.representation == LineRepresentation.RAY) {
        val endpoints = listOf(MathPoint(line.startX, line.startY), MathPoint(line.endX, line.endY))
        endpoints.filter { point -> xRange.containsX(point.x) && mathPointOnRepresentedLine(point, line) }.forEach { point ->
            if (candidates.none { it.distanceTo(point) <= 0.25 }) {
                candidates += point
            }
        }
    }
    return candidates.ifEmpty {
        listOf(projectGuessToLineRange(guess, line, xRange))
            .filter { mathPointOnRepresentedLine(it, line) }
    }
}

private fun extremumCandidatesOnCircle(
    circle: GeoObject.Circle,
    searchStartValue: Double?,
    searchEndValue: Double?,
    findMax: Boolean
): List<MathPoint> {
    val xRange = searchStartValue?.let { start ->
        searchEndValue?.let { end -> orderedRange(start, end) }
    } ?: return emptyList()
    val candidates = mutableListOf<MathPoint>()
    val centerX = circle.centerX
    if (xRange.containsX(centerX)) {
        candidates += MathPoint(centerX, if (findMax) circle.centerY + circle.radius else circle.centerY - circle.radius)
    }
    verticalCircleIntersections(circle, xRange.start).forEach { point ->
        if (candidates.none { it.distanceTo(point) <= 0.25 }) {
            candidates += point
        }
    }
    verticalCircleIntersections(circle, xRange.end).forEach { point ->
        if (candidates.none { it.distanceTo(point) <= 0.25 }) {
            candidates += point
        }
    }
    if (candidates.isEmpty()) {
        return emptyList()
    }
    val bestValue = candidates.maxOfOrNull { if (findMax) it.y else -it.y } ?: return emptyList()
    return candidates.filter { point -> abs((if (findMax) point.y else -point.y) - bestValue) <= 0.001 }
}

private fun normalizeVector(vector: Offset): Offset {
    val length = hypot(vector.x, vector.y)
    return if (length <= NUMERICAL_EPSILON) Offset(1f, 0f) else Offset(vector.x / length, vector.y / length)
}

private fun normalizedDirection(startX: Double, startY: Double, endX: Double, endY: Double): MathPoint {
    val dx = endX - startX
    val dy = endY - startY
    val length = hypot(dx, dy)
    return if (length <= GEOMETRY_EPSILON) MathPoint(1.0, 0.0) else MathPoint(dx / length, dy / length)
}

private fun normalized(vector: MathPoint): MathPoint {
    val length = hypot(vector.x, vector.y)
    return if (length <= GEOMETRY_EPSILON) MathPoint(1.0, 0.0) else MathPoint(vector.x / length, vector.y / length)
}

fun projectPointToLine(point: MathPoint, line: MathLine): MathPoint {
    val lineVector = MathPoint(line.end.x - line.start.x, line.end.y - line.start.y)
    val lengthSquared = lineVector.x * lineVector.x + lineVector.y * lineVector.y
    if (lengthSquared <= GEOMETRY_EPSILON) {
        return line.start
    }

    val pointVector = MathPoint(point.x - line.start.x, point.y - line.start.y)
    val t = ((pointVector.x * lineVector.x) + (pointVector.y * lineVector.y)) / lengthSquared
    return MathPoint(
        x = line.start.x + lineVector.x * t,
        y = line.start.y + lineVector.y * t
    )
}

private fun distanceToLine(point: Offset, line: MathLine): Float {
    val mathPoint = MathPoint.from(point)
    val projected = projectPointToLine(mathPoint, line)
    return mathPoint.distanceTo(projected).toFloat()
}

private fun lineFrom(segment: GeoObject.LineSegment): MathLine {
    return MathLine(
        start = MathPoint(segment.startX, segment.startY),
        end = MathPoint(segment.endX, segment.endY),
    )
}

private fun circleFrom(circle: GeoObject.Circle): MathCircle {
    return MathCircle(
        center = MathPoint(circle.centerX, circle.centerY),
        radius = circle.radius,
    )
}
