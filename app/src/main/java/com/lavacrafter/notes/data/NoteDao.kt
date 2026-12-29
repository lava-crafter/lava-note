// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

/**
 * Room access to the note library. App code writes the `folders`, `notes` and `library_settings`
 * tables through [LibraryStore], which records every change; the one exception is the canvas size cache that
 * [com.lavacrafter.notes.canvas.viewport.CanvasViewportController] keeps per note. The write methods
 * here stay public for that and for test fixtures.
 */
@Dao
interface NoteDao {
    @Query("SELECT * FROM notes WHERE folderId = :folderId AND deletedAt IS NULL ORDER BY createdAt DESC")
    fun getNotesInFolder(folderId: Long): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes WHERE deletedAt IS NULL ORDER BY createdAt DESC")
    fun getAllNotes(): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes WHERE folderId IS NULL AND deletedAt IS NULL ORDER BY createdAt DESC")
    fun getRootNotes(): Flow<List<NoteEntity>>

    /**
     * Candidates for the home Recent list in one consistent read: active notes in [openedIds] plus
     * the [createdLimit] newest active notes. Unordered; see `recentNotesInOpenOrder`.
     */
    @Query(
        """
        SELECT * FROM notes WHERE deletedAt IS NULL AND (
            id IN (:openedIds) OR id IN (
                SELECT id FROM notes WHERE deletedAt IS NULL ORDER BY createdAt DESC, id DESC LIMIT :createdLimit
            )
        )
        """
    )
    fun observeRecentCandidates(openedIds: List<Long>, createdLimit: Int): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes WHERE deletedAt IS NOT NULL ORDER BY deletedAt DESC")
    fun getTrashNotes(): Flow<List<NoteEntity>>

    @Query("SELECT * FROM folders WHERE deletedAt IS NULL ORDER BY name ASC")
    fun getAllFolders(): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folders WHERE deletedAt IS NOT NULL ORDER BY name ASC")
    fun getTrashFolders(): Flow<List<FolderEntity>>

    @Query("SELECT * FROM notes WHERE deletedAt IS NOT NULL AND folderId = :folderId ORDER BY deletedAt DESC")
    fun getTrashNotesInFolder(folderId: Long): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes WHERE deletedAt IS NOT NULL AND (folderId IS NULL OR folderId NOT IN (SELECT id FROM folders WHERE deletedAt IS NOT NULL)) ORDER BY deletedAt DESC")
    fun getRootTrashNotes(): Flow<List<NoteEntity>>

    /** Includes active and trashed objects. Used by lifecycle reconciliation, never by library browsing. */
    @Query("SELECT * FROM notes ORDER BY id ASC")
    fun observeAllNoteMetadata(): Flow<List<NoteEntity>>

    @Query("SELECT * FROM folders ORDER BY id ASC")
    suspend fun getAllFoldersSnapshot(): List<FolderEntity>

    @Query("SELECT * FROM folders WHERE id = :id")
    suspend fun getFolderById(id: Long): FolderEntity?

    @Query("SELECT * FROM folders WHERE uuid = :uuid")
    suspend fun getFolderByUuid(uuid: String): FolderEntity?

    @Query("SELECT * FROM folders WHERE id IN (:ids)")
    suspend fun getFoldersByIds(ids: List<Long>): List<FolderEntity>

    @Query("SELECT uuid FROM folders WHERE id = :id")
    suspend fun getFolderUuid(id: Long): String?

    @Query("SELECT * FROM folders WHERE parentId IS NULL AND deletedAt IS NULL AND name = :name ORDER BY id ASC LIMIT 1")
    suspend fun getRootFolderByName(name: String): FolderEntity?

    @Query("SELECT * FROM notes ORDER BY id ASC")
    suspend fun getAllNotesSnapshot(): List<NoteEntity>

    @Query("SELECT * FROM folders WHERE deletedAt IS NOT NULL AND deletedAt <= :cutoff ORDER BY id ASC")
    suspend fun getTrashFoldersDeletedBefore(cutoff: Long): List<FolderEntity>

    @Query("SELECT * FROM notes WHERE deletedAt IS NOT NULL AND deletedAt <= :cutoff ORDER BY id ASC")
    suspend fun getTrashNotesDeletedBefore(cutoff: Long): List<NoteEntity>

    @Query("SELECT * FROM notes WHERE folderId IN (:folderIds) ORDER BY id ASC")
    suspend fun getNotesInFolders(folderIds: List<Long>): List<NoteEntity>

    @Query("SELECT * FROM notes WHERE deletedAt IS NULL AND folderId IN (:folderIds) ORDER BY id ASC")
    suspend fun getActiveNotesInFolders(folderIds: List<Long>): List<NoteEntity>

    /** Never REPLACE: a clash on the unique uuid would silently delete the other folder. */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertFolder(folder: FolderEntity): Long

    @Transaction
    suspend fun ensureRootFolder(name: String): Long {
        return getRootFolderByName(name)?.id
            ?: insertFolder(FolderEntity(name = name))
    }

    @Update
    suspend fun updateFolder(folder: FolderEntity)

    @Query("DELETE FROM folders WHERE id IN (:folderIds)")
    suspend fun deleteFoldersByIds(folderIds: List<Long>)

    /** Never REPLACE: a clash on the unique uuid would silently delete the other note. */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertNote(note: NoteEntity): Long

    @Delete
    suspend fun deleteNote(note: NoteEntity)

    @Query("DELETE FROM notes WHERE id IN (:noteIds)")
    suspend fun deleteNotesByIds(noteIds: List<Long>)

    @Update
    suspend fun updateNote(note: NoteEntity)

    @Query("SELECT * FROM notes WHERE id = :id")
    suspend fun getNoteById(id: Long): NoteEntity?

    @Query("SELECT * FROM notes WHERE uuid = :uuid")
    suspend fun getNoteByUuid(uuid: String): NoteEntity?

    @Query("SELECT uuid FROM notes WHERE id = :id")
    suspend fun getNoteUuid(id: Long): String?

    @Query("SELECT EXISTS(SELECT 1 FROM notes WHERE uuid = :uuid)")
    suspend fun noteUuidExists(uuid: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM folders WHERE uuid = :uuid)")
    suspend fun folderUuidExists(uuid: String): Boolean

    @Query("SELECT * FROM notes WHERE id IN (:ids)")
    suspend fun getNotesByIds(ids: List<Long>): List<NoteEntity>

    @Query("SELECT * FROM library_settings WHERE id = 0")
    suspend fun getLibrarySettings(): LibrarySettingsEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertLibrarySettings(settings: LibrarySettingsEntity)

    @Update
    suspend fun updateLibrarySettings(settings: LibrarySettingsEntity)

    /** Only these columns: the note may be renamed or moved while its canvas is open. */
    @Query("UPDATE notes SET canvasWidth = :width, canvasHeight = :height, canvasPageHeight = :pageHeight WHERE id = :noteId")
    suspend fun updateCanvasSize(noteId: Long, width: Float, height: Float, pageHeight: Float): Int

    @Query("UPDATE notes SET previewPath = :previewPath, previewRevision = previewRevision + 1 WHERE id = :noteId")
    suspend fun publishGeneratedPreview(noteId: Long, previewPath: String): Int

    @Query("UPDATE notes SET previewPath = NULL, previewRevision = previewRevision + 1 WHERE id = :noteId AND previewPath IS NOT NULL")
    suspend fun clearPublishedPreview(noteId: Long): Int
}

suspend fun NoteDao.publishPreview(noteId: Long, result: NotePreviewGenerationResult) {
    when (result) {
        is NotePreviewGenerationResult.Generated -> publishGeneratedPreview(noteId, result.path)
        NotePreviewGenerationResult.Empty -> clearPublishedPreview(noteId)
        is NotePreviewGenerationResult.Failed -> Unit
    }
}
