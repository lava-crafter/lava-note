package com.lavacrafter.notes.automation

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import org.junit.Rule
import org.junit.Test

@LargeTest
class MainActivityReadingE2eTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun seededNoteEntersAndExitsReadingModeWithoutWorkspaceChrome() {
        val fixture = DeviceTestFixture()
        val testId = "READING-E2E-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedMultiPageNote(TestRun.runId, testId, "Reading automation note", pageCount = 3)

        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithContentDescription("More options").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithContentDescription("More options").performClick()
        listOf(
            "lava-menu-item:add",
            "lava-menu-item:export-pdf",
            "lava-menu-item:reading-mode",
            "lava-menu-item:math-workspace",
        ).forEach { actionTag ->
            composeRule.onNodeWithTag(actionTag).assertIsDisplayed()
        }
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("lava-menu-item:reading-mode").fetchSemanticsNodes().isNotEmpty()
        }

        DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "reading", "enter-requested")
        composeRule.onNodeWithTag("lava-menu-item:reading-mode").performClick()
        composeRule.onNodeWithTag("reading-surface").assertIsDisplayed()
        composeRule.onAllNodesWithContentDescription("More options").assertCountEquals(0)
        composeRule.onAllNodesWithContentDescription("Toggle sidebar").assertCountEquals(0)
        composeRule.onAllNodesWithTag("fast-scroll-thumb").assertCountEquals(0)
        composeRule.onNodeWithTag("reading-exit").assertIsDisplayed()
        assertReadingPage(1)
        composeRule.onNodeWithTag("reading-next")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertIsEnabled()
            .performClick()
        assertReadingPage(2)
        composeRule.onNodeWithTag("reading-next").performClick()
        assertReadingPage(3)
        composeRule.onNodeWithTag("reading-previous").performClick()
        assertReadingPage(2)
        composeRule.onNodeWithTag("reading-fit").performClick()
        composeRule.onNodeWithTag("reading-surface").performTouchInput {
            down(center)
            advanceEventTime(700L)
            up()
        }
        composeRule.onAllNodesWithTag("reading-exit").assertCountEquals(0)
        composeRule.onNodeWithTag("reading-surface").performTouchInput {
            down(center)
            advanceEventTime(700L)
            up()
        }
        composeRule.onNodeWithTag("reading-exit").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithContentDescription("More options").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithContentDescription("More options").performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("lava-menu-item:reading-mode").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lava-menu-item:reading-mode").assertIsDisplayed()
        DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "reading", "exit-confirmed")
        fixture.writeStateSnapshot(TestRun.runId, testId, "reading-e2e")
    }

    private fun assertReadingPage(page: Int) {
        val expected = "$page / 3"
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText(expected).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("reading-page-indicator").assertTextEquals(expected)
    }
}
