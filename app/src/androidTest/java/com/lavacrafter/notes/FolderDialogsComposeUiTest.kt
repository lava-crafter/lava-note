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
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.FolderEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class FolderDialogsComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun sidebarLongPressShowsAllFolderActions() {
        var folderForOptions by mutableStateOf<FolderEntity?>(null)
        var folderForRename by mutableStateOf<FolderEntity?>(null)

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(modifier = Modifier.width(320.dp).fillMaxHeight()) {
                    AppSidebar(
                        folders = basicFolders,
                        selectedFolderId = null,
                        isExpanded = true,
                        onFolderSelected = {},
                        onAddFolder = { _, _, _, _ -> },
                        onSettingsClick = {},
                        onFolderLongClick = { folderForOptions = it },
                    )
                    folderForOptions?.let { folder ->
                        FolderOptionsDialog(
                            folder = folder,
                            duplicateInProgress = false,
                            onDismiss = { folderForOptions = null },
                            onRename = {
                                folderForRename = folder
                                folderForOptions = null
                            },
                            onChangeAppearance = {},
                            onMove = {},
                            onDuplicate = {},
                            onDelete = {},
                        )
                    }
                    folderForRename?.let { folder ->
                        FolderNameDialog(
                            folder = folder,
                            onDismiss = { folderForRename = null },
                            onConfirm = {},
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("folder-item:1").performTouchInput { longClick() }

        composeRule.onNodeWithText("Folder Options").assertIsDisplayed()
        composeRule.onNodeWithText("Rename").assertIsDisplayed()
        composeRule.onNodeWithText("Change icon/color").assertIsDisplayed()
        composeRule.onNodeWithText("Move").assertIsDisplayed()
        composeRule.onNodeWithText("Duplicate").assertIsDisplayed()
        composeRule.onNodeWithText("Delete").assertIsDisplayed()

        composeRule.onNodeWithText("Rename").performClick()
        composeRule.onNodeWithText("Rename Folder").assertIsDisplayed()
    }

    @Test
    fun renameRequiresChangedValidFolderName() {
        var renamedTo: String? = null

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                FolderNameDialog(
                    folder = FolderEntity(id = 1, name = "Original"),
                    onDismiss = {},
                    onConfirm = { renamedTo = it },
                )
            }
        }

        composeRule.onNodeWithText("Rename").assertIsNotEnabled()
        composeRule.onNodeWithText("Original").performTextReplacement("x".repeat(31))
        composeRule.onNodeWithText("31 / 30").assertIsDisplayed()
        composeRule.onNodeWithText("Rename").assertIsNotEnabled()
        composeRule.onNodeWithText("x".repeat(31)).performTextReplacement("Renamed")
        composeRule.onNodeWithText("Rename").assertIsEnabled().performClick()

        composeRule.runOnIdle { assertEquals("Renamed", renamedTo) }
    }

    @Test
    fun appearanceDialogReturnsSelectedIconAndColor() {
        var result: Pair<String, String>? = null

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                FolderAppearanceDialog(
                    folder = FolderEntity(id = 1, name = "Folder"),
                    onDismiss = {},
                    onConfirm = { iconName, iconColor -> result = iconName to iconColor },
                )
            }
        }

        composeRule.onNodeWithContentDescription("Folder icon Work").performClick()
        composeRule.onNodeWithContentDescription("Folder color #D32F2F").performClick()
        composeRule.onNodeWithText("Save").performClick()

        composeRule.runOnIdle { assertEquals("work" to "#D32F2F", result) }
    }

    @Test
    fun moveDialogOnlyShowsLegalTargets() {
        var movedTo: Long? = -1L
        var moveConfirmed = false
        val folders = deepMoveFolders()
        val source = folders.single { it.id == 10L }

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                MoveFolderDialog(
                    folder = source,
                    folders = folders,
                    onDismiss = {},
                    onConfirm = {
                        movedTo = it
                        moveConfirmed = true
                    },
                )
            }
        }

        composeRule.onAllNodesWithText("Source").assertCountEquals(0)
        composeRule.onAllNodesWithText("Source Child").assertCountEquals(0)
        composeRule.onNodeWithText("Allowed").assertIsDisplayed()

        composeRule.onNodeWithText("Allowed").performClick()
        composeRule.onNodeWithText("Move").performClick()

        composeRule.runOnIdle {
            assertTrue(moveConfirmed)
            assertEquals(20L, movedTo)
        }
    }

    @Test
    fun duplicateActionIsDisabledWhileRunning() {
        var duplicateTriggered = false

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                FolderOptionsDialog(
                    folder = FolderEntity(id = 1, name = "Folder"),
                    duplicateInProgress = true,
                    onDismiss = {},
                    onRename = {},
                    onChangeAppearance = {},
                    onMove = {},
                    onDuplicate = { duplicateTriggered = true },
                    onDelete = {},
                )
            }
        }

        composeRule.onNodeWithText("In progress").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Action Duplicate").assertIsNotEnabled()
        composeRule.runOnIdle { assertFalse(duplicateTriggered) }
    }

    @Test
    fun deleteConfirmationExplainsRecursiveTrashBehavior() {
        var deleted = false

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                DeleteFolderConfirmationDialog(
                    folder = FolderEntity(id = 1, name = "Projects"),
                    onDismiss = {},
                    onConfirm = { deleted = true },
                )
            }
        }

        composeRule.onNodeWithText(
            "This folder, all subfolders, and their notes will be removed. Notes will be moved to Trash.",
        ).assertIsDisplayed()
        composeRule.onNodeWithText("Delete").performClick()

        composeRule.runOnIdle { assertTrue(deleted) }
    }

    private fun deepMoveFolders(): List<FolderEntity> = buildList {
        add(FolderEntity(id = 10, name = "Source"))
        add(FolderEntity(id = 11, name = "Source Child", parentId = 10))
        add(FolderEntity(id = 20, name = "Allowed"))
        var parentId = 30L
        add(FolderEntity(id = parentId, name = "Deep 1"))
        for (level in 2..9) {
            val id = 29L + level
            add(FolderEntity(id = id, name = "Deep $level", parentId = parentId))
            parentId = id
        }
    }

    private companion object {
        val basicFolders = listOf(
            FolderEntity(id = 1, name = "Root"),
            FolderEntity(id = 2, name = "Child", parentId = 1),
        )
    }
}
