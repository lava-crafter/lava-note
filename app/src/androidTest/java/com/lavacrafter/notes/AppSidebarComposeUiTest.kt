package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.automation.AutomationTags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class AppSidebarComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun expandedTreeTogglesDescendantsWithoutSelectingFolder() {
        var selectedFolderId: Long? = null

        setSidebarContent(
            onFolderSelected = { selectedFolderId = it },
        )

        composeRule.onNodeWithText("Root A").assertIsDisplayed()
        composeRule.onNodeWithText("Child A").assertIsDisplayed()
        composeRule.onNodeWithText("Grandchild").assertIsDisplayed()
        composeRule.onNodeWithText("Root B").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Collapse Root A").performClick()

        composeRule.onAllNodesWithText("Child A").assertCountEquals(0)
        composeRule.onAllNodesWithText("Grandchild").assertCountEquals(0)
        composeRule.onNodeWithText("Root B").assertIsDisplayed()
        composeRule.runOnIdle { assertNull(selectedFolderId) }

        composeRule.onNodeWithContentDescription("Expand Root A").performClick()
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

        composeRule.onNodeWithContentDescription("Folder options for Root A")
            .performClick()
        composeRule.runOnIdle {
            assertEquals(1L, longPressedFolderId)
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

        composeRule.onNodeWithContentDescription("Collapse Root A").performClick()
        composeRule.runOnIdle { expanded = false }

        composeRule.onNodeWithTag(AutomationTags.folderItem(1L)).assertIsDisplayed()
        composeRule.onAllNodesWithTag(AutomationTags.folderItem(2L)).assertCountEquals(0)

        composeRule.runOnIdle { expanded = true }
        composeRule.onNodeWithContentDescription("Expand Root A").assertIsDisplayed()
        composeRule.onAllNodesWithText("Child A").assertCountEquals(0)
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

    private companion object {
        val testFolders = listOf(
            FolderEntity(id = 1, name = "Root A"),
            FolderEntity(id = 2, name = "Child A", parentId = 1),
            FolderEntity(id = 3, name = "Grandchild", parentId = 2),
            FolderEntity(id = 4, name = "Root B"),
        )
    }
}
