package com.lavacrafter.lavanote.data

import com.lavacrafter.lavanote.manager.Stroke

sealed class HistoryAction {
    data class AddStroke(val stroke: Stroke) : HistoryAction()
    data class RemoveStrokes(val strokes: List<Stroke>) : HistoryAction()
}

class DrawingData {
    val lock = Any()
    val strokes = mutableListOf<Stroke>()
    val undoStack = mutableListOf<HistoryAction>()
    val redoStack = mutableListOf<HistoryAction>()
}
