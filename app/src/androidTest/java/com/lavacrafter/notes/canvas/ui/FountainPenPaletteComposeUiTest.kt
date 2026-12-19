// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.R
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.canvas.tools.CanvasBrushState
import com.lavacrafter.notes.model.ToolType
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertTrue

class FountainPenPaletteComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun penPanelProvidesDefaultPresetTypesAndColorNavigation() {
        var openedPresetId: String? = null
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                val brushState = remember { CanvasBrushState() }
                Box(Modifier.fillMaxSize()) {
                    FountainPenPalette(brushState) { openedPresetId = it.value }
                }
            }
        }

        composeRule.onNodeWithText(text(R.string.canvas_brush_pen_1)).performClick()
        composeRule.onNodeWithText(text(R.string.canvas_brush_pen_2)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.canvas_brush_pencil)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("#000000").performClick()
        assertTrue(openedPresetId != null)
    }

    @Test
    fun penPanelDoesNotContainCompleteColorPicker() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                val brushState = remember { CanvasBrushState() }
                Box(Modifier.fillMaxSize()) {
                    FountainPenPalette(brushState) {}
                }
            }
        }

        assertTrue(composeRule.onAllNodesWithText(text(R.string.canvas_color_wheel)).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText(text(R.string.canvas_more_colors)).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun highlighterUsesTheSharedSettingsSections() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                val brushState = remember { CanvasBrushState() }
                Box(Modifier.fillMaxSize()) {
                    BrushSettingsPanel(
                        toolType = ToolType.HIGHLIGHTER,
                        selectedPenPresetId = brushState.selectedPenPresetId,
                        onSelectedPenPresetIdChange = { brushState.selectedPenPresetId = it },
                        selectedHighlighterPresetId = brushState.selectedHighlighterPresetId,
                        onSelectedHighlighterPresetIdChange = { brushState.selectedHighlighterPresetId = it },
                        penPresets = brushState.penPresets,
                        highlighterPresets = brushState.highlighterPresets,
                    )
                }
            }
        }

        assertTrue(composeRule.onAllNodesWithTag(AutomationTags.canvasHighlighterPanel).fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText(text(R.string.canvas_brush_type)).fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText(text(R.string.canvas_colors)).fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText(text(R.string.canvas_transparency_value, 60)).fetchSemanticsNodes().isNotEmpty())
    }
}

private fun FountainPenPaletteComposeUiTest.text(resourceId: Int, vararg formatArgs: Any): String =
    composeRule.activity.getString(resourceId, *formatArgs)

@androidx.compose.runtime.Composable
private fun FountainPenPalette(brushState: CanvasBrushState, onOpenColor: (com.lavacrafter.notes.canvas.tools.BrushPresetId) -> Unit) {
    BrushSettingsPanel(
        toolType = ToolType.PEN,
        selectedPenPresetId = brushState.selectedPenPresetId,
        onSelectedPenPresetIdChange = { brushState.selectedPenPresetId = it },
        selectedHighlighterPresetId = brushState.selectedHighlighterPresetId,
        onSelectedHighlighterPresetIdChange = { brushState.selectedHighlighterPresetId = it },
        penPresets = brushState.penPresets,
        highlighterPresets = brushState.highlighterPresets,
        onOpenColor = onOpenColor,
        onAddPenPreset = { brushState.addPenPreset(it) },
        onPenPresetEdited = brushState::markPenEdited,
        onDeletePenPreset = { brushState.deletePenPreset(it) },
        onMovePenPreset = { id, index -> brushState.movePenPreset(id, index) },
    )
}
