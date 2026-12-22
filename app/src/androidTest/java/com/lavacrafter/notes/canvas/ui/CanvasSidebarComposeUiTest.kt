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
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.material3.Text
import com.lavacrafter.notes.automation.AutomationTags
import org.junit.Assert.assertFalse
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
        composeRule.onAllNodesWithText(composeRule.activity.getString(R.string.canvas_sidebar_branches)).assertCountEquals(0)
    }

    @Test
    fun branchesOpenFromThePagesTabAndGoBack() {
        var showingBranches by mutableStateOf(false)
        setSidebar(showingBranches = { showingBranches }, onShowingBranchesChange = { showingBranches = it })

        composeRule.onNodeWithTag(AutomationTags.canvasSidebarShowBranches)
            .assertHasClickAction()
            .assertTextContains("Main", substring = true)
            .performClick()
        composeRule.onNodeWithText("branches-content").assertExists()
        composeRule.onAllNodesWithText("pages-content").assertCountEquals(0)

        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.canvas_sidebar_back_to_pages))
            .performClick()
        composeRule.onNodeWithText("pages-content").assertExists()
        composeRule.runOnIdle { assertFalse(showingBranches) }
    }

    private fun setSidebar(
        mode: () -> CanvasSidebarMode = { CanvasSidebarMode.Pages },
        onModeChange: (CanvasSidebarMode) -> Unit = {},
        showingBranches: () -> Boolean = { false },
        onShowingBranchesChange: (Boolean) -> Unit = {},
    ) {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box {
                    CanvasSidebar(
                        mode = mode(),
                        onModeChange = onModeChange,
                        notesContent = { Text("notes-content") },
                        pagesContent = { Text("pages-content") },
                        branchesContent = { Text("branches-content") },
                        activeBranchName = "Main",
                        showingBranches = showingBranches(),
                        onShowingBranchesChange = onShowingBranchesChange,
                        tasksContent = { Text("tasks-content") },
                    )
                }
            }
        }
    }
}
