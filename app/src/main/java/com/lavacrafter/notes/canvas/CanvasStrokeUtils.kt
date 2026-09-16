package com.lavacrafter.notes.canvas

import android.graphics.RectF
import androidx.ink.geometry.AffineTransform
import androidx.ink.geometry.ImmutableVec
import androidx.ink.geometry.Intersection.intersects
import androidx.ink.geometry.MutableVec
import androidx.ink.geometry.PartitionedMesh
import com.lavacrafter.notes.canvas.geometry.StrokeSpaceHelper
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.manager.Stroke
import kotlin.math.max


/**
 * Remove strokes intersecting a circular area on the given page, recording history actions.
 */
internal fun eraseStrokesAt(
    x: Float,
    y: Float,
    radius: Float,
    pageIndex: Int,
    drawingData: DrawingData,
    historyController: CanvasHistoryController,
    pageRectResolver: (Int) -> RectF?,
): List<Stroke> {
    synchronized(drawingData.lock) {
        val documentSelectionRect = RectF(x - radius, y - radius, x + radius, y + radius)
        val pageStrokes = drawingData.strokesInPage(
            pageIndex = pageIndex,
            viewportRect = documentSelectionRect,
            pageRect = pageRectResolver(pageIndex),
        )
        val removedStrokes = mutableListOf<Stroke>()
        pageStrokes.forEach { stroke ->
            val strokePageRect = pageRectResolver(stroke.pageIndex)
            val documentBounds = StrokeSpaceHelper.strokeBoundsInDocument(stroke, strokePageRect)
            if (documentBounds != null && !documentBounds.intersectsCircle(x, y, radius)) {
                return@forEach
            }
            val selectionRect = StrokeSpaceHelper.documentRectToStrokeSpace(documentSelectionRect, stroke, strokePageRect)
                ?: return@forEach
            if (stroke.inkStroke.shape.intersectsCircle(
                    centerX = selectionRect.centerX(),
                    centerY = selectionRect.centerY(),
                    radius = max(selectionRect.width(), selectionRect.height()) / 2f,
                )
            ) {
                removedStrokes.add(stroke)
            }
        }
        if (removedStrokes.isNotEmpty()) {
            historyController.removeStrokesById(removedStrokes)
            historyController.addUndoAction(com.lavacrafter.notes.data.HistoryAction.RemoveStrokes(removedStrokes))
            historyController.clearRedo()
        }
        return removedStrokes
    }
}

private fun RectF.intersectsCircle(centerX: Float, centerY: Float, radius: Float): Boolean {
    if (radius <= 0f) return contains(centerX, centerY)
    val closestX = centerX.coerceIn(left, right)
    val closestY = centerY.coerceIn(top, bottom)
    val dx = closestX - centerX
    val dy = closestY - centerY
    return dx * dx + dy * dy <= radius * radius
}

private fun PartitionedMesh.intersectsCircle(centerX: Float, centerY: Float, radius: Float): Boolean {
    val center = ImmutableVec(centerX, centerY)
    if (this.intersects(center, AffineTransform.IDENTITY)) return true
    if (radius <= 0f) return false

    val radiusSquared = radius * radius
    val previous = MutableVec()
    val current = MutableVec()
    for (renderGroupIndex in 0 until getRenderGroupCount()) {
        for (outlineIndex in 0 until getOutlineCount(renderGroupIndex)) {
            val vertexCount = getOutlineVertexCount(renderGroupIndex, outlineIndex)
            if (vertexCount <= 0) continue

            populateOutlinePosition(renderGroupIndex, outlineIndex, 0, previous)
            if (previous.isInsideCircle(centerX, centerY, radiusSquared)) return true
            for (vertexIndex in 1 until vertexCount) {
                populateOutlinePosition(renderGroupIndex, outlineIndex, vertexIndex, current)
                if (current.isInsideCircle(centerX, centerY, radiusSquared)) return true
                if (segmentIntersectsCircle(previous, current, center, radiusSquared)) return true
                previous.populateFrom(current)
            }

            if (vertexCount > 1) {
                populateOutlinePosition(renderGroupIndex, outlineIndex, 0, current)
                if (segmentIntersectsCircle(previous, current, center, radiusSquared)) return true
            }
        }
    }
    return false
}

private fun MutableVec.isInsideCircle(centerX: Float, centerY: Float, radiusSquared: Float): Boolean {
    val dx = x - centerX
    val dy = y - centerY
    return dx * dx + dy * dy <= radiusSquared
}

private fun segmentIntersectsCircle(
    start: MutableVec,
    end: MutableVec,
    center: ImmutableVec,
    radiusSquared: Float,
): Boolean {
    val segmentX = end.x - start.x
    val segmentY = end.y - start.y
    val segmentLengthSquared = segmentX * segmentX + segmentY * segmentY
    val projection = if (segmentLengthSquared > 0f) {
        (((center.x - start.x) * segmentX + (center.y - start.y) * segmentY) / segmentLengthSquared)
            .coerceIn(0f, 1f)
    } else {
        0f
    }
    val nearestX = start.x + segmentX * projection
    val nearestY = start.y + segmentY * projection
    val dx = nearestX - center.x
    val dy = nearestY - center.y
    return dx * dx + dy * dy <= radiusSquared
}
