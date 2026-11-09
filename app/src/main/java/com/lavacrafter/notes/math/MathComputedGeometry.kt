package com.lavacrafter.notes.math

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.hypot

data class MathCurvePoint(val x: Double, val y: Double, val connected: Boolean)

class MathComputedGeometry(points: List<MathCurvePoint>) {
    private val points = points.toList()
    val pointCount: Int get() = points.size
    val estimatedBytes: Int get() = points.size * 24 + 256
    private val path = Path().apply {
        var previousVisible = false
        for (point in points) {
            require(!point.x.isInfinite() && !point.y.isInfinite())
            val x = point.x.toFloat(); val y = point.y.toFloat()
            val visible = x.isFinite() && y.isFinite()
            if (visible) {
                if (point.connected && previousVisible) lineTo(x, y) else moveTo(x, y)
            }
            previousVisible = visible
        }
    }

    internal fun draw(canvas: Canvas, paint: Paint) = canvas.drawPath(path, paint)

    fun hitTest(widget: MathWidget, documentX: Float, documentY: Float, tolerance: Float): Boolean {
        val matrix = widget.contentToDocumentMatrix()
        val inverse = android.graphics.Matrix()
        if (!matrix.invert(inverse)) return false
        val local = floatArrayOf(documentX, documentY)
        inverse.mapPoints(local)
        if (!widget.contentViewportOrDefault().contains(local[0], local[1])) return false
        val segment = FloatArray(4)
        for (index in 1 until points.size) {
            val point = points[index]; val previous = points[index - 1]
            if (!point.connected || !point.y.isFinite() || !previous.y.isFinite()) continue
            segment[0] = previous.x.toFloat(); segment[1] = previous.y.toFloat()
            segment[2] = point.x.toFloat(); segment[3] = point.y.toFloat()
            if (!segment.all(Float::isFinite)) continue
            matrix.mapPoints(segment)
            val dx = (segment[2] - segment[0]).toDouble(); val dy = (segment[3] - segment[1]).toDouble()
            val length = dx * dx + dy * dy
            val t = if (length == 0.0) 0.0 else (((documentX - segment[0]) * dx +
                (documentY - segment[1]) * dy) / length).coerceIn(0.0, 1.0)
            if (hypot(documentX - segment[0] - dx * t, documentY - segment[1] - dy * t) <= tolerance) return true
        }
        return false
    }
}

data class MathComputedContent(
    val geometry: MathComputedGeometry?,
    val stale: Boolean = false,
    val color: Int = 0xFF2665C6.toInt(),
    val strokeWidthPx: Float = 3f,
    val calculation: com.lavacrafter.notes.data.math.MathCalculation? = null,
    val calculationStale: Boolean = false,
)
