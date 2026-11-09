package com.lavacrafter.notes.math.compute

import android.content.Context
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.math.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil
import kotlin.math.min

/** Prepares one immutable render snapshot before any Canvas/PDF drawing starts. */
internal class MathFunctionPreparer(private val evaluate: suspend (MathGraphQuery) -> MathFunctionResult) {
    constructor(context: Context) : this(clientEvaluator(context.applicationContext))

    private companion object {
        private fun clientEvaluator(context: Context): suspend (MathGraphQuery) -> MathFunctionResult {
            // NoteContentRepository creates its preview generator during AppContainer construction.
            val client by lazy { (context as? LavaNoteApplication)?.appContainer?.mathInputClient ?: MathInputClient(context) }
            return { query -> client.evaluateGraph(query) }
        }
    }

    private val revisions = AtomicLong()

    suspend fun prepare(widgets: List<MathWidget>): MathPreparedFunctions {
        val snapshot = snapshotMathRenderWidgets(widgets)
        return withContext(Dispatchers.Default) {
            val revision = revisions.incrementAndGet()
            val prepared = linkedMapOf<MathFunctionGeometryKey, MathComputedGeometry>()
            val byQuery = mutableMapOf<MathGraphQuery, MathFunctionResult>()
            val geometryByQuery = mutableMapOf<MathGraphQuery, MathComputedGeometry>()
            var engine: String? = null
            for (widget in snapshot) for (graph in widget.geoObjects.filterIsInstance<GeoObject.FunctionGraph>()) {
                currentCoroutineContext().ensureActive()
                val key = widget.functionGeometryKey(graph)
                if (key in prepared) continue
                val query = widget.functionQuery(graph, revision)
                val result = byQuery[query] ?: evaluate(query).also { byQuery[query] = it }
                currentCoroutineContext().ensureActive()
                require(result.query == query && result.status == MathFunctionStatus.READY && result.graph != null) {
                    "Function geometry is not ready: ${result.status}"
                }
                require(result.samples.size == query.sampleCount) { "Incomplete function geometry" }
                require(result.graph.variableName == graph.variableName && result.graph.orientation == graph.orientation) {
                    "Function direction does not match the source"
                }
                require(engine == null || engine == result.engine) { "Math engine changed during render preparation" }
                engine = result.engine
                prepared[key] = geometryByQuery.getOrPut(query) {
                    MathComputedGeometry(result.samples.map { point ->
                        if (graph.orientation == GraphOrientation.X_OF_Y) MathCurvePoint(point.value, point.axis, point.connected)
                        else MathCurvePoint(point.axis, point.value, point.connected)
                    })
                }
            }
            currentCoroutineContext().ensureActive()
            MathPreparedFunctions(prepared.toMap(), revision, engine)
        }
    }
}

internal fun MathWidget.functionQuery(graph: GeoObject.FunctionGraph, revision: Long): MathGraphQuery {
    val viewport = contentViewportOrDefault()
    val horizontal = graph.orientation == GraphOrientation.Y_OF_X
    val minAxis = (if (horizontal) viewport.left else viewport.top).toDouble()
    val maxAxis = (if (horizontal) viewport.right else viewport.bottom).toDouble()
    val spacing = min(graph.sampleSpacingPx, 2f) / contentToDocumentScale().coerceAtLeast(.001f)
    require(spacing.isFinite() && spacing > 0f)
    val intervals = ceil((maxAxis - minAxis) / spacing.coerceIn(.001f, 24f)).toLong().coerceIn(1, 16_383).toInt()
    val domain = if (graph.domainStart != null && graph.domainEnd != null)
        minOf(graph.domainStart, graph.domainEnd) to maxOf(graph.domainStart, graph.domainEnd) else
        (graph.domainStart ?: Double.NaN) to (graph.domainEnd ?: Double.NaN)
    val input = graph.rawInput ?: if (horizontal) graph.expression else "x=${graph.expression}"
    return MathGraphQuery(input, graph.variableName, revision, minAxis, maxAxis,
        (if (horizontal) viewport.top else viewport.left).toDouble(),
        (if (horizontal) viewport.bottom else viewport.right).toDouble(), domain.first, domain.second, intervals + 1)
        .also { it.validate() }
}
