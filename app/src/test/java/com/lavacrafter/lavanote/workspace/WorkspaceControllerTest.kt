package com.lavacrafter.notes.workspace

import org.junit.Assert.*
import org.junit.Test

class WorkspaceControllerTest {
    @Test fun `open is unique per pane and sixth unique document is rejected`() {
        val controller = WorkspaceController()
        (1L..5L).forEach { assertEquals(OpenNoteResult.Opened, controller.openNote(it)) }
        assertEquals(OpenNoteResult.Activated, controller.openNote(3L))
        assertEquals(OpenNoteResult.MaxDocuments, controller.openNote(6L))
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), controller.state.panes.getValue(ROOT_PANE_ID).tabs)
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

    @Test fun `same note can be shown in two panes without consuming unique limit`() {
        val controller = WorkspaceController().also { it.openNote(1L) }
        val second = requireNotNull(controller.splitPaneWithNote(ROOT_PANE_ID, SplitDirection.Right, 1L))
        assertEquals(setOf(1L), controller.state.documents.keys)
        assertEquals(listOf(1L), controller.state.panes.getValue(second).tabs)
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
            val note = controller.state.panes.getValue(paneToClose).activeNoteId!!
            controller.closeTab(paneToClose, note)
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
        assertEquals(
            listOf(
                WorkspaceTabRef(left, 3L), WorkspaceTabRef(left, 4L),
                WorkspaceTabRef(ROOT_PANE_ID, 1L), WorkspaceTabRef(ROOT_PANE_ID, 2L),
            ),
            controller.orderedTabsForGlobalBar(),
        )
    }

    @Test fun `close activates right then left`() {
        val controller = WorkspaceController()
        (1L..3L).forEach { controller.openNote(it) }
        controller.closeTab(ROOT_PANE_ID, 2L)
        assertEquals(3L, controller.state.panes.getValue(ROOT_PANE_ID).activeNoteId)
        controller.closeTab(ROOT_PANE_ID, 3L)
        assertEquals(1L, controller.state.panes.getValue(ROOT_PANE_ID).activeNoteId)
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
}
