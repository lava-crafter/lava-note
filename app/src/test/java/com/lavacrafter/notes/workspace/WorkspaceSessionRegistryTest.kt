package com.lavacrafter.notes.workspace

import com.lavacrafter.notes.canvas.viewport.PreciseViewportPosition
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertEquals
import org.junit.Test

class WorkspaceSessionRegistryTest {
    @Test
    fun `lookups retain document and pane identities for their keys`() {
        val registry = WorkspaceSessionRegistry()
        val key = PaneDocumentKey(ROOT_PANE_ID, TabId("tab-1"), 1L)

        assertSame(registry.documentState(1L), registry.documentState(1L))
        assertSame(registry.paneState(key), registry.paneState(key))
    }

    @Test
    fun `prune drops sessions not represented by workspace state`() {
        val registry = WorkspaceSessionRegistry()
        val retainedDocument = registry.documentState(1L)
        val key = PaneDocumentKey(ROOT_PANE_ID, TabId("tab-1"), 1L)
        val retainedPane = registry.paneState(key)

        registry.prune(WorkspaceState())

        assertNotSame(retainedDocument, registry.documentState(1L))
        assertNotSame(retainedPane, registry.paneState(key))
    }

    @Test
    fun `branch removal releases retained branch state`() {
        val registry = WorkspaceSessionRegistry()
        val document = registry.documentState(1L)
        val branchState = document.branchDocumentState("branch-a")

        registry.removeBranch(1L, "branch-a")

        assertNotSame(branchState, document.branchDocumentState("branch-a"))
    }

    @Test
    fun `tab runtime survives a pane move`() {
        val registry = WorkspaceSessionRegistry()
        val tabId = TabId("moving-tab")

        val before = registry.paneState(PaneDocumentKey(ROOT_PANE_ID, tabId, 1L))
        val after = registry.paneState(PaneDocumentKey(PaneId("pane-2"), tabId, 1L))

        assertSame(before, after)
    }

    @Test
    fun `history state is branch global across tabs`() {
        val document = WorkspaceRetainedDocumentState()

        val first = document.historyState("branch-a")
        val second = document.historyState("branch-a")
        val otherBranch = document.historyState("branch-b")

        assertSame(first, second)
        assertNotSame(first, otherBranch)
    }

    @Test
    fun `reading mode persistence keeps the canvas viewport from before reading`() {
        val pane = WorkspaceRetainedPaneState()
        val canvasPosition = PreciseViewportPosition(1.25f, 12.5, 24.5)
        val readingPosition = PreciseViewportPosition(2.0f, 100.0, 200.0)

        pane.canvasUiState.updateViewport(canvasPosition)
        pane.readingEntryViewport = canvasPosition
        pane.canvasUiState.updateViewport(readingPosition)

        assertEquals(canvasPosition, pane.canvasViewportPositionForPersistence())
    }
}
