// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math.compute

import android.content.Context
import android.graphics.RectF
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.math.*
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min

/** Prepares one immutable render snapshot before any Canvas/PDF drawing starts. */
internal class MathFunctionPreparer(
    /** P6-3 analysis by (input, default variable); null when unavailable, which never blocks drawing. */
    private val analyze: suspend (String, String) -> MathFunctionAnalysis? = { _, _ -> null },
    /** P7-B4 curves (math2/7); throws [MathCapabilityUnsupportedException] when the plugin has no curves. */
    private val evaluateCurve: suspend (MathCurveQuery) -> MathCurveResult = { throw MathCapabilityUnsupportedException() },
    private val evaluate: suspend (MathGraphQuery) -> MathFunctionResult,
) {
    constructor(context: Context) : this(clientAnalyzer(context.applicationContext), clientCurves(context.applicationContext),
        clientEvaluator(context.applicationContext))

    private companion object {
        private fun client(context: Context) =
            // NoteContentRepository creates its preview generator during AppContainer construction.
            (context as? LavaNoteApplication)?.appContainer?.mathInputClient ?: MathInputClient(context)

        private fun clientEvaluator(context: Context): suspend (MathGraphQuery) -> MathFunctionResult {
            val client by lazy { client(context) }
            return { query -> client.evaluateGraph(query) }
        }

        private fun clientCurves(context: Context): suspend (MathCurveQuery) -> MathCurveResult {
            val client by lazy { client(context) }
            return { query -> client.evaluateCurve(query) }
        }

        @Volatile private var analyses: MathFunctionAnalysisCache? = null
        private fun clientAnalyzer(context: Context): suspend (String, String) -> MathFunctionAnalysis? {
            val cache = analyses ?: synchronized(this) {
                analyses ?: MathFunctionAnalysisCache { input, variable -> client(context).analyzeGraph(input, variable) }.also { analyses = it }
            }
            return cache::get
        }
    }

    private val revisions = AtomicLong()

    suspend fun prepare(widgets: List<MathWidget>): MathPreparedFunctions = prepareDemands(functionDemands(widgets))

    suspend fun prepareViewport(widgets: List<MathWidget>, viewport: RectF, zoom: Float, isolateFailures: Boolean = false): MathPreparedFunctions =
        prepareDemands(functionDemands(widgets, RectF(viewport), zoom), isolateFailures)

    /**
     * With [isolateFailures] (the live page, thumbnails, PDF export) a function the plugin cannot prepare (a
     * timeout, an error, no plugin) is left out and recorded, and the others are still prepared.
     */
    internal suspend fun prepareDemands(demands: List<MathFunctionDemand>, isolateFailures: Boolean = false): MathPreparedFunctions {
        return withContext(Dispatchers.Default) {
            val revision = revisions.incrementAndGet()
            val prepared = linkedMapOf<MathFunctionGeometryKey, MathPreparedFunction>()
            val byQuery = mutableMapOf<MathGraphQuery, MathFunctionResult>()
            val geometryByQuery = mutableMapOf<MathGraphQuery, MathComputedGeometry>()
            // Analyses use the exact lane and sampling the graph lane: started beside the sampling, a cold
            // page waits for the slower of the two rather than for both in turn (P6-4).
            val analysisKeys = linkedMapOf<MathFunctionGeometryKey, Pair<String, String>>()
            val analysisByInput = mutableMapOf<Pair<String, String>, Deferred<MathFunctionAnalysis?>>()
            val unsupportedCurves = linkedSetOf<MathFunctionGeometryKey>()
            val unsupportedFunctions = linkedSetOf<MathFunctionGeometryKey>()
            val curveResults = mutableMapOf<MathCurveQuery, MathComputedGeometry?>()
            var engine: String? = null
            val failed = linkedSetOf<MathFunctionGeometryKey>()
            for (demand in demands) {
                currentCoroutineContext().ensureActive()
                val key = demand.key
                if (key in prepared || key in unsupportedCurves || key in unsupportedFunctions) continue
                try {
                val requested = demand.curve
                if (requested != null) {
                    val curve = requested.copy(revision = revision)
                    val geometry = curveResults.getOrPut(curve) {
                        val result = try { evaluateCurve(curve) } catch (error: Exception) {
                            if (error.isCapabilityUnsupported()) null else throw error
                        }
                        currentCoroutineContext().ensureActive()
                        if (result == null) null else {
                            require(result.query == curve && result.status == MathFunctionStatus.READY && result.kind == key.curveKind) {
                                "Curve geometry is not ready: ${result.status}"
                            }
                            require(engine == null || engine == result.engine) { "Math engine changed during render preparation" }
                            engine = result.engine
                            MathComputedGeometry(result.points)
                        }
                    }
                    if (geometry == null) unsupportedCurves += key else prepared[key] = MathPreparedFunction(geometry, demand.viewport)
                } else {
                val query = requireNotNull(demand.query).copy(revision = revision)
                val result = byQuery[query] ?: evaluate(query).also { byQuery[query] = it }
                currentCoroutineContext().ensureActive()
                // Review H1: the plugin answered that it cannot draw this function. That will not change by
                // waiting, so it is not an error: it is drawn as unsupported, and the rest of the page is drawn
                // (otherwise the note's thumbnail would never update again).
                if (result.query == query && result.status == MathFunctionStatus.UNSUPPORTED) { unsupportedFunctions += key; continue }
                require(result.query == query && result.status == MathFunctionStatus.READY && result.graph != null) {
                    "Function geometry is not ready: ${result.status}"
                }
                require(result.samples.size == query.sampleCount) { "Incomplete function geometry" }
                require(result.graph.variableName == key.variable && result.graph.orientation == key.orientation) {
                    "Function direction does not match the source"
                }
                require(engine == null || engine == result.engine) { "Math engine changed during render preparation" }
                engine = result.engine
                val geometry = geometryByQuery.getOrPut(query) {
                    MathComputedGeometry(result.samples.map { point ->
                        if (key.orientation == GraphOrientation.X_OF_Y) MathCurvePoint(point.value, point.axis, point.connected)
                        else MathCurvePoint(point.axis, point.value, point.connected)
                    })
                }
                prepared[key] = MathPreparedFunction(geometry, demand.viewport)
                val input = query.input to query.defaultVariable
                analysisByInput.getOrPut(input) { async { analyze(input.first, input.second) } }
                analysisKeys[key] = input
                }
                } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel
                } catch (error: Exception) {
                    if (!isolateFailures || (error.message ?: "").startsWith("Math engine changed")) throw error
                    android.util.Log.w("MathFunctionPreparer", "not prepared: ${demand.key}", error)
                    failed += key
                }
            }
            val analyses = linkedMapOf<MathFunctionGeometryKey, MathFunctionAnalysis>()
            for ((key, input) in analysisKeys) analysisByInput.getValue(input).await()?.let { analyses[key] = it }
            currentCoroutineContext().ensureActive()
            MathPreparedFunctions(prepared.toMap(), revision, engine, analyses.toMap(), unsupportedCurves.toSet(), unsupportedFunctions.toSet(), failed.toSet())
        }
    }
}

/**
 * P7-B4: a curve over [viewport] (content units). One screen pixel in content units on each axis follows
 * from the widget's per-axis content-to-document scale and the document [zoom].
 */
internal fun MathWidget.curveQuery(curve: GeoObject.Curve, revision: Long,
    viewport: RectF = contentViewportOrDefault(), zoom: Float = 1f): MathCurveQuery {
    val content = contentViewportOrDefault()
    val scaleX = (bounds.width() / content.width().coerceAtLeast(1e-6f)).takeIf { it.isFinite() && it > 0 } ?: 1f
    val scaleY = (bounds.height() / content.height().coerceAtLeast(1e-6f)).takeIf { it.isFinite() && it > 0 } ?: 1f
    val safeZoom = zoom.coerceAtLeast(.001f)
    // At most 1e5 pixels across the view (the contract's bound).
    val unitsX = max(1.0 / (scaleX * safeZoom), viewport.width() / 1e5 * 1.000001)
    val unitsY = max(1.0 / (scaleY * safeZoom), viewport.height() / 1e5 * 1.000001)
    val range = if (curve.kind == MathCurveKind.IMPLICIT) DefaultCurveStart.projection to DefaultCurveEnd.projection
        else curve.parameterStart.projection to curve.parameterEnd.projection
    return MathCurveQuery(curve.rawInput, viewport.left.toDouble(), viewport.right.toDouble(), viewport.top.toDouble(), viewport.bottom.toDouble(),
        unitsX, unitsY, range.first, range.second, revision)
}

internal fun MathWidget.functionQuery(graph: GeoObject.FunctionGraph, revision: Long,
    viewport: RectF = contentViewportOrDefault(), zoom: Float = 1f): MathGraphQuery {
    val horizontal = graph.orientation == GraphOrientation.Y_OF_X
    val (minAxis, maxAxis, intervals) = alignedSampleGrid((if (horizontal) viewport.left else viewport.top).toDouble(),
        (if (horizontal) viewport.right else viewport.bottom).toDouble(), sampleSpacing(graph, zoom))
    val domain = if (graph.domainStart != null && graph.domainEnd != null)
        minOf(graph.domainStart, graph.domainEnd) to maxOf(graph.domainStart, graph.domainEnd) else
        (graph.domainStart ?: Double.NaN) to (graph.domainEnd ?: Double.NaN)
    val input = graph.rawInput ?: if (horizontal) graph.expression else "x=${graph.expression}"
    return MathGraphQuery(input, graph.variableName, revision, minAxis, maxAxis,
        (if (horizontal) viewport.top else viewport.left).toDouble(),
        (if (horizontal) viewport.bottom else viewport.right).toDouble(), domain.first, domain.second, intervals + 1)
}

/** The sample spacing (content units) a function asks for at document [zoom], before the grid rounds it. */
internal fun MathWidget.sampleSpacing(graph: GeoObject.FunctionGraph, zoom: Float): Double {
    val spacing = min(graph.sampleSpacingPx, 2f) / (contentToDocumentScale() * zoom).coerceAtLeast(.001f)
    require(spacing.isFinite() && spacing > 0f)
    return spacing.coerceIn(.001f, 24f).toDouble()
}

/**
 * P8-4: samples on a grid fixed in content coordinates. The step is the power of two nearest [spacing]
 * (between spacing/√2 and spacing·√2, so as many samples on average as an exact spacing) and the range is widened to whole multiples of twice the step, so the plugin's uniform base
 * grid (every other sample) and its bisection points all fall on that grid: a pan keeps every sample's
 * position, and a zoom changes the grid only when the step halves or doubles. Before, the grid started
 * at the view's edge and its step followed the zoom, so each preparation sampled other points and an
 * under-resolved curve changed shape (it jittered). At most [MAX_INTERVALS] intervals (the step grows).
 */
internal fun alignedSampleGrid(minAxis: Double, maxAxis: Double, spacing: Double): Triple<Double, Double, Int> {
    require(maxAxis > minAxis && spacing > 0)
    var step = Math.scalb(1.0, Math.getExponent(spacing * kotlin.math.sqrt(2.0)))
    while (true) {
        val grid = step * 2
        val low = kotlin.math.floor(minAxis / grid) * grid
        val high = kotlin.math.ceil(maxAxis / grid) * grid
        val intervals = Math.round((high - low) / step)
        if (intervals <= MAX_INTERVALS) return Triple(low, high, intervals.toInt().coerceAtLeast(2))
        step *= 2
    }
}

/** The contract allows 16384 samples; an even count of intervals keeps the base grid on every other sample. */
private const val MAX_INTERVALS = 16_382L
