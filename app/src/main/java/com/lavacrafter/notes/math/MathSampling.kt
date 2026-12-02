// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

// Function contours are sampled by the math plugin (see MathFunctionPreparer); only the
// coordinate clipping of a graph's domain against a visible axis range remains here.

internal data class VisibleGraphAxisRange(val start: Float, val end: Float)

internal fun resolveVisibleGraphAxisRange(
    graph: GeoObject.FunctionGraph,
    visibleStart: Float,
    visibleEnd: Float,
    ignoreDomain: Boolean = false,
): VisibleGraphAxisRange? {
    if (!visibleStart.isFinite() || !visibleEnd.isFinite()) {
        return null
    }
    val viewportStart = minOf(visibleStart, visibleEnd).toDouble()
    val viewportEnd = maxOf(visibleStart, visibleEnd).toDouble()
    val domainStart = if (ignoreDomain) viewportStart else graph.domainStart ?: viewportStart
    val domainEnd = if (ignoreDomain) viewportEnd else graph.domainEnd ?: viewportEnd
    if (domainStart.isNaN() || domainEnd.isNaN()) {
        return null
    }
    val start = maxOf(viewportStart, minOf(domainStart, domainEnd))
    val end = minOf(viewportEnd, maxOf(domainStart, domainEnd))
    if (end <= start) {
        return null
    }
    return VisibleGraphAxisRange(start.toFloat(), end.toFloat())
}
