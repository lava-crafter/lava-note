// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.R
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@LargeTest
class MainActivityNewNoteMoreMenuE2eTest {
    @get:Rule
    val composeRule = createFreshMainActivityComposeRule()

    @Test
    fun newlyCreatedNoteShowsCanvasMoreMenuAfterInitialLoad() {
        val fixture = DeviceTestFixture()
        fixture.reset(TestRun.runId, "NEW-NOTE-MORE-MENU-E2E-01")
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            runCatching {
                composeRule.onNodeWithContentDescription(text(R.string.home_create)).fetchSemanticsNode()
            }.isSuccess
        }

        composeRule.onNodeWithContentDescription(text(R.string.home_create))
            .performSemanticsAction(SemanticsActions.OnClick) { action -> assertTrue(action()) }
        composeRule.onNodeWithContentDescription(text(R.string.home_new_note))
            .performSemanticsAction(SemanticsActions.OnClick) { action -> assertTrue(action()) }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithText(text(R.string.home_create)).assertIsDisplayed()
            }.isSuccess
        }
        composeRule.onNodeWithText(text(R.string.home_create))
            .performSemanticsAction(SemanticsActions.OnClick) { action -> assertTrue(action()) }

        val noteId = composeRule.waitForSingleNoteId(fixture)
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            runCatching {
                composeRule.onNodeWithTag(AutomationTags.canvasActionMore).fetchSemanticsNode()
            }.isSuccess &&
                composeRule.onAllNodesWithText(text(R.string.canvas_note_loading)).fetchSemanticsNodes().isEmpty() &&
                fixture.pageCount(noteId) == 1
        }
        assertEquals(1, fixture.pageCount(noteId))

        composeRule.onNodeWithTag(AutomationTags.canvasActionMore).performClick()
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            runCatching {
                composeRule.onNodeWithTag("lava-menu-item:add").fetchSemanticsNode()
            }.isSuccess
        }

        listOf(
            "lava-menu-item:add",
            "lava-menu-item:export-pdf",
            "lava-menu-item:reading-mode",
            "lava-menu-item:math-workspace",
        ).forEach { actionTag ->
            composeRule.onNodeWithTag(actionTag).assertIsDisplayed()
        }
        composeRule.onAllNodesWithTag("lava-menu-item:add-page").assertCountEquals(0)
        composeRule.onAllNodesWithTag("lava-menu-item:image").assertCountEquals(0)
        composeRule.onAllNodesWithTag("lava-menu-item:pdf").assertCountEquals(0)
    }

    private fun text(resourceId: Int): String = composeRule.activity.getString(resourceId)

    private fun androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>.waitForSingleNoteId(
        fixture: DeviceTestFixture,
    ): Long {
        var noteId: Long? = null
        waitUntil(timeoutMillis = 15_000L) {
            noteId = runBlocking {
                fixture.database.noteDao().getAllNotesSnapshot().singleOrNull()?.id
            }
            noteId != null
        }
        return requireNotNull(noteId)
    }
}
