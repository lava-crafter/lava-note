package com.lavacrafter.notes.canvas

import android.graphics.RectF
import androidx.ink.geometry.ImmutableBox
import androidx.ink.geometry.ImmutableVec
import androidx.ink.geometry.AffineTransform
import androidx.ink.geometry.Intersection.intersects
import com.lavacrafter.notes.canvas.geometry.StrokeSpaceHelper
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.manager.Stroke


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
        val pageStrokes = drawingData.strokesInPage(pageIndex).toList()
        val removedStrokes = mutableListOf<Stroke>()
        pageStrokes.forEach { stroke ->
            val strokePageRect = pageRectResolver(stroke.pageIndex)
            val documentBounds = StrokeSpaceHelper.strokeBoundsInDocument(stroke, strokePageRect)
            if (documentBounds != null && !RectF.intersects(documentBounds, documentSelectionRect)) {
                return@forEach
            }
            val selectionRect = StrokeSpaceHelper.documentRectToStrokeSpace(documentSelectionRect, stroke, strokePageRect)
                ?: return@forEach
            val selectionBox = ImmutableBox.fromCenterAndDimensions(
                ImmutableVec(selectionRect.centerX(), selectionRect.centerY()),
                selectionRect.width(),
                selectionRect.height(),
            )
            if (stroke.inkStroke.shape.intersects(selectionBox, AffineTransform.IDENTITY)) {
                historyController.removeStrokeById(stroke.id)
                removedStrokes.add(stroke)
            }
        }
        if (removedStrokes.isNotEmpty()) {
            historyController.addUndoAction(com.lavacrafter.notes.data.HistoryAction.RemoveStrokes(removedStrokes))
            historyController.clearRedo()
        }
        return removedStrokes
    }
}
