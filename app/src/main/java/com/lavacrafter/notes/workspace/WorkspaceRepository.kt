// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace

import com.lavacrafter.notes.data.NoteLastSessionEntity
import com.lavacrafter.notes.data.WorkspaceDao
import com.lavacrafter.notes.data.WorkspaceEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class WorkspaceRepository(
    private val dao: WorkspaceDao,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val noteSessionMutex = Mutex()

    /** Marked as on the screen by this process, which has one of these for all its windows. */
    private val markedHere = java.util.concurrent.ConcurrentHashMap.newKeySet<WorkspaceId>()
    fun observeWorkspaceEntities(): Flow<List<WorkspaceEntity>> = dao.observeWorkspaces()

    fun observeAll(): Flow<List<WorkspaceState>> = observeWorkspaceEntities().map { rows ->
        withContext(Dispatchers.Default) { rows.mapNotNull { it.decode() } }
    }

    fun observeSaved(): Flow<List<WorkspaceEntity>> = observeWorkspaceEntities().map { rows ->
        rows.filter { it.isPinned }
    }

    fun observeRecent(): Flow<List<WorkspaceEntity>> = observeWorkspaceEntities().map { rows ->
        rows.filterNot { it.isPinned }.take(MAX_RECENT_WORKSPACES)
    }

    /**
     * Performs the one-time startup cleanup for rows from the former single-tab persistence
     * behavior. Provenance is not stored, so this is deliberately a conservative heuristic:
     * delete only an unpinned, clean row whose snapshot decodes to exactly one tab and one pane.
     * Pinned rows, foreground-dirty recovery rows, multi-tab workspaces, and undecodable rows
     * are preserved. This is persistence cleanup, not catalog or Home filtering.
     */
    suspend fun cleanupLegacySingleTabWorkspaces() {
        dao.getWorkspacesSnapshot()
            .filter { entity ->
                if (entity.isPinned || entity.foregroundDirty) return@filter false
                val state = withContext(Dispatchers.Default) { entity.decode() } ?: return@filter false
                !state.metadata.isPinned && state.tabs.size == 1 && state.panes.size == 1
            }
            .forEach { entity -> dao.deleteWorkspace(entity.workspaceId) }
    }

    suspend fun loadLatest(): WorkspaceState? = withContext(Dispatchers.Default) { dao.getLatestWorkspace()?.decode() }

    suspend fun loadAll(): List<WorkspaceState> = withContext(Dispatchers.Default) {
        dao.getWorkspacesSnapshot().mapNotNull { it.decode() }
    }

    suspend fun load(workspaceId: WorkspaceId): WorkspaceState? = withContext(Dispatchers.Default) {
        dao.getWorkspace(workspaceId.value)?.decode()
    }

    /** Open when the app was interrupted, the last saved first. Not what another window has on the screen now. */
    suspend fun dirtyWorkspaces(): List<WorkspaceState> = withContext(Dispatchers.Default) {
        dao.getDirtyWorkspaces().filterNot { isOnScreen(WorkspaceId(it.workspaceId)) }.mapNotNull { it.decode() }
    }

    /** Whether a window of this process has the workspace on the screen. */
    fun isOnScreen(workspaceId: WorkspaceId): Boolean = workspaceId in markedHere

    /** Before the mark is written, so that no other window takes it for one that an interruption left. */
    private fun noteMark(workspaceIds: Collection<WorkspaceId>, dirty: Boolean) {
        if (dirty) markedHere.addAll(workspaceIds) else markedHere.removeAll(workspaceIds.toSet())
    }

    suspend fun workspaceExists(workspaceId: WorkspaceId): Boolean = dao.workspaceExists(workspaceId.value)

    suspend fun save(state: WorkspaceState, foregroundDirty: Boolean? = null): Set<WorkspaceId> {
        foregroundDirty?.let { noteMark(listOf(state.workspaceId), it) }
        val now = clock()
        val metadata = state.metadata
        val previous = dao.getWorkspace(state.workspaceId.value)
        val snapshotBlob = withContext(Dispatchers.Default) {
            WorkspaceSnapshotCodec.encode(
                state.copy(metadata = metadata.copy(updatedAtUtcMillis = now))
            )
        }
        dao.upsertWorkspace(
            WorkspaceEntity(
                workspaceId = state.workspaceId.value,
                name = metadata.name,
                isPinned = metadata.isPinned,
                createdAtUtcMillis = metadata.createdAtUtcMillis,
                updatedAtUtcMillis = now,
                lastActivatedAtUtcMillis = metadata.lastActivatedAtUtcMillis,
                orderKey = state.workspaceOrderKey,
                snapshotBlob = snapshotBlob,
                foregroundDirty = foregroundDirty ?: previous?.foregroundDirty ?: false,
            )
        )
        pruneRecent()
        return dao.getWorkspaceIdsSnapshot().mapTo(linkedSetOf(), ::WorkspaceId)
    }

    suspend fun setPinned(state: WorkspaceState, pinned: Boolean): WorkspaceState {
        val updated = state.copy(metadata = state.metadata.copy(isPinned = pinned, updatedAtUtcMillis = clock()))
        save(updated)
        return updated
    }

    suspend fun markForegroundDirty(workspaceIds: Collection<WorkspaceId>, dirty: Boolean) {
        noteMark(workspaceIds, dirty)
        dao.setForegroundDirty(workspaceIds.map { it.value }, dirty)
    }

    suspend fun delete(workspaceId: WorkspaceId) {
        noteMark(listOf(workspaceId), false)
        dao.deleteWorkspace(workspaceId.value)
    }

    suspend fun saveNoteLastSession(noteId: Long, state: PaneDocumentViewState) {
        noteSessionMutex.withLock {
            val mathNavigation = loadNoteLastSession(noteId)?.mathNavigation ?: state.mathNavigation
            writeNoteLastSession(noteId, state.copy(mathNavigation = mathNavigation))
        }
    }

    suspend fun saveMathNavigation(noteId: Long, navigation: MathNavigationSnapshot) {
        noteSessionMutex.withLock {
            val existing = loadNoteLastSession(noteId) ?: PaneDocumentViewState()
            writeNoteLastSession(noteId, existing.copy(mathNavigation = MathNavigationSnapshot(
                lastPageId = navigation.lastPageId ?: existing.mathNavigation.lastPageId,
                viewports = existing.mathNavigation.viewports + navigation.viewports,
            )))
        }
    }

    private suspend fun writeNoteLastSession(noteId: Long, state: PaneDocumentViewState) {
        val stateBlob = withContext(Dispatchers.Default) {
            WorkspaceSnapshotCodec.encodeTabViewState(state)
        }
        dao.upsertNoteLastSession(
            NoteLastSessionEntity(noteId, clock(), stateBlob)
        )
    }

    suspend fun loadNoteLastSession(noteId: Long): PaneDocumentViewState? = withContext(Dispatchers.Default) {
        dao.getNoteLastSession(noteId)?.stateBlob?.let(WorkspaceSnapshotCodec::decodeTabViewState)
    }

    private suspend fun pruneRecent() {
        val retained = dao.getWorkspacesSnapshot()
            .filterNot { it.isPinned }
            .take(MAX_RECENT_WORKSPACES)
            .map { it.workspaceId }
        if (retained.isNotEmpty()) dao.deleteUnpinnedExcept(retained)
    }

    private fun WorkspaceEntity.decode(): WorkspaceState? = WorkspaceSnapshotCodec.decode(snapshotBlob)

    private companion object {
        const val MAX_RECENT_WORKSPACES = 10
    }
}
