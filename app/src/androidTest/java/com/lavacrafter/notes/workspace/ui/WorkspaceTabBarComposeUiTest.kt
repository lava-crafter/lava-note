package com.lavacrafter.notes.workspace.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.workspace.ROOT_PANE_ID
import com.lavacrafter.notes.workspace.WorkspaceDocument
import com.lavacrafter.notes.workspace.WorkspacePaneState
import com.lavacrafter.notes.workspace.WorkspaceState
import com.lavacrafter.notes.workspace.WorkspaceTabRef
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class WorkspaceTabBarComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun workspaceTabBarRendersTabsAndDispatchesActivationAndClose() {
        val firstTab = WorkspaceTabRef(ROOT_PANE_ID, 1L)
        val secondTab = WorkspaceTabRef(ROOT_PANE_ID, 2L)
        var activatedTab: WorkspaceTabRef? = null
        var closedTab: WorkspaceTabRef? = null
        val state = WorkspaceState(
            documents = mapOf(
                1L to WorkspaceDocument(noteId = 1L, title = "First note"),
                2L to WorkspaceDocument(noteId = 2L, title = "Second note"),
            ),
            panes = mapOf(
                ROOT_PANE_ID to WorkspacePaneState(
                    paneId = ROOT_PANE_ID,
                    tabs = listOf(1L, 2L),
                    activeNoteId = 1L,
                ),
            ),
        )

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                WorkspaceTabBar(
                    state = state,
                    collapsed = false,
                    onActivate = { activatedTab = it },
                    onClose = { closedTab = it },
                    onCollapsedChange = {},
                )
            }
        }

        composeRule.onNodeWithText("First note").assertIsDisplayed()
        composeRule.onNodeWithText("Second note")
            .assertHasClickAction()
            .performClick()
        composeRule.onAllNodesWithContentDescription("关闭标签")
            .assertCountEquals(2)[0]
            .performClick()

        composeRule.runOnIdle {
            assertEquals(secondTab, activatedTab)
            assertEquals(firstTab, closedTab)
        }
    }
}
