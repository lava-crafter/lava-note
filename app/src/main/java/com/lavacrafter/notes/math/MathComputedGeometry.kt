// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.Canvas
import android.graphics.Paint
import kotlin.math.hypot

data class MathCurvePoint(val x: Double, val y: Double, val connected: Boolean)

class MathComputedGeometry(points: List<MathCurvePoint>) {
    private val points = points.toList()
    val pointCount: Int get() = points.size
    /** The prepared samples (device tests compare them across preparations). */
    internal val samples: List<MathCurvePoint> get() = points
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

    internal companion object {
        /** Segments issued by UI-thread draws (the viewport performance test reads it per gesture). */
        @Volatile internal var issuedSegments = 0L
    }

    private var culledBuffer = FloatArray(0)
    private val clip = android.graphics.Rect()
    private val localClip = android.graphics.RectF()
    private val inverse = android.graphics.Matrix()

    private val matrix = android.graphics.Matrix()
    private val matrixValues = FloatArray(9)
    private var culledCount = 0
    private var outX = 0f; private var outY = 0f; private var outOpen = false

    /** Appends a segment from the last output point to (x, y), or starts a run at it. */
    private fun out(x: Float, y: Float, start: Boolean) {
        if (!start && outOpen && (x != outX || y != outY)) {
            culledBuffer[culledCount++] = outX; culledBuffer[culledCount++] = outY
            culledBuffer[culledCount++] = x; culledBuffer[culledCount++] = y
        }
        outX = x; outY = y; outOpen = true
    }

    /**
     * The segments that can reach the canvas's clip (local coordinates, rounded outward, widened by the
     * stroke) into [culledBuffer], returning their float count: geometry is prepared beyond the view so
     * that a pan keeps it, and issuing the off-screen part cost every frame of a pinch. Drawing is on
     * the UI thread, one geometry at a time.
     *
     * Where a run is denser than the pixels (an oscillating function zoomed out, or geometry prepared
     * at a larger scale during a pinch-out), the vertices inside one pixel-wide column are reduced to
     * its entry, lowest, highest and exit vertex, in their order: a continuous run inside the column
     * covers every height between them, so the drawn pixels stay the same while dense zigzags no
     * longer stroke hundreds of overlapping segments per column (which missed most frame deadlines of
     * a mid-zoom pinch).
     */
    private fun cull(canvas: Canvas, paint: Paint): Int {
        // The decimated output never exceeds the input (each kept vertex was an input vertex).
        if (culledBuffer.size < segments.size) culledBuffer = FloatArray(segments.size)
        @Suppress("DEPRECATION") canvas.getMatrix(matrix)
        matrix.getValues(matrixValues)
        val pixelsPerUnit = kotlin.math.sqrt(kotlin.math.abs(matrixValues[android.graphics.Matrix.MSCALE_X] * matrixValues[android.graphics.Matrix.MSCALE_Y] -
            matrixValues[android.graphics.Matrix.MSKEW_X] * matrixValues[android.graphics.Matrix.MSKEW_Y]))
        val column = if (pixelsPerUnit.isFinite() && pixelsPerUnit > 0f) 1f / pixelsPerUnit else 0f
        // The clip in local units, to within a pixel. getClipBounds rounds to whole local units, and a local
        // unit can be many pixels (a math page's unit is ~144): the segment leaving the view was dropped and
        // the curve stopped up to a unit short of the edge. So the clip is read in pixels and mapped back.
        canvas.save()
        val inPixels = try { @Suppress("DEPRECATION") canvas.setMatrix(null); canvas.getClipBounds(clip) } finally { canvas.restore() }
        if (!inPixels || !matrix.invert(inverse)) return 0
        localClip.set(clip)
        inverse.mapRect(localClip)
        val pad = paint.strokeWidth + 2 * column
        val left = localClip.left - pad; val right = localClip.right + pad; val top = localClip.top - pad; val bottom = localClip.bottom + pad
        culledCount = 0; outOpen = false
        // The open column: its index, its lowest and highest vertex (and which came first), its last vertex.
        var open = false
        var columnIndex = 0L
        var minX = 0f; var minY = 0f; var maxX = 0f; var maxY = 0f; var minFirst = true
        var lastX = Float.NaN; var lastY = Float.NaN
        fun flush() {
            if (!open) return
            if (minFirst) { out(minX, minY, false); out(maxX, maxY, false) } else { out(maxX, maxY, false); out(minX, minY, false) }
            out(lastX, lastY, false)
            open = false
        }
        fun vertex(x: Float, y: Float, start: Boolean) {
            val index = if (column > 0f) kotlin.math.floor(x / column).toLong() else Long.MIN_VALUE
            if (!start && open && column > 0f && index == columnIndex) {
                if (y < minY) { minX = x; minY = y; minFirst = false }
                if (y > maxY) { maxX = x; maxY = y; minFirst = true }
                lastX = x; lastY = y
                return
            }
            if (start) { flush(); outOpen = false } else flush()
            out(x, y, start)
            open = true; columnIndex = index
            minX = x; minY = y; maxX = x; maxY = y; minFirst = true
            lastX = x; lastY = y
        }
        var i = 0
        while (i < segments.size) {
            val x0 = segments[i]; val y0 = segments[i + 1]; val x1 = segments[i + 2]; val y1 = segments[i + 3]
            if (!(maxOf(x0, x1) < left || minOf(x0, x1) > right || maxOf(y0, y1) < top || minOf(y0, y1) > bottom)) {
                vertex(x0, y0, start = x0 != lastX || y0 != lastY || !open)
                vertex(x1, y1, start = false)
            }
            i += 4
        }
        flush()
        return culledCount
    }

    /**
     * Since API29 a hardware canvas draws the segments as square-capped lines: batched quads that also
     * close the joins. A stroked Path per run (tessellated again whenever the scale changes) and
     * round-capped lines (a round cap per segment) both kept pinches over a few thousand segments from
     * meeting their frames. Older hardware canvases and software canvases (exports) keep the paint's cap.
     */
    private fun stroke(canvas: Canvas, lines: FloatArray, count: Int, paint: Paint) {
        if (android.os.Build.VERSION.SDK_INT < 29 || !canvas.isHardwareAccelerated) { canvas.drawLines(lines, 0, count, paint); return }
        val cap = paint.strokeCap; val style = paint.style
        paint.strokeCap = Paint.Cap.SQUARE; paint.style = Paint.Style.STROKE
        try { canvas.drawLines(lines, 0, count, paint) } finally { paint.strokeCap = cap; paint.style = style }
    }

    internal fun draw(canvas: Canvas, paint: Paint) {
        // Exports and thumbnails draw on other threads: all segments, no shared buffer.
        val onUi = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
        val count = if (onUi) cull(canvas, paint) else segments.size
        val lines = if (onUi) culledBuffer else segments
        if (count == 0) return
        if (onUi) issuedSegments += count / 4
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

    /**
     * Where a label anchors: the point of the drawn curve inside [viewport] nearest its centre. P8-4: on
     * the drawn segments rather than at the nearest sample, so the label slides along the curve as the
     * view moves instead of jumping from sample to sample (and with them when the curve is re-sampled).
     */
    internal fun visiblePoint(viewport: android.graphics.RectF): androidx.compose.ui.geometry.Offset? {
        val cx = viewport.centerX().toDouble(); val cy = viewport.centerY().toDouble()
        fun inside(x: Double, y: Double) = x >= viewport.left && x <= viewport.right && y >= viewport.top && y <= viewport.bottom
        var bestX = Double.NaN; var bestY = Double.NaN; var best = Double.POSITIVE_INFINITY
        fun consider(x: Double, y: Double) {
            if (!inside(x, y)) return
            val d = (x - cx) * (x - cx) + (y - cy) * (y - cy)
            if (d < best) { best = d; bestX = x; bestY = y }
        }
        for (i in points.indices) {
            val p = points[i]
            if (!p.x.isFinite() || !p.y.isFinite()) continue
            consider(p.x, p.y)
            val q = points.getOrNull(i - 1) ?: continue
            if (!p.connected || !q.x.isFinite() || !q.y.isFinite()) continue
            val dx = p.x - q.x; val dy = p.y - q.y
            val length = dx * dx + dy * dy
            if (length <= 0) continue
            val t = (((cx - q.x) * dx + (cy - q.y) * dy) / length).coerceIn(0.0, 1.0)
            consider(q.x + dx * t, q.y + dy * t)
        }
        return if (best.isFinite()) androidx.compose.ui.geometry.Offset(bestX.toFloat(), bestY.toFloat()) else null
    }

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
