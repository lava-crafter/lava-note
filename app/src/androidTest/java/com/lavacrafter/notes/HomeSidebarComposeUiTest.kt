// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.library.HOME_FOLDER_ID
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class HomeSidebarComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun expandedLayoutSeparatesRailFromFolderPane() {
        var selectedFolderId: Long? = 42L
        var settingsClicks = 0

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                HomeSidebar(
                    folders = testFolders,
                    selectedFolderId = selectedFolderId,
                    windowClass = LavaWindowClass(LavaWindowWidthClass.EXPANDED),
                    onFolderSelected = { selectedFolderId = it },
                    onAddFolder = { _, _, _, _ -> },
                    onFolderLongClick = {},
                    onSettingsClick = { settingsClicks++ },
                ) {
                    Text("Library content")
                }
            }
        }

        clickTaggedAction(AutomationTags.homeAllNotes)
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_folders)).assertIsDisplayed()
        clickTaggedAction(AutomationTags.folderItem(7L))
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.settings_title)).assertIsDisplayed().performClick()

        composeRule.runOnIdle {
            assertEquals(7L, selectedFolderId)
            assertEquals(1, settingsClicks)
        }
    }

    @Test
    fun railSelectsHomeFolderBeforeAllNotesAndRecent() {
        var selectedFolderId: Long? = null

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                HomeSidebar(
                    folders = testFolders,
                    selectedFolderId = HOME_FOLDER_ID,
                    windowClass = LavaWindowClass(LavaWindowWidthClass.EXPANDED),
                    onFolderSelected = { selectedFolderId = it },
                    onAddFolder = { _, _, _, _ -> },
                    onFolderLongClick = {},
                    onSettingsClick = {},
                ) {
                    Text("Library content")
                }
            }
        }

        composeRule.onNodeWithTag(AutomationTags.homeFolder)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        clickTaggedAction(AutomationTags.homeFolder)
        composeRule.runOnIdle { assertEquals(HOME_FOLDER_ID, selectedFolderId) }
    }

    @Test
    fun mediumLayoutTogglesFolderPaneWithoutRemovingRail() {
        var selectedFolderId: Long? = null

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(
                    modifier = Modifier
                        .requiredWidth(500.dp)
                        .height(400.dp)
                        .testTag("medium-sidebar-host"),
                ) {
                    HomeSidebar(
                        folders = testFolders,
                        selectedFolderId = null,
                        windowClass = LavaWindowClass(LavaWindowWidthClass.MEDIUM),
                    onFolderSelected = { selectedFolderId = it },
                        onAddFolder = { _, _, _, _ -> },
                        onFolderLongClick = {},
                        onSettingsClick = {},
                    ) { onToggleFolderPane ->
                        Button(onClick = onToggleFolderPane) {
                            Text("Toggle folders")
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_recent)).assertIsDisplayed()
        clickTaggedAction(AutomationTags.homeFolder)
        composeRule.runOnIdle { assertEquals(HOME_FOLDER_ID, selectedFolderId) }
        composeRule.onAllNodesWithText("Root").assertCountEquals(0)
        val railBoundsBefore = composeRule
            .onNodeWithText(composeRule.activity.getString(R.string.home_recent))
            .getUnclippedBoundsInRoot()

        composeRule.onNodeWithText("Toggle folders").performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_folders)).assertIsDisplayed()
        composeRule.onNodeWithText("Root").assertIsDisplayed()
        composeRule.onNodeWithTag("home-folder-pane-scrim").assertIsDisplayed()
        val paneBounds = composeRule.onNodeWithTag("home-folder-pane").getUnclippedBoundsInRoot()
        val hostBounds = composeRule.onNodeWithTag("medium-sidebar-host").getUnclippedBoundsInRoot()
        assertTrue("folder pane must stay within available content", paneBounds.right <= hostBounds.right)
        val railBoundsAfter = composeRule
            .onNodeWithText(composeRule.activity.getString(R.string.home_recent))
            .getUnclippedBoundsInRoot()
        assertEquals(railBoundsBefore.left.value, railBoundsAfter.left.value, 0.5f)
        assertEquals(railBoundsBefore.right.value, railBoundsAfter.right.value, 0.5f)
        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.home_collapse_folder, "Root"),
        ).performClick()
        composeRule.onAllNodesWithText("Child").assertCountEquals(0)

        composeRule.onNodeWithTag("home-folder-pane-scrim").performTouchInput {
            click(Offset(right - 4f, centerY))
        }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("home-folder-pane-scrim", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun compactLayoutCombinesRailDestinationsAndFoldersInModalNavigation() {
        var selectedFolderId: Long? = null
        var settingsClicks = 0

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                HomeSidebar(
                    folders = testFolders,
                    selectedFolderId = selectedFolderId,
                    windowClass = LavaWindowClass(LavaWindowWidthClass.COMPACT),
                    onFolderSelected = { selectedFolderId = it },
                    onAddFolder = { _, _, _, _ -> },
                    onFolderLongClick = {},
                    onSettingsClick = { settingsClicks++ },
                ) { onOpenNavigation ->
                    Button(onClick = onOpenNavigation) {
                        Text("Open navigation")
                    }
                }
            }
        }

        composeRule.onNodeWithText("Open navigation").performClick()
        composeRule.onNodeWithTag(AutomationTags.homeFolder).assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(HOME_FOLDER_ID, selectedFolderId) }

        composeRule.onNodeWithText("Open navigation").performClick()
        scrollDrawerFoldersUntilDisplayed { composeRule.onNodeWithText("Root").assertIsDisplayed() }
        clickTaggedAction(AutomationTags.folderItem(7L))
        composeRule.runOnIdle { assertEquals(7L, selectedFolderId) }

        composeRule.onNodeWithText("Open navigation").performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.settings_title)).assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(1, settingsClicks) }
    }

    @Test
    fun compactModalDrawerKeepsFolderLongPressReachableAtSmallHeight() {
        var longPressedFolderId: Long? = null

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(
                    modifier = Modifier
                        .width(360.dp)
                        .height(332.dp),
                ) {
                    HomeSidebar(
                        folders = testFolders,
                        selectedFolderId = null,
                        windowClass = LavaWindowClass(LavaWindowWidthClass.COMPACT),
                        onFolderSelected = {},
                        onAddFolder = { _, _, _, _ -> },
                        onFolderLongClick = { longPressedFolderId = it.id },
                        onSettingsClick = {},
                    ) { onOpenNavigation ->
                        Button(onClick = onOpenNavigation) {
                            Text("Open navigation")
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithText("Open navigation").performClick()
        scrollDrawerFoldersUntilDisplayed {
            composeRule.onNodeWithTag(AutomationTags.folderItem(8L)).assertIsDisplayed()
        }
        composeRule.onNodeWithTag(AutomationTags.folderItem(8L))
            .assertIsDisplayed()
            .performTouchInput { longClick() }

        composeRule.runOnIdle { assertEquals(8L, longPressedFolderId) }
    }

    private fun scrollDrawerFoldersUntilDisplayed(assertTarget: () -> Unit) {
        val folderScroll = composeRule.onNodeWithTag(
            AutomationTags.homeFolderList,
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

    private fun clickTaggedAction(tag: String) {
        composeRule.onNodeWithTag(tag)
            .assertHasClickAction()
            .performSemanticsAction(SemanticsActions.OnClick) { action ->
                assertTrue("$tag should invoke its click action", action())
            }
        composeRule.waitForIdle()
    }

    private companion object {
        val testFolders = listOf(
            FolderEntity(id = 7L, name = "Root"),
            FolderEntity(id = 8L, name = "Child", parentId = 7L),
        )
    }
}
