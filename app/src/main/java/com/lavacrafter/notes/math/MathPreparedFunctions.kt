// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.RectF

internal fun snapshotMathRenderWidgets(widgets: List<MathWidget>): List<MathWidget> = widgets.map {
    it.copy(bounds = RectF(it.bounds), contentViewport = it.contentViewport?.let(::RectF),
        transform = android.graphics.Matrix(it.transform), geoObjects = it.geoObjects.toList())
}

internal data class MathFunctionGeometryKey(
    val widgetId: Long,
    val frameLeft: Int, val frameTop: Int, val frameRight: Int, val frameBottom: Int,
    val transform: List<Int>, val rotation: Int,
    val sourceId: String,
    val objectId: String,
    val expression: String,
    val rawInput: String?,
    val variable: String,
    val orientation: GraphOrientation,
    val domainStart: Long?,
    val domainEnd: Long?,
    val left: Int, val top: Int, val right: Int, val bottom: Int,
    val contentScale: Int,
    val spacing: Int,
    /** P7-B4: set for a curve, whose parameter range is in [domainStart]/[domainEnd]. */
    val curveKind: MathCurveKind? = null,
)

internal fun MathWidget.functionGeometryKey(graph: GeoObject.FunctionGraph): MathFunctionGeometryKey {
    val viewport = contentViewportOrDefault()
    val matrix = FloatArray(9).also(transform::getValues).map(Float::toBits)
    return MathFunctionGeometryKey(id, bounds.left.toBits(), bounds.top.toBits(), bounds.right.toBits(), bounds.bottom.toBits(),
        matrix, rotationDegrees.toBits(),
        graph.metadata?.sourceId.orEmpty(), graph.metadata?.id.orEmpty(),
        graph.expression, graph.rawInput, graph.variableName, graph.orientation, graph.domainStart?.toBits(), graph.domainEnd?.toBits(),
        viewport.left.toBits(), viewport.top.toBits(), viewport.right.toBits(), viewport.bottom.toBits(),
        contentToDocumentScale().toBits(), graph.sampleSpacingPx.toBits())
}

/** P7-B4: a curve's key; the per-axis content scale is in [MathFunctionGeometryKey.spacing]. */
internal fun MathWidget.curveGeometryKey(curve: GeoObject.Curve): MathFunctionGeometryKey {
    val viewport = contentViewportOrDefault()
    val matrix = FloatArray(9).also(transform::getValues).map(Float::toBits)
    return MathFunctionGeometryKey(id, bounds.left.toBits(), bounds.top.toBits(), bounds.right.toBits(), bounds.bottom.toBits(),
        matrix, rotationDegrees.toBits(),
        curve.metadata?.sourceId.orEmpty(), curve.metadata?.id.orEmpty(),
        curve.rawInput, curve.rawInput, curve.kind.parameter, GraphOrientation.Y_OF_X,
        curve.parameterStart.projection.toBits(), curve.parameterEnd.projection.toBits(),
        viewport.left.toBits(), viewport.top.toBits(), viewport.right.toBits(), viewport.bottom.toBits(),
        contentToDocumentScale().toBits(), 0, curve.kind)
}

/** The key of a plotted object (a function graph or a curve), or null for other objects. */
internal fun MathWidget.plottedGeometryKey(shape: GeoObject): MathFunctionGeometryKey? = when (shape) {
    is GeoObject.FunctionGraph -> functionGeometryKey(shape)
    is GeoObject.Curve -> curveGeometryKey(shape)
    else -> null
}

/** A completed, host-owned render snapshot. It is not serialized into the mathematical source. */
class MathPreparedFunctions internal constructor(
    private val geometries: Map<MathFunctionGeometryKey, MathPreparedFunction>,
    val renderRevision: Long,
    val engine: String?,
    /** P6-3: conditions and holes per function, when the plugin offers math2/6. */
    private val analyses: Map<MathFunctionGeometryKey, com.lavacrafter.notes.math.compute.MathFunctionAnalysis> = emptyMap(),
    /** P7-B4: curves left undrawn because the math plugin does not offer curves (math2/7); their text is kept. */
    private val unsupportedCurves: Set<MathFunctionGeometryKey> = emptySet(),
    /** Review H1: functions the plugin answered it cannot draw (UNSUPPORTED); drawn as such, never an error. */
    private val unsupportedFunctions: Set<MathFunctionGeometryKey> = emptySet(),
    /** Functions left out because the plugin could not prepare them (preparation that isolates failures). */
    private val failed: Set<MathFunctionGeometryKey> = emptySet(),
) {
    val failedCount: Int get() = failed.size
    val unsupportedFunctionCount: Int get() = unsupportedFunctions.size
    val functionCount: Int get() = geometries.size

    /** Review H2: [widget] has a function or curve the plugin could not prepare, so it is not drawn and cannot be tapped. */
    internal fun notPrepared(widget: MathWidget): Boolean = (failed.isNotEmpty() || unsupportedFunctions.isNotEmpty()) &&
        widget.geoObjects.any { widget.plottedGeometryKey(it).let { key -> key in failed || key in unsupportedFunctions } }

    /**
     * [widget] has a curve the installed plugin cannot draw (no math2/7). On screen that is only a note in
     * place of the curve; an export, which must not silently leave math out, refuses it.
     */
    internal fun hasUnsupportedCurve(widget: MathWidget): Boolean = unsupportedCurves.isNotEmpty() &&
        widget.geoObjects.any { it is GeoObject.Curve && widget.curveGeometryKey(it) in unsupportedCurves }

    /** The plugin cannot draw this function: not drawn, never an error (as [curveUnsupported]). */
    internal fun functionUnsupported(widget: MathWidget, graph: GeoObject.FunctionGraph): Boolean =
        widget.plottedGeometryKey(graph) in unsupportedFunctions
    val unsupportedCurveCount: Int get() = unsupportedCurves.size
    /** A function graph's or curve's geometry for this view, or null. */
    internal fun geometryFor(widget: MathWidget, shape: GeoObject): MathComputedGeometry? =
        widget.plottedGeometryKey(shape)?.let { geometries[it]?.geometry }

    /** The curve was prepared but the plugin cannot draw curves: not drawn, never an error. */
    internal fun curveUnsupported(widget: MathWidget, curve: GeoObject.Curve): Boolean = widget.curveGeometryKey(curve) in unsupportedCurves

    internal fun hitTest(widget: MathWidget, shape: GeoObject, point: androidx.compose.ui.geometry.Offset, tolerance: Float): Boolean {
        val entry = widget.plottedGeometryKey(shape)?.let { geometries[it] } ?: return false
        return entry.geometry.hitTest(widget, point.x, point.y, tolerance, entry.viewport)
    }

    /** Distance from [point] to the nearest plotted object of [widget] within [tolerance], or null. */
    internal fun plottedDistance(widget: MathWidget, point: androidx.compose.ui.geometry.Offset, tolerance: Float): Double? =
        widget.geoObjects.mapNotNull { shape -> widget.plottedGeometryKey(shape)?.let { geometries[it] }
            ?.let { it.geometry.distance(widget, point.x, point.y, tolerance, it.viewport) } }.minOrNull()

    internal fun analysisFor(widget: MathWidget, graph: GeoObject.FunctionGraph): com.lavacrafter.notes.math.compute.MathFunctionAnalysis? =
        analyses[widget.functionGeometryKey(graph)]

    internal fun labelPoint(widget: MathWidget, shape: GeoObject, viewport: RectF): androidx.compose.ui.geometry.Offset? =
        geometryFor(widget, shape)?.visiblePoint(viewport)

    companion object {
        val Empty = MathPreparedFunctions(emptyMap(), 0, null)
    }
}

internal class MathPreparedFunction(val geometry: MathComputedGeometry, viewport: RectF) {
    val viewport = RectF(viewport)
}

internal fun consistentMathOutputEngine(previous: String?, functions: MathPreparedFunctions): String? {
    require(previous == null || functions.engine == null || previous == functions.engine) { "Math engine changed during output" }
    return functions.engine ?: previous
}

/** A function widget's name for messages: its function's label, the widget's label, or its id. */
internal fun MathWidget.functionDisplayName(): String =
    firstFunctionGraphOrNull()?.label?.takeIf(String::isNotBlank) ?: label?.takeIf(String::isNotBlank) ?: id.toString()
