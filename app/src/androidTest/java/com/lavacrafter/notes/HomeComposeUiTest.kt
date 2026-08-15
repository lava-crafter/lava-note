package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.automation.AutomationTags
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
}
