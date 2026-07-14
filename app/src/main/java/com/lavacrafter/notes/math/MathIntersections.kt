package com.lavacrafter.notes.math

import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

private const val INTERSECTION_EPSILON = 1e-4f
private data class RootSample(val axis: Float, val value: Float?)

data class MathLine(val start: Offset, val end: Offset)
data class MathCircle(val center: Offset, val radius: Float)

fun lineIntersection(first: MathLine, second: MathLine): Offset? {
    val x1 = first.start.x; val y1 = first.start.y; val x2 = first.end.x; val y2 = first.end.y
    val x3 = second.start.x; val y3 = second.start.y; val x4 = second.end.x; val y4 = second.end.y
    val denominator = (x1 - x2) * (y3 - y4) - (y1 - y2) * (x3 - x4)
    if (abs(denominator) <= INTERSECTION_EPSILON) return null
    val det1 = x1 * y2 - y1 * x2; val det2 = x3 * y4 - y3 * x4
    return Offset((det1 * (x3 - x4) - (x1 - x2) * det2) / denominator, (det1 * (y3 - y4) - (y1 - y2) * det2) / denominator)
}

fun circleLineIntersections(circle: MathCircle, line: MathLine): List<Offset> {
    val dx = line.end.x - line.start.x; val dy = line.end.y - line.start.y
    val fx = line.start.x - circle.center.x; val fy = line.start.y - circle.center.y; val a = dx * dx + dy * dy
    if (a <= INTERSECTION_EPSILON) return emptyList()
    val b = 2f * (fx * dx + fy * dy); val c = fx * fx + fy * fy - circle.radius * circle.radius; val discriminant = b * b - 4f * a * c
    if (discriminant < -INTERSECTION_EPSILON) return emptyList()
    val root = sqrt(discriminant.coerceAtLeast(0f)); val firstT = (-b - root) / (2f * a); val secondT = (-b + root) / (2f * a)
    return buildList { add(Offset(line.start.x + firstT * dx, line.start.y + firstT * dy)); if (abs(secondT - firstT) > INTERSECTION_EPSILON) add(Offset(line.start.x + secondT * dx, line.start.y + secondT * dy)) }
}

fun circleCircleIntersections(first: MathCircle, second: MathCircle): List<Offset> {
    val dx = second.center.x - first.center.x; val dy = second.center.y - first.center.y; val centerDistance = hypot(dx, dy)
    if (centerDistance <= INTERSECTION_EPSILON) return emptyList()
    val sumRadius = first.radius + second.radius; val radiusDelta = abs(first.radius - second.radius)
    if (centerDistance > sumRadius + INTERSECTION_EPSILON || centerDistance < radiusDelta - INTERSECTION_EPSILON) return emptyList()
    val a = (first.radius * first.radius - second.radius * second.radius + centerDistance * centerDistance) / (2f * centerDistance); val heightSquared = first.radius * first.radius - a * a
    if (heightSquared < -INTERSECTION_EPSILON) return emptyList()
    val height = sqrt(heightSquared.coerceAtLeast(0f)); val xm = first.center.x + a * dx / centerDistance; val ym = first.center.y + a * dy / centerDistance; val rx = -dy * height / centerDistance; val ry = dx * height / centerDistance
    val firstPoint = Offset(xm + rx, ym + ry)
    return if (height <= INTERSECTION_EPSILON) listOf(firstPoint) else listOf(firstPoint, Offset(xm - rx, ym - ry))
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
    if (!start.isFinite() || !end.isFinite() || end - start <= INTERSECTION_EPSILON) return emptyList()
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

private fun rootSign(value: Float): Int = when { value > INTERSECTION_EPSILON -> 1; value < -INTERSECTION_EPSILON -> -1; else -> 0 }
