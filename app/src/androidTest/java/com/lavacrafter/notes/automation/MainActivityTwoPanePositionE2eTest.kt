// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.util.Log
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.ViewModelProvider
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.canvas.viewport.PreciseViewportPosition
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.workspace.PaneId
import com.lavacrafter.notes.workspace.ROOT_PANE_ID
import com.lavacrafter.notes.workspace.SplitDirection
import com.lavacrafter.notes.workspace.TabId
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** One note in two panes, each scrolled to its own place: both are there after the workspace was closed and opened again. */
@LargeTest
class MainActivityTwoPanePositionE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "two-pane-position")

    @Test fun bothPanesOfOneNoteOpenAgainWhereTheyWere(): Unit = with(driver) {
        val fixture = DeviceTestFixture()
        val testId = "TWO-PANE-POSITION-01"
        fixture.reset(TestRun.runId, testId)
        val preferences = AppPreferences(fixture.context)
        val stylusOnly = runBlocking { preferences.isStylusOnly.first() }
        runBlocking { preferences.setStylusOnly(true) }
        try {
            val noteId = fixture.seedMultiPageNote(TestRun.runId, testId, "Two places", pageCount = 6)
            openNote(noteId)
            val workspace = compose.runOnIdle {
                ViewModelProvider(compose.activity, (compose.activity.application as LavaNoteApplication).appContainer.viewModelFactory)[WorkspaceViewModel::class.java]
            }
            val right = requireNotNull(runBlocking { workspace.splitPaneWithNote(ROOT_PANE_ID, SplitDirection.Right, noteId) })
            fun waitBoth() {
                compose.waitUntil(30_000) { workspace.state.value.panes.size == 2 }
                waitCanvas()
            }
            fun position(tab: TabId): PreciseViewportPosition {
                fun read() = compose.runOnIdle { workspace.sessionRegistry.tabRuntime(tab).canvasUiState.preciseViewportPosition() }
                var last = read()
                compose.waitUntil(15_000) {
                    Thread.sleep(300)
                    val now = read()
                    (now == last && compose.runOnIdle { workspace.sessionRegistry.tabRuntime(tab).canvasUiState.initialViewportSet }).also { last = now }
                }
                return last
            }
            fun scroll(pane: PaneId, times: Int) = repeat(times) {
                val center = compose.onNodeWithTag(AutomationTags.workspacePane(pane.value)).fetchSemanticsNode().boundsInRoot.center
                drag(listOf(center + Offset(0f, 300f), center - Offset(0f, 300f)), MotionEvent.TOOL_TYPE_FINGER)
            }
            waitBoth()
            scroll(ROOT_PANE_ID, 1)
            scroll(right, 3)
            val workspaceId = workspace.state.value.workspaceId
            val tabs = workspace.state.value.panes.values.map { requireNotNull(it.activeTabId) }
            val before = tabs.associateWith(::position)
            Log.i("TwoPanePositionE2e", "before=$before")
            screenshot("1-before.png")
            assertTrue("the panes are at one place: $before", before.values.map { it.screenOriginDocumentY }.let { (a, b) -> kotlin.math.abs(a - b) > 100 })

            compose.runOnIdle { workspace.closeAllWorkspacesAfterViewportFlush() }
            compose.waitUntil(15_000) { workspace.managerState.value.workspaces.isEmpty() }
            compose.showRecent()
            compose.waitUntil(15_000) { compose.onAllNodesWithTag("workspace-card:${workspaceId.value}").fetchSemanticsNodes().isNotEmpty() }
            tapNode(compose.onNodeWithTag("workspace-card:${workspaceId.value}"))
            waitBoth()
            val after = tabs.associateWith(::position)
            Log.i("TwoPanePositionE2e", "after=$after")
            screenshot("2-after.png")
            for (tab in tabs) {
                assertEquals(before.getValue(tab).scale, after.getValue(tab).scale, 0.0001f)
                assertEquals(before.getValue(tab).screenOriginDocumentX, after.getValue(tab).screenOriginDocumentX, 0.5)
                assertEquals(before.getValue(tab).screenOriginDocumentY, after.getValue(tab).screenOriginDocumentY, 0.5)
            }
        } finally {
            runBlocking { preferences.setStylusOnly(stylusOnly) }
        }
    }
}
