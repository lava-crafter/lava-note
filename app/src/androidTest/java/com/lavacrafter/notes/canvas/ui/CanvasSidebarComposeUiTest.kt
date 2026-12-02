// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import org.junit.Rule
import org.junit.Test

class CanvasSidebarComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun segmentedNavigationShowsSelectionAndChangesContent() {
        var mode by mutableStateOf(CanvasSidebarMode.Notes)

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box {
                    CanvasSidebar(
                        mode = mode,
                        onModeChange = { mode = it },
                        notesContent = { androidx.compose.material3.Text("notes-content") },
                        pagesContent = { androidx.compose.material3.Text("pages-content") },
                        branchesContent = { androidx.compose.material3.Text("branches-content") },
                        tasksContent = { androidx.compose.material3.Text("tasks-content") },
                    )
                }
            }
        }

        composeRule.onNodeWithText(composeRule.activity.getString(R.string.canvas_sidebar_notes)).assertIsSelected()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.canvas_sidebar_pages)).performClick().assertIsSelected()
        composeRule.onNodeWithText("pages-content").assertExists()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.canvas_sidebar_tasks)).performClick().assertIsSelected()
        composeRule.onNodeWithText("tasks-content").assertExists()
    }

    @Test
    fun segmentedNavigationUsesCompactSingleLineBranchLabelWithClickSemantics() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box {
                    CanvasSidebar(
                        mode = CanvasSidebarMode.Notes,
                        onModeChange = {},
                        notesContent = {},
                        pagesContent = {},
                        branchesContent = {},
                        tasksContent = {},
                    )
                }
            }
        }

        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.canvas_sidebar_notes),
        ).assertHasClickAction()
        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.canvas_sidebar_pages),
        ).assertHasClickAction()
        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.canvas_sidebar_branches),
        ).assertHasClickAction()
        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.canvas_sidebar_tasks),
        ).assertHasClickAction()
    }
}
