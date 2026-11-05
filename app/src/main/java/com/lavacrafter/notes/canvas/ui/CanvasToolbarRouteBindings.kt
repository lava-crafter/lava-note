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

import com.lavacrafter.notes.data.BrushKind
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.lavacrafter.notes.canvas.CanvasToolState
import com.lavacrafter.notes.canvas.tools.CanvasBrushState

@Stable
internal class CanvasToolbarRouteBindings(
    private val toolState: CanvasToolState,
    private val brushState: CanvasBrushState,
) {
    var selectedToolType by toolState::selectedToolType
    var activeMenuTool by toolState::activeMenuTool
    var shapesModeEnabled by toolState::shapesModeEnabled
    var sidebarVisible by toolState::sidebarVisible
    val lastWritingToolType: com.lavacrafter.notes.model.ToolType
        get() = toolState.lastWritingToolType
    var selectedShapeMode by toolState::selectedShapeMode
    var regularShapeEnabled by toolState::regularShapeEnabled

    var selectedPenPresetId by brushState::selectedPenPresetId
    var selectedHighlighterPresetId by brushState::selectedHighlighterPresetId
    var eraserSize by brushState::eraserSize

    fun addPenPreset(kind: BrushKind?) = brushState.addPenPreset(kind)

    fun markPenEdited(id: com.lavacrafter.notes.canvas.tools.BrushPresetId) = brushState.markPenEdited(id)

    fun deletePenPreset(id: com.lavacrafter.notes.canvas.tools.BrushPresetId) = brushState.deletePenPreset(id)

    fun movePenPreset(id: com.lavacrafter.notes.canvas.tools.BrushPresetId, targetIndex: Int) = brushState.movePenPreset(id, targetIndex)

    companion object {
        fun from(
            toolState: CanvasToolState,
            brushState: CanvasBrushState,
        ): CanvasToolbarRouteBindings {
            return CanvasToolbarRouteBindings(
                toolState = toolState,
                brushState = brushState,
            )
        }
    }
}
