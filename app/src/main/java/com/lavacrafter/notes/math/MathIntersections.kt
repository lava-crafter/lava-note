package com.lavacrafter.notes.math

import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

private const val INTERSECTION_EPSILON = 1e-12

data class MathLine(
    val start: MathPoint,
    val end: MathPoint,
) {
    constructor(start: Offset, end: Offset) : this(MathPoint.from(start), MathPoint.from(end))
}

data class MathCircle(
    val center: MathPoint,
    val radius: Double,
) {
    constructor(center: Offset, radius: Float) : this(MathPoint.from(center), radius.toDouble())
}

fun lineIntersection(first: MathLine, second: MathLine): MathPoint? {
    val firstDx = first.end.x - first.start.x
    val firstDy = first.end.y - first.start.y
    val secondDx = second.end.x - second.start.x
    val secondDy = second.end.y - second.start.y
    val denominator = cross(firstDx, firstDy, secondDx, secondDy)
    val scale = max(1.0, hypot(firstDx, firstDy) * hypot(secondDx, secondDy))
    if (abs(denominator) <= INTERSECTION_EPSILON * scale) return null

    val betweenX = second.start.x - first.start.x
    val betweenY = second.start.y - first.start.y
    val t = cross(betweenX, betweenY, secondDx, secondDy) / denominator
    return MathPoint(
        x = first.start.x + t * firstDx,
        y = first.start.y + t * firstDy,
    ).takeIf(MathPoint::isFinite)
}

fun circleLineIntersections(circle: MathCircle, line: MathLine): List<MathPoint> {
    if (!circle.center.isFinite() || !circle.radius.isFinite() || circle.radius < 0.0) return emptyList()
    val dx = line.end.x - line.start.x
    val dy = line.end.y - line.start.y
    val fx = line.start.x - circle.center.x
    val fy = line.start.y - circle.center.y
    val a = dx * dx + dy * dy
    if (a <= INTERSECTION_EPSILON) return emptyList()

    val b = 2.0 * (fx * dx + fy * dy)
    val c = fx * fx + fy * fy - circle.radius * circle.radius
    val discriminant = b * b - 4.0 * a * c
    val discriminantTolerance = INTERSECTION_EPSILON * max(1.0, abs(b * b) + abs(4.0 * a * c))
    if (discriminant < -discriminantTolerance) return emptyList()

    val root = sqrt(discriminant.coerceAtLeast(0.0))
    val firstT = (-b - root) / (2.0 * a)
    val secondT = (-b + root) / (2.0 * a)
    return buildList {
        add(MathPoint(line.start.x + firstT * dx, line.start.y + firstT * dy))
        if (abs(secondT - firstT) > INTERSECTION_EPSILON) {
            add(MathPoint(line.start.x + secondT * dx, line.start.y + secondT * dy))
        }
    }.filter(MathPoint::isFinite)
}

fun circleCircleIntersections(first: MathCircle, second: MathCircle): List<MathPoint> {
    if (!first.center.isFinite() || !second.center.isFinite() ||
        !first.radius.isFinite() || !second.radius.isFinite() ||
        first.radius < 0.0 || second.radius < 0.0
    ) {
        return emptyList()
    }
    val dx = second.center.x - first.center.x
    val dy = second.center.y - first.center.y
    val centerDistance = hypot(dx, dy)
    if (centerDistance <= INTERSECTION_EPSILON) return emptyList()

    val sumRadius = first.radius + second.radius
    val radiusDelta = abs(first.radius - second.radius)
    val distanceTolerance = INTERSECTION_EPSILON * max(1.0, max(centerDistance, sumRadius))
    if (centerDistance > sumRadius + distanceTolerance || centerDistance < radiusDelta - distanceTolerance) {
        return emptyList()
    }

    val along = (
        first.radius * first.radius - second.radius * second.radius + centerDistance * centerDistance
    ) / (2.0 * centerDistance)
    val heightSquared = first.radius * first.radius - along * along
    val heightTolerance = INTERSECTION_EPSILON * max(1.0, first.radius * first.radius)
    if (heightSquared < -heightTolerance) return emptyList()

    val height = sqrt(heightSquared.coerceAtLeast(0.0))
    val midpointX = first.center.x + along * dx / centerDistance
    val midpointY = first.center.y + along * dy / centerDistance
    val offsetX = -dy * height / centerDistance
    val offsetY = dx * height / centerDistance
    val firstPoint = MathPoint(midpointX + offsetX, midpointY + offsetY)
    return if (height <= distanceTolerance) {
        listOf(firstPoint)
    } else {
        listOf(firstPoint, MathPoint(midpointX - offsetX, midpointY - offsetY))
    }.filter(MathPoint::isFinite)
}

/** Numerically resolves crossing and tangent roots without conflating sign and residual tolerances. */
internal fun rootPointsInRangeDouble(
    start: Double,
    end: Double,
    valueTolerance: Double,
    rootTolerance: Double,
    minSamples: Int,
    maxSamples: Int,
    residual: (Double) -> Double?,
    pointAt: (Double) -> MathPoint?,
): List<MathPoint> {
    if (!start.isFinite() || !end.isFinite() || end < start ||
        !valueTolerance.isFinite() || valueTolerance < 0.0 ||
        !rootTolerance.isFinite() || rootTolerance <= 0.0 ||
        minSamples <= 0 || maxSamples < minSamples
    ) {
        return emptyList()
    }

    if (start == end) {
        val value = residual(start)?.takeIf(Double::isFinite) ?: return emptyList()
        if (abs(value) > valueTolerance) return emptyList()
        val point = pointAt(start)?.takeIf(MathPoint::isFinite) ?: return emptyList()
        return listOf(point)
    }

    val width = end - start
    val sampleCount = width.coerceAtMost(maxSamples.toDouble()).toInt().coerceIn(minSamples, maxSamples)
    val step = width / sampleCount.toDouble()
    val samples = List(sampleCount + 1) { index ->
        val axis = if (index == sampleCount) end else start + step * index.toDouble()
        RootSample(axis, residual(axis)?.takeIf(Double::isFinite))
    }
    val roots = mutableListOf<MathPoint>()
    val pointMergeTolerance = max(rootTolerance * 8.0, 1e-12)

    fun addRoot(axis: Double) {
        val point = pointAt(axis)?.takeIf(MathPoint::isFinite) ?: return
        if (roots.none { it.distanceTo(point) <= pointMergeTolerance }) roots += point
    }

    samples.forEach { sample ->
        if (sample.value != null && abs(sample.value) <= valueTolerance) addRoot(sample.axis)
    }

    for (index in 1 until samples.size) {
        val left = samples[index - 1]
        val right = samples[index]
        val leftValue = left.value ?: continue
        val rightValue = right.value ?: continue
        if (hasOppositeSigns(leftValue, rightValue)) {
            bisectDoubleRoot(residual, left.axis, right.axis, rootTolerance)?.let(::addRoot)
        }
    }

    for (index in 1 until samples.lastIndex) {
        val previous = samples[index - 1].value ?: continue
        val current = samples[index].value ?: continue
        val next = samples[index + 1].value ?: continue
        if (abs(current) <= abs(previous) && abs(current) <= abs(next)) {
            val axis = minimizeDoubleAbsResidual(
                residual = residual,
                start = samples[index - 1].axis,
                end = samples[index + 1].axis,
                rootTolerance = rootTolerance,
            )
            val value = residual(axis)?.takeIf(Double::isFinite) ?: continue
            if (abs(value) <= valueTolerance) addRoot(axis)
        }
    }
    return roots
}

private data class RootSample(val axis: Double, val value: Double?)

private fun bisectDoubleRoot(
    residual: (Double) -> Double?,
    start: Double,
    end: Double,
    rootTolerance: Double,
): Double? {
    var left = start
    var right = end
    var leftValue = residual(left)?.takeIf(Double::isFinite) ?: return null
    val rightValue = residual(right)?.takeIf(Double::isFinite) ?: return null
    if (leftValue == 0.0) return left
    if (rightValue == 0.0) return right
    if (!hasOppositeSigns(leftValue, rightValue)) return null

    repeat(128) {
        if (right - left <= rootTolerance) return (left + right) * 0.5
        val middle = left + (right - left) * 0.5
        val middleValue = residual(middle)?.takeIf(Double::isFinite) ?: return null
        if (middleValue == 0.0) return middle
        if (hasOppositeSigns(leftValue, middleValue)) {
            right = middle
        } else {
            left = middle
            leftValue = middleValue
        }
    }
    return (left + right) * 0.5
}

private fun minimizeDoubleAbsResidual(
    residual: (Double) -> Double?,
    start: Double,
    end: Double,
    rootTolerance: Double,
): Double {
    var left = start
    var right = end
    repeat(96) {
        if (right - left <= rootTolerance) return (left + right) * 0.5
        val first = left + (right - left) / 3.0
        val second = right - (right - left) / 3.0
        val firstValue = residual(first)?.takeIf(Double::isFinite)?.let(::abs) ?: Double.POSITIVE_INFINITY
        val secondValue = residual(second)?.takeIf(Double::isFinite)?.let(::abs) ?: Double.POSITIVE_INFINITY
        if (firstValue <= secondValue) right = second else left = first
    }
    return (left + right) * 0.5
}

private fun hasOppositeSigns(first: Double, second: Double): Boolean =
    (first < 0.0 && second > 0.0) || (first > 0.0 && second < 0.0)

private fun cross(firstX: Double, firstY: Double, secondX: Double, secondY: Double): Double =
    firstX * secondY - firstY * secondX
