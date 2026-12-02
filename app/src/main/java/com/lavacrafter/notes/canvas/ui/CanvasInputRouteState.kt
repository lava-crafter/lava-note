// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.canvas.CanvasInputState
import com.lavacrafter.notes.canvas.CanvasTransientState
import com.lavacrafter.notes.canvas.viewport.toScreenClipBounds
import com.lavacrafter.notes.model.CanvasViewportTransform

@Stable
internal class CanvasInputRouteState(
    private val inputState: CanvasInputState,
    private val transientState: CanvasTransientState,
) {
    var activePointerId by inputState::activePointerId
    val activeStylusStroke: Boolean get() = inputState.activeStylusStroke
    val touchNavigationActive: Boolean get() = inputState.touchNavigationActive
    val inProgressOverlayVisible: Boolean get() = inputState.inProgressOverlayVisible
    val cursorPosition: Offset? get() = transientState.cursorPosition
    val isEraserActive: Boolean get() = transientState.isEraserActive

    fun inProgressStrokeClipBounds(
        viewportTransform: CanvasViewportTransform,
    ): android.graphics.Rect? {
        return inputState.inProgressStrokeClipBounds?.toScreenClipBounds(viewportTransform)
    }

    companion object {
        fun from(
            inputState: CanvasInputState,
            transientState: CanvasTransientState,
        ): CanvasInputRouteState {
            return CanvasInputRouteState(
                inputState = inputState,
                transientState = transientState,
            )
        }
    }
}
