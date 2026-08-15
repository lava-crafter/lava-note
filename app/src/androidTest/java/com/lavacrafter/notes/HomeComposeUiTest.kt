package com.lavacrafter.notes

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.data.LibraryContentMode
import com.lavacrafter.notes.library.ui.LibraryContent
import com.lavacrafter.notes.library.ui.LibraryEntryKind
import com.lavacrafter.notes.library.ui.LibraryEntryUiModel
import com.lavacrafter.notes.library.ui.LibrarySort
import com.lavacrafter.notes.library.ui.LibraryToolbar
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

    @Test
    fun gridDetailsTransitionRetainsEntryActionWhenAnimationsAreDisabled() {
        val note = NoteEntity(title = "Transition note", folderId = null)
        var mode by mutableStateOf(LibraryContentMode.GRID)
        var openCount = 0

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                LibraryContent(
                    mode = mode,
                    entries = listOf(
                        LibraryEntryUiModel(
                            id = "note:${note.id}",
                            kind = LibraryEntryKind.NOTE,
                            title = note.title,
                            createdAt = note.createdAt,
                            secondaryInfo = null,
                            note = note,
                            contextActions = emptyList(),
                            onOpen = { openCount++ },
                        ),
                    ),
                )
            }
        }

        composeRule.onNodeWithTag("library-entry:${note.id}").performClick()
        composeRule.runOnIdle { mode = LibraryContentMode.DETAILS }
        composeRule.onNodeWithTag("library-entry:${note.id}").performClick()

        composeRule.runOnIdle { assertEquals(2, openCount) }
    }

    @Test
    fun libraryModeAndEmptyStateExposeDiscoverableActions() {
        var selectedMode by mutableStateOf(LibraryContentMode.GRID)
        var emptyActionCount = 0

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Column {
                    LibraryToolbar(
                        title = "Library",
                        query = "",
                        onQueryChange = {},
                        mode = selectedMode,
                        onModeChange = { selectedMode = it },
                        sort = LibrarySort.NAME,
                        onSortChange = {},
                        onNewNote = {},
                        onImportPdf = {},
                        onNewFolder = {},
                    )
                    LibraryContent(
                        mode = selectedMode,
                        entries = emptyList(),
                        emptyActionLabel = "Create note",
                        onEmptyAction = { emptyActionCount++ },
                    )
                }
            }
        }

        composeRule.onNodeWithContentDescription("Grid view").assertIsSelected()
        composeRule.onNodeWithContentDescription("Details view")
            .assertIsNotSelected()
            .performClick()
        composeRule.onNodeWithText("Create note").performClick()

        composeRule.runOnIdle {
            assertEquals(LibraryContentMode.DETAILS, selectedMode)
            assertEquals(1, emptyActionCount)
        }
    }
}
