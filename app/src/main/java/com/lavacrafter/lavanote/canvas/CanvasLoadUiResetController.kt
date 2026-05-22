package com.lavacrafter.notes.canvas

import androidx.compose.runtime.Stable
import com.lavacrafter.notes.SelectionOverlayView
import com.lavacrafter.notes.canvas.math.CanvasMathState

@Stable
internal class CanvasLoadUiResetController(
    private val viewportState: CanvasViewportState,
    private val selectionState: CanvasSelectionUiState,
    private val mathState: CanvasMathState,
    private val transientState: CanvasTransientState,
    private val selectionOverlayViewProvider: () -> SelectionOverlayView?,
    private val onMathOverlayInvalidated: () -> Unit,
) {
    fun resetAfterLoad(loadResult: CanvasLoadResult, defaultCanvasPageHeight: Float?) {
        viewportState.savedCanvasWidth = loadResult.savedCanvasWidth
        viewportState.savedCanvasHeight = loadResult.savedCanvasHeight
        transientState.savedCanvasPageHeight = loadResult.savedCanvasPageHeight ?: defaultCanvasPageHeight
        selectionState.selectionMenuVisible = false
        selectionState.selectionMenuAnchor = null
        selectionOverlayViewProvider()?.clearSelection()
        selectionOverlayViewProvider()?.visibility = android.view.View.GONE
        mathState.selectedMathWidgetIndex = null
        selectionState.selectedImageObjectId = null
        viewportState.loadVersion += 1
        onMathOverlayInvalidated()
    }
}
