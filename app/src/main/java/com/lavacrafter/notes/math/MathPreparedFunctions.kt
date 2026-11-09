package com.lavacrafter.notes.math

import android.graphics.RectF

internal fun snapshotMathRenderWidgets(widgets: List<MathWidget>): List<MathWidget> = widgets.map {
    it.copy(bounds = RectF(it.bounds), contentViewport = it.contentViewport?.let(::RectF), geoObjects = it.geoObjects.toList())
}

internal data class MathFunctionGeometryKey(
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
    return MathFunctionGeometryKey(graph.metadata?.sourceId.orEmpty(), graph.metadata?.id.orEmpty(),
        graph.expression, graph.rawInput, graph.variableName, graph.orientation, graph.domainStart?.toBits(), graph.domainEnd?.toBits(),
        viewport.left.toBits(), viewport.top.toBits(), viewport.right.toBits(), viewport.bottom.toBits(),
        contentToDocumentScale().toBits(), graph.sampleSpacingPx.toBits())
}

/** A completed, host-owned render snapshot. It is not serialized into the mathematical source. */
class MathPreparedFunctions internal constructor(
    private val geometries: Map<MathFunctionGeometryKey, MathComputedGeometry>,
    val renderRevision: Long,
    val engine: String?,
) {
    val functionCount: Int get() = geometries.size
    internal fun geometryFor(widget: MathWidget, graph: GeoObject.FunctionGraph): MathComputedGeometry? =
        geometries[widget.functionGeometryKey(graph)]

    companion object {
        val Empty = MathPreparedFunctions(emptyMap(), 0, null)
    }
}
