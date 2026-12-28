// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.ViewModelProvider
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.workspace.OpenNoteResult
import com.lavacrafter.notes.workspace.PaneId
import com.lavacrafter.notes.workspace.ROOT_PANE_ID
import com.lavacrafter.notes.workspace.SplitDirection
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Tabs tapped and strokes written by turns in the two panes of a split page. */
@LargeTest
class MainActivitySplitTabsE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "split-tabs")

    @Test fun aTappedTabShowsInThePaneInUseAndTheFirstStrokeThereIsKept(): Unit = with(driver) {
        val fixture = DeviceTestFixture()
        val testId = "SPLIT-TABS-01"
        fixture.reset(TestRun.runId, testId)
        val (first, second, third, fourth) = listOf("Waves", "Optics", "Heat", "Fields").map { fixture.seedNote(TestRun.runId, testId, it) }
        openNote(first)
        val workspace = compose.runOnIdle {
            ViewModelProvider(compose.activity, (compose.activity.application as LavaNoteApplication).appContainer.viewModelFactory)[WorkspaceViewModel::class.java]
        }
        for (noteId in listOf(second, third)) assertEquals(OpenNoteResult.Opened, runBlocking { workspace.openNote(noteId) })
        val right = requireNotNull(runBlocking { workspace.splitPaneWithNote(ROOT_PANE_ID, SplitDirection.Right, fourth) })

        fun shown(pane: PaneId) = workspace.state.value.let { state -> state.tabs[state.panes.getValue(pane).activeTabId]?.noteId }
        fun waitFor(left: Long, inRight: Long, focused: PaneId) {
            compose.waitUntil(15_000) { shown(ROOT_PANE_ID) == left && shown(right) == inRight && workspace.state.value.focusedPaneId == focused }
            waitCanvas()
            compose.waitUntil(30_000) {
                workspace.state.value.panes.values.all { pane -> compose.runOnIdle { workspace.sessionRegistry.tabRuntime(pane.activeTabId!!).canvasUiState.initialViewportSet } }
            }
        }
        fun tapTab(noteId: Long) {
            val tab = workspace.state.value.tabs.values.single { it.noteId == noteId }
            tapNode(compose.onNodeWithTag(AutomationTags.workspaceTab(tab.tabId.value)))
        }
        fun write(pane: PaneId, noteId: Long, strokes: Int) {
            val bounds = compose.onNodeWithTag(AutomationTags.workspacePane(pane.value)).fetchSemanticsNode().boundsInRoot
            val start = bounds.center + Offset(-80f, strokes * 60f)
            drag(listOf(start, start + Offset(80f, 40f), start + Offset(160f, 0f)))
            compose.waitUntil(15_000) { workspace.state.value.focusedPaneId == pane }
            compose.waitUntil(15_000) { fixture.strokeCount(noteId) == strokes }
        }

        waitFor(third, fourth, right)
        screenshot("1-right-focused.png")
        // Each is the first stroke after the focus was in the other pane.
        write(ROOT_PANE_ID, third, 1)
        screenshot("2-left-focused.png")
        write(right, fourth, 1)

        tapTab(first)
        waitFor(third, first, right)
        write(right, first, 1)
        screenshot("3-hidden-tab-in-right.png")
        tapTab(third)
        waitFor(third, first, ROOT_PANE_ID)
        // Hidden in the right pane now.
        tapTab(fourth)
        waitFor(fourth, first, ROOT_PANE_ID)
        write(ROOT_PANE_ID, fourth, 2)
        write(right, first, 2)
        screenshot("4-tabs-moved.png")
        assertEquals(1, fixture.strokeCount(third))
        assertEquals(0, fixture.strokeCount(second))
        assertEquals(4, workspace.state.value.tabs.size)
    }

    @Test fun swipesOnTheCollapsedBarGoThereAndBack(): Unit = with(driver) {
        val fixture = DeviceTestFixture()
        val testId = "SPLIT-TABS-02"
        fixture.reset(TestRun.runId, testId)
        val (first, second, third, fourth) = listOf("Waves", "Optics", "Heat", "Fields").map { fixture.seedNote(TestRun.runId, testId, it) }
        openNote(first)
        val workspace = compose.runOnIdle {
            ViewModelProvider(compose.activity, (compose.activity.application as LavaNoteApplication).appContainer.viewModelFactory)[WorkspaceViewModel::class.java]
        }
        for (noteId in listOf(second, third)) assertEquals(OpenNoteResult.Opened, runBlocking { workspace.openNote(noteId) })
        requireNotNull(runBlocking { workspace.splitPaneWithNote(ROOT_PANE_ID, SplitDirection.Right, fourth) })
        waitCanvas()
        fun focusedNote() = workspace.state.value.let { state -> state.tabs[state.panes.getValue(state.focusedPaneId).activeTabId]?.noteId }
        fun places() = workspace.state.value.panes.mapValues { it.value.tabIds.toList() }
        compose.waitUntil(15_000) { focusedNote() == fourth }
        val before = places()

        tapNode(compose.onNodeWithTag(AutomationTags.workspaceActionCollapseTabs))
        compose.waitUntil(5_000) { compose.onAllNodesWithTag(AutomationTags.workspaceActionExpandTabs).fetchSemanticsNodes().isNotEmpty() }
        try {
            fun swipe(by: Float) {
                val center = compose.onNodeWithTag(AutomationTags.workspaceActionExpandTabs).fetchSemanticsNode().boundsInRoot.center
                drag(listOf(center, center + Offset(by, 0f)), MotionEvent.TOOL_TYPE_FINGER)
            }
            for ((by, expected) in listOf(150f to third, 150f to second, 150f to first, -150f to second, -150f to third, -150f to fourth)) {
                swipe(by)
                compose.waitUntil(15_000) { focusedNote() == expected }
                assertEquals("a swipe moved a tab", before, places())
            }
            screenshot("5-collapsed.png")
        } finally {
            workspace.setTabBarCollapsed(false)
        }
    }
}
