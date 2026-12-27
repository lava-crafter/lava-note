// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface WorkspaceDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWorkspace(entity: WorkspaceEntity)

    @Query("SELECT * FROM workspaces WHERE workspaceId = :workspaceId")
    suspend fun getWorkspace(workspaceId: String): WorkspaceEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM workspaces WHERE workspaceId = :workspaceId)")
    suspend fun workspaceExists(workspaceId: String): Boolean

    @Query("SELECT workspaceId FROM workspaces")
    suspend fun getWorkspaceIdsSnapshot(): List<String>

    @Query("SELECT * FROM workspaces ORDER BY updatedAtUtcMillis DESC")
    fun observeWorkspaces(): Flow<List<WorkspaceEntity>>

    @Query("SELECT * FROM workspaces ORDER BY updatedAtUtcMillis DESC")
    suspend fun getWorkspacesSnapshot(): List<WorkspaceEntity>

    @Query("SELECT * FROM workspaces ORDER BY updatedAtUtcMillis DESC LIMIT 1")
    suspend fun getLatestWorkspace(): WorkspaceEntity?

    @Query("DELETE FROM workspaces WHERE workspaceId = :workspaceId")
    suspend fun deleteWorkspace(workspaceId: String)

    @Query("UPDATE workspaces SET foregroundDirty = :dirty WHERE workspaceId = :workspaceId")
    suspend fun setForegroundDirty(workspaceId: String, dirty: Boolean)

    @Query("UPDATE workspaces SET foregroundDirty = :dirty WHERE workspaceId IN (:workspaceIds) AND foregroundDirty != :dirty")
    suspend fun setForegroundDirty(workspaceIds: List<String>, dirty: Boolean)

    @Query("SELECT * FROM workspaces WHERE foregroundDirty = 1 ORDER BY updatedAtUtcMillis DESC LIMIT 1")
    suspend fun getDirtyWorkspace(): WorkspaceEntity?

    @Query("DELETE FROM workspaces WHERE isPinned = 0 AND workspaceId NOT IN (:retainedIds)")
    suspend fun deleteUnpinnedExcept(retainedIds: List<String>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNoteLastSession(entity: NoteLastSessionEntity)

    @Query("SELECT * FROM note_last_sessions WHERE noteId = :noteId")
    suspend fun getNoteLastSession(noteId: Long): NoteLastSessionEntity?

    @Query("SELECT * FROM note_last_sessions ORDER BY noteId")
    suspend fun getNoteLastSessionsSnapshot(): List<NoteLastSessionEntity>

    @Query("DELETE FROM note_last_sessions WHERE noteId = :noteId")
    suspend fun deleteNoteLastSession(noteId: Long)
}
