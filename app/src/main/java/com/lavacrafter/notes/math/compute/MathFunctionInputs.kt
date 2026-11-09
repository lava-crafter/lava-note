package com.lavacrafter.notes.math.compute

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.math.GraphOrientation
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

internal data class MathFunctionInput(val input: String?, val defaultVariable: String, val status: MathFunctionStatus, val graph: ParsedGraphInput? = null,
    val fromSource: Boolean = false) {
    fun graphFor(raw: String, variable: String): ParsedGraphInput? =
        graph.takeIf { input == raw && defaultVariable == variable && status == MathFunctionStatus.READY }
}

@Composable
internal fun rememberMathFunctionInput(input: String?, defaultVariable: String, knownGraph: ParsedGraphInput? = null): MathFunctionInput {
    val context = LocalContext.current.applicationContext
    val client = remember(context) { (context as? LavaNoteApplication)?.appContainer?.mathInputClient ?: MathInputClient(context) }
    var state by remember(input, defaultVariable, knownGraph) {
        mutableStateOf(MathFunctionInput(input, defaultVariable, if (knownGraph != null) MathFunctionStatus.READY else MathFunctionStatus.PENDING, knownGraph,
            fromSource = knownGraph != null))
    }
    LaunchedEffect(input, defaultVariable, knownGraph, client) {
        if (input == null || knownGraph != null) return@LaunchedEffect
        delay(120)
        val query = MathGraphQuery(input, defaultVariable)
        state = try {
            query.validate()
            val result = client.evaluateGraph(query)
            MathFunctionInput(input, defaultVariable, result.status, result.graph)
        } catch (cancel: CancellationException) { throw cancel
        } catch (_: IllegalArgumentException) { MathFunctionInput(input, defaultVariable, MathFunctionStatus.UNSUPPORTED)
        } catch (_: Exception) { MathFunctionInput(input, defaultVariable, MathFunctionStatus.UNAVAILABLE) }
    }
    return state
}
