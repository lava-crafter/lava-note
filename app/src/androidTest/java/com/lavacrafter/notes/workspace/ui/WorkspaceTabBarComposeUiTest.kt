package com.lavacrafter.notes.workspace.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.workspace.ROOT_PANE_ID
import com.lavacrafter.notes.workspace.WorkspaceDocument
import com.lavacrafter.notes.workspace.WorkspacePaneState
import com.lavacrafter.notes.workspace.WorkspaceState
import com.lavacrafter.notes.workspace.WorkspaceTabRef
import com.lavacrafter.notes.workspace.WorkspaceTabState
import com.lavacrafter.notes.workspace.TabId
import com.lavacrafter.notes.workspace.WorkspaceId
import com.lavacrafter.notes.workspace.WorkspaceManagerState
import com.lavacrafter.notes.automation.AutomationTags
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class WorkspaceTabBarComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun workspaceTabBarRendersTabsAndDispatchesActivationAndClose() {
        val workspaceId = WorkspaceId("workspace")
        val firstTabId = TabId("first")
        val secondTabId = TabId("second")
        val firstTab = WorkspaceTabRef(workspaceId, ROOT_PANE_ID, firstTabId, 1L)
        val secondTab = WorkspaceTabRef(workspaceId, ROOT_PANE_ID, secondTabId, 2L)
        var activatedTab: WorkspaceTabRef? = null
        var closedTab: WorkspaceTabRef? = null
        var reorderedTab: WorkspaceTabRef? = null
        var reorderedTarget: Int? = null
        val state = WorkspaceState(
            workspaceId = workspaceId,
            tabs = mapOf(
                firstTabId to WorkspaceTabState(firstTabId, 1L, "First note"),
                secondTabId to WorkspaceTabState(secondTabId, 2L, "Second note"),
            ),
            documents = mapOf(
                1L to WorkspaceDocument(noteId = 1L, title = "First note"),
                2L to WorkspaceDocument(noteId = 2L, title = "Second note"),
            ),
            panes = mapOf(
                ROOT_PANE_ID to WorkspacePaneState(
                    paneId = ROOT_PANE_ID,
                    tabIds = listOf(firstTabId, secondTabId),
                    activeTabId = firstTabId,
                ),
            ),
        )

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                WorkspaceTabBar(
                    state = state,
                    managerState = WorkspaceManagerState(workspaceId, mapOf(workspaceId to state)),
                    collapsed = false,
                    onActivate = { activatedTab = it },
                    onClose = { closedTab = it },
                    onDuplicate = {},
                    onTabReorder = { tab, target ->
                        reorderedTab = tab
                        reorderedTarget = target
                    },
                    onTabDragStart = { _, _, _ -> },
                    onTabDrag = {},
                    onTabDragEnd = {},
                    onTabDragCancel = {},
                    onCollapsedChange = {},
                )
            }
        }

        composeRule.onNodeWithText("First note").assertIsDisplayed()
        composeRule.onNodeWithTag(AutomationTags.workspaceTab(firstTabId.value)).assertIsSelected()
        composeRule.onNodeWithText("Second note")
            .assertHasClickAction()
            .performClick()
        composeRule.onAllNodesWithContentDescription(
            composeRule.activity.getString(R.string.workspace_close_tab),
        )
            .assertCountEquals(2)[0]
            .performClick()

        composeRule.onNodeWithTag(AutomationTags.workspaceTab(secondTabId.value)).performTouchInput {
            down(center)
            advanceEventTime(700L)
            up()
        }
        composeRule.onNodeWithText(
            composeRule.activity.getString(R.string.workspace_move_tab_left),
        )
            .performClick()

        composeRule.runOnIdle {
            assertEquals(secondTab, activatedTab)
            assertEquals(firstTab, closedTab)
            assertEquals(secondTab, reorderedTab)
            assertEquals(0, reorderedTarget)
        }
    }

    @Test
    fun longPressUsesStableDebugTagAndDispatchesDuplicate() {
        val workspaceId = WorkspaceId("workspace")
        val firstTabId = TabId("first")
        val secondTabId = TabId("second")
        var duplicated: WorkspaceTabRef? = null
        val state = WorkspaceState(
            workspaceId = workspaceId,
            tabs = mapOf(
                firstTabId to WorkspaceTabState(firstTabId, 1L, "First note"),
                secondTabId to WorkspaceTabState(secondTabId, 2L, "Second note"),
            ),
            documents = mapOf(
                1L to WorkspaceDocument(1L, "First note"),
                2L to WorkspaceDocument(2L, "Second note"),
            ),
            panes = mapOf(
                ROOT_PANE_ID to WorkspacePaneState(ROOT_PANE_ID, listOf(firstTabId, secondTabId), firstTabId),
            ),
        )

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                WorkspaceTabBar(
                    state = state,
                    managerState = WorkspaceManagerState(workspaceId, mapOf(workspaceId to state)),
                    collapsed = false,
                    onActivate = {},
                    onClose = {},
                    onDuplicate = { duplicated = it },
                    onTabDragStart = { _, _, _ -> },
                    onTabDrag = {},
                    onTabDragEnd = {},
                    onTabDragCancel = {},
                    onCollapsedChange = {},
                )
            }
        }

        composeRule.onAllNodesWithContentDescription(
            composeRule.activity.getString(R.string.workspace_tab_actions),
        ).assertCountEquals(2)[0].performClick()
        composeRule.onNodeWithText(
            composeRule.activity.getString(R.string.workspace_duplicate),
        ).assertIsDisplayed().performClick()
        composeRule.runOnIdle {
            assertEquals(firstTabId, duplicated?.tabId)
            duplicated = null
        }

        composeRule.onNodeWithTag(AutomationTags.workspaceTab(firstTabId.value)).performTouchInput {
            down(center)
            advanceEventTime(700L)
            up()
        }
        composeRule.onNodeWithText(
            composeRule.activity.getString(R.string.workspace_duplicate),
        ).assertIsDisplayed().performClick()

        composeRule.runOnIdle {
            assertEquals(firstTabId, duplicated?.tabId)
        }
    }

    @Test
    fun collapsedRevealRequiresTwoTapsToExpandAndThenDisappears() {
        val workspaceId = WorkspaceId("workspace")
        val firstTabId = TabId("first")
        val secondTabId = TabId("second")
        val state = twoTabWorkspaceState(workspaceId, firstTabId, secondTabId)
        var collapsed by mutableStateOf(true)
        var expandCount = 0

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                WorkspaceTabBar(
                    state = state,
                    managerState = WorkspaceManagerState(workspaceId, mapOf(workspaceId to state)),
                    collapsed = collapsed,
                    onActivate = {},
                    onClose = {},
                    onDuplicate = {},
                    onTabDragStart = { _, _, _ -> },
                    onTabDrag = {},
                    onTabDragEnd = {},
                    onTabDragCancel = {},
                    onCollapsedChange = {
                        collapsed = it
                        if (!it) expandCount += 1
                    },
                )
            }
        }

        composeRule.onAllNodesWithTag(AutomationTags.workspaceTab(firstTabId.value)).assertCountEquals(0)
        composeRule.onNodeWithTag(AutomationTags.workspaceActionExpandTabs).assertIsDisplayed().performClick()
        composeRule.runOnIdle {
            assertEquals(true, collapsed)
            assertEquals(0, expandCount)
        }

        composeRule.onNodeWithTag(AutomationTags.workspaceActionExpandTabs).performClick()
        composeRule.runOnIdle {
            assertEquals(false, collapsed)
            assertEquals(1, expandCount)
        }
        composeRule.onNodeWithTag(AutomationTags.workspaceTab(firstTabId.value)).assertIsDisplayed()
        composeRule.onAllNodesWithTag(AutomationTags.workspaceActionExpandTabs).assertCountEquals(0)
    }

    @Test
    fun collapsedRevealDisarmsAfterThreeSecondsWithoutExpanding() {
        val workspaceId = WorkspaceId("workspace")
        val firstTabId = TabId("first")
        val secondTabId = TabId("second")
        val state = twoTabWorkspaceState(workspaceId, firstTabId, secondTabId)
        var expandCount = 0

        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.setContent {
                LavaNoteTheme(SettingsUiState()) {
                    WorkspaceTabBar(
                        state = state,
                        managerState = WorkspaceManagerState(workspaceId, mapOf(workspaceId to state)),
                        collapsed = true,
                        onActivate = {},
                        onClose = {},
                        onDuplicate = {},
                        onTabDragStart = { _, _, _ -> },
                        onTabDrag = {},
                        onTabDragEnd = {},
                        onTabDragCancel = {},
                        onCollapsedChange = { if (!it) expandCount += 1 },
                    )
                }
            }

            composeRule.onNodeWithTag(AutomationTags.workspaceActionExpandTabs).performClick()
            composeRule.mainClock.advanceTimeBy(3_001)
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(AutomationTags.workspaceActionExpandTabs).performClick()
            composeRule.runOnIdle { assertEquals(0, expandCount) }
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    private fun twoTabWorkspaceState(
        workspaceId: WorkspaceId,
        firstTabId: TabId,
        secondTabId: TabId,
    ) = WorkspaceState(
        workspaceId = workspaceId,
        tabs = mapOf(
            firstTabId to WorkspaceTabState(firstTabId, 1L, "First note"),
            secondTabId to WorkspaceTabState(secondTabId, 2L, "Second note"),
        ),
        documents = mapOf(
            1L to WorkspaceDocument(1L, "First note"),
            2L to WorkspaceDocument(2L, "Second note"),
        ),
        panes = mapOf(
            ROOT_PANE_ID to WorkspacePaneState(ROOT_PANE_ID, listOf(firstTabId, secondTabId), firstTabId),
        ),
    )
}
