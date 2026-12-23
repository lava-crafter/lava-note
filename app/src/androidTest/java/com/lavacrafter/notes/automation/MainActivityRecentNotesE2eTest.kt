// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.LibrarySort
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * Note sorting in the real app: Home sorts names naturally, and Recent lists notes in the order they were
 * last opened (never-opened notes after them), with Recently opened as Recent's default sort.
 */
@LargeTest
class MainActivityRecentNotesE2eTest {
    @get:Rule
    val composeRule = createFreshMainActivityComposeRule()

    @Test
    fun homeSortsNamesNaturallyAndRecentFollowsOpenOrder() {
        val fixture = DeviceTestFixture()
        val testId = "RECENT-NOTES-E2E-01"
        fixture.reset(TestRun.runId, testId)
        runBlocking { AppPreferences(fixture.context).setLibrarySort(LibrarySort.NAME) }
        val ten = fixture.seedNote(TestRun.runId, testId, "10")
        val two = fixture.seedNote(TestRun.runId, testId, "2")
        val one = fixture.seedNote(TestRun.runId, testId, "1")

        waitForHome()
        selectHomeScope(AutomationTags.homeFolder)
        assertEquals(listOf(one, two, ten), displayedNoteOrder(one, two, ten))

        openAndReturn(two)
        openAndReturn(ten)

        showRecent()
        composeRule.waitUntil(timeoutMillis = 10_000L) { displayedNoteOrder(one, two, ten) == listOf(ten, two, one) }

        openSortMenu()
        composeRule.onNodeWithTag("lava-menu-item:sort-recent-opened").assertIsSelected()
        composeRule.onNodeWithTag("lava-menu-item:sort-name").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { displayedNoteOrder(one, two, ten) == listOf(one, two, ten) }

        // Folders keep their own choice: home is still sorted by name, and recent remembers Name.
        selectHomeScope(AutomationTags.homeFolder)
        composeRule.waitUntil(timeoutMillis = 5_000L) { displayedNoteOrder(one, two, ten) == listOf(one, two, ten) }
        fixture.writeStateSnapshot(TestRun.runId, testId, "recent-notes-e2e")
    }

    private fun openAndReturn(noteId: Long) {
        selectHomeScope(AutomationTags.homeFolder)
        waitForEntry(noteId)
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("workspace-root").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.activity.onBackPressedDispatcher.onBackPressed()
        composeRule.activity.onBackPressedDispatcher.onBackPressed()
        waitForHome()
    }

    /** Note ids in reading order (row by row, then left to right), limited to [noteIds]. */
    private fun displayedNoteOrder(vararg noteIds: Long): List<Long> = noteIds.toList().mapNotNull { id ->
        composeRule.onAllNodesWithTag("library-entry:note:$id").fetchSemanticsNodes().firstOrNull()
            ?.boundsInRoot?.let { bounds -> Triple(id, bounds.top.toInt(), bounds.left.toInt()) }
    }.sortedWith(compareBy({ it.second }, { it.third })).map { it.first }

    private fun waitForEntry(noteId: Long) {
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun openSortMenu() {
        val inline = composeRule.onAllNodesWithTag("library-action-sort").fetchSemanticsNodes().isNotEmpty()
        composeRule.onNodeWithTag(if (inline) "library-action-sort" else "library-action-more").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("lava-menu-item:sort-recent-opened").fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** Recent is a top-level destination of its own. */
    private fun showRecent() {
        composeRule.onNodeWithTag(AutomationTags.appNavRecent).performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodesWithTag(AutomationTags.recentRoot).fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("home-root").fetchSemanticsNodes().isEmpty()
        }
    }

    /** Selects a place in the home destination's folder pane, showing home first if needed. */
    private fun selectHomeScope(tag: String) {
        if (composeRule.onAllNodesWithTag("home-root").fetchSemanticsNodes().isEmpty()) {
            composeRule.onNodeWithTag(AutomationTags.appNavHome).performClick()
            waitForHome()
        }
        if (composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()) {
            composeRule.onNodeWithTag(AutomationTags.homeToggleSidebar).performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
        }
        composeRule.onNodeWithTag(tag, useUnmergedTree = true).performClick()
        composeRule.waitForIdle()
        // Between 600 and 840dp the pane floats over the notes until it is dismissed.
        val scrim = composeRule.onAllNodesWithTag("home-folder-pane-scrim")
        if (scrim.fetchSemanticsNodes().isNotEmpty()) {
            scrim[0].performTouchInput { click(centerRight - Offset(4f, 0f)) }
            composeRule.waitForIdle()
        }
    }

    private fun waitForHome() {
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("home-root").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("workspace-root").fetchSemanticsNodes().isEmpty()
        }
    }
}
