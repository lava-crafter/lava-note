// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.FolderEntity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ExternalPdfPlacementActionComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun normalNoteDoesNotShowPlacementAction() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                ExternalPdfPlacementAction(
                    pendingNoteId = null,
                    folders = emptyList(),
                    onFolderSelected = { _, _ -> },
                    onDismiss = {},
                )
            }
        }

        composeRule.onAllNodesWithText(saveToLibraryText()).assertCountEquals(0)
    }

    @Test
    fun pendingNoteShowsPickerAndCancelKeepsAction() {
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                ExternalPdfPlacementAction(
                    pendingNoteId = 42L,
                    folders = listOf(FolderEntity(id = 7L, name = "Reading")),
                    onFolderSelected = { _, _ -> },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithText(saveToLibraryText()).assertIsDisplayed().performClick()
        composeRule.onNodeWithText(
            composeRule.activity.getString(R.string.home_select_target_folder),
        ).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.common_cancel)).performClick()

        composeRule.onNodeWithText(saveToLibraryText()).assertIsDisplayed()
    }

    @Test
    fun successfulPlacementHidesAction() {
        var pendingNoteId by mutableStateOf<Long?>(42L)
        var selectedFolderId: Long? = null
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                ExternalPdfPlacementAction(
                    pendingNoteId = pendingNoteId,
                    folders = listOf(FolderEntity(id = 7L, name = "Reading")),
                    onFolderSelected = { noteId, folderId ->
                        assertEquals(42L, noteId)
                        selectedFolderId = folderId
                        pendingNoteId = null
                    },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithText(saveToLibraryText()).performClick()
        composeRule.onNodeWithText("Reading").performClick()
        composeRule.runOnIdle { assertEquals(null, selectedFolderId) }
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.common_confirm)).performClick()

        composeRule.runOnIdle { assertEquals(7L, selectedFolderId) }
        composeRule.onAllNodesWithText(saveToLibraryText()).assertCountEquals(0)
    }

    @Test
    fun pendingNoteAutomaticallyHidesAfterFiveSeconds() {
        var pendingNoteId by mutableStateOf<Long?>(42L)
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                ExternalPdfPlacementAction(
                    pendingNoteId = pendingNoteId,
                    folders = emptyList(),
                    onFolderSelected = { _, _ -> },
                    onDismiss = { noteId ->
                        assertEquals(42L, noteId)
                        pendingNoteId = null
                    },
                )
            }
        }

        composeRule.onNodeWithText(saveToLibraryText()).assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(1L)
        composeRule.mainClock.advanceTimeBy(5_000L)
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(saveToLibraryText()).assertCountEquals(0)
    }

    @Test
    fun openPickerPausesAutoDismissUntilItIsCancelled() {
        var pendingNoteId by mutableStateOf<Long?>(42L)
        var selectedFolderId: Long? = null
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                ExternalPdfPlacementAction(
                    pendingNoteId = pendingNoteId,
                    folders = listOf(FolderEntity(id = 7L, name = "Reading")),
                    onFolderSelected = { _, folderId -> selectedFolderId = folderId; pendingNoteId = null },
                    onDismiss = { pendingNoteId = null },
                )
            }
        }

        composeRule.onNodeWithText(saveToLibraryText()).performClick()
        composeRule.mainClock.advanceTimeBy(6_000L)
        composeRule.waitForIdle()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_select_target_folder)).assertIsDisplayed()
        composeRule.onNodeWithText("Reading").performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.common_cancel)).performClick()
        composeRule.mainClock.advanceTimeBy(4_000L)
        composeRule.waitForIdle()
        composeRule.onNodeWithText(saveToLibraryText()).assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(1_500L)
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(saveToLibraryText()).assertCountEquals(0)
        assertEquals(null, selectedFolderId)
    }

    private fun saveToLibraryText(): String =
        composeRule.activity.getString(R.string.external_pdf_save_to_library)
}
