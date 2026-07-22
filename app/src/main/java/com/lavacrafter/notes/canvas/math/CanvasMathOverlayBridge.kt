package com.lavacrafter.notes.canvas.math

import com.lavacrafter.notes.math.MathOverlayView

internal class CanvasMathOverlayBridge(
    private val mathOverlayViewProvider: () -> MathOverlayView?,
) {
    fun syncMathOverlay() {
        mathOverlayViewProvider()?.invalidate()
    }

    fun onCurrentPageChanged() {
        syncMathOverlay()
    }

    fun onMathEditorDismissed() {
        syncMathOverlay()
    }

    fun onWidgetsChanged() {
        syncMathOverlay()
    }
}
