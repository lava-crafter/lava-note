// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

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

private fun cross(firstX: Double, firstY: Double, secondX: Double, secondY: Double): Double =
    firstX * secondY - firstY * secondX
