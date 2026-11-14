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

/** A completed, host-owned render snapshot. It is not serialized into the mathematical source. */
class MathPreparedFunctions internal constructor(
    private val geometries: Map<MathFunctionGeometryKey, MathPreparedFunction>,
    val renderRevision: Long,
    val engine: String?,
    /** P6-3: conditions and holes per function, when the plugin offers math2/6. */
    private val analyses: Map<MathFunctionGeometryKey, com.lavacrafter.notes.math.compute.MathFunctionAnalysis> = emptyMap(),
) {
    val functionCount: Int get() = geometries.size
    internal fun geometryFor(widget: MathWidget, graph: GeoObject.FunctionGraph): MathComputedGeometry? =
        geometries[widget.functionGeometryKey(graph)]?.geometry

    internal fun hitTest(widget: MathWidget, graph: GeoObject.FunctionGraph, point: androidx.compose.ui.geometry.Offset, tolerance: Float): Boolean {
        val entry = geometries[widget.functionGeometryKey(graph)] ?: return false
        return entry.geometry.hitTest(widget, point.x, point.y, tolerance, entry.viewport)
    }

    internal fun analysisFor(widget: MathWidget, graph: GeoObject.FunctionGraph): com.lavacrafter.notes.math.compute.MathFunctionAnalysis? =
        analyses[widget.functionGeometryKey(graph)]

    internal fun labelPoint(widget: MathWidget, graph: GeoObject.FunctionGraph, viewport: RectF): androidx.compose.ui.geometry.Offset? =
        geometryFor(widget, graph)?.visiblePoint(viewport)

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
