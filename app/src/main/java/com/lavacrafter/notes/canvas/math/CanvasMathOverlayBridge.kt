// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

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

    fun onWidgetsChanged() {
        syncMathOverlay()
    }
}
