// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.lavacrafter.notes.canvas.tools.BrushPresetId
import com.lavacrafter.notes.canvas.tools.CanvasBrushState
import com.lavacrafter.notes.model.ToolType

/** The pen panel with its pen page, switched as the toolbar does, for tests without a toolbar. */
@Composable
internal fun BrushPanelWithPenPage(
    brushState: CanvasBrushState,
    toolType: ToolType = ToolType.PEN,
    onOpenColor: (BrushPresetId) -> Unit = {},
) {
    var penPage by remember { mutableStateOf<BrushPresetId?>(null) }
    val index = brushState.penPresets.indexOfFirst { it.id == penPage }
    val preset = brushState.penPresets.getOrNull(index)
    if (preset != null) {
        PenDetailsPanel(
            preset = preset,
            displayName = presetDisplayName(preset, index),
            canDelete = brushState.penPresets.size > 1,
            onBack = { penPage = null },
            onEdited = { brushState.markPenEdited(preset.id) },
            onDelete = {
                penPage = null
                brushState.deletePenPreset(preset.id)
            },
            onKindChange = { kind ->
                brushState.changePenKind(preset.id, kind)?.let {
                    penPage = it
                    brushState.markPenEdited(it)
                }
            },
        )
    } else {
        BrushSettingsPanel(
            toolType = toolType,
            selectedPenPresetId = brushState.selectedPenPresetId,
            onSelectedPenPresetIdChange = { brushState.selectedPenPresetId = it },
            selectedHighlighterPresetId = brushState.selectedHighlighterPresetId,
            onSelectedHighlighterPresetIdChange = { brushState.selectedHighlighterPresetId = it },
            penPresets = brushState.penPresets,
            highlighterPresets = brushState.highlighterPresets,
            onOpenColor = onOpenColor,
            onPickColor = { id, color ->
                (brushState.penPresets + brushState.highlighterPresets).firstOrNull { it.id == id }?.color = color
                brushState.markPenEdited(id)
            },
            onOpenPen = { penPage = it },
            onAddPenPreset = { brushState.addPenPreset(it) },
            onPenPresetEdited = brushState::markPenEdited,
            onMovePenPreset = { id, target -> brushState.movePenPreset(id, target) },
        )
    }
}

/**
 * Opens the page of pen [id]: a tap selects a pen, a tap on the selected pen opens its page. From
 * another pen's page it goes back to the presets first.
 */
internal fun ComposeTestRule.openPenPage(id: BrushPresetId) {
    fun exists(tag: String) = onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    if (exists("pen-pressure-${id.value}")) return
    if (exists("panel-page-back")) {
        onNodeWithTag("panel-page-back").performClick()
        waitForIdle()
    }
    repeat(2) {
        if (!exists("pen-pressure-${id.value}")) {
            onNodeWithTag("pen-preset-${id.value}").performScrollTo().performClick()
            waitForIdle()
        }
    }
}
