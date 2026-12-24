// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.library.BrowserNote
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Notes tab of the editor sidebar: what is related first, then recent notes as covers, then the tree. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h900dp-mdpi")
class NoteBrowserRelatedRobolectricTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val folders = listOf(FolderEntity(id = 1, name = "Physics"), FolderEntity(id = 2, name = "Waves", parentId = 1))
    private val notes = (1..9).map { BrowserNote("$it", "Note $it", if (it == 9) 2 else null) }
    private val opened = mutableListOf<String>()
    private val dragged = mutableListOf<String>()

    private fun show(related: List<NoteBrowserRelated>) = compose.setContent {
        LavaNoteTheme(SettingsUiState()) {
            NoteBrowser(
                folders, notes, { opened += it }, Modifier.width(300.dp).height(800.dp),
                recentNoteIds = listOf(1, 2, 3, 4), currentNoteId = "1", related = related, recentAsCovers = true,
                onNoteDragStart = { id, _, _ -> dragged += id },
            )
        }
    }

    @Test
    fun relatedNotesComeFirstAndAreNotRepeatedAmongTheRecentOnes() {
        show(listOf(NoteBrowserRelated(noteId = "3", caption = "Exam · Essay"), NoteBrowserRelated(noteId = "77", caption = "Gone")))
        compose.onNodeWithTag("note-browser-related:3").assertIsDisplayed().performClick()
        compose.onNodeWithText("Exam · Essay").assertIsDisplayed()
        compose.onAllNodesWithTag("note-browser-related:77").assertCountEquals(0)
        compose.onAllNodesWithTag("note-browser-recent:3").assertCountEquals(0)
        compose.onNodeWithTag("note-browser-recent:1").assertIsDisplayed().assertIsSelected()
        compose.onNodeWithTag("note-browser-recent:2").performClick()
        assertEquals(listOf("3", "2"), opened)

        compose.onNodeWithTag("note-browser-search").performTextInput("Note")
        compose.waitForIdle()
        compose.onAllNodesWithTag("note-browser-related:3").assertCountEquals(0)
        compose.onAllNodesWithTag("note-browser-recent-covers").assertCountEquals(0)
    }

    /** As in the sidebar: the tasks are read after the first frame, and closing it keeps the state of the list. */
    @Test
    fun theListStartsAtItsTopWithWhatIsRelatedInSight() {
        var related by mutableStateOf(emptyList<NoteBrowserRelated>())
        var current by mutableStateOf("1")
        var open by mutableStateOf(true)
        val many = (1..60).map { BrowserNote("$it", "Note $it", null) }
        compose.setContent {
            val states = rememberSaveableStateHolder()
            LavaNoteTheme(SettingsUiState()) {
                if (open) states.SaveableStateProvider("notes") {
                    NoteBrowser(
                        folders, many, {}, Modifier.width(300.dp).height(500.dp),
                        recentNoteIds = listOf(1, 2, 3, 4), currentNoteId = current, related = related, recentAsCovers = true,
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle { related = listOf(NoteBrowserRelated(noteId = "5", caption = "Exam")) }
        compose.onNodeWithTag("note-browser-related:5").assertIsDisplayed()

        fun scrollDown() = compose.onNodeWithTag("note-browser-list").performScrollToNode(hasTestTag("note-browser-tree:50"))
        scrollDown()
        compose.runOnIdle { open = false }
        compose.waitForIdle()
        compose.runOnIdle { open = true }
        compose.onNodeWithTag("note-browser-related:5").assertIsDisplayed()

        scrollDown()
        compose.runOnIdle { current = "50" }
        compose.onNodeWithTag("note-browser-related:5").assertIsDisplayed()

        // Opened from far down in the results of a search, which is there again and then cleared.
        compose.onNodeWithTag("note-browser-search").performTextInput("Note")
        compose.onNodeWithTag("note-browser-list").performScrollToNode(hasTestTag("note-browser-search:40"))
        compose.runOnIdle { open = false; current = "40" }
        compose.waitForIdle()
        compose.runOnIdle { open = true }
        compose.waitForIdle()
        compose.onNodeWithTag("note-browser-search").performTextClearance()
        compose.onNodeWithTag("note-browser-related:5").assertIsDisplayed()
    }

    @Test
    fun allThatIsRelatedIsShownOnlyForTheNoteItWasAskedFor() {
        var current by mutableStateOf("1")
        var open by mutableStateOf(true)
        compose.setContent {
            val states = rememberSaveableStateHolder()
            LavaNoteTheme(SettingsUiState()) {
                if (open) states.SaveableStateProvider("notes") {
                    NoteBrowser(
                        folders, notes, {}, Modifier.width(300.dp).height(800.dp), currentNoteId = current,
                        related = (2..9).map { NoteBrowserRelated(noteId = "$it", caption = "Task") }, recentAsCovers = true,
                    )
                }
            }
        }
        compose.onNodeWithTag("note-browser-related-more").performClick()
        compose.onAllNodesWithTag("note-browser-related-more").assertCountEquals(0)
        compose.runOnIdle { open = false; current = "2" }
        compose.waitForIdle()
        compose.runOnIdle { open = true }
        compose.onNodeWithTag("note-browser-related-more").assertIsDisplayed()
    }

    @Test
    fun fiveAreShownUntilTheRestIsAskedFor() {
        show((2..9).map { NoteBrowserRelated(noteId = "$it", caption = "Task") })
        compose.onNodeWithTag("note-browser-related:6").assertExists()
        compose.onAllNodesWithTag("note-browser-related:7").assertCountEquals(0)
        compose.onNodeWithText("Show 3 more").performClick()
        compose.onNodeWithTag("note-browser-list").performScrollToNode(hasTestTag("note-browser-related:9"))
        compose.onAllNodesWithTag("note-browser-related-more").assertCountEquals(0)
    }

    @Test
    fun aRelatedFolderOpensInTheTreeAndNotesCanBeDraggedOut() {
        show(listOf(NoteBrowserRelated(folderId = 2, caption = "Exam"), NoteBrowserRelated(noteId = "3", caption = "Exam")))
        compose.onNodeWithTag("note-browser-related-folder:2").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("note-browser-tree:9").assertExists()
        assertEquals("a folder is not opened as a note", emptyList<String>(), opened)

        compose.onNodeWithTag("note-browser-list").performScrollToNode(hasTestTag("note-browser-recent-covers"))
        compose.onNodeWithTag("note-browser-recent:2").performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 200)
            moveBy(Offset(40f, 60f))
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf("2"), dragged)
        assertEquals(emptyList<String>(), opened)
    }

    /** One hidden behind "Show more" is in sight among the recent notes until it is asked for. */
    @Test
    fun aRecentNoteIsLeftOutOnlyWhileItIsShownAsRelated() {
        show(listOf(9, 8, 7, 6, 5, 2).map { NoteBrowserRelated(noteId = "$it", caption = "Task") })
        compose.onNodeWithTag("note-browser-recent:2").assertExists()
        compose.onNodeWithTag("note-browser-related-more").performClick()
        compose.onNodeWithTag("note-browser-related:2").assertExists()
        compose.onAllNodesWithTag("note-browser-recent:2").assertCountEquals(0)
    }

    /** With real text widths. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test
    fun aNoteThatSharesManyTasksTakesNoMoreRoomThanOthers() {
        val tasks = (1..25).joinToString(" · ") { "A task with a long title $it" }
        show(listOf(NoteBrowserRelated(noteId = "3", caption = tasks), NoteBrowserRelated(noteId = "4", caption = "One\nTwo")))
        fun height(id: String) = compose.onNodeWithTag("note-browser-related:$id").fetchSemanticsNode().size.height
        assertEquals(height("4"), height("3"))
    }

    @Test
    fun theCoverOfTheNoteJustOpenedIsInSight() {
        var current by mutableStateOf("1")
        var recent by mutableStateOf((1L..9L).toList())
        compose.setContent {
            LavaNoteTheme(SettingsUiState()) {
                NoteBrowser(
                    folders, notes, {}, Modifier.width(300.dp).height(800.dp),
                    recentNoteIds = recent, currentNoteId = current, recentAsCovers = true,
                )
            }
        }
        compose.runOnIdle { current = "2"; recent = listOf(2L, 1L) + (3L..9L) }
        compose.onNodeWithTag("note-browser-recent:2").assertIsDisplayed().assertIsSelected()
        compose.onNodeWithTag("note-browser-recent-covers").performScrollToNode(hasTestTag("note-browser-recent:6"))
        compose.waitForIdle()
        compose.runOnIdle { current = "5"; recent = listOf(5L, 2L, 1L, 3L, 4L) + (6L..9L) }
        compose.onNodeWithTag("note-browser-recent:5").assertIsDisplayed()
    }
}
