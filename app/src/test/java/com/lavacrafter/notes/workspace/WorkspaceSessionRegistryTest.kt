package com.lavacrafter.notes.workspace

import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class WorkspaceSessionRegistryTest {
    @Test
    fun `lookups retain document and pane identities for their keys`() {
        val registry = WorkspaceSessionRegistry()
        val key = PaneDocumentKey(ROOT_PANE_ID, 1L)

        assertSame(registry.documentState(1L), registry.documentState(1L))
        assertSame(registry.paneState(key), registry.paneState(key))
    }

    @Test
    fun `prune drops sessions not represented by workspace state`() {
        val registry = WorkspaceSessionRegistry()
        val retainedDocument = registry.documentState(1L)
        val retainedPane = registry.paneState(PaneDocumentKey(ROOT_PANE_ID, 1L))

        registry.prune(WorkspaceState())

        assertNotSame(retainedDocument, registry.documentState(1L))
        assertNotSame(retainedPane, registry.paneState(PaneDocumentKey(ROOT_PANE_ID, 1L)))
    }

    @Test
    fun `branch removal releases retained branch state`() {
        val registry = WorkspaceSessionRegistry()
        val document = registry.documentState(1L)
        val branchState = document.branchDocumentState("branch-a")

        registry.removeBranch(1L, "branch-a")

        assertNotSame(branchState, document.branchDocumentState("branch-a"))
    }
}
