package com.lavacrafter.notes.canvas.history

import com.lavacrafter.notes.HistoryCanvasView

internal class CanvasHistoryRedrawBridge(
    private val historyCanvasViewProvider: () -> HistoryCanvasView?,
) {
    fun requestRedraw() {
        historyCanvasViewProvider()?.rebuildHistory()
    }

    fun onStrokesCommitted() {
        requestRedraw()
    }

    fun onStrokesErased() {
        requestRedraw()
    }

    fun onSelectionMutated() {
        requestRedraw()
    }
}
