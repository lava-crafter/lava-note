package com.lavacrafter.notes.canvas

import androidx.ink.geometry.ImmutableBox
import androidx.ink.geometry.ImmutableVec
import androidx.ink.geometry.AffineTransform
import androidx.ink.geometry.Intersection.intersects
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
): List<Stroke> {
    synchronized(drawingData.lock) {
        val selectionBox = ImmutableBox.fromCenterAndDimensions(ImmutableVec(x, y), radius * 2, radius * 2)
        val pageStrokes = drawingData.strokesInPage(pageIndex).toList()
        val removedStrokes = mutableListOf<Stroke>()
        pageStrokes.forEach { stroke ->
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
