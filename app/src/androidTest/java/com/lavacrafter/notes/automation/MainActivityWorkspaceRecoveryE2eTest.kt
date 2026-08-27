package com.lavacrafter.notes.automation

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import com.lavacrafter.notes.MainActivity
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
        composeRule.onNodeWithTag(originalTabTag).assertIsDisplayed().performTouchInput {
            longClick()
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("workspace-tab-duplicate:${originalTabId.value}")
                    .assertIsDisplayed()
            }.isSuccess
        }
        composeRule.onNodeWithTag("workspace-tab-duplicate:${originalTabId.value}").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            restoredTabCount(fixture) == 3
        }
        composeRule.onNodeWithTag("workspace-tab-close:${originalTabId.value}").performClick()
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
}
