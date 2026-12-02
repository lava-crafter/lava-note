// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace

import com.lavacrafter.notes.canvas.viewport.PreciseViewportPosition
import com.lavacrafter.notes.data.NoteBranchMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking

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
    fun `branch metadata updates every retained branch state without changing its content branch`() {
        val document = WorkspaceRetainedDocumentState()
        val mainState = document.branchDocumentState("main")
        val branchState = document.branchDocumentState("branch-a")
        val branches = listOf(
            branch("main", isActive = false),
            branch("branch-a", isActive = false),
            branch("branch-b", isActive = true),
        )

        document.updateBranchMetadata(branches)

        assertEquals(branches, mainState.noteBranches)
        assertEquals(branches, branchState.noteBranches)
        assertEquals("main", mainState.activeNoteBranchId)
        assertEquals("branch-a", branchState.activeNoteBranchId)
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

    @Test
    fun `inactive eviction runs barrier and retains lightweight identity`() = runBlocking {
        val registry = WorkspaceSessionRegistry(maxRetainedBytes = { 0L })
        val document = registry.documentState(1L)
        document.branchDocumentState("main")
        var barrierCount = 0
        var dirty = true
        document.registerRuntime(
            "runtime",
            WorkspaceDocumentRuntimeHooks(
                flushJournalBarrier = {
                    barrierCount += 1
                    dirty = false
                },
                pinReasons = {
                    if (dirty) setOf(WorkspaceDocumentPinReason.DirtyJournal) else emptySet()
                },
            ),
        )
        val workspace = workspaceWithActiveNote(1L)
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        registry.reconcileActivity(WorkspaceManagerState(workspace.workspaceId, mapOf(workspace.workspaceId to workspace)), scope)
        assertEquals(WorkspaceDocumentSessionStatus.Active, document.status)

        registry.reconcileActivity(WorkspaceManagerState(null, mapOf(workspace.workspaceId to workspace)), scope)
        val evicted = registry.evictInactive(force = true)

        assertEquals(listOf(1L), evicted)
        assertEquals(1, barrierCount)
        assertEquals(WorkspaceDocumentSessionStatus.Unloaded, document.status)
        assertSame(document, registry.documentState(1L))
    }

    @Test
    fun `note leaving the workspace retains page models but memory eviction releases them`() = runBlocking {
        val pruned = RecordingSession()
        val registry = WorkspaceSessionRegistry(maxRetainedBytes = { 0L })
        registry.documentState(1L).documentSession(1L, "main", sourceOpening(pruned))
        registry.prune(WorkspaceState())
        assertEquals(1 to 0, pruned.retainingCloses to pruned.plainCloses)

        val evictedSession = RecordingSession()
        val document = registry.documentState(2L)
        document.branchDocumentState("main")
        document.documentSession(2L, "main", sourceOpening(evictedSession))
        assertEquals(listOf(2L), registry.evictInactive(force = true))
        assertEquals(0 to 1, evictedSession.retainingCloses to evictedSession.plainCloses)
    }

    @Test
    fun `leaving the workspace and memory eviction both report the unloaded note`() = runBlocking {
        val unloaded = mutableListOf<Long>()
        val registry = WorkspaceSessionRegistry(maxRetainedBytes = { 0L }, onDocumentUnloaded = { noteId, _ -> unloaded += noteId })
        val pruned = RecordingSession()
        registry.documentState(1L).documentSession(1L, "main", sourceOpening(pruned))
        registry.prune(WorkspaceState())
        assertEquals(listOf(1L), unloaded)
        // The session was closed before the callback, so a GC it starts sees no open session.
        assertEquals(1, pruned.retainingCloses)

        val document = registry.documentState(2L)
        document.branchDocumentState("main")
        document.documentSession(2L, "main", sourceOpening(RecordingSession()))
        registry.evictInactive(force = true)
        assertEquals(listOf(1L, 2L), unloaded)
    }

    @Test
    fun `closing a tab hands the GC a barrier over the canvas writes queued before the unload`() = runBlocking {
        val barriers = mutableMapOf<Long, suspend () -> Unit>()
        val registry = WorkspaceSessionRegistry(maxRetainedBytes = { Long.MAX_VALUE }, onDocumentUnloaded = { noteId, saved -> barriers[noteId] = saved })
        var flushes = 0
        registry.documentState(1L).registerRuntime("canvas", WorkspaceDocumentRuntimeHooks(flushJournalBarrier = { flushes += 1 }))
        registry.prune(WorkspaceState())

        assertEquals(0, flushes)
        barriers.getValue(1L).invoke()
        assertEquals(1, flushes)
    }

    @Test
    fun `pin blocks inactive eviction until released`() = runBlocking {
        val registry = WorkspaceSessionRegistry(maxRetainedBytes = { 0L })
        val document = registry.documentState(2L)
        document.branchDocumentState("main")
        var pins = setOf(WorkspaceDocumentPinReason.Selection)
        document.registerRuntime(
            "runtime",
            WorkspaceDocumentRuntimeHooks(
                flushJournalBarrier = {},
                pinReasons = { pins },
            ),
        )
        val workspace = workspaceWithActiveNote(2L)
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        registry.reconcileActivity(WorkspaceManagerState(null, mapOf(workspace.workspaceId to workspace)), scope)

        assertTrue(registry.evictInactive(force = true).isEmpty())
        assertEquals(WorkspaceDocumentSessionStatus.Idle, document.status)

        pins = emptySet()
        assertEquals(listOf(2L), registry.evictInactive(force = true))
        assertEquals(WorkspaceDocumentSessionStatus.Unloaded, document.status)
    }

    private fun workspaceWithActiveNote(noteId: Long): WorkspaceState {
        val tabId = TabId("tab-$noteId")
        return WorkspaceState(
            workspaceId = WorkspaceId("workspace-$noteId"),
            tabs = mapOf(tabId to WorkspaceTabState(tabId, noteId)),
            documents = mapOf(noteId to WorkspaceDocument(noteId)),
            panes = mapOf(ROOT_PANE_ID to WorkspacePaneState(ROOT_PANE_ID, listOf(tabId), tabId)),
        )
    }

    private class RecordingSession : com.lavacrafter.notes.data.DocumentSession {
        var plainCloses = 0
        var retainingCloses = 0
        override fun close() { plainCloses += 1 }
        override fun closeRetainingPageModels() { retainingCloses += 1 }
        override suspend fun manifest(refresh: Boolean) = error("unused")
        override suspend fun updateDemand(demand: com.lavacrafter.notes.data.DocumentPageDemand) = error("unused")
        override suspend fun removeDemand(ownerId: String) = error("unused")
        override suspend fun loadPagesForAggregate(pageIds: Set<Long>) = error("unused")
        override suspend fun refreshMathWidgets(pageIds: Set<Long>) = error("unused")
        override suspend fun evictUnpinned(): Set<Long> = emptySet()
        override fun pageStates(): Map<Long, com.lavacrafter.notes.data.DocumentPageState> = emptyMap()
        override fun estimatedMaterializedBytes(): Long = 0L
    }

    private fun sourceOpening(session: com.lavacrafter.notes.data.DocumentSession): com.lavacrafter.notes.data.DocumentSource =
        java.lang.reflect.Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(com.lavacrafter.notes.data.DocumentSource::class.java),
        ) { _, method, _ ->
            if (method.name == "openDocumentSession") session else throw UnsupportedOperationException(method.name)
        } as com.lavacrafter.notes.data.DocumentSource

    private fun branch(branchId: String, isActive: Boolean): NoteBranchMeta = NoteBranchMeta(
        branchId = branchId,
        displayName = branchId,
        createdAt = 0L,
        updatedAt = 0L,
        isActive = isActive,
    )
}
