package com.lavacrafter.notes.workspace

import com.lavacrafter.notes.data.NoteLastSessionEntity
import com.lavacrafter.notes.data.WorkspaceDao
import com.lavacrafter.notes.data.WorkspaceEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class WorkspaceRepository(
    private val dao: WorkspaceDao,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun observeWorkspaceEntities(): Flow<List<WorkspaceEntity>> = dao.observeWorkspaces()

    fun observeAll(): Flow<List<WorkspaceState>> = observeWorkspaceEntities().map { rows ->
        rows.mapNotNull { it.decode() }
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
                val state = entity.decode() ?: return@filter false
                !state.metadata.isPinned && state.tabs.size == 1 && state.panes.size == 1
            }
            .forEach { entity -> dao.deleteWorkspace(entity.workspaceId) }
    }

    suspend fun loadLatest(): WorkspaceState? = dao.getLatestWorkspace()?.decode()

    suspend fun loadAll(): List<WorkspaceState> = dao.getWorkspacesSnapshot().mapNotNull { it.decode() }

    suspend fun load(workspaceId: WorkspaceId): WorkspaceState? = dao.getWorkspace(workspaceId.value)?.decode()

    suspend fun dirtyWorkspace(): WorkspaceState? = dao.getDirtyWorkspace()?.decode()

    suspend fun save(state: WorkspaceState, foregroundDirty: Boolean? = null) {
        val now = clock()
        val metadata = state.metadata
        val previous = dao.getWorkspace(state.workspaceId.value)
        dao.upsertWorkspace(
            WorkspaceEntity(
                workspaceId = state.workspaceId.value,
                name = metadata.name,
                isPinned = metadata.isPinned,
                createdAtUtcMillis = metadata.createdAtUtcMillis,
                updatedAtUtcMillis = now,
                lastActivatedAtUtcMillis = metadata.lastActivatedAtUtcMillis,
                orderKey = state.workspaceOrderKey,
                snapshotBlob = WorkspaceSnapshotCodec.encode(
                    state.copy(metadata = metadata.copy(updatedAtUtcMillis = now))
                ),
                foregroundDirty = foregroundDirty ?: previous?.foregroundDirty ?: false,
            )
        )
        pruneRecent()
    }

    suspend fun setPinned(state: WorkspaceState, pinned: Boolean): WorkspaceState {
        val updated = state.copy(metadata = state.metadata.copy(isPinned = pinned, updatedAtUtcMillis = clock()))
        save(updated)
        return updated
    }

    suspend fun markForegroundDirty(workspaceId: WorkspaceId, dirty: Boolean) {
        dao.setForegroundDirty(workspaceId.value, dirty)
    }

    suspend fun delete(workspaceId: WorkspaceId) {
        dao.deleteWorkspace(workspaceId.value)
    }

    suspend fun saveNoteLastSession(noteId: Long, state: PaneDocumentViewState) {
        dao.upsertNoteLastSession(
            NoteLastSessionEntity(noteId, clock(), WorkspaceSnapshotCodec.encodeTabViewState(state))
        )
    }

    suspend fun loadNoteLastSession(noteId: Long): PaneDocumentViewState? =
        dao.getNoteLastSession(noteId)?.stateBlob?.let(WorkspaceSnapshotCodec::decodeTabViewState)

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
