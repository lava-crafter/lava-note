// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.os.SystemClock
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Workspaces are offered again after an interruption, and not after the app was left as usual. */
@LargeTest
class MainActivityInterruptedWorkspaceE2eTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun onlyAnInterruptedWorkspaceIsOfferedAndReopens() {
        val fixture = DeviceTestFixture()
        val testId = "WORKSPACE-INTERRUPTED-01"
        fixture.reset(TestRun.runId, testId)
        val notes = listOf("Waves", "Optics").map { fixture.seedNote(TestRun.runId, testId, it) }
        val workspace = fixture.seedWorkspace(TestRun.runId, testId, "Interrupted workspace", notes, pinned = false)
        val id = workspace.workspaceId.value
        val message = fixture.context.getString(R.string.workspace_interrupted)
        fun marked() = runBlocking { fixture.database.workspaceDao().getDirtyWorkspaces().map { it.workspaceId } }
        fun offered() = compose.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty()

        ActivityScenario.launch(MainActivity::class.java).use {
            compose.showRecent()
            compose.waitUntil(15_000) { compose.onAllNodesWithTag("workspace-card:$id").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("workspace-card:$id").performClick()
            compose.waitUntil(30_000) { compose.onAllNodesWithTag(AutomationTags.workspaceRoot).fetchSemanticsNodes().isNotEmpty() }
            compose.waitUntil(10_000) { marked() == listOf(id) }
        }
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (marked().isNotEmpty() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(50)
        assertEquals("left as usual", emptyList<String>(), marked())

        ActivityScenario.launch(MainActivity::class.java).use {
            compose.showRecent()
            SystemClock.sleep(3_000)
            assertTrue("offered without an interruption", !offered())
        }

        // What an interruption leaves behind.
        runBlocking { fixture.database.workspaceDao().setForegroundDirty(listOf(id), true) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitUntil(15_000) { offered() }
            // Longer than the message stays (10 s): out of sight it must not count as a no.
            scenario.moveToState(Lifecycle.State.CREATED)
            SystemClock.sleep(13_000)
            assertEquals("answered while out of sight", listOf(id), marked())
            scenario.moveToState(Lifecycle.State.RESUMED)
            compose.waitUntil(15_000) { offered() }
            compose.onNodeWithText(fixture.context.getString(R.string.workspace_interrupted_reopen)).performClick()
            compose.waitUntil(30_000) { compose.onAllNodesWithTag(AutomationTags.workspaceRoot).fetchSemanticsNodes().isNotEmpty() }
            compose.waitUntil(10_000) {
                workspace.tabs.keys.all { tab -> compose.onAllNodesWithTag(AutomationTags.workspaceTab(tab.value)).fetchSemanticsNodes().isNotEmpty() }
            }
        }
    }
}
