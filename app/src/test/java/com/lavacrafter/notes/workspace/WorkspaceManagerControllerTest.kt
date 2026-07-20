package com.lavacrafter.notes.workspace

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkspaceManagerControllerTest {
    @Test
    fun globalLimitCountsTabInstancesAcrossWorkspaces() {
        val manager = WorkspaceManagerController()
        val first = manager.createWorkspace("First")
        val second = manager.createWorkspace("Second")

        repeat(3) { index ->
            assertEquals(OpenNoteResult.Opened, manager.openNote(first, index.toLong(), mode = OpenNoteMode.CreateNewTab))
        }
        repeat(2) { index ->
            assertEquals(OpenNoteResult.Opened, manager.openNote(second, (index + 10).toLong(), mode = OpenNoteMode.CreateNewTab))
        }

        assertEquals(MAX_OPEN_TABS, manager.state.globalTabCount)
        assertEquals(OpenNoteResult.MaxDocuments, manager.openNote(second, 99L, mode = OpenNoteMode.CreateNewTab))
    }
}
