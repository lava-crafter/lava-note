// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertCountEquals
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.canvas.tools.BrushPresetId
import com.lavacrafter.notes.canvas.tools.CanvasBrushState
import com.lavacrafter.notes.data.BrushKind
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The highlighter panel's shelf adds highlighters and opens a page for each, as the pen panel does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w420dp-h900dp")
class HighlighterShelfTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun theEmptySlotAddsAHighlighterAndThePanelShowsIt() {
        val state = CanvasBrushState()
        showPanel(state)

        composeRule.onNodeWithTag("pen-preset-add").performClick()

        val added = composeRule.runOnIdle {
            assertEquals(3, state.highlighterPresets.size)
            assertEquals(3, state.penPresets.size)
            state.highlighterPresets.last().id.also { assertEquals(it, state.selectedHighlighterPresetId) }
        }
        composeRule.onNodeWithTag("pen-preset-${added.value}").assertExists()
        composeRule.onNodeWithText("Highlighter 3").assertExists()
    }

    @Test
    fun theSelectedHighlighterAndItsNameOpenItsPage() {
        val state = CanvasBrushState()
        val opened = mutableListOf<BrushPresetId>()
        showPanel(state, onOpenPen = { opened += it })

        composeRule.onNodeWithTag("pen-preset-${BrushPresetId.DefaultHighlighter2.value}").performClick()
        composeRule.runOnIdle { assertEquals(emptyList<BrushPresetId>(), opened) }
        composeRule.onNodeWithTag("pen-preset-${BrushPresetId.DefaultHighlighter2.value}").performClick()
        composeRule.onNodeWithTag("pen-open-page").performClick()

        composeRule.runOnIdle {
            assertEquals(listOf(BrushPresetId.DefaultHighlighter2, BrushPresetId.DefaultHighlighter2), opened)
        }
    }

    @Test
    fun aHighlighterPageHasNameAndDeleteButNoKindOrPressure() {
        val state = CanvasBrushState()
        val preset = state.presetState(BrushPresetId.DefaultHighlighter1)
        var canDelete by mutableStateOf(true)
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                PenDetailsPanel(
                    preset = preset,
                    displayName = "Highlighter 1",
                    canDelete = canDelete,
                    onBack = {},
                    onEdited = {},
                    onDelete = {},
                )
            }
        }

        composeRule.onNodeWithTag("pen-preset-name").assertExists()
        composeRule.onNodeWithTag("pen-preset-delete").assertIsEnabled()
        BrushKind.entries.forEach { composeRule.onAllNodesWithTag("pen-kind-${it.name}").assertCountEquals(0) }
        composeRule.onAllNodesWithTag("pen-pressure-${preset.id.value}").assertCountEquals(0)

        canDelete = false
        composeRule.onNodeWithTag("pen-preset-delete").assertIsNotEnabled()
        composeRule.onNodeWithText("Keep at least one highlighter.").assertExists()
    }

    private fun showPanel(state: CanvasBrushState, onOpenPen: (BrushPresetId) -> Unit = {}) {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                BrushSettingsPanel(
                    toolType = ToolType.HIGHLIGHTER,
                    selectedPenPresetId = state.selectedPenPresetId,
                    onSelectedPenPresetIdChange = { state.selectedPenPresetId = it },
                    selectedHighlighterPresetId = state.selectedHighlighterPresetId,
                    onSelectedHighlighterPresetIdChange = { state.selectedHighlighterPresetId = it },
                    penPresets = state.penPresets,
                    highlighterPresets = state.highlighterPresets,
                    onOpenPen = onOpenPen,
                    onAddPenPreset = { state.addPenPreset(it) },
                    onMovePenPreset = { id, index -> state.movePenPreset(id, index) },
                )
            }
        }
    }
}
