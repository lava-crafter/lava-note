// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import android.graphics.RectF
import androidx.ink.geometry.AffineTransform
import androidx.ink.geometry.ImmutableSegment
import androidx.ink.geometry.ImmutableVec
import androidx.ink.geometry.Intersection.intersects
import androidx.ink.geometry.MutableVec
import androidx.ink.geometry.PartitionedMesh
import com.lavacrafter.notes.canvas.geometry.StrokeSpaceHelper
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.performance.MeasurementTrace


/**
 * Remove strokes the eraser swept on the given page, recording history actions: everything within [radius] of the
 * segment from ([fromX], [fromY]) to ([toX], [toY]), in document coordinates. A DOWN passes the same point twice.
 *
 * Phase 10 W4: a MOVE sweeps from the previous point, so a fast eraser no longer skips strokes that lie between two
 * samples further apart than its diameter.
 */
internal fun eraseStrokesAlong(
    fromX: Float,
    fromY: Float,
    toX: Float,
    toY: Float,
    radius: Float,
    pageIndex: Int,
    drawingData: DrawingData,
    historyController: CanvasHistoryController,
    pageRectResolver: (Int) -> RectF?,
): List<Stroke> {
    synchronized(drawingData.lock) {
        // The loop below mutates the page bucket, so it iterates a copy; the copy is only the strokes that can reach
        // the eraser, not the whole page (Phase 8B C3).
        val pageStrokes = MeasurementTrace.section("p8c:eraser-candidates") {
            eraserCandidateStrokes(drawingData, pageIndex, fromX, fromY, toX, toY, radius, pageRectResolver(pageIndex))
        }
        val removedStrokes = mutableListOf<Stroke>()
        // Phase 8C slices (Profile only): candidates / per-stroke test / removal split the 8B hit-test slice.
        MeasurementTrace.section("p8c:eraser-shape-test") {
            pageStrokes.forEach { stroke ->
                val strokePageRect = pageRectResolver(stroke.pageIndex)
                val documentBounds = StrokeSpaceHelper.strokeBoundsInDocument(stroke, strokePageRect)
                if (documentBounds != null && !documentBounds.intersectsCapsule(fromX, fromY, toX, toY, radius)) {
                    return@forEach
                }
                // Stroke space differs from document space by a translation only, so the radius carries over.
                val from = StrokeSpaceHelper.documentPointToStrokeSpace(fromX, fromY, stroke, strokePageRect)
                    ?: return@forEach
                val to = StrokeSpaceHelper.documentPointToStrokeSpace(toX, toY, stroke, strokePageRect)
                    ?: return@forEach
                if (stroke.inkStroke.shape.intersectsCapsule(from.x, from.y, to.x, to.y, radius)) {
                    removedStrokes.add(stroke)
                }
            }
        }
        if (removedStrokes.isNotEmpty()) {
            // One pass per index for all hits instead of one linear removal per stroke (Phase 8B C3b).
            historyController.eraseStrokes(removedStrokes)
        }
        return removedStrokes
    }
}

/**
 * The strokes of [pageIndex], in page order, that the per-stroke eraser test below can still select: a superset of
 * those whose document bounds touch the circle or that have no usable bounds. The query rectangle is one document
 * unit wider than the circle's square so float edge cases (bounds touching the circle) cannot drop a stroke.
 * Caller holds [DrawingData.lock] and copies the result before mutating the page.
 */
internal fun eraserCandidateStrokes(
    drawingData: DrawingData,
    pageIndex: Int,
    x: Float,
    y: Float,
    radius: Float,
    pageRect: RectF?,
): List<Stroke> = eraserCandidateStrokes(drawingData, pageIndex, x, y, x, y, radius, pageRect)

/** As above for a sweep: the query rectangle bounds the whole capsule. */
internal fun eraserCandidateStrokes(
    drawingData: DrawingData,
    pageIndex: Int,
    fromX: Float,
    fromY: Float,
    toX: Float,
    toY: Float,
    radius: Float,
    pageRect: RectF?,
): List<Stroke> {
    val margin = radius + ERASER_CANDIDATE_MARGIN
    val query = RectF(minOf(fromX, toX) - margin, minOf(fromY, toY) - margin, maxOf(fromX, toX) + margin, maxOf(fromY, toY) + margin)
    return drawingData.strokesNear(pageIndex, query, pageRect).toList()
}

private const val ERASER_CANDIDATE_MARGIN = 1f

/** Whether this rectangle comes within [radius] of the segment (ax, ay)–(bx, by). */
internal fun RectF.intersectsCapsule(ax: Float, ay: Float, bx: Float, by: Float, radius: Float): Boolean {
    if (contains(ax, ay) || contains(bx, by)) return true
    val r2 = maxOf(radius, 0f).let { it * it }
    return segmentDistanceSquared(ax, ay, bx, by, left, top, right, top) <= r2 ||
        segmentDistanceSquared(ax, ay, bx, by, right, top, right, bottom) <= r2 ||
        segmentDistanceSquared(ax, ay, bx, by, right, bottom, left, bottom) <= r2 ||
        segmentDistanceSquared(ax, ay, bx, by, left, bottom, left, top) <= r2
}

/**
 * Whether the mesh comes within [radius] of the segment (ax, ay)–(bx, by): the mesh covers a point of the segment, or
 * an outline edge (or a lone outline vertex) is within [radius] of it. With a == b this is the eraser circle test.
 */
private fun PartitionedMesh.intersectsCapsule(ax: Float, ay: Float, bx: Float, by: Float, radius: Float): Boolean {
    val start = ImmutableVec(ax, ay)
    if (ax == bx && ay == by) {
        if (this.intersects(start, AffineTransform.IDENTITY)) return true
    } else if (this.intersects(ImmutableSegment(start, ImmutableVec(bx, by)), AffineTransform.IDENTITY)) {
        return true
    }
    if (radius <= 0f) return false

    val radiusSquared = radius * radius
    val previous = MutableVec()
    val current = MutableVec()
    for (renderGroupIndex in 0 until getRenderGroupCount()) {
        for (outlineIndex in 0 until getOutlineCount(renderGroupIndex)) {
            val vertexCount = getOutlineVertexCount(renderGroupIndex, outlineIndex)
            if (vertexCount <= 0) continue

            populateOutlinePosition(renderGroupIndex, outlineIndex, 0, previous)
            if (vertexCount == 1) {
                if (segmentDistanceSquared(ax, ay, bx, by, previous.x, previous.y, previous.x, previous.y) <= radiusSquared) {
                    return true
                }
                continue
            }
            for (vertexIndex in 1 until vertexCount) {
                populateOutlinePosition(renderGroupIndex, outlineIndex, vertexIndex, current)
                if (segmentDistanceSquared(ax, ay, bx, by, previous.x, previous.y, current.x, current.y) <= radiusSquared) {
                    return true
                }
                previous.populateFrom(current)
            }
            populateOutlinePosition(renderGroupIndex, outlineIndex, 0, current)
            if (segmentDistanceSquared(ax, ay, bx, by, previous.x, previous.y, current.x, current.y) <= radiusSquared) {
                return true
            }
        }
    }
    return false
}

/** Squared distance between segments p0–p1 and q0–q1 (0 when they cross); a segment may be a single point. */
internal fun segmentDistanceSquared(
    p0x: Float, p0y: Float, p1x: Float, p1y: Float,
    q0x: Float, q0y: Float, q1x: Float, q1y: Float,
): Float {
    val d1 = cross(q0x, q0y, q1x, q1y, p0x, p0y)
    val d2 = cross(q0x, q0y, q1x, q1y, p1x, p1y)
    val d3 = cross(p0x, p0y, p1x, p1y, q0x, q0y)
    val d4 = cross(p0x, p0y, p1x, p1y, q1x, q1y)
    if (((d1 > 0f && d2 < 0f) || (d1 < 0f && d2 > 0f)) && ((d3 > 0f && d4 < 0f) || (d3 < 0f && d4 > 0f))) return 0f
    return minOf(
        minOf(pointSegmentDistanceSquared(p0x, p0y, q0x, q0y, q1x, q1y), pointSegmentDistanceSquared(p1x, p1y, q0x, q0y, q1x, q1y)),
        minOf(pointSegmentDistanceSquared(q0x, q0y, p0x, p0y, p1x, p1y), pointSegmentDistanceSquared(q1x, q1y, p0x, p0y, p1x, p1y)),
    )
}

private fun cross(ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float): Float =
    (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)

private fun pointSegmentDistanceSquared(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
    val sx = bx - ax
    val sy = by - ay
    val lengthSquared = sx * sx + sy * sy
    val t = if (lengthSquared > 0f) (((px - ax) * sx + (py - ay) * sy) / lengthSquared).coerceIn(0f, 1f) else 0f
    val dx = ax + sx * t - px
    val dy = ay + sy * t - py
    return dx * dx + dy * dy
}
