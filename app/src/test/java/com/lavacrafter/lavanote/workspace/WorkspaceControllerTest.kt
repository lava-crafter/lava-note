package com.lavacrafter.notes.workspace

import org.junit.Assert.*
import org.junit.Test

class WorkspaceControllerTest {
    @Test fun `open is unique and sixth document is rejected`() {
        val controller = WorkspaceController()
        (1L..5L).forEach { assertEquals(OpenNoteResult.Opened, controller.openNote(it)) }
        assertEquals(OpenNoteResult.Activated, controller.openNote(3L))
        assertEquals(OpenNoteResult.MaxDocuments, controller.openNote(6L))
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), controller.state.panes.getValue(ROOT_PANE_ID).tabs)
    }

    @Test fun `close activates right then left`() {
        val controller = WorkspaceController()
        (1L..3L).forEach { controller.openNote(it) }
        controller.closeTab(ROOT_PANE_ID, 2L)
        assertEquals(3L, controller.state.panes.getValue(ROOT_PANE_ID).activeNoteId)
        controller.closeTab(ROOT_PANE_ID, 3L)
        assertEquals(1L, controller.state.panes.getValue(ROOT_PANE_ID).activeNoteId)
    }

    @Test fun `restore keeps document identity and original index`() {
        val controller = WorkspaceController()
        (1L..3L).forEach { controller.openNote(it) }
        val identity = controller.state.documents.getValue(2L).sessionIdentity
        controller.closeTab(ROOT_PANE_ID, 2L)
        assertTrue(controller.restoreRecentlyClosed())
        assertSame(identity, controller.state.documents.getValue(2L).sessionIdentity)
        assertEquals(listOf(1L, 2L, 3L), controller.state.panes.getValue(ROOT_PANE_ID).tabs)
    }

    @Test fun `initial layout is root pane`() {
        assertEquals(WorkspaceLayoutNode.Pane(ROOT_PANE_ID), WorkspaceController().state.layout)
    }
}
