// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math.compute

import com.lavacrafter.notes.math.MathCurveKind
import com.lavacrafter.notes.math.MathCurvePoint
import com.lavacrafter.plugin.math.CurveResult

/**
 * P7-B3: one curve request (math2/7). The plugin decides the kind from [input]; the parameter range
 * applies to parametric (t) and polar (θ) curves, the view and the size of one screen pixel on each axis
 * (math units) to all.
 */
internal data class MathCurveQuery(
    val input: String,
    val minX: Double,
    val maxX: Double,
    val minY: Double,
    val maxY: Double,
    val unitsPerPixelX: Double,
    val unitsPerPixelY: Double,
    val parameterMin: Double = 0.0,
    val parameterMax: Double = 2 * Math.PI,
    val revision: Long = 0,
    val maxPoints: Int = 8192,
    val budgetMillis: Int = 2000,
) {
    fun validate() {
        require(revision >= 0)
        CurveResult.validateRequest(input, parameterMin, parameterMax, minX, maxX, minY, maxY, unitsPerPixelX, unitsPerPixelY, maxPoints, budgetMillis)
    }
}

/** Approximate geometry of the curve: runs of connected points (a point not connected starts a run). */
internal data class MathCurveResult(
    val query: MathCurveQuery,
    val engine: String,
    val status: MathFunctionStatus,
    val kind: MathCurveKind?,
    val points: List<MathCurvePoint>,
)

internal fun CurveResult.toHostCurve(query: MathCurveQuery): MathCurveResult = MathCurveResult(query, engine,
    when (status) {
        CurveResult.READY -> MathFunctionStatus.READY
        CurveResult.TIMEOUT -> MathFunctionStatus.TIMEOUT
        else -> MathFunctionStatus.UNSUPPORTED
    },
    when (kind) {
        CurveResult.PARAMETRIC -> MathCurveKind.PARAMETRIC
        CurveResult.POLAR -> MathCurveKind.POLAR
        CurveResult.IMPLICIT -> MathCurveKind.IMPLICIT
        else -> null
    },
    points.map { MathCurvePoint(it.x, it.y, it.connected) })
