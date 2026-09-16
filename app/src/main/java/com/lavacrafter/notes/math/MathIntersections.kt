package com.lavacrafter.notes.math

import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

private const val INTERSECTION_EPSILON = 1e-9
private data class RootSample(val axis: Float, val value: Float?)
private data class DoubleRootSample(val axis: Double, val value: Double?)

data class MathLine(
    val start: Offset,
    val end: Offset,
    val preciseStart: MathPoint = MathPoint.from(start),
    val preciseEnd: MathPoint = MathPoint.from(end),
)

data class MathCircle(
    val center: Offset,
    val radius: Float,
    val preciseCenter: MathPoint = MathPoint.from(center),
    val preciseRadius: Double = radius.toDouble(),
)

fun lineIntersection(first: MathLine, second: MathLine): Offset? {
    val x1 = first.preciseStart.x; val y1 = first.preciseStart.y; val x2 = first.preciseEnd.x; val y2 = first.preciseEnd.y
    val x3 = second.preciseStart.x; val y3 = second.preciseStart.y; val x4 = second.preciseEnd.x; val y4 = second.preciseEnd.y
    val denominator = (x1 - x2) * (y3 - y4) - (y1 - y2) * (x3 - x4)
    if (abs(denominator) <= INTERSECTION_EPSILON) return null
    val det1 = x1 * y2 - y1 * x2; val det2 = x3 * y4 - y3 * x4
    return Offset(
        ((det1 * (x3 - x4) - (x1 - x2) * det2) / denominator).toFloat(),
        ((det1 * (y3 - y4) - (y1 - y2) * det2) / denominator).toFloat(),
    )
}

fun circleLineIntersections(circle: MathCircle, line: MathLine): List<Offset> {
    val dx = line.preciseEnd.x - line.preciseStart.x; val dy = line.preciseEnd.y - line.preciseStart.y
    val fx = line.preciseStart.x - circle.preciseCenter.x; val fy = line.preciseStart.y - circle.preciseCenter.y; val a = dx * dx + dy * dy
    if (a <= INTERSECTION_EPSILON) return emptyList()
    val radius = circle.preciseRadius
    val b = 2.0 * (fx * dx + fy * dy); val c = fx * fx + fy * fy - radius * radius; val discriminant = b * b - 4.0 * a * c
    if (discriminant < -INTERSECTION_EPSILON) return emptyList()
    val root = sqrt(discriminant.coerceAtLeast(0.0)); val firstT = (-b - root) / (2.0 * a); val secondT = (-b + root) / (2.0 * a)
    return buildList {
        add(Offset((line.preciseStart.x + firstT * dx).toFloat(), (line.preciseStart.y + firstT * dy).toFloat()))
        if (abs(secondT - firstT) > INTERSECTION_EPSILON) add(Offset((line.preciseStart.x + secondT * dx).toFloat(), (line.preciseStart.y + secondT * dy).toFloat()))
    }
}

fun circleCircleIntersections(first: MathCircle, second: MathCircle): List<Offset> {
    val dx = second.preciseCenter.x - first.preciseCenter.x; val dy = second.preciseCenter.y - first.preciseCenter.y; val centerDistance = hypot(dx, dy)
    if (centerDistance <= INTERSECTION_EPSILON) return emptyList()
    val firstRadius = first.preciseRadius; val secondRadius = second.preciseRadius
    val sumRadius = firstRadius + secondRadius; val radiusDelta = abs(firstRadius - secondRadius)
    if (centerDistance > sumRadius + INTERSECTION_EPSILON || centerDistance < radiusDelta - INTERSECTION_EPSILON) return emptyList()
    val a = (firstRadius * firstRadius - secondRadius * secondRadius + centerDistance * centerDistance) / (2.0 * centerDistance); val heightSquared = firstRadius * firstRadius - a * a
    if (heightSquared < -INTERSECTION_EPSILON) return emptyList()
    val height = sqrt(heightSquared.coerceAtLeast(0.0)); val xm = first.preciseCenter.x + a * dx / centerDistance; val ym = first.preciseCenter.y + a * dy / centerDistance; val rx = -dy * height / centerDistance; val ry = dx * height / centerDistance
    val firstPoint = Offset((xm + rx).toFloat(), (ym + ry).toFloat())
    return if (height <= INTERSECTION_EPSILON) listOf(firstPoint) else listOf(firstPoint, Offset((xm - rx).toFloat(), (ym - ry).toFloat()))
}

/** Numerically resolves crossing and tangent roots for graph intersection callers. */
internal fun rootPointsInRange(
    start: Float,
    end: Float,
    valueTolerance: Float,
    rootTolerance: Float,
    minSamples: Int,
    maxSamples: Int,
    residual: (Float) -> Float?,
    pointAt: (Float) -> Offset?,
): List<Offset> {
    if (!start.isFinite() || !end.isFinite() || end - start <= 1e-4f) return emptyList()
    val width = abs(end - start)
    val sampleCount = width.toInt().coerceIn(minSamples, maxSamples)
    val step = width / sampleCount
    val samples = List(sampleCount + 1) { index ->
        val axis = if (index == sampleCount) end else start + step * index
        RootSample(axis, residual(axis)?.takeIf { it.isFinite() })
    }
    val roots = mutableListOf<Offset>()
    fun addRoot(axis: Float) {
        val point = pointAt(axis) ?: return
        if (point.x.isFinite() && point.y.isFinite() && roots.none { distance(it, point) <= .25f }) roots += point
    }
    samples.forEach { sample -> if (sample.value != null && abs(sample.value) <= valueTolerance) addRoot(sample.axis) }
    for (index in 1 until samples.size) {
        val left = samples[index - 1]; val right = samples[index]
        val leftValue = left.value ?: continue; val rightValue = right.value ?: continue
        if (rootSign(leftValue) != 0 && rootSign(rightValue) != 0 && rootSign(leftValue) != rootSign(rightValue)) {
            bisectScalarRoot(residual, left.axis, right.axis, rootTolerance)?.let(::addRoot)
        }
    }
    for (index in 1 until samples.lastIndex) {
        val previous = samples[index - 1].value ?: continue; val current = samples[index].value ?: continue; val next = samples[index + 1].value ?: continue
        if (abs(current) <= abs(previous) && abs(current) <= abs(next)) {
            val axis = minimizeAbsResidual(residual, samples[index - 1].axis, samples[index + 1].axis)
            if (abs(residual(axis)?.takeIf { it.isFinite() } ?: continue) <= valueTolerance) addRoot(axis)
        }
    }
    return roots
}

private fun bisectScalarRoot(residual: (Float) -> Float?, start: Float, end: Float, tolerance: Float): Float? {
    var left = start; var right = end
    var leftValue = residual(left)?.takeIf { it.isFinite() } ?: return null
    val rightValue = residual(right)?.takeIf { it.isFinite() } ?: return null
    if (rootSign(leftValue) == 0) return left
    if (rootSign(rightValue) == 0) return right
    if (rootSign(leftValue) == rootSign(rightValue)) return null
    repeat(48) {
        val middle = (left + right) * .5f; val middleValue = residual(middle)?.takeIf { it.isFinite() } ?: return null
        if (abs(middleValue) <= tolerance) return middle
        if (rootSign(leftValue) != rootSign(middleValue)) right = middle else { left = middle; leftValue = middleValue }
    }
    return (left + right) * .5f
}

private fun minimizeAbsResidual(residual: (Float) -> Float?, start: Float, end: Float): Float {
    var left = start; var right = end
    repeat(40) {
        val first = left + (right - left) / 3f; val second = right - (right - left) / 3f
        val firstValue = residual(first)?.takeIf { it.isFinite() }?.let(::abs) ?: Float.POSITIVE_INFINITY
        val secondValue = residual(second)?.takeIf { it.isFinite() }?.let(::abs) ?: Float.POSITIVE_INFINITY
        if (firstValue <= secondValue) right = second else left = first
    }
    return (left + right) * .5f
}

private fun rootSign(value: Float): Int = when { value > 1e-4f -> 1; value < -1e-4f -> -1; else -> 0 }

/** Double-precision root search used by function intersections and extrema. */
internal fun rootPointsInRangeDouble(
    start: Double,
    end: Double,
    valueTolerance: Double,
    rootTolerance: Double,
    minSamples: Int,
    maxSamples: Int,
    residual: (Double) -> Double?,
    pointAt: (Double) -> Offset?,
): List<Offset> {
    if (!start.isFinite() || !end.isFinite() || end - start <= 1e-10) return emptyList()
    val width = abs(end - start)
    val sampleCount = width.toInt().coerceIn(minSamples, maxSamples)
    val step = width / sampleCount.toDouble()
    val samples = List(sampleCount + 1) { index ->
        val axis = if (index == sampleCount) end else start + step * index.toDouble()
        DoubleRootSample(axis, residual(axis)?.takeIf { it.isFinite() })
    }
    val roots = mutableListOf<Offset>()
    fun addRoot(axis: Double) {
        val point = pointAt(axis) ?: return
        if (point.x.isFinite() && point.y.isFinite() && roots.none { distance(it, point) <= .25f }) roots += point
    }
    samples.forEach { sample ->
        if (sample.value != null && abs(sample.value) <= valueTolerance) addRoot(sample.axis)
    }
    for (index in 1 until samples.size) {
        val left = samples[index - 1]
        val right = samples[index]
        val leftValue = left.value ?: continue
        val rightValue = right.value ?: continue
        if (doubleRootSign(leftValue) != 0 && doubleRootSign(rightValue) != 0 && doubleRootSign(leftValue) != doubleRootSign(rightValue)) {
            bisectDoubleRoot(residual, left.axis, right.axis, rootTolerance)?.let(::addRoot)
        }
    }
    for (index in 1 until samples.lastIndex) {
        val previous = samples[index - 1].value ?: continue
        val current = samples[index].value ?: continue
        val next = samples[index + 1].value ?: continue
        if (abs(current) <= abs(previous) && abs(current) <= abs(next)) {
            val axis = minimizeDoubleAbsResidual(residual, samples[index - 1].axis, samples[index + 1].axis)
            if (abs(residual(axis)?.takeIf { it.isFinite() } ?: continue) <= valueTolerance) addRoot(axis)
        }
    }
    return roots
}

private fun bisectDoubleRoot(
    residual: (Double) -> Double?,
    start: Double,
    end: Double,
    tolerance: Double,
): Double? {
    var left = start
    var right = end
    var leftValue = residual(left)?.takeIf { it.isFinite() } ?: return null
    val rightValue = residual(right)?.takeIf { it.isFinite() } ?: return null
    if (doubleRootSign(leftValue) == 0) return left
    if (doubleRootSign(rightValue) == 0) return right
    if (doubleRootSign(leftValue) == doubleRootSign(rightValue)) return null
    repeat(64) {
        val middle = (left + right) * 0.5
        val middleValue = residual(middle)?.takeIf { it.isFinite() } ?: return null
        if (abs(middleValue) <= tolerance) return middle
        if (doubleRootSign(leftValue) != doubleRootSign(middleValue)) {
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
): Double {
    var left = start
    var right = end
    repeat(56) {
        val first = left + (right - left) / 3.0
        val second = right - (right - left) / 3.0
        val firstValue = residual(first)?.takeIf { it.isFinite() }?.let(::abs) ?: Double.POSITIVE_INFINITY
        val secondValue = residual(second)?.takeIf { it.isFinite() }?.let(::abs) ?: Double.POSITIVE_INFINITY
        if (firstValue <= secondValue) right = second else left = first
    }
    return (left + right) * 0.5
}

private fun doubleRootSign(value: Double): Int = when {
    value > 1e-10 -> 1
    value < -1e-10 -> -1
    else -> 0
}
