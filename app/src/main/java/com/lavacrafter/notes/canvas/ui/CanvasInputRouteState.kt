package com.lavacrafter.notes.canvas.ui

/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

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
