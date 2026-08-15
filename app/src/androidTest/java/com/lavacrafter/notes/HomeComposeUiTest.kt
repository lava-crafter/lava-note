package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.data.LibraryContentMode
import com.lavacrafter.notes.library.ui.LibraryContent
import com.lavacrafter.notes.library.ui.LibraryEntryKind
import com.lavacrafter.notes.library.ui.LibraryEntryUiModel
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class HomeComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun noteGridRendersMinimalNoteCardAndInvokesClick() {
        val note = NoteEntity(title = "Compose note", folderId = null)
        var clickedNote: NoteEntity? = null

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                NoteGrid(
                    notes = listOf(note),
                    onNoteClick = { clickedNote = it },
                    onNoteLongClick = {},
                )
            }
        }

        composeRule.onNodeWithTag(AutomationTags.noteCard(note.id))
            .assertIsDisplayed()
            .assertHasClickAction()
            .performClick()

        composeRule.runOnIdle {
            assertEquals(note, clickedNote)
        }
    }

    @Test
    fun detailsModeShowsColumnsAndVisibleOverflow() {
        val note = NoteEntity(title = "Details note", folderId = null)
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                LibraryContent(
                    mode = LibraryContentMode.DETAILS,
                    entries = listOf(
                        LibraryEntryUiModel(
                            id = "note:${note.id}",
                            kind = LibraryEntryKind.NOTE,
                            title = note.title,
                            createdAt = note.createdAt,
                            secondaryInfo = null,
                            note = note,
                            contextActions = listOf(LavaContextAction("rename", "Rename", {})),
                            onOpen = {},
                        ),
                    ),
                )
            }
        }

        composeRule.onNodeWithText("Name").assertIsDisplayed()
        composeRule.onNodeWithText("Type").assertIsDisplayed()
        composeRule.onNodeWithText("Created").assertIsDisplayed()
        composeRule.onNodeWithText("Actions").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("More actions for Details note")
            .assertIsDisplayed()
            .assertHasClickAction()
    }
}
