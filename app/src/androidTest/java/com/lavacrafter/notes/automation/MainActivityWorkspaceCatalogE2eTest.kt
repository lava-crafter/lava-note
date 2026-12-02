// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test

/** Verifies the clean-exit catalog boundary independently of force-stop recovery. */
@LargeTest
class MainActivityWorkspaceCatalogE2eTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun standaloneNoteClosesWithoutCreatingWorkspaceCatalogEntry() {
        val fixture = DeviceTestFixture()
        val testId = "WORKSPACE-CATALOG-E2E-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Standalone catalog note")

        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("workspace-root").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.activity.onBackPressedDispatcher.onBackPressed()
        composeRule.activity.onBackPressedDispatcher.onBackPressed()
        waitForHome()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            runBlocking { fixture.database.workspaceDao().getWorkspacesSnapshot().isEmpty() }
        }

        selectHomeScope(R.string.home_recent)
        composeRule.onAllNodesWithText(composeRule.activity.getString(R.string.home_workspaces)).assertCountEquals(0)
        fixture.writeStateSnapshot(TestRun.runId, testId, "workspace-catalog-standalone")
    }

    private fun selectHomeScope(labelRes: Int) {
        val tag = when (labelRes) {
            R.string.home_recent -> AutomationTags.homeRecent
            R.string.home_all_notes -> AutomationTags.homeAllNotes
            else -> error("Unsupported Home workspace scope")
        }
        if (composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()) {
            composeRule.onNodeWithTag(AutomationTags.homeToggleSidebar).performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
        }
        composeRule.onNodeWithTag(tag, useUnmergedTree = true).performClick()
    }

    private fun waitForHome() {
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("home-root").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("workspace-root").fetchSemanticsNodes().isEmpty()
        }
    }
}
