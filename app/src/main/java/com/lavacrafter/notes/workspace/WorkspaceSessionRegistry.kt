// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Runtime state retained by [WorkspaceViewModel], separate from the immutable workspace model.
 * Sessions exist only for documents and pane/document pairs represented by the current state.
 */
internal class WorkspaceSessionRegistry(
    private val maxRetainedBytes: () -> Long = {
        (Runtime.getRuntime().maxMemory() / 8L).coerceIn(32L * 1024L * 1024L, 256L * 1024L * 1024L)
    },
    /**
     * A note's sessions and undo history are gone; its pending asset GC may run (#141 PR6) once
     * `saved` returns, which waits for the canvas writes queued before the unload.
     */
    private val onDocumentUnloaded: (noteId: Long, saved: suspend () -> Unit) -> Unit = { _, _ -> },
) {
    private val documentStates = mutableMapOf<Long, WorkspaceRetainedDocumentState>()
    private val tabStates = mutableMapOf<TabId, WorkspaceRetainedPaneState>()
    private val workspaceStates = mutableMapOf<WorkspaceId, WorkspaceRetainedWorkspaceState>()
    private var accessSequence = 0L
    private var activeDocumentIds: Set<Long> = emptySet()

    fun documentState(noteId: Long): WorkspaceRetainedDocumentState =
        documentStates.getOrPut(noteId) { WorkspaceRetainedDocumentState() }.also { state ->
            accessSequence += 1L
            if (noteId in activeDocumentIds) state.markActive(accessSequence) else state.markIdle(accessSequence)
        }

    fun paneState(key: PaneDocumentKey): WorkspaceRetainedPaneState =
        tabStates.getOrPut(key.tabId) { WorkspaceRetainedPaneState() }

    fun tabRuntime(tabId: TabId): WorkspaceRetainedPaneState =
        tabStates.getOrPut(tabId) { WorkspaceRetainedPaneState() }

    fun workspaceRuntime(workspaceId: WorkspaceId): WorkspaceRetainedWorkspaceState =
        workspaceStates.getOrPut(workspaceId) { WorkspaceRetainedWorkspaceState() }

    fun removeBranch(noteId: Long, branchId: String) {
        documentStates[noteId]?.removeBranch(branchId)
    }

    fun prune(state: WorkspaceState) {
        (documentStates.keys - state.documents.keys).forEach(::unloadPruned)
        documentStates.keys.retainAll(state.documents.keys)
        tabStates.keys.retainAll(state.tabs.keys)
        workspaceStates.keys.retainAll(setOf(state.workspaceId))
    }

    fun prune(managerState: WorkspaceManagerState) {
        val retainedDocumentIds = managerState.workspaces.values.flatMap { it.documents.keys }.toSet()
        (documentStates.keys - retainedDocumentIds).forEach(::unloadPruned)
        documentStates.keys.retainAll(retainedDocumentIds)
        tabStates.keys.retainAll(
            managerState.workspaces.values.flatMap { it.tabs.keys }.toSet()
        )
        workspaceStates.keys.retainAll(managerState.workspaces.keys)
    }

    fun reconcileActivity(managerState: WorkspaceManagerState, scope: CoroutineScope) {
        activeDocumentIds = managerState.activeWorkspaceId
            ?.let(managerState.workspaces::get)
            ?.let { workspace ->
                workspace.panes.values.mapNotNullTo(linkedSetOf()) { pane ->
                    pane.activeTabId?.let(workspace.tabs::get)?.takeIf { it.availability == WorkspaceTabAvailability.Available }?.noteId
                }
            }
            .orEmpty().toSet()
        documentStates.forEach { (noteId, state) ->
            accessSequence += 1L
            if (noteId in activeDocumentIds) state.markActive(accessSequence)
            else state.markIdle(accessSequence)
        }
        if (estimatedRetainedBytes() > maxRetainedBytes()) {
            scope.launch { evictInactive(force = false) }
        }
    }

    suspend fun evictInactive(force: Boolean): List<Long> {
        val evicted = mutableListOf<Long>()
        val candidates = documentStates.entries
            .filter { it.value.status == WorkspaceDocumentSessionStatus.Idle }
            .sortedBy { it.value.lastAccessSequence }
        var retainedBytes = estimatedRetainedBytes()
        for ((noteId, state) in candidates) {
            if (!force && retainedBytes <= maxRetainedBytes()) break
            val before = state.estimatedHeavyweightBytes()
            if (state.evictIfIdle()) {
                // Eviction flushed the journal before unloading.
                onDocumentUnloaded(noteId) {}
                evicted += noteId
                retainedBytes = (retainedBytes - before).coerceAtLeast(0L)
            }
        }
        return evicted
    }

    /**
     * Unlike eviction, closing a tab does not flush first: the canvas may still have queued writes,
     * such as an undo that restored an image. The GC must wait for them, or it deletes that asset.
     */
    private fun unloadPruned(noteId: Long) {
        val state = documentStates[noteId] ?: return
        val saved = state.journalBarrier()
        state.unloadHeavyweightState(retainPageModels = true)
        onDocumentUnloaded(noteId, saved)
    }

    fun estimatedRetainedBytes(): Long = documentStates.values.sumOf(WorkspaceRetainedDocumentState::estimatedHeavyweightBytes)

    fun handleMemoryPressure(level: Int, scope: CoroutineScope) {
        // ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW (10). Apps are not notified of the RUNNING
        // levels since API 34, so there this only runs on UI_HIDDEN (20) and BACKGROUND (40).
        if (level >= 10) {
            scope.launch { evictInactive(force = true) }
        }
    }
}

internal class WorkspaceRetainedWorkspaceState

internal object WorkspaceSessionMemoryPressure {
    private val callbacks = linkedMapOf<Any, (Int) -> Unit>()

    @Synchronized
    fun register(owner: Any, callback: (Int) -> Unit) {
        callbacks[owner] = callback
    }

    @Synchronized
    fun unregister(owner: Any) {
        callbacks.remove(owner)
    }

    fun dispatch(level: Int) {
        val snapshot = synchronized(this) { callbacks.values.toList() }
        snapshot.forEach { it(level) }
    }
}
