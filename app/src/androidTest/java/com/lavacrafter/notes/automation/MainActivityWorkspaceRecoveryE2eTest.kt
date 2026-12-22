// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.workspace.WorkspaceSnapshotCodec
import kotlinx.coroutines.runBlocking
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class MainActivityWorkspaceRecoveryE2eTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun persistedWorkspaceRestoresThenDuplicatesAndClosesTab() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("recoveryAssert") == "true")
        val fixture = DeviceTestFixture()
        val testId = "WORKSPACE-RECOVERY-E2E-01"
        val workspaceId = "test-workspace-recovery-workspace"
        // The recovery fixture is pinned, so its catalog card belongs to Home Folder.
        selectHomeScope(AutomationTags.homeFolder)
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("workspace-card:$workspaceId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("workspace-card:$workspaceId").performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("workspace-root").fetchSemanticsNodes().isNotEmpty()
        }

        val originalTabId = com.lavacrafter.notes.workspace.TabId("test-tab-0-$workspaceId")
        val originalTabTag = "workspace-tab:${originalTabId.value}"
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching { composeRule.onNodeWithTag(originalTabTag).assertIsDisplayed() }.isSuccess
        }
        composeRule.onNodeWithTag(originalTabTag).assertIsDisplayed().performSemanticsAction(
            SemanticsActions.OnLongClick,
        ) { action ->
            action()
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithText(composeRule.activity.getString(R.string.workspace_duplicate))
                    .assertIsDisplayed()
            }.isSuccess
        }
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.workspace_duplicate))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            restoredTabCount(fixture) == 3
        }
        composeRule.onNodeWithTag(originalTabTag).performSemanticsAction(SemanticsActions.OnLongClick) { action ->
            action()
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithText(composeRule.activity.getString(R.string.workspace_close_tab))
                    .assertIsDisplayed()
            }.isSuccess
        }
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.workspace_close_tab)).performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            restoredTabCount(fixture) == 2
        }
        DebugTestDiagnostics.record(
            fixture.context,
            TestRun.runId,
            testId,
            "workspace",
            "restore-duplicate-close-confirmed",
            mapOf("workspaceId" to workspaceId),
        )
        fixture.writeStateSnapshot(TestRun.runId, testId, "workspace-recovery-e2e")
    }

    private fun restoredTabCount(fixture: DeviceTestFixture): Int = runBlocking {
        val entity = fixture.database.workspaceDao().getWorkspacesSnapshot().single()
        requireNotNull(WorkspaceSnapshotCodec.decode(entity.snapshotBlob)).tabs.size
    }

    private fun selectHomeScope(tag: String) {
        // The app opens on the home destination once it has read the "default home" setting.
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("home-root").fetchSemanticsNodes().isNotEmpty()
        }
        if (composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()) {
            composeRule.onNodeWithTag(AutomationTags.homeToggleSidebar).performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
        }
        composeRule.onNodeWithTag(tag, useUnmergedTree = true).performClick()
    }
}
