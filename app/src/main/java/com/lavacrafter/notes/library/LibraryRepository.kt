// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.AppDatabase
import androidx.room.withTransaction
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.NoteFileSnapshots
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import com.lavacrafter.notes.data.PaperStyle
import com.lavacrafter.notes.data.PageBackgroundData
import com.lavacrafter.notes.data.PageBackgroundKind
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.data.PageSizeData
import com.lavacrafter.notes.data.newLibraryUuid
import com.lavacrafter.notes.data.publishPreview
import com.lavacrafter.notes.data.tasks.folderIdentity
import com.lavacrafter.notes.data.tasks.noteIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import com.lavacrafter.notes.references.ObjectIdentity
import com.lavacrafter.notes.references.ObjectKinds
import com.lavacrafter.notes.references.TargetLifecycle
import java.util.UUID

/** Shared note-library operations used by both home and workspace surfaces. */
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
class LibraryRepository(
    private val noteDao: NoteDao,
    private val contentFileStore: NoteContentFileStore,
    private val appPreferences: AppPreferences,
    private val database: AppDatabase,
    private val targetLifecycle: TargetLifecycle,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clearPdfOverviewCache: (Long) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
    private val newBatchId: () -> String = { UUID.randomUUID().toString() },
    /** The app passes [com.lavacrafter.notes.data.NoteContentRepository], so a copy is captured under the source's lock. */
    private val noteFiles: NoteFileSnapshots = NoteFileSnapshots.unguarded(contentFileStore),
) : LibraryPdfImportStore {
    val folders: Flow<List<FolderEntity>> = noteDao.getAllFolders()
    val trashFolders: Flow<List<FolderEntity>> = noteDao.getTrashFolders()
    val allNotes: Flow<List<NoteEntity>> = noteDao.getAllNotes()

    fun notesForSelection(folderId: Long?): Flow<List<NoteEntity>> = when (folderId) {
        null -> noteDao.getAllNotes()
        HOME_FOLDER_ID -> noteDao.getRootNotes()
        RECENT_FOLDER_ID -> recentNotes()
        TRASH_FOLDER_ID -> notesForTrashFolder(null)
        else -> noteDao.getNotesInFolder(folderId)
    }

    /** Recently opened notes first, filled up with recently created ones; see [recentNotesInOpenOrder]. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun recentNotes(): Flow<List<NoteEntity>> = appPreferences.recentOpenedNoteIds
        .distinctUntilChanged()
        .flatMapLatest { ids ->
            // One query, so a trash or rename never shows a mix of old and new rows.
            noteDao.observeRecentCandidates(ids, RECENT_NOTES_LIMIT).map { candidates ->
                recentNotesInOpenOrder(ids, candidates)
            }
        }

    fun notesForTrashFolder(folderId: Long?): Flow<List<NoteEntity>> = if (folderId == null)
        noteDao.getRootTrashNotes() else noteDao.getTrashNotesInFolder(folderId)

    suspend fun addFolder(
        name: String,
        parentId: Long? = null,
        iconName: String = DEFAULT_FOLDER_ICON_NAME,
        iconColor: String = DEFAULT_FOLDER_ICON_COLOR,
    ) {
        val trimmedName = name.trim()
        if (trimmedName.isBlank() || trimmedName.folderNameCodePointCount() > MAX_FOLDER_NAME_CODE_POINTS) return
        database.withTransaction {
            requireActiveDestination(parentId)
            if (folderDepth(parentId) + 1 > MAX_FOLDER_DEPTH) return@withTransaction
            noteDao.insertFolder(
                FolderEntity(
                    name = trimmedName,
                    parentId = parentId,
                    iconName = normalizedFolderIconName(iconName),
                    iconColor = normalizedFolderIconColor(iconColor),
                )
            )
        }
    }

    /** Returns the existing root-level folder with [name], or atomically creates it. */
    suspend fun ensureRootFolder(name: String): Long = database.withTransaction { noteDao.ensureRootFolder(name) }

    suspend fun renameFolder(folderId: Long, name: String) {
        val trimmedName = name.trim()
        if (trimmedName.isBlank() || trimmedName.folderNameCodePointCount() > MAX_FOLDER_NAME_CODE_POINTS) return
        database.withTransaction {
            val folder = noteDao.getFolderById(folderId)?.takeIf { it.deletedAt == null } ?: return@withTransaction
            if (folder.name != trimmedName) noteDao.updateFolder(folder.copy(name = trimmedName))
        }
    }

    suspend fun updateFolderAppearance(
        folderId: Long,
        iconName: String,
        iconColor: String,
    ) {
        database.withTransaction {
            val folder = noteDao.getFolderById(folderId)?.takeIf { it.deletedAt == null } ?: return@withTransaction
            val updatedFolder = folder.copy(
                iconName = normalizedFolderIconName(iconName),
                iconColor = normalizedFolderIconColor(iconColor),
            )
            if (updatedFolder == folder) return@withTransaction
            noteDao.updateFolder(updatedFolder)
        }
    }

    suspend fun moveFolder(folderId: Long, targetParentId: Long?) {
        database.withTransaction {
            // Preserve the existing no-op contract for an already missing picker destination.
            if (targetParentId != null && noteDao.getFolderById(targetParentId) == null) return@withTransaction
            requireActiveDestination(targetParentId)
            val hierarchy = FolderHierarchy(noteDao.getAllFoldersSnapshot().filter { it.deletedAt == null })
            val folder = hierarchy.folder(folderId) ?: return@withTransaction
            if (folder.parentId == targetParentId) return@withTransaction
            if (hierarchy.wouldExceedDepthLimit(folderId, targetParentId, MAX_FOLDER_DEPTH)) return@withTransaction
            noteDao.updateFolder(folder.copy(parentId = targetParentId))
        }
    }

    suspend fun duplicateFolder(folderId: Long): Long? {
        val hierarchy = FolderHierarchy(noteDao.getAllFoldersSnapshot().filter { it.deletedAt == null })
        val sourceFolders = hierarchy.subtree(folderId)
        if (sourceFolders.isEmpty()) return null

        val sourceRoot = sourceFolders.first()
        val sourceFolderIds = sourceFolders.map(FolderEntity::id)
        val sourceNotes = noteDao.getActiveNotesInFolders(sourceFolderIds)
        val targetFolderIdsBySource = linkedMapOf<Long, Long>()
        val createdFolderIds = mutableListOf<Long>()
        val createdNoteIds = mutableListOf<Long>()

        try {
            sourceFolders.forEach { sourceFolder ->
                val targetParentId = if (sourceFolder.id == sourceRoot.id) {
                    sourceRoot.parentId
                } else {
                    targetFolderIdsBySource[sourceFolder.parentId]
                        ?: error("Missing duplicated parent for folder ${sourceFolder.id}")
                }
                val targetFolderId = database.withTransaction {
                    requireActiveDestination(targetParentId)
                    noteDao.insertFolder(
                        sourceFolder.copy(
                            id = 0,
                            name = if (sourceFolder.id == sourceRoot.id) {
                                sourceRoot.name.folderCopyName()
                            } else {
                                sourceFolder.name
                            },
                            parentId = targetParentId,
                            deletedAt = null,
                            deletionBatchId = null,
                            uuid = newLibraryUuid(),
                        )
                    )
                }
                targetFolderIdsBySource[sourceFolder.id] = targetFolderId
                createdFolderIds += targetFolderId
            }

            sourceNotes.forEach { sourceNote ->
                val targetFolderId = sourceNote.folderId?.let(targetFolderIdsBySource::get)
                    ?: error("Missing duplicated folder for note ${sourceNote.id}")
                copyNote(
                    note = sourceNote,
                    targetFolderId = targetFolderId,
                    title = sourceNote.title,
                    onTargetCreated = createdNoteIds::add,
                )
            }

            return targetFolderIdsBySource[sourceRoot.id]
        } catch (cancellation: CancellationException) {
            attachRollbackFailure(
                originalFailure = cancellation,
                createdNoteIds = createdNoteIds,
                createdFolderIds = createdFolderIds,
            )
            throw cancellation
        } catch (failure: Exception) {
            attachRollbackFailure(
                originalFailure = failure,
                createdNoteIds = createdNoteIds,
                createdFolderIds = createdFolderIds,
            )
            throw failure
        }
    }

    suspend fun deleteFolderSubtree(folderId: Long): Set<Long> = database.withTransaction {
        val subtree = FolderHierarchy(noteDao.getAllFoldersSnapshot()).subtree(folderId)
        if (subtree.isEmpty() || subtree.first().deletedAt != null) return@withTransaction emptySet()
        val ids = subtree.map { it.id }.toSet()
        val batch = newBatchId()
        val deletedAt = now()
        subtree.filter { it.deletedAt == null }.forEach {
            noteDao.updateFolder(it.copy(deletedAt = deletedAt, deletionBatchId = batch))
        }
        noteDao.getActiveNotesInFolders(ids.toList()).forEach {
            noteDao.updateNote(it.copy(deletedAt = deletedAt, deletionBatchId = batch))
        }
        ids
    }

    /** Default restoration preserves the original location when valid, otherwise safely falls back to root. */
    suspend fun restoreFolderSubtree(folderId: Long) = restoreFolder(folderId, null, useOriginal = true)
    suspend fun restoreFolderSubtree(folderId: Long, targetParentId: Long?) = restoreFolder(folderId, targetParentId, useOriginal = false)

    private suspend fun restoreFolder(folderId: Long, requestedParentId: Long?, useOriginal: Boolean) = database.withTransaction {
        val hierarchy = FolderHierarchy(noteDao.getAllFoldersSnapshot())
        val root = requireNotNull(hierarchy.folder(folderId)) { "Folder no longer exists" }
        require(root.deletedAt != null) { "Folder is not in Trash" }
        val original = root.parentId?.takeIf { hierarchy.isActiveLocation(it) }
        val parent = if (useOriginal && !hierarchy.wouldExceedDepthLimit(folderId, original, MAX_FOLDER_DEPTH)) original
            else if (useOriginal) null else requestedParentId
        requireActiveDestination(parent)
        require(!hierarchy.wouldExceedDepthLimit(folderId, parent, MAX_FOLDER_DEPTH)) { "Restore destination creates a cycle or exceeds ten folder levels" }
        val restoredFolders = hierarchy.restorableSubtree(folderId)
        val restoredIds = restoredFolders.map { it.id }.toSet()
        val batch = root.deletionBatchId
        noteDao.updateFolder(root.copy(parentId = parent, deletedAt = null, deletionBatchId = null))
        restoredFolders.drop(1).forEach { child ->
            noteDao.updateFolder(child.copy(deletedAt = null, deletionBatchId = null))
        }
        if (batch != null) noteDao.getAllNotesSnapshot().filter { it.folderId in restoredIds && it.deletedAt != null && it.deletionBatchId == batch }.forEach {
            noteDao.updateNote(it.copy(deletedAt = null, deletionBatchId = null))
        }
    }

    suspend fun permanentlyDeleteFolderSubtree(folderId: Long) { purgeFolderSubtree(folderId, expiredBefore = null) }

    /**
     * Removes the folder tree and its notes, returning how many rows went. With [expiredBefore] the tree is re-read and
     * re-checked inside the transaction and left untouched unless every folder and note in it expired by then.
     */
    private suspend fun purgeFolderSubtree(folderId: Long, expiredBefore: Long?, unfinishedCleanup: MutableSet<Long>? = null): Int {
        fun expired(deletedAt: Long?) = deletedAt != null && (expiredBefore == null || deletedAt <= expiredBefore)
        val none = emptyList<Long>() to 0
        val (noteIds, folderCount) = database.withTransaction {
            val hierarchy = FolderHierarchy(noteDao.getAllFoldersSnapshot())
            val subtree = hierarchy.subtree(folderId)
            if (expiredBefore == null) require(subtree.isNotEmpty() && subtree.all { it.deletedAt != null }) { "Folder tree is not in Trash" }
            if (subtree.isEmpty() || !subtree.all { expired(it.deletedAt) }) return@withTransaction none
            // A folder deleted together with its parent is restored with, and therefore purged with, that parent.
            if (expiredBefore != null && hierarchy.sharesTrashBatchWithParent(subtree.first())) return@withTransaction none
            val folderIds = subtree.map { it.id }.toSet()
            val notes = folderIds.chunked(SQL_VARIABLE_BATCH).flatMap { noteDao.getNotesInFolders(it) }
            require(expiredBefore != null || notes.all { it.deletedAt != null }) { "An active note cannot be permanently deleted through Trash" }
            if (!notes.all { expired(it.deletedAt) }) return@withTransaction none
            notes.forEach { targetLifecycle.invalidate(ObjectIdentity(ObjectKinds.NOTE, it.uuid)) }
            subtree.forEach { targetLifecycle.invalidate(ObjectIdentity(ObjectKinds.FOLDER, it.uuid)) }
            notes.forEach { database.workspaceDao().deleteNoteLastSession(it.id) }
            notes.map { it.id }.chunked(SQL_VARIABLE_BATCH).forEach { noteDao.deleteNotesByIds(it) }
            folderIds.chunked(SQL_VARIABLE_BATCH).forEach { noteDao.deleteFoldersByIds(it) }
            notes.map { it.id } to subtree.size
        }
        cleanupAfterPurge(noteIds, unfinishedCleanup)
        return folderCount + noteIds.size
    }

    override suspend fun createNote(title: String, folderId: Long?): Long {
        val config = appPreferences.defaultCanvasConfig.first()
        val paperStyle = PaperStyle.fromStored(appPreferences.gridType.first())
        val width = config.dimensions?.width?.toFloat()
        val height = config.dimensions?.height?.toFloat()
        val noteId = database.withTransaction {
            requireActiveDestination(folderId)
            noteDao.insertNote(
                NoteEntity(
                    title = title,
                    folderId = folderId,
                    canvasWidth = width,
                    canvasHeight = height,
                    canvasPageHeight = height,
                )
            )
        }
        val defaults = NotePageDefaults(
            defaultPageSize = PageSizeData(
                width = width?.takeIf { it > 0f } ?: com.lavacrafter.notes.data.DEFAULT_PAGE_WIDTH_PX,
                height = height?.takeIf { it > 0f } ?: com.lavacrafter.notes.data.DEFAULT_PAGE_HEIGHT_PX,
            ),
            defaultBackground = PageBackgroundData(
                kind = when (paperStyle) {
                    PaperStyle.Blank -> PageBackgroundKind.BLANK
                    PaperStyle.Lined -> PageBackgroundKind.LINED
                    PaperStyle.Grid -> PageBackgroundKind.GRID
                    PaperStyle.Dots -> PageBackgroundKind.DOT
                }
            ),
        )
        try {
            withContext(ioDispatcher) {
                PageMetadataStore(contentFileStore).initializeNote(noteId, defaults)
            }
        } catch (failure: Throwable) {
            withContext(NonCancellable) {
                try {
                    database.withTransaction {
                        invalidateNote(noteId)
                        database.workspaceDao().deleteNoteLastSession(noteId)
                        noteDao.deleteNotesByIds(listOf(noteId))
                    }
                    cleanupCommittedNotes(listOf(noteId))
                } catch (cleanupFailure: Throwable) {
                    failure.addSuppressed(cleanupFailure)
                }
            }
            throw failure
        }
        return noteId
    }

    suspend fun deleteNote(note: NoteEntity) {
        if (note.deletedAt != null) { permanentlyDeleteNote(note.id); return }
        database.withTransaction {
            val current = noteDao.getNoteById(note.id) ?: return@withTransaction
            // A repeated action from a stale active card must never become permanent deletion.
            if (current.deletedAt == null) noteDao.updateNote(current.copy(deletedAt = now(), deletionBatchId = null))
        }
    }

    suspend fun permanentlyDeleteNote(noteId: Long) { purgeNote(noteId, expiredBefore = null) }

    /** Removes a Trash note; with [expiredBefore] it is re-read and skipped inside the transaction unless it still expired by then. */
    private suspend fun purgeNote(noteId: Long, expiredBefore: Long?, unfinishedCleanup: MutableSet<Long>? = null): Int {
        val deleted = database.withTransaction {
            val current = noteDao.getNoteById(noteId) ?: return@withTransaction false
            if (expiredBefore == null) require(current.deletedAt != null) { "Note is not in Trash" }
            else {
                if (current.deletedAt == null || current.deletedAt > expiredBefore) return@withTransaction false
                // A note deleted together with its folder is restored with, and therefore purged with, that folder.
                val folder = current.folderId?.let { noteDao.getFolderById(it) }
                if (current.deletionBatchId != null && folder?.deletedAt != null && folder.deletionBatchId == current.deletionBatchId)
                    return@withTransaction false
            }
            targetLifecycle.invalidate(ObjectIdentity(ObjectKinds.NOTE, current.uuid))
            database.workspaceDao().deleteNoteLastSession(noteId)
            noteDao.deleteNote(current)
            true
        }
        if (deleted) cleanupAfterPurge(listOf(noteId), unfinishedCleanup)
        return if (deleted) 1 else 0
    }

    /**
     * Permanently deletes Trash content deleted at or before [cutoff]. A folder tree is removed only when every
     * folder and note in it has expired; anything younger waits for a later sweep. Every candidate is re-checked inside
     * its own transaction, so one restored and re-trashed after the scan survives. A failing item does not stop the others;
     * the first failure is rethrown once all items were tried. File cleanup that failed after a commit is retried once
     * at the end, and note directories without a note that are older than [cutoff] are removed, so a file failure never
     * leaves orphans behind for good. Returns the number of removed folders and notes.
     */
    suspend fun purgeExpiredTrash(cutoff: Long): Int {
        var purged = 0
        var failure: Exception? = null
        suspend fun attempt(block: suspend () -> Int) {
            try { purged += block() } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) { failure?.addSuppressed(error) ?: run { failure = error } }
        }
        val unfinishedCleanup = linkedSetOf<Long>()
        val trashFolders = noteDao.getTrashFoldersDeletedBefore(cutoff)
        val trashFoldersById = trashFolders.associateBy { it.id }
        // A folder trashed with its trashed parent goes with that parent; skip it without loading the folder table.
        trashFolders.filterNot { folder ->
            folder.deletionBatchId != null && folder.parentId?.let(trashFoldersById::get)?.deletionBatchId == folder.deletionBatchId
        }.forEach { attempt { purgeFolderSubtree(it.id, cutoff, unfinishedCleanup) } }
        noteDao.getTrashNotesDeletedBefore(cutoff).forEach { attempt { purgeNote(it.id, cutoff, unfinishedCleanup) } }
        if (unfinishedCleanup.isNotEmpty()) attempt { cleanupCommittedNotes(unfinishedCleanup.toList()); 0 }
        attempt { sweepOrphanedNoteFiles(cutoff); 0 }
        failure?.let { throw it }
        return purged
    }

    /**
     * Cleans up after rows were committed as deleted. A manual delete reports a file failure so the user can retry it;
     * a sweep has nobody to report to, so it collects the notes in [unfinishedCleanup] and retries them itself.
     */
    private suspend fun cleanupAfterPurge(noteIds: List<Long>, unfinishedCleanup: MutableSet<Long>?) {
        try { cleanupCommittedNotes(noteIds) } catch (failure: LibraryCleanupFailure) {
            if (unfinishedCleanup == null) throw failure
            unfinishedCleanup += failure.failuresByNoteId.keys
        }
    }

    /**
     * Removes note directories that no note row owns any more, which is what a failed post-commit file cleanup leaves.
     * Only directories untouched since [cutoff] qualify, so files an import or restore is still writing are never taken.
     */
    private suspend fun sweepOrphanedNoteFiles(cutoff: Long) {
        val stale = withContext(ioDispatcher) {
            contentFileStore.noteDirectoryIds().filter { contentFileStore.lastModifiedUnder(it) <= cutoff }
        }
        val orphans = stale.filter { noteDao.getNoteById(it) == null }
        if (orphans.isNotEmpty()) cleanupCommittedNotes(orphans)
    }

    /** Removes a note created by an unfinished coordinator operation; it never enters Trash. */
    override suspend fun discardCreatedNote(noteId: Long) = withContext(NonCancellable) {
        database.withTransaction {
            invalidateNote(noteId)
            database.workspaceDao().deleteNoteLastSession(noteId)
            noteDao.deleteNotesByIds(listOf(noteId))
        }
        cleanupCommittedNotes(listOf(noteId))
    }

    override suspend fun publishPreview(noteId: Long, result: NotePreviewGenerationResult) {
        noteDao.publishPreview(noteId, result)
    }

    suspend fun restoreNote(note: NoteEntity) = restoreNoteAt(note.id, null, useOriginal = true)
    suspend fun restoreNote(note: NoteEntity, targetFolderId: Long?) = restoreNoteAt(note.id, targetFolderId, useOriginal = false)

    private suspend fun restoreNoteAt(noteId: Long, requestedFolderId: Long?, useOriginal: Boolean) = database.withTransaction {
        val current = requireNotNull(noteDao.getNoteById(noteId)) { "Note no longer exists" }
        require(current.deletedAt != null) { "Note is not in Trash" }
        val target = if (useOriginal) current.folderId?.takeIf { FolderHierarchy(noteDao.getAllFoldersSnapshot()).isActiveLocation(it) }
            else requestedFolderId
        requireActiveDestination(target)
        noteDao.updateNote(current.copy(folderId = target, deletedAt = null, deletionBatchId = null))
    }

    suspend fun renameNote(note: NoteEntity, title: String) {
        val trimmedTitle = title.trim()
        if (trimmedTitle.isBlank()) return
        database.withTransaction {
            val current = noteDao.getNoteById(note.id)?.takeIf { it.deletedAt == null } ?: return@withTransaction
            noteDao.updateNote(current.copy(title = trimmedTitle))
        }
    }

    suspend fun duplicateNote(note: NoteEntity) {
        copyNote(note, targetFolderId = note.folderId, title = "${note.title} (Copy)")
    }

    suspend fun moveNote(note: NoteEntity, targetFolderId: Long?) {
        database.withTransaction {
            requireActiveDestination(targetFolderId)
            val current = requireNotNull(noteDao.getNoteById(note.id)) { "Note no longer exists" }
            require(current.deletedAt == null) { "Restore the note before moving it" }
            noteDao.updateNote(current.copy(folderId = targetFolderId))
        }
    }

    suspend fun moveNote(noteId: Long, targetFolderId: Long?): Boolean {
        val note = noteDao.getNoteById(noteId) ?: return false
        moveNote(note, targetFolderId)
        return true
    }

    suspend fun moveNotes(noteIds: Set<Long>, targetFolderId: Long?): Int = database.withTransaction {
        if (targetFolderId != null && !FolderHierarchy(noteDao.getAllFoldersSnapshot()).isActiveLocation(targetFolderId)) {
            throw NoteBatchException(NoteBatchFailure.DESTINATION_UNAVAILABLE)
        }
        val current = activeBatchNotes(noteIds)
        current.forEach { noteDao.updateNote(it.copy(folderId = targetFolderId)) }
        current.size
    }

    suspend fun trashNotes(noteIds: Set<Long>): Int = database.withTransaction {
        val current = activeBatchNotes(noteIds)
        val timestamp = now()
        current.forEach { noteDao.updateNote(it.copy(deletedAt = timestamp, deletionBatchId = null)) }
        current.size
    }

    /** Same per-note rule as [moveNote]: a note with a broken folder chain must stay movable so it can be repaired. */
    private suspend fun activeBatchNotes(noteIds: Set<Long>): List<NoteEntity> {
        require(noteIds.isNotEmpty()) { "Select at least one note" }
        return noteIds.map { id ->
            noteDao.getNoteById(id)?.takeIf { it.deletedAt == null }
                ?: throw NoteBatchException(NoteBatchFailure.NOTE_UNAVAILABLE)
        }
    }

    suspend fun copyNoteToFolder(note: NoteEntity, targetFolderId: Long?) {
        copyNote(note, targetFolderId = targetFolderId, title = note.title)
    }

    suspend fun noteTitle(noteId: Long): String? = noteDao.getNoteById(noteId)?.title

    /** The identity task references use for the note with local ID [noteId], or null when there is no such note. */
    suspend fun noteIdentity(noteId: Long): ObjectIdentity? = noteDao.noteIdentity(noteId)

    /** Invalidates references to the note before its row goes; call inside the deleting transaction. */
    private suspend fun invalidateNote(noteId: Long) {
        noteDao.noteIdentity(noteId)?.let { targetLifecycle.invalidate(it) }
    }

    private suspend fun copyNote(
        note: NoteEntity,
        targetFolderId: Long?,
        title: String,
        onTargetCreated: (Long) -> Unit = {},
    ): Long {
        val draftNote = note.copy(
            id = 0,
            // A copy is a different note: sharing the identity would also fail the unique index.
            uuid = newLibraryUuid(),
            title = title,
            folderId = targetFolderId,
            createdAt = System.currentTimeMillis(),
            deletedAt = null,
            deletionBatchId = null,
            previewPath = null,
            canvasWidth = note.canvasWidth,
            canvasHeight = note.canvasHeight,
            canvasPageHeight = note.canvasPageHeight ?: note.canvasHeight,
        )
        val newId = database.withTransaction {
            requireActiveDestination(targetFolderId)
            require(noteDao.getNoteById(note.id)?.deletedAt == null && noteDao.getNoteById(note.id) != null) { "Source note is unavailable" }
            noteDao.insertNote(draftNote)
        }
        try {
            onTargetCreated(newId)
            val previewPath = withContext(ioDispatcher) {
                noteFiles.copyNoteFiles(note.id, newId)
                contentFileStore.previewFile(newId).takeIf { it.exists() }?.absolutePath
            }
            database.withTransaction {
                val insertedNote = requireNotNull(noteDao.getNoteById(newId)) {
                    "Inserted note $newId disappeared before its copy completed."
                }
                noteDao.updateNote(insertedNote.copy(previewPath = previewPath))
            }
            return newId
        } catch (cancellation: CancellationException) {
            attachRollbackFailure(cancellation, listOf(newId), emptyList())
            throw cancellation
        } catch (failure: Exception) {
            attachRollbackFailure(failure, listOf(newId), emptyList())
            throw failure
        }
    }

    private suspend fun attachRollbackFailure(
        originalFailure: Throwable,
        createdNoteIds: List<Long>,
        createdFolderIds: List<Long>,
    ) {
        runCatching {
            rollbackCopiedLibraryItems(createdNoteIds, createdFolderIds)
        }.exceptionOrNull()?.let(originalFailure::addSuppressed)
    }

    private suspend fun rollbackCopiedLibraryItems(
        createdNoteIds: List<Long>,
        createdFolderIds: List<Long>,
    ) = withContext(NonCancellable) {
        var cleanupFailure: Throwable? = null

        fun recordFailure(failure: Throwable) {
            cleanupFailure?.addSuppressed(failure) ?: run { cleanupFailure = failure }
        }

        suspend fun attempt(block: suspend () -> Unit) {
            try {
                block()
            } catch (failure: Exception) {
                recordFailure(failure)
            }
        }

        attempt {
            database.withTransaction {
                createdNoteIds.forEach {
                    invalidateNote(it)
                    database.workspaceDao().deleteNoteLastSession(it)
                }
                createdFolderIds.forEach { id -> noteDao.folderIdentity(id)?.let { targetLifecycle.invalidate(it) } }
                if (createdNoteIds.isNotEmpty()) noteDao.deleteNotesByIds(createdNoteIds)
                if (createdFolderIds.isNotEmpty()) noteDao.deleteFoldersByIds(createdFolderIds.asReversed())
            }
        }
        attempt { cleanupCommittedNotes(createdNoteIds.asReversed()) }

        cleanupFailure?.let { throw it }
    }

    private fun String.folderCopyName(): String {
        val suffix = " (Copy)"
        val availableCodePoints = MAX_FOLDER_NAME_CODE_POINTS - suffix.codePointCount(0, suffix.length)
        val sourceCodePoints = codePointCount(0, length)
        val prefix = if (sourceCodePoints <= availableCodePoints) {
            this
        } else {
            substring(0, offsetByCodePoints(0, availableCodePoints)).trimEnd()
        }
        return prefix + suffix
    }

    private suspend fun folderDepth(parentId: Long?): Int {
        var current = parentId
        var depth = 0
        val visited = hashSetOf<Long>()
        while (current != null && visited.add(current)) {
            depth += 1
            current = noteDao.getFolderById(current)?.parentId
            if (depth >= MAX_FOLDER_DEPTH) break
        }
        return depth
    }

    private suspend fun requireActiveDestination(folderId: Long?) {
        if (folderId == null) return
        require(FolderHierarchy(noteDao.getAllFoldersSnapshot()).isActiveLocation(folderId)) {
            "Destination folder is missing, in Trash, cyclic, or exceeds ten levels"
        }
    }

    /** Metadata and references are already committed. Every cleanup is attempted; failures are explicitly retryable. */
    suspend fun cleanupCommittedNotes(noteIds: List<Long>) = withContext(NonCancellable + ioDispatcher) {
        val failures = linkedMapOf<Long, Throwable>()
        noteIds.distinct().forEach { id ->
            // Guard retries against any subsequently restored/imported identity.
            if (noteDao.getNoteById(id) != null) return@forEach
            var failure: Throwable? = null
            try { contentFileStore.deleteNoteFiles(id) } catch (error: Exception) { failure = error }
            try { clearPdfOverviewCache(id) } catch (error: Exception) { failure?.addSuppressed(error) ?: run { failure = error } }
            failure?.let { failures[id] = it }
        }
        if (failures.isNotEmpty()) throw LibraryCleanupFailure(failures)
    }

}

/** Android before API 30 allows at most 999 bound variables per statement; stay well below it. */
private const val SQL_VARIABLE_BATCH = 500

class LibraryCleanupFailure(val failuresByNoteId: Map<Long, Throwable>) : java.io.IOException(
    "Deletion committed, but file/cache cleanup failed for notes ${failuresByNoteId.keys.joinToString()}. Retry cleanup.",
    failuresByNoteId.values.firstOrNull(),
)

enum class NoteBatchFailure { DESTINATION_UNAVAILABLE, NOTE_UNAVAILABLE, GENERIC }

class NoteBatchException(val failure: NoteBatchFailure) : IllegalStateException(failure.name)
