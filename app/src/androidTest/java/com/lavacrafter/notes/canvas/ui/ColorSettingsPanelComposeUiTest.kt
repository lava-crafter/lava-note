package com.lavacrafter.notes.canvas.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextReplacement
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.canvas.tools.BrushPresetId
import com.lavacrafter.notes.data.QuickColorFamily
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ColorSettingsPanelComposeUiTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun validHexUpdatesOnlyTheProvidedBrushTarget() {
        var color by mutableStateOf(Color.Red)
        var changes = 0
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box {
                    ColorSettingsPanel(
                        target = ColorEditTarget.Brush(BrushPresetId.DefaultPen1),
                        color = color,
                        onColorChange = { color = it; changes++ },
                        onBack = {},
                        onClose = {},
                    )
                }
            }
        }

        composeRule.onNodeWithText("#FF0000").performTextReplacement("#3f7ad8")

        composeRule.runOnIdle {
            assertEquals(Color(0xFF3F7AD8), color)
            assertEquals(1, changes)
        }
    }

    @Test
    fun incompleteHexDoesNotMutateQuickTarget() {
        var color by mutableStateOf(Color(0xFF1976D2))
        var changes = 0
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box {
                    ColorSettingsPanel(
                        target = ColorEditTarget.QuickColor(QuickColorFamily.PEN, 2),
                        color = color,
                        onColorChange = { color = it; changes++ },
                        onBack = null,
                        onClose = {},
                    )
                }
            }
        }

        composeRule.onNodeWithText("#1976D2").performTextReplacement("#3F7")

        composeRule.runOnIdle {
            assertEquals(Color(0xFF1976D2), color)
            assertEquals(0, changes)
        }
    }
}
