package com.lavacrafter.notes.math

import android.graphics.Canvas
import android.graphics.Paint
import kotlin.math.hypot

data class MathCurvePoint(val x: Double, val y: Double, val connected: Boolean)

class MathComputedGeometry(points: List<MathCurvePoint>) {
    private val points = points.toList()
    val pointCount: Int get() = points.size
    val estimatedBytes: Int get() = points.size * 24 + segments.size * 4 + 256
    private val segments = run {
        val lines = FloatArray((points.size - 1).coerceAtLeast(0) * 4)
        var count = 0
        var previous: MathCurvePoint? = null
        for (point in this.points) {
            require(!point.x.isInfinite() && !point.y.isInfinite())
            val x = point.x.toFloat(); val y = point.y.toFloat()
            val visible = x.isFinite() && y.isFinite()
            val before = previous
            if (visible && point.connected && before != null) {
                lines[count++] = before.x.toFloat(); lines[count++] = before.y.toFloat()
                lines[count++] = x; lines[count++] = y
            }
            previous = point.takeIf { visible }
        }
        lines.copyOf(count)
    }

    private var culledBuffer = FloatArray(0)
    private val clip = android.graphics.Rect()

    /**
     * The segments that can reach the canvas's clip (local coordinates, rounded outward, widened by the
     * stroke) into [culledBuffer], returning their float count: geometry is prepared beyond the view so
     * that a pan keeps it, and issuing the off-screen part cost every frame of a pinch. Drawing is on
     * the UI thread, one geometry at a time.
     */
    private fun cull(canvas: Canvas, paint: Paint): Int {
        if (culledBuffer.size < segments.size) culledBuffer = FloatArray(segments.size)
        if (!canvas.getClipBounds(clip)) return 0
        val pad = paint.strokeWidth
        val left = clip.left - pad; val right = clip.right + pad; val top = clip.top - pad; val bottom = clip.bottom + pad
        var count = 0
        var i = 0
        while (i < segments.size) {
            val x0 = segments[i]; val y0 = segments[i + 1]; val x1 = segments[i + 2]; val y1 = segments[i + 3]
            if (!(maxOf(x0, x1) < left || minOf(x0, x1) > right || maxOf(y0, y1) < top || minOf(y0, y1) > bottom)) {
                culledBuffer[count++] = x0; culledBuffer[count++] = y0; culledBuffer[count++] = x1; culledBuffer[count++] = y1
            }
            i += 4
        }
        return count
    }

    private val path = android.graphics.Path()

    /**
     * Since API29 (the Skia pipeline) a hardware canvas strokes a path at its drawn size, so connected
     * segments go out as one path per run: one stroke instead of a round-capped line each, which kept
     * pinches over thousands of segments (a function denser than the pixels) from keeping up. Older
     * hardware canvases rasterize small paths before magnifying them; they keep drawLines.
     */
    private fun stroke(canvas: Canvas, lines: FloatArray, count: Int, paint: Paint) {
        if (android.os.Build.VERSION.SDK_INT < 29 || !canvas.isHardwareAccelerated) { canvas.drawLines(lines, 0, count, paint); return }
        path.rewind()
        var i = 0
        var endX = Float.NaN; var endY = Float.NaN
        while (i < count) {
            val x0 = lines[i]; val y0 = lines[i + 1]
            if (x0 != endX || y0 != endY) path.moveTo(x0, y0)
            endX = lines[i + 2]; endY = lines[i + 3]
            path.lineTo(endX, endY)
            i += 4
        }
        val style = paint.style
        paint.style = Paint.Style.STROKE
        try { canvas.drawPath(path, paint) } finally { paint.style = style }
    }

    internal fun draw(canvas: Canvas, paint: Paint) {
        // API24 hardware Canvas rasterizes small mathematical Paths before magnifying them.
        // Exports and thumbnails draw on other threads: all segments, no shared buffer.
        val onUi = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
        val count = if (onUi) cull(canvas, paint) else segments.size
        val lines = if (onUi) culledBuffer else segments
        if (count == 0) return
        val alpha = paint.alpha
        if (alpha == 255) { stroke(canvas, lines, count, paint); return }
        val saved = canvas.saveLayerAlpha(null, alpha)
        try {
            paint.alpha = 255
            stroke(canvas, lines, count, paint)
        } finally {
            paint.alpha = alpha
            canvas.restoreToCount(saved)
        }
    }

    internal fun visiblePoint(viewport: android.graphics.RectF): androidx.compose.ui.geometry.Offset? = points.asSequence()
        .filter { it.x.isFinite() && it.y.isFinite() && it.x >= viewport.left && it.x <= viewport.right && it.y >= viewport.top && it.y <= viewport.bottom }
        .minByOrNull { (it.x - viewport.centerX()) * (it.x - viewport.centerX()) + (it.y - viewport.centerY()) * (it.y - viewport.centerY()) }
        ?.let { androidx.compose.ui.geometry.Offset(it.x.toFloat(), it.y.toFloat()) }

    fun hitTest(widget: MathWidget, documentX: Float, documentY: Float, tolerance: Float,
        contentViewport: android.graphics.RectF = widget.contentViewportOrDefault()): Boolean =
        distance(widget, documentX, documentY, tolerance, contentViewport) != null

    /** Document distance from the point to the drawn curve when it is within [tolerance], else null. */
    fun distance(widget: MathWidget, documentX: Float, documentY: Float, tolerance: Float,
        contentViewport: android.graphics.RectF = widget.contentViewportOrDefault()): Double? {
        val matrix = widget.contentToDocumentMatrix()
        val inverse = android.graphics.Matrix()
        if (!matrix.invert(inverse)) return null
        val local = floatArrayOf(documentX, documentY)
        inverse.mapPoints(local)
        if (!contentViewport.contains(local[0], local[1])) return null
        var best: Double? = null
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
            val d = hypot(documentX - segment[0] - dx * t, documentY - segment[1] - dy * t)
            if (d <= tolerance && (best == null || d < best)) best = d
        }
        return best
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
