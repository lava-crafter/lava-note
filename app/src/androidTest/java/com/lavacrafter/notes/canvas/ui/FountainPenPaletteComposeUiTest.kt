package com.lavacrafter.notes.canvas.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
    fun paletteProvidesScrollablePresetRowAndAddsSelectedClone() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                val brushState = remember { CanvasBrushState() }
                Box(Modifier.fillMaxSize()) {
                    FountainPenPalette(brushState)
                }
            }
        }

        assertTrue(
            composeRule.onAllNodesWithText(text(R.string.canvas_fountain_pen_settings)).fetchSemanticsNodes().isNotEmpty(),
        )
        composeRule.onNodeWithContentDescription(text(R.string.canvas_add_fountain_pen_preset)).performClick()

        assertTrue(composeRule.onAllNodesWithText("Fountain Pen 3").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun advancedColorWheelRemainsCollapsedUntilMoreColorsIsRequested() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                val brushState = remember { CanvasBrushState() }
                Box(Modifier.fillMaxSize()) {
                    FountainPenPalette(brushState)
                }
            }
        }

        assertTrue(composeRule.onAllNodesWithText(text(R.string.canvas_color_wheel)).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithText(text(R.string.canvas_more_colors)).performClick()
        assertTrue(composeRule.onAllNodesWithText(text(R.string.canvas_color_wheel)).fetchSemanticsNodes().isNotEmpty())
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
                        onAddPenPreset = brushState::addPenPreset,
                        onDeletePenPreset = brushState::deletePenPreset,
                        onClose = {},
                    )
                }
            }
        }

        assertTrue(composeRule.onAllNodesWithText(text(R.string.canvas_highlighter_settings)).fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText(text(R.string.canvas_presets)).fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText(text(R.string.canvas_colors)).fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText(text(R.string.canvas_opacity_value, 40)).fetchSemanticsNodes().isNotEmpty())
    }
}

private fun FountainPenPaletteComposeUiTest.text(resourceId: Int, vararg formatArgs: Any): String =
    composeRule.activity.getString(resourceId, *formatArgs)

@androidx.compose.runtime.Composable
private fun FountainPenPalette(brushState: CanvasBrushState) {
    BrushSettingsPanel(
        toolType = ToolType.PEN,
        selectedPenPresetId = brushState.selectedPenPresetId,
        onSelectedPenPresetIdChange = { brushState.selectedPenPresetId = it },
        selectedHighlighterPresetId = brushState.selectedHighlighterPresetId,
        onSelectedHighlighterPresetIdChange = { brushState.selectedHighlighterPresetId = it },
        penPresets = brushState.penPresets,
        highlighterPresets = brushState.highlighterPresets,
        onAddPenPreset = brushState::addPenPreset,
        onDeletePenPreset = brushState::deletePenPreset,
        onClose = {},
    )
}
