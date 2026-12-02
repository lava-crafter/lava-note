// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import android.content.res.Configuration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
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

    @Test
    fun compactPanelScrollsToEveryControlWithoutShrinkingTouchTargets() {
        composeRule.setContent {
            val compactConfiguration = Configuration(LocalConfiguration.current).apply {
                screenHeightDp = 332
            }
            CompositionLocalProvider(LocalConfiguration provides compactConfiguration) {
                LavaNoteTheme(SettingsUiState()) {
                    Box(
                        modifier = Modifier
                            .width(320.dp)
                            .height(332.dp),
                    ) {
                        ColorSettingsPanel(
                            target = ColorEditTarget.Brush(BrushPresetId.DefaultPen1),
                            color = Color.Red,
                            onColorChange = {},
                            onBack = {},
                            onClose = {},
                        )
                    }
                }
            }
        }

        val back = composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.canvas_back),
        )
        val close = composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.canvas_close),
        )
        back.assertIsDisplayed().assertHasClickAction()
        close.assertIsDisplayed().assertHasClickAction()
        assertEquals(40f, (back.getUnclippedBoundsInRoot().right - back.getUnclippedBoundsInRoot().left).value, 0.5f)
        assertEquals(40f, (close.getUnclippedBoundsInRoot().right - close.getUnclippedBoundsInRoot().left).value, 0.5f)

        composeRule.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
            useUnmergedTree = true,
        ).assertCountEquals(1)

        composeRule.onNodeWithText(composeRule.activity.getString(R.string.canvas_current_brush))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.canvas_hex))
            .performScrollTo()
            .assertIsDisplayed()
        val wheel = composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.canvas_color_wheel),
        ).performScrollTo().assertIsDisplayed()
        assertEquals(192f, (wheel.getUnclippedBoundsInRoot().right - wheel.getUnclippedBoundsInRoot().left).value, 0.5f)
        composeRule.onNodeWithText(
            composeRule.activity.getString(R.string.canvas_brightness_value, 100),
        ).performScrollTo().assertIsDisplayed()
        composeRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo),
            useUnmergedTree = true,
        ).performScrollTo().assertIsDisplayed()

        back.performScrollTo().assertIsDisplayed()
        close.assertIsDisplayed()
    }
}
