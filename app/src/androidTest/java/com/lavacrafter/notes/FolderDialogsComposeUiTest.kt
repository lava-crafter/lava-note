// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.library.ui.FolderEditForm
import com.lavacrafter.notes.library.ui.FolderFormState
import com.lavacrafter.notes.library.ui.FolderPickerAction
import com.lavacrafter.notes.library.ui.FolderPickerDialog
import com.lavacrafter.notes.library.ui.FolderPlace
import com.lavacrafter.notes.library.ui.folderDestinations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class FolderDialogsComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var state: FolderFormState

    @Test
    fun theEditPanelFitsALowWindowAndSavesEverythingTogether() {
        var saved: List<Any?>? = null
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.width(320.dp).height(332.dp)) {
                    FolderEditForm(remember { FolderFormState.edit(FolderEntity(id = 1, name = "Original")) }.also { state = it }, onDismiss = {}) {
                        saved = state.run { listOf(folderId, name, iconName, iconColor) }
                    }
                }
            }
        }
        val folder = composeRule.onNodeWithTag("folder-edit-icon:folder").getUnclippedBoundsInRoot()
        val school = composeRule.onNodeWithTag("folder-edit-icon:school").getUnclippedBoundsInRoot()
        assertEquals("icons go side by side", folder.top.value, school.top.value, 0.5f)
        composeRule.onNodeWithTag("folder-edit-done").assertIsNotEnabled()
        composeRule.onNodeWithTag("folder-edit-name").performScrollTo().performTextReplacement("x".repeat(31))
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_name_code_points, 31, 30), useUnmergedTree = true).assertExists()
        composeRule.onNodeWithTag("folder-edit-done").assertIsNotEnabled()
        composeRule.onNodeWithTag("folder-edit-name").performTextReplacement("Renamed")
        composeRule.onNodeWithTag("folder-edit-icon:psychology").performScrollTo().performClick()
        composeRule.onNodeWithTag("folder-edit-color:#7B1FA2").performScrollTo().performClick()
        composeRule.onNodeWithTag("folder-edit-done").assertIsEnabled().performClick()

        composeRule.runOnIdle { assertEquals(listOf(1L, "Renamed", "psychology", "#7B1FA2"), saved) }
    }

    @Test
    fun onlyLegalPlacesTakeAMovedFolder() {
        val moved = mutableListOf<Long?>()
        val folders = deepMoveFolders()
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                FolderPickerDialog(
                    folders = folders,
                    actions = listOf(FolderPickerAction("move", "Move here", { it != FolderPlace(null) }) { moved += it }),
                    onDismiss = {},
                    onCreateFolder = null,
                    current = FolderPlace(null),
                    allowed = folderDestinations(folders, emptyList(), folderId = 10),
                )
            }
        }

        composeRule.onNodeWithTag("folder-picker-folder:10").assertIsNotEnabled()
        composeRule.onNodeWithTag("folder-picker-action:move").assertIsNotEnabled()
        composeRule.onNodeWithTag("folder-picker-folder:20").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("folder-picker-action:move").performClick()

        composeRule.runOnIdle { assertEquals(listOf<Long?>(20L), moved) }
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
            composeRule.activity.getString(R.string.home_delete_folder_message),
        ).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_delete)).performClick()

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
}
