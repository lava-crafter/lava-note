// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math.compute

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.math.GraphOrientation
import com.lavacrafter.notes.math.MathCurveKind
import com.lavacrafter.notes.math.ParsedGraphInput
import com.lavacrafter.plugin.math.GraphResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal data class MathGraphQuery(
    val input: String,
    val defaultVariable: String = "x",
    val revision: Long = 0,
    val minAxis: Double = -10.0,
    val maxAxis: Double = 10.0,
    val minValue: Double = -10.0,
    val maxValue: Double = 10.0,
    val domainMin: Double = Double.NaN,
    val domainMax: Double = Double.NaN,
    val sampleCount: Int = 81,
    val budgetMillis: Int = 2000,
) {
    fun validate() {
        require(revision >= 0)
        GraphResult.validateRequest(input, defaultVariable, minAxis, maxAxis, minValue, maxValue, domainMin, domainMax, sampleCount, budgetMillis)
    }
}

internal enum class MathFunctionStatus { PENDING, READY, UNSUPPORTED, TIMEOUT, UNAVAILABLE }
internal data class MathFunctionSample(val axis: Double, val value: Double, val connected: Boolean)
internal data class MathFunctionResult(
    val query: MathGraphQuery,
    val engine: String,
    val status: MathFunctionStatus,
    val graph: ParsedGraphInput?,
    val samples: List<MathFunctionSample>,
)

internal fun GraphResult.toHostFunction(query: MathGraphQuery, expectedEngine: String): MathFunctionResult {
    require(revision == query.revision && inputHash == GraphResult.hashInput(query.input, query.defaultVariable) && engine == expectedEngine)
    require(minAxis.toBits() == query.minAxis.toBits() && maxAxis.toBits() == query.maxAxis.toBits() &&
        minValue.toBits() == query.minValue.toBits() && maxValue.toBits() == query.maxValue.toBits() &&
        domainMin.toBits() == query.domainMin.toBits() && domainMax.toBits() == query.domainMax.toBits())
    if (status == GraphResult.READY) {
        require(points.size == query.sampleCount && points.first().x == query.minAxis && points.last().x == query.maxAxis)
    }
    return MathFunctionResult(query, engine, when (status) {
        GraphResult.READY -> MathFunctionStatus.READY
        GraphResult.TIMEOUT -> MathFunctionStatus.TIMEOUT
        else -> MathFunctionStatus.UNSUPPORTED
    }, if (status == GraphResult.READY) ParsedGraphInput(expression, variable,
        if (orientation == GraphResult.X_OF_Y) GraphOrientation.X_OF_Y else GraphOrientation.Y_OF_X) else null,
        points.map { MathFunctionSample(it.x, it.y, it.connected) })
}

/**
 * The plugin's reading of the function field: a function graph ([graph]) or, P7-B4, a parametric, polar
 * or implicit curve ([curve], math2/7). [curvesUnavailable]: the text is no function and the installed
 * plugin cannot read curves. [pluginOutdated]: the installed plugin cannot read functions at all (older than
 * the graph lane), so nothing is known about the text.
 */
internal data class MathFunctionInput(val input: String?, val defaultVariable: String, val status: MathFunctionStatus, val graph: ParsedGraphInput? = null,
    val fromSource: Boolean = false, val curve: MathCurveKind? = null, val curvesUnavailable: Boolean = false,
    val pluginOutdated: Boolean = false) {
    fun graphFor(raw: String, variable: String): ParsedGraphInput? =
        graph.takeIf { input == raw && defaultVariable == variable && status == MathFunctionStatus.READY }
    fun curveFor(raw: String): MathCurveKind? = curve.takeIf { input == raw && status == MathFunctionStatus.READY }
}

/** A view large enough to recognize any curve cheaply; the kind does not depend on it. */
internal fun curveRecognitionQuery(input: String) = MathCurveQuery(input, -10.0, 10.0, -10.0, 10.0, .05, .05, maxPoints = 1024)

/** Graph lane first (y = f(x), x = f(y)); text that is no function is offered to the curve reader. */
internal suspend fun readMathFunctionInput(input: String, defaultVariable: String,
    evaluateGraph: suspend (MathGraphQuery) -> MathFunctionResult, evaluateCurve: suspend (MathCurveQuery) -> MathCurveResult): MathFunctionInput {
    val query = MathGraphQuery(input, defaultVariable)
    query.validate()
    val result = evaluateGraph(query)
    if (result.status != MathFunctionStatus.UNSUPPORTED) return MathFunctionInput(input, defaultVariable, result.status, result.graph)
    val curve = try { evaluateCurve(curveRecognitionQuery(input).also { it.validate() }) } catch (error: Exception) {
        if (error.isCapabilityUnsupported()) return MathFunctionInput(input, defaultVariable, MathFunctionStatus.UNSUPPORTED, curvesUnavailable = true)
        throw error
    }
    return MathFunctionInput(input, defaultVariable, curve.status, curve = curve.kind.takeIf { curve.status == MathFunctionStatus.READY })
}

@Composable
internal fun rememberMathFunctionInput(input: String?, defaultVariable: String, knownGraph: ParsedGraphInput? = null,
    knownCurve: MathCurveKind? = null): MathFunctionInput {
    val context = LocalContext.current.applicationContext
    val client = remember(context) { (context as? LavaNoteApplication)?.appContainer?.mathInputClient ?: MathInputClient(context) }
    val known = knownGraph != null || knownCurve != null
    var state by remember(input, defaultVariable, knownGraph, knownCurve) {
        mutableStateOf(MathFunctionInput(input, defaultVariable, if (known) MathFunctionStatus.READY else MathFunctionStatus.PENDING, knownGraph,
            fromSource = known, curve = knownCurve))
    }
    LaunchedEffect(input, defaultVariable, knownGraph, knownCurve, client) {
        if (input == null || known) return@LaunchedEffect
        delay(120)
        state = try {
            readMathFunctionInput(input, defaultVariable, client::evaluateGraph, client::evaluateCurve)
        } catch (cancel: CancellationException) { throw cancel
        } catch (error: Exception) { functionReadFailure(input, defaultVariable, error) }
    }
    return state
}

/**
 * Why reading failed. Review: an older plugin's missing capability is an IllegalArgumentException as well, and was
 * reported as text the plugin cannot read; it is a plugin that needs an update.
 */
internal fun functionReadFailure(input: String, defaultVariable: String, error: Exception): MathFunctionInput = when {
    error.isCapabilityUnsupported() -> MathFunctionInput(input, defaultVariable, MathFunctionStatus.UNSUPPORTED, pluginOutdated = true)
    error is IllegalArgumentException -> MathFunctionInput(input, defaultVariable, MathFunctionStatus.UNSUPPORTED)
    else -> MathFunctionInput(input, defaultVariable, MathFunctionStatus.UNAVAILABLE)
}
