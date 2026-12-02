// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.library.HOME_FOLDER_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class AppSidebarComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun homeFolderDestinationIsSelectedAndInvokesItsSyntheticScope() {
        var selectedFolderId: Long? = null

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(modifier = Modifier.width(320.dp).fillMaxHeight()) {
                    AppSidebar(
                        folders = emptyList(),
                        selectedFolderId = HOME_FOLDER_ID,
                        isExpanded = true,
                        onFolderSelected = { selectedFolderId = it },
                        onAddFolder = { _, _, _, _ -> },
                        onSettingsClick = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag(AutomationTags.homeFolder)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
            .performClick()
        composeRule.runOnIdle { assertEquals(HOME_FOLDER_ID, selectedFolderId) }
    }

    @Test
    fun expandedTreeTogglesDescendantsWithoutSelectingFolder() {
        var selectedFolderId: Long? = null

        setSidebarContent(
            onFolderSelected = { selectedFolderId = it },
        )

        scrollFoldersUntilDisplayed { composeRule.onNodeWithText("Root A").assertIsDisplayed() }
        scrollFoldersUntilDisplayed { composeRule.onNodeWithText("Child A").assertIsDisplayed() }
        scrollFoldersUntilDisplayed { composeRule.onNodeWithText("Grandchild").assertIsDisplayed() }
        scrollFoldersUntilDisplayed { composeRule.onNodeWithText("Root B").assertIsDisplayed() }

        scrollFoldersToStart()
        scrollFoldersUntilDisplayed {
            composeRule.onNodeWithContentDescription("Collapse Root A").assertIsDisplayed()
        }
        composeRule.onNodeWithContentDescription("Collapse Root A").performClick()

        composeRule.onAllNodesWithText("Child A").assertCountEquals(0)
        composeRule.onAllNodesWithText("Grandchild").assertCountEquals(0)
        scrollFoldersUntilDisplayed { composeRule.onNodeWithText("Root B").assertIsDisplayed() }
        composeRule.runOnIdle { assertNull(selectedFolderId) }

        scrollFoldersToStart()
        scrollFoldersUntilDisplayed {
            composeRule.onNodeWithContentDescription("Expand Root A").assertIsDisplayed()
        }
        composeRule.onNodeWithContentDescription("Expand Root A").performClick()
        scrollFoldersUntilDisplayed {
            composeRule.onNodeWithTag(AutomationTags.folderItem(2L)).assertIsDisplayed()
        }
        composeRule.onNodeWithTag(AutomationTags.folderItem(2L)).performClick()

        composeRule.runOnIdle { assertEquals(2L, selectedFolderId) }
    }

    @Test
    fun longPressInvokesFolderActionWithoutOrdinaryClick() {
        var selectedFolderId: Long? = null
        var longPressedFolderId: Long? = null

        setSidebarContent(
            onFolderSelected = { selectedFolderId = it },
            onFolderLongClick = { longPressedFolderId = it.id },
        )

        scrollFoldersUntilDisplayed {
            composeRule.onNodeWithContentDescription("Folder options for Root A").assertIsDisplayed()
        }
        composeRule.onNodeWithContentDescription("Folder options for Root A").performClick()
        composeRule.runOnIdle {
            assertEquals(1L, longPressedFolderId)
        }

        scrollFoldersUntilDisplayed {
            composeRule.onNodeWithTag(AutomationTags.folderItem(1L)).assertIsDisplayed()
        }
        composeRule.onNodeWithTag(AutomationTags.folderItem(1L)).performTouchInput { longClick() }

        composeRule.runOnIdle {
            assertNull(selectedFolderId)
            assertEquals(1L, longPressedFolderId)
        }
    }

    @Test
    fun collapsedTreeStateSurvivesRailToggleWithinSession() {
        var expanded by mutableStateOf(true)

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(
                    modifier = Modifier
                        .width(if (expanded) 320.dp else 80.dp)
                        .fillMaxHeight(),
                ) {
                    AppSidebar(
                        folders = testFolders,
                        selectedFolderId = null,
                        isExpanded = expanded,
                        onFolderSelected = {},
                        onAddFolder = { _, _, _, _ -> },
                        onSettingsClick = {},
                    )
                }
            }
        }

        scrollFoldersUntilDisplayed {
            composeRule.onNodeWithContentDescription("Collapse Root A").assertIsDisplayed()
        }
        composeRule.onNodeWithContentDescription("Collapse Root A").performClick()
        composeRule.runOnIdle { expanded = false }

        scrollFoldersToStart()
        scrollFoldersUntilDisplayed {
            composeRule.onNodeWithTag(AutomationTags.folderItem(1L)).assertIsDisplayed()
        }
        composeRule.onAllNodesWithTag(AutomationTags.folderItem(2L)).assertCountEquals(0)

        composeRule.runOnIdle { expanded = true }
        scrollFoldersToStart()
        scrollFoldersUntilDisplayed {
            composeRule.onNodeWithContentDescription("Expand Root A").assertIsDisplayed()
        }
        composeRule.onAllNodesWithText("Child A").assertCountEquals(0)
    }

    @Test
    fun compactHeightScrollsFoldersAndKeepsSettingsReachable() {
        var selectedFolderId: Long? = null
        var settingsClicks = 0

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(
                    modifier = Modifier
                        .width(320.dp)
                        .height(332.dp),
                ) {
                    AppSidebar(
                        folders = compactFolders,
                        selectedFolderId = null,
                        isExpanded = true,
                        onFolderSelected = { selectedFolderId = it },
                        onAddFolder = { _, _, _, _ -> },
                        onSettingsClick = { settingsClicks++ },
                    )
                }
            }
        }

        val settings = composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.settings_title),
        )
        settings.assertIsDisplayed().assertHasClickAction()
        assertTrue(
            "Settings must retain a 48dp interaction target",
            settings.getUnclippedBoundsInRoot().let { bounds ->
                bounds.bottom - bounds.top >= 48.dp
            },
        )
        settings.performClick()

        val folderScroll = composeRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
            useUnmergedTree = true,
        )
        folderScroll.performSemanticsAction(SemanticsActions.ScrollBy) { action ->
            action(0f, 10_000f)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AutomationTags.folderItem(109L))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()

        composeRule.runOnIdle {
            assertEquals(109L, selectedFolderId)
            assertEquals(1, settingsClicks)
        }
    }

    private fun setSidebarContent(
        onFolderSelected: (Long?) -> Unit,
        onFolderLongClick: (FolderEntity) -> Unit = {},
    ) {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(modifier = Modifier.width(320.dp).fillMaxHeight()) {
                    AppSidebar(
                        folders = testFolders,
                        selectedFolderId = null,
                        isExpanded = true,
                        onFolderSelected = onFolderSelected,
                        onAddFolder = { _, _, _, _ -> },
                        onSettingsClick = {},
                        onFolderLongClick = onFolderLongClick,
                    )
                }
            }
        }
    }

    private fun scrollFoldersUntilDisplayed(assertTarget: () -> Unit) {
        val folderScroll = composeRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
            useUnmergedTree = true,
        )
        val distancePx = with(composeRule.density) { 48.dp.toPx() }
        for (step in 0 until 8) {
            try {
                assertTarget()
                return
            } catch (_: AssertionError) {
                folderScroll.performSemanticsAction(SemanticsActions.ScrollBy) { action ->
                    action(0f, distancePx)
                }
                composeRule.waitForIdle()
            }
        }
        assertTarget()
    }

    private fun scrollFoldersToStart() {
        val folderScroll = composeRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
            useUnmergedTree = true,
        )
        folderScroll.performSemanticsAction(SemanticsActions.ScrollBy) { action ->
            action(0f, -10_000f)
        }
        composeRule.waitForIdle()
    }

    private companion object {
        val testFolders = listOf(
            FolderEntity(id = 1, name = "Root A"),
            FolderEntity(id = 2, name = "Child A", parentId = 1),
            FolderEntity(id = 3, name = "Grandchild", parentId = 2),
            FolderEntity(id = 4, name = "Root B"),
        )
        val compactFolders = buildList {
            add(FolderEntity(id = 101L, name = "Compact root"))
            var parentId = 101L
            for (level in 1..8) {
                val id = 100L + level + 1L
                add(FolderEntity(id = id, name = "Deep $level", parentId = parentId))
                parentId = id
            }
        }
    }
}
