package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass
import org.junit.Assert.assertEquals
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

        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_all_notes)).assertIsDisplayed().performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_folders)).assertIsDisplayed()
        composeRule.onNodeWithText("Root").assertIsDisplayed().performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.settings_title)).assertIsDisplayed().performClick()

        composeRule.runOnIdle {
            assertEquals(7L, selectedFolderId)
            assertEquals(1, settingsClicks)
        }
    }

    @Test
    fun mediumLayoutTogglesFolderPaneWithoutRemovingRail() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                HomeSidebar(
                    folders = testFolders,
                    selectedFolderId = null,
                    windowClass = LavaWindowClass(LavaWindowWidthClass.MEDIUM),
                    onFolderSelected = {},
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

        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_recent)).assertIsDisplayed()
        composeRule.onAllNodesWithText("Root").assertCountEquals(0)

        composeRule.onNodeWithText("Toggle folders").performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_folders)).assertIsDisplayed()
        composeRule.onNodeWithText("Root").assertIsDisplayed()
        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.home_collapse_folder, "Root"),
        ).performClick()
        composeRule.onAllNodesWithText("Child").assertCountEquals(0)

        composeRule.onNodeWithText("Toggle folders").performClick()
        composeRule.onNodeWithText("Toggle folders").performClick()
        composeRule.onNodeWithContentDescription(
            composeRule.activity.getString(R.string.home_expand_folder, "Root"),
        ).assertIsDisplayed()
        composeRule.onAllNodesWithText("Child").assertCountEquals(0)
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
        composeRule.onNodeWithText("Root").assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(7L, selectedFolderId) }

        composeRule.onNodeWithText("Open navigation").performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.settings_title)).assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(1, settingsClicks) }
    }

    private companion object {
        val testFolders = listOf(
            FolderEntity(id = 7L, name = "Root"),
            FolderEntity(id = 8L, name = "Child", parentId = 7L),
        )
    }
}
