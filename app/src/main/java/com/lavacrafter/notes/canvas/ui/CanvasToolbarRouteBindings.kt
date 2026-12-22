// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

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
    var toolPanelClosedByPaperTouch by toolState::toolPanelClosedByPaperTouch
    var shapesModeEnabled by toolState::shapesModeEnabled
    val lastWritingToolType: com.lavacrafter.notes.model.ToolType
        get() = toolState.lastWritingToolType
    val toolBeforeLasso: com.lavacrafter.notes.model.ToolType
        get() = toolState.toolBeforeLasso
    var selectedShapeMode by toolState::selectedShapeMode
    var regularShapeEnabled by toolState::regularShapeEnabled

    var selectedPenPresetId by brushState::selectedPenPresetId
    var selectedHighlighterPresetId by brushState::selectedHighlighterPresetId
    var eraserSize by brushState::eraserSize

    /**
     * Closes what floats over the page when the page is touched (the tool settings panel and the
     * [sidebar]). The touch itself still goes to the canvas. Called from the canvas touch path on every
     * down, so it must stay cheap and synchronous.
     */
    fun dismissPanelsOnPaperTouch(sidebar: CanvasSidebarHostState? = null) {
        if (activeMenuTool != null) {
            // Set first, in the same snapshot: the panel must not fade out over the stroke this touch draws.
            toolPanelClosedByPaperTouch = true
            activeMenuTool = null
        }
        sidebar?.close(SidebarCloseReason.PaperTouch)
    }

    fun addPenPreset(kind: BrushKind?) = brushState.addPenPreset(kind)

    fun markPenEdited(id: com.lavacrafter.notes.canvas.tools.BrushPresetId) = brushState.markPenEdited(id)

    fun deletePenPreset(id: com.lavacrafter.notes.canvas.tools.BrushPresetId) = brushState.deletePenPreset(id)

    fun changePenKind(id: com.lavacrafter.notes.canvas.tools.BrushPresetId, kind: BrushKind) = brushState.changePenKind(id, kind)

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
