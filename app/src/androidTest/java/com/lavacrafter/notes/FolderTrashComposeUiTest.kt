// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.clickable
import androidx.compose.ui.Modifier
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

class FolderTrashComposeUiTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val tree = listOf(
        FolderEntity(id = 7, name = "Deleted root", deletedAt = 1, deletionBatchId = "a"),
        FolderEntity(id = 8, name = "Deleted child", parentId = 7, deletedAt = 1, deletionBatchId = "a"),
        FolderEntity(id = 9, name = "Independent root", deletedAt = 2, deletionBatchId = "b"),
    )

    @Test fun breadcrumbBrowsesRootChildAndParentAndChildrenAreScoped() {
        val selected = mutableStateOf<Long?>(null)
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Column {
                    TrashBreadcrumb(tree, selected.value) { selected.value = it }
                    trashChildren(tree, selected.value).forEach { folder -> androidx.compose.material3.Text(folder.name, Modifier.clickable { selected.value = folder.id }) }
                }
            }
        }
        composeRule.onNodeWithText("Deleted root").assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(7L, selected.value) }
        composeRule.onNodeWithText("Deleted child").assertIsDisplayed()
        composeRule.onNodeWithText("Deleted child").performClick()
        composeRule.runOnIdle { assertEquals(8L, selected.value) }
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.trash_parent)).performClick()
        composeRule.runOnIdle { assertEquals(7L, selected.value) }
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.trash_parent)).performClick()
        composeRule.runOnIdle { assertEquals(null, selected.value) }
        composeRule.onNodeWithText("Independent root").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(listOf(7L, 9L), trashChildren(tree, null).map { it.id }) }
    }

    @Test fun permanentDeleteRequiresConfirmationAndCanBeCancelled() {
        var confirmed = false
        val visible = mutableStateOf(true)
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                if (visible.value) PermanentFolderDeleteDialog(tree.first(),
                    onDismiss = { visible.value = false },
                    onConfirm = { confirmed = true; visible.value = false },
                )
            }
        }
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.common_cancel)).performClick()
        composeRule.runOnIdle { assertFalse(confirmed); visible.value = true }
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_delete_permanently)).performClick()
        composeRule.runOnIdle { assertEquals(true, confirmed) }
    }

    @Test fun activeRootIsRestorePickerRootAndTrashNotesCannotOpen() {
        var selected: Long? = -1L
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                TrashRestoreDestinationDialog(listOf(FolderEntity(id = 10, name = "Active")) + tree, onDismiss = {}) { selected = it }
            }
        }
        val confirm = composeRule.activity.getString(R.string.home_restore_here)
        composeRule.onNodeWithTag("folder-picker-root").assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(-1L, selected) }
        composeRule.onNodeWithText(confirm).performClick()
        composeRule.runOnIdle { assertEquals(null, selected) }
        composeRule.onNodeWithText("Active").performClick()
        composeRule.onNodeWithText(confirm).performClick()
        composeRule.runOnIdle { assertEquals(10L, selected) }
        composeRule.onNodeWithText("Deleted root").assertDoesNotExist()
        assertFalse(canOpenLibraryNote(NoteEntity(title = "Deleted", folderId = null, deletedAt = 1L), -4L))
    }
}
