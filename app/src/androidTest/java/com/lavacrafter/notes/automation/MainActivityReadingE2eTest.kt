package com.lavacrafter.notes.automation

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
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
        val noteId = fixture.seedNote(TestRun.runId, testId, "Reading automation note")

        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("note-card:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("note-card:$noteId").performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("reading-enter").fetchSemanticsNodes().isNotEmpty()
        }

        DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "reading", "enter-requested")
        composeRule.onNodeWithTag("reading-enter").performClick()
        composeRule.onNodeWithTag("reading-surface").assertIsDisplayed()
        composeRule.onNodeWithTag("reading-exit").assertIsDisplayed()
        composeRule.onNodeWithTag("reading-surface").performTouchInput {
            down(center)
            advanceEventTime(700L)
            up()
        }
        composeRule.onNodeWithTag("reading-exit").assertDoesNotExist()
        composeRule.onNodeWithTag("reading-surface").performTouchInput {
            down(center)
            advanceEventTime(700L)
            up()
        }
        composeRule.onNodeWithTag("reading-exit").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("reading-enter").assertIsDisplayed()
        DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "reading", "exit-confirmed")
        fixture.writeStateSnapshot(TestRun.runId, testId, "reading-e2e")
    }
}
