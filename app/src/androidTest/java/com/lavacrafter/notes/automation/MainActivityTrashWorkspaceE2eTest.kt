// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.R
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

@LargeTest
class MainActivityTrashWorkspaceE2eTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun restoredWorkspaceShowsInTrashTabAsSafePlaceholder() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("trashAssert") == "true")
        val fixture = DeviceTestFixture()
        val testId = "WORKSPACE-TRASH-E2E-01"
        val workspaceId = "test-workspace-trash-workspace"
        composeRule.showRecent()
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("workspace-card:$workspaceId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("workspace-card:$workspaceId").performClick()
        composeRule.onNodeWithText(
            composeRule.activity.getString(R.string.workspace_note_in_trash),
        ).assertIsDisplayed()
        composeRule.onNodeWithText(
            composeRule.activity.getString(R.string.workspace_remove_from_workspace),
        ).assertIsDisplayed()
        DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "workspace", "trash-placeholder-confirmed")
    }
}
