package com.lavacrafter.notes.automation

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@LargeTest
class MainActivityNewNoteAddPageE2eTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun newlyCreatedNoteCanAddPageAfterInitialLoad() {
        val fixture = DeviceTestFixture()
        fixture.reset(TestRun.runId, "NEW-NOTE-ADD-PAGE-E2E-01")

        composeRule.onNodeWithContentDescription(text(R.string.home_create)).performClick()
        composeRule.onNodeWithContentDescription(text(R.string.home_new_note)).performClick()
        composeRule.onNodeWithText(text(R.string.home_create)).performClick()

        val noteId = composeRule.waitForSingleNoteId(fixture)
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            runCatching {
                composeRule.onNodeWithContentDescription(text(R.string.canvas_more_options)).fetchSemanticsNode()
            }.isSuccess &&
                composeRule.onAllNodesWithText(text(R.string.canvas_note_loading)).fetchSemanticsNodes().isEmpty() &&
                fixture.pageCount(noteId) == 1
        }

        composeRule.onNodeWithContentDescription(text(R.string.canvas_more_options)).performClick()
        composeRule.onNodeWithText(text(R.string.canvas_tool_add_page)).performClick()

        composeRule.waitUntil(timeoutMillis = 15_000L) {
            fixture.pageCount(noteId) == 2
        }
        assertEquals(2, fixture.pageCount(noteId))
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
