// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace

import org.junit.Assert.*
import org.junit.Test

class WorkspaceControllerTest {
    @Test fun `open activates existing by default and sixth tab is rejected`() {
        val controller = WorkspaceController()
        (1L..5L).forEach { assertEquals(OpenNoteResult.Opened, controller.openNote(it)) }
        assertEquals(OpenNoteResult.Activated, controller.openNote(3L))
        assertEquals(OpenNoteResult.MaxDocuments, controller.openNote(6L))
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), noteIdsInPane(controller, ROOT_PANE_ID))
    }

    @Test fun `one pane allows all directions`() {
        val controller = WorkspaceController()
        assertEquals(SplitDirection.entries.toSet(), controller.allowedDropTargets(ROOT_PANE_ID, 1L))
    }

    @Test fun `horizontal root only permits vertical third pane split`() {
        val controller = WorkspaceController().also { it.openNote(1L) }
        val second = requireNotNull(controller.splitPaneWithNote(ROOT_PANE_ID, SplitDirection.Right, 2L))
        assertEquals(setOf(SplitDirection.Top, SplitDirection.Bottom), controller.allowedDropTargets(second, 3L))
        assertNotNull(controller.splitPaneWithNote(second, SplitDirection.Bottom, 3L))
        assertTrue(controller.validateStateInvariants())
        controller.state.panes.keys.forEach { assertTrue(controller.allowedDropTargets(it, 4L).isEmpty()) }
    }

    @Test fun `vertical root only permits horizontal third pane split`() {
        val controller = WorkspaceController().also { it.openNote(1L) }
        val second = requireNotNull(controller.splitPaneWithNote(ROOT_PANE_ID, SplitDirection.Bottom, 2L))
        assertEquals(setOf(SplitDirection.Left, SplitDirection.Right), controller.allowedDropTargets(second, 3L))
        assertNull(controller.splitPaneWithNote(second, SplitDirection.Bottom, 3L))
    }

    @Test fun `same note in two panes creates two tab identities`() {
        val controller = WorkspaceController().also { it.openNote(1L) }
        val second = requireNotNull(controller.splitPaneWithNote(ROOT_PANE_ID, SplitDirection.Right, 1L))
        assertEquals(setOf(1L), controller.state.documents.keys)
        assertEquals(listOf(1L), noteIdsInPane(controller, second))
        assertEquals(2, controller.state.tabs.size)
        assertEquals(2, controller.state.tabs.keys.toSet().size)
    }

    @Test fun `deleting current branch changes only that pane's same-note tab`() {
        val (controller, secondPane) = sameNoteInTwoPanes()

        controller.replaceDeletedBranch(NOTE_ID, BRANCH_A, BRANCH_C)

        assertEquals(BRANCH_C, activeBranchId(controller, ROOT_PANE_ID))
        assertEquals(BRANCH_B, activeBranchId(controller, secondPane))
        assertTrue(controller.validateStateInvariants())
    }

    @Test fun `switching one same-note pane branch leaves the other pane unchanged`() {
        val (controller, secondPane) = sameNoteInTwoPanes()

        assertTrue(controller.switchPaneBranch(ROOT_PANE_ID, NOTE_ID, BRANCH_C))

        assertEquals(BRANCH_C, activeBranchId(controller, ROOT_PANE_ID))
        assertEquals(BRANCH_B, activeBranchId(controller, secondPane))
        assertTrue(controller.validateStateInvariants())
    }

    @Test fun `closing last tab removes pane and collapses layout`() {
        val controller = WorkspaceController().also { it.openNote(1L) }
        val second = requireNotNull(controller.splitPaneWithNote(ROOT_PANE_ID, SplitDirection.Right, 2L))
        assertTrue(controller.closeTab(second, 2L))
        assertEquals(WorkspaceLayoutNode.Pane(ROOT_PANE_ID), controller.state.layout)
        assertEquals(setOf(ROOT_PANE_ID), controller.state.panes.keys)
        assertTrue(controller.validateStateInvariants())
    }

    @Test fun `closing any T leaf degrades to valid two pane layout`() {
        SplitDirection.entries.forEach { closingDirection ->
            val controller = WorkspaceController().also { it.openNote(1L) }
            val second = requireNotNull(controller.splitPaneWithNote(ROOT_PANE_ID, SplitDirection.Right, 2L))
            val third = requireNotNull(controller.splitPaneWithNote(second, SplitDirection.Bottom, 3L))
            val paneToClose = when (closingDirection) {
                SplitDirection.Left -> ROOT_PANE_ID
                SplitDirection.Right -> second
                else -> third
            }
            val tabId = controller.state.panes.getValue(paneToClose).activeTabId!!
            controller.closeTab(paneToClose, tabId)
            assertEquals(2, controller.state.layout.visiblePaneCount())
            assertTrue(controller.validateStateInvariants())
        }
    }

    @Test fun `divider ratio is clamped`() {
        val controller = WorkspaceController().also { it.openNote(1L) }
        controller.splitPaneWithNote(ROOT_PANE_ID, SplitDirection.Right, 2L)
        controller.updateSplitRatio(WorkspaceLayoutPath(), -2f)
        assertEquals(0.1f, (controller.state.layout as WorkspaceLayoutNode.Split).ratio)
        controller.updateSplitRatio(WorkspaceLayoutPath(), 2f)
        assertEquals(0.9f, (controller.state.layout as WorkspaceLayoutNode.Split).ratio)
    }

    @Test fun `global tabs follow visual pane order and preserve pane order`() {
        val controller = WorkspaceController().also {
            it.openNote(1L)
            it.openNote(2L)
        }
        val left = requireNotNull(controller.splitPaneWithNote(ROOT_PANE_ID, SplitDirection.Left, 3L))
        controller.openNote(4L, targetPaneId = left)
        assertEquals(listOf(left, left, ROOT_PANE_ID, ROOT_PANE_ID), controller.orderedTabsForGlobalBar().map { it.paneId })
        assertEquals(listOf(3L, 4L, 1L, 2L), controller.orderedTabsForGlobalBar().map { it.noteId })
    }

    @Test fun `close activates right then left`() {
        val controller = WorkspaceController()
        (1L..3L).forEach { controller.openNote(it) }
        controller.closeTab(ROOT_PANE_ID, 2L)
        assertEquals(3L, activeNoteId(controller, ROOT_PANE_ID))
        controller.closeTab(ROOT_PANE_ID, 3L)
        assertEquals(1L, activeNoteId(controller, ROOT_PANE_ID))
    }

    @Test fun `reordering a tab only changes its pane order`() {
        val controller = WorkspaceController().also {
            it.openNote(1L)
            it.openNote(2L)
            it.openNote(3L)
        }
        val secondTab = controller.orderedTabsForGlobalBar()[1]

        assertTrue(controller.reorderTab(secondTab, targetIndex = 0))
        assertEquals(listOf(2L, 1L, 3L), noteIdsInPane(controller, ROOT_PANE_ID))
        assertEquals(3L, activeNoteId(controller, ROOT_PANE_ID))
        assertTrue(controller.validateStateInvariants())
    }

    @Test fun `reordering to the same position leaves workspace unchanged`() {
        val controller = WorkspaceController().also {
            it.openNote(1L)
            it.openNote(2L)
        }
        val before = controller.state

        assertFalse(controller.reorderTab(controller.orderedTabsForGlobalBar().first(), targetIndex = 0))
        assertSame(before, controller.state)
    }

    @Test fun `focusing the already focused pane does not replace workspace state`() {
        val controller = WorkspaceController()
        val before = controller.state

        assertFalse(controller.focusPane(ROOT_PANE_ID))

        assertSame(before, controller.state)
    }

    @Test fun `focusing another pane changes focus once`() {
        val controller = WorkspaceController().also { it.openNote(1L) }
        val second = requireNotNull(controller.splitPaneWithNote(ROOT_PANE_ID, SplitDirection.Right, 2L))
        val before = controller.state

        assertTrue(controller.focusPane(ROOT_PANE_ID))
        val focused = controller.state

        assertEquals(ROOT_PANE_ID, focused.focusedPaneId)
        assertNotSame(before, focused)
        assertFalse(controller.focusPane(ROOT_PANE_ID))
        assertSame(focused, controller.state)
        assertTrue(controller.focusPane(second))
    }

    @Test fun `duplicate creates a new tab and copies persisted view state`() {
        val controller = WorkspaceController()
        controller.openNote(7L)
        controller.switchPaneBranch(ROOT_PANE_ID, 7L, "branch-b")
        val original = controller.orderedTabsForGlobalBar().single()

        val duplicate = requireNotNull(controller.duplicateTab(original))

        assertNotEquals(original.tabId, duplicate.tabId)
        assertEquals(7L, duplicate.noteId)
        assertEquals(2, controller.state.tabs.size)
        assertEquals(
            controller.state.tabs.getValue(original.tabId).persistedViewState,
            controller.state.tabs.getValue(duplicate.tabId).persistedViewState,
        )
    }

    @Test fun `duplicate counts toward global five tab limit`() {
        val controller = WorkspaceController()
        controller.openNote(1L)
        var active = controller.orderedTabsForGlobalBar().single()
        repeat(4) { active = requireNotNull(controller.duplicateTab(active)) }

        assertNull(controller.duplicateTab(active))
        assertEquals(OpenNoteResult.MaxDocuments, controller.createNewTab(2L))
        assertEquals(MAX_OPEN_TABS, controller.state.tabs.size)
    }

    @Test fun `attaching an existing tab preserves tab identity and reading state`() {
        val source = WorkspaceController().also { it.openNote(7L) }
        val originalRef = source.orderedTabsForGlobalBar().single()
        source.updateViewState(originalRef.tabId) { state ->
            state.copy(
                readingViewports = mapOf(
                    9L to ReadingPageViewportState(9L, 2f, 30.0, 40.0, fitMode = false)
                )
            )
        }
        val originalTab = source.state.tabs.getValue(originalRef.tabId)
        val target = WorkspaceController().also { it.openNote(1L) }

        val paneId = target.splitPaneWithExistingTab(ROOT_PANE_ID, SplitDirection.Right, originalTab)

        assertNotNull(paneId)
        val attachedTab = target.state.tabs.getValue(originalRef.tabId)
        assertEquals(originalTab.tabId, attachedTab.tabId)
        assertEquals(originalTab.persistedViewState, attachedTab.persistedViewState)
    }

    @Test fun `manager global count includes tabs from every workspace`() {
        val first = WorkspaceController().also { it.openNote(1L); it.openNote(2L) }.state
        val second = WorkspaceController().also { it.openNote(3L); it.openNote(4L); it.openNote(5L) }.state
        val manager = WorkspaceManagerState(
            activeWorkspaceId = first.workspaceId,
            workspaces = mapOf(first.workspaceId to first, second.workspaceId to second),
        )

        assertEquals(MAX_OPEN_TABS, manager.globalTabCount)
    }

    @Test fun `a hidden tab is shown in the focused pane and a shown one is focused where it is`() {
        val controller = WorkspaceController()
        for (noteId in 1L..3L) controller.openNote(noteId)
        val right = requireNotNull(controller.splitPaneWithNote(ROOT_PANE_ID, SplitDirection.Right, 4L))
        val bottom = requireNotNull(controller.splitPaneWithNote(right, SplitDirection.Bottom, 5L))
        fun ref(noteId: Long) = controller.orderedTabsForGlobalBar().single { it.noteId == noteId }

        controller.focusPane(right)
        assertTrue(controller.showInFocusedPane(ref(1L)))
        assertEquals(listOf(2L, 3L), noteIdsInPane(controller, ROOT_PANE_ID))
        assertEquals(3L, activeNoteId(controller, ROOT_PANE_ID))
        assertEquals(listOf(4L, 1L), noteIdsInPane(controller, right))
        assertEquals(1L, activeNoteId(controller, right))
        assertEquals(right, controller.state.focusedPaneId)

        // The first pane shows it.
        assertTrue(controller.showInFocusedPane(ref(3L)))
        assertEquals(ROOT_PANE_ID, controller.state.focusedPaneId)
        assertEquals(listOf(4L, 1L), noteIdsInPane(controller, right))

        controller.focusPane(bottom)
        assertTrue(controller.showInFocusedPane(ref(4L)))
        assertEquals(listOf(5L, 4L), noteIdsInPane(controller, bottom))
        assertEquals(3, controller.state.panes.size)
        assertTrue(controller.validateStateInvariants())
    }

    @Test fun `of two tabs of a note in a pane the one shown is meant`() {
        val controller = WorkspaceController()
        controller.openNote(1L)
        val right = requireNotNull(controller.splitPaneWithNote(ROOT_PANE_ID, SplitDirection.Right, 1L))
        controller.openNote(2L, targetPaneId = ROOT_PANE_ID)
        controller.focusPane(right)
        val hidden = controller.state.panes.getValue(right).activeTabId!!
        val moved = controller.orderedTabsForGlobalBar().first { it.noteId == 1L }
        assertTrue(controller.showInFocusedPane(moved))
        assertEquals(listOf(hidden, moved.tabId), controller.state.panes.getValue(right).tabIds)

        controller.updateViewState(right, 1L) { it.copy(mathRefreshToken = 7L) }
        assertEquals(7L, controller.state.tabs.getValue(moved.tabId).persistedViewState.mathRefreshToken)
        assertEquals(0L, controller.state.tabs.getValue(hidden).persistedViewState.mathRefreshToken)
        controller.openNote(1L, targetPaneId = right)
        assertEquals(moved.tabId, controller.state.panes.getValue(right).activeTabId)
    }

    private fun noteIdsInPane(controller: WorkspaceController, paneId: PaneId): List<Long> =
        controller.state.panes.getValue(paneId).tabIds.map { controller.state.tabs.getValue(it).noteId }

    private fun activeNoteId(controller: WorkspaceController, paneId: PaneId): Long? =
        controller.state.panes.getValue(paneId).activeTabId?.let { controller.state.tabs[it]?.noteId }

    private fun sameNoteInTwoPanes(): Pair<WorkspaceController, PaneId> {
        val controller = WorkspaceController().also { it.openNote(NOTE_ID) }
        val secondPane = requireNotNull(controller.splitPaneWithNote(ROOT_PANE_ID, SplitDirection.Right, NOTE_ID))
        assertTrue(controller.switchPaneBranch(ROOT_PANE_ID, NOTE_ID, BRANCH_A))
        assertTrue(controller.switchPaneBranch(secondPane, NOTE_ID, BRANCH_B))
        return controller to secondPane
    }

    private fun activeBranchId(controller: WorkspaceController, paneId: PaneId): String {
        val tabId = requireNotNull(controller.state.panes.getValue(paneId).activeTabId)
        return controller.state.tabs.getValue(tabId).persistedViewState.activeBranchId
    }

    private companion object {
        const val NOTE_ID = 41L
        const val BRANCH_A = "branch-a"
        const val BRANCH_B = "branch-b"
        const val BRANCH_C = "branch-c"
    }
}
