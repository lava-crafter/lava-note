// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import androidx.compose.runtime.Stable
import android.util.Log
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
        Log.d(
            "CanvasLoadUiResetController",
            "resetAfterLoad before width=${viewportState.savedCanvasWidth} height=${viewportState.savedCanvasHeight} pageHeight=${transientState.savedCanvasPageHeight} loadWidth=${loadResult.savedCanvasWidth} loadHeight=${loadResult.savedCanvasHeight} loadPageHeight=${loadResult.savedCanvasPageHeight} defaultPageHeight=$defaultCanvasPageHeight"
        )
        viewportState.savedCanvasWidth = loadResult.savedCanvasWidth ?: viewportState.savedCanvasWidth
        viewportState.savedCanvasHeight = loadResult.savedCanvasHeight ?: viewportState.savedCanvasHeight
        transientState.savedCanvasPageHeight =
            loadResult.savedCanvasPageHeight
                ?: transientState.savedCanvasPageHeight
                ?: defaultCanvasPageHeight
        Log.d(
            "CanvasLoadUiResetController",
            "resetAfterLoad after width=${viewportState.savedCanvasWidth} height=${viewportState.savedCanvasHeight} pageHeight=${transientState.savedCanvasPageHeight}"
        )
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
