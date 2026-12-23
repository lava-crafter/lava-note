// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.material3.Text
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
    fun threeTabsShowSelectionAndChangeContent() {
        var mode by mutableStateOf(CanvasSidebarMode.Pages)
        setSidebar(mode = { mode }, onModeChange = { mode = it })

        composeRule.onNodeWithText(composeRule.activity.getString(R.string.canvas_sidebar_pages)).assertIsSelected()
        composeRule.onNodeWithText("pages-content").assertExists()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.canvas_sidebar_notes)).performClick().assertIsSelected()
        composeRule.onNodeWithText("notes-content").assertExists()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.canvas_sidebar_tasks)).performClick().assertIsSelected()
        composeRule.onNodeWithText("tasks-content").assertExists()
    }

    private fun setSidebar(
        mode: () -> CanvasSidebarMode = { CanvasSidebarMode.Pages },
        onModeChange: (CanvasSidebarMode) -> Unit = {},
    ) {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box {
                    CanvasSidebar(
                        mode = mode(),
                        onModeChange = onModeChange,
                        notesContent = { Text("notes-content") },
                        pagesContent = { Text("pages-content") },
                        tasksContent = { Text("tasks-content") },
                    )
                }
            }
        }
    }
}
