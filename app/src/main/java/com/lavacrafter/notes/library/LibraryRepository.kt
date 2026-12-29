// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import android.util.Log
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.LibraryTransaction
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.data.NoteDirAdoption
import com.lavacrafter.notes.data.NoteDirStaging
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.NoteFileSnapshots
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import com.lavacrafter.notes.data.DEFAULT_LINE_SPACING_PX
import com.lavacrafter.notes.data.DEFAULT_PAGE_HEIGHT_PX
import com.lavacrafter.notes.data.DEFAULT_PAGE_WIDTH_PX
import com.lavacrafter.notes.data.LINE_SPACING_PARAM
import com.lavacrafter.notes.data.lineSpacingPx
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.data.PaperStyle
import com.lavacrafter.notes.data.PageBackgroundData
import com.lavacrafter.notes.data.PageBackgroundKind
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.data.PageSizeData
import com.lavacrafter.notes.data.StagedNoteDir
import com.lavacrafter.notes.data.newLibraryUuid
import com.lavacrafter.notes.data.withNoteDirAdoption
import com.lavacrafter.notes.data.tasks.folderIdentity
import com.lavacrafter.notes.data.tasks.noteIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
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
    /** Every library write goes through it, so it sees each change. */
    private val library = database.libraryStore
    val folders: Flow<List<FolderEntity>> = noteDao.getAllFolders()
    val trashFolders: Flow<List<FolderEntity>> = noteDao.getTrashFolders()
    val allNotes: Flow<List<NoteEntity>> = noteDao.getAllNotes()
    /** Every note in Trash, also those in its folders, latest deleted first. */
    val trashNotes: Flow<List<NoteEntity>> = noteDao.getTrashNotes()

    fun notesForSelection(folderId: Long?): Flow<List<NoteEntity>> = when (folderId) {
        null -> noteDao.getAllNotes()
        HOME_FOLDER_ID -> noteDao.getRootNotes()
        RECENT_FOLDER_ID -> recentNotes()
        TRASH_FOLDER_ID -> notesForTrashFolder(null)
        else -> noteDao.getNotesInFolder(folderId)
    }

    /** The active notes among [ids]. */
    fun notesWithIds(ids: Set<Long>): Flow<List<NoteEntity>> =
        if (ids.isEmpty()) flowOf(emptyList()) else noteDao.observeRecentCandidates(ids.toList(), createdLimit = 0)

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
        /** Null takes that of the parent. */
        iconName: String? = null,
        iconColor: String? = null,
    ): FolderAddResult {
        val trimmedName = name.trim()
        if (!trimmedName.isValidFolderName()) return FolderAddResult.InvalidName
        return library.transaction { tx ->
            requireActiveDestination(parentId)
            if (folderDepth(parentId) + 1 > MAX_FOLDER_DEPTH) return@transaction FolderAddResult.TooDeep
            val parent = parentId?.let { noteDao.getFolderById(it) }
            val id = tx.insertFolder(
                FolderEntity(
                    name = trimmedName,
                    parentId = parentId,
                    iconName = normalizedFolderIconName(iconName ?: parent?.iconName ?: DEFAULT_FOLDER_ICON_NAME),
                    iconColor = normalizedFolderIconColor(iconColor ?: parent?.iconColor ?: DEFAULT_FOLDER_ICON_COLOR),
                )
            )
            FolderAddResult.Added(id)
        }
    }

    /** Returns the existing root-level folder with [name], or atomically creates it. */
    suspend fun ensureRootFolder(name: String): Long = library.transaction { it.ensureRootFolder(name) }

    /** Name, icon and colour in one step; null leaves one as it is. A name that is blank or too long changes nothing. */
    suspend fun editFolder(folderId: Long, name: String? = null, iconName: String? = null, iconColor: String? = null) {
        val trimmedName = name?.trim()
        if (trimmedName != null && !trimmedName.isValidFolderName()) return
        library.transaction { tx ->
            val folder = noteDao.getFolderById(folderId)?.takeIf { it.deletedAt == null } ?: return@transaction
            val edited = folder.copy(
                name = trimmedName ?: folder.name,
                iconName = iconName?.let(::normalizedFolderIconName) ?: folder.iconName,
                iconColor = iconColor?.let(::normalizedFolderIconColor) ?: folder.iconColor,
            )
            if (edited != folder) tx.updateFolder(edited)
        }
    }

    suspend fun moveFolder(folderId: Long, targetParentId: Long?): FolderMoveResult = library.transaction { tx ->
        // Preserve the existing no-op contract for an already missing picker destination.
        if (targetParentId != null && noteDao.getFolderById(targetParentId) == null) return@transaction FolderMoveResult.Unchanged
        requireActiveDestination(targetParentId)
        val hierarchy = FolderHierarchy(noteDao.getAllFoldersSnapshot().filter { it.deletedAt == null })
        val folder = hierarchy.folder(folderId) ?: return@transaction FolderMoveResult.Unchanged
        if (folder.parentId == targetParentId) return@transaction FolderMoveResult.Unchanged
        if (hierarchy.wouldExceedDepthLimit(folderId, targetParentId, MAX_FOLDER_DEPTH)) return@transaction FolderMoveResult.NotAllowed
        tx.updateFolder(folder.copy(parentId = targetParentId))
        FolderMoveResult.Moved(LibraryUndo.FolderMoved(folderId, from = folder.parentId, to = targetParentId))
    }

    /**
     * Takes back a move or a move to Trash. What has changed since stays as it is; what came from a
     * folder that is gone goes to the top level. Returns how many notes or folders went back.
     */
    suspend fun undo(undo: LibraryUndo): Int = library.transaction { tx ->
        val hierarchy = FolderHierarchy(noteDao.getAllFoldersSnapshot())
        when (undo) {
            is LibraryUndo.NotesMoved -> undo.from.count { (noteId, from) ->
                val note = noteDao.getNoteById(noteId)
                if (note == null || note.deletedAt != null || note.folderId != undo.to) return@count false
                tx.updateNote(note.copy(folderId = from?.takeIf { hierarchy.isActiveLocation(it) }))
                true
            }
            is LibraryUndo.NotesTrashed -> undo.noteIds.count { noteId ->
                val note = noteDao.getNoteById(noteId)
                if (note == null || note.deletedAt != undo.deletedAt || note.deletionBatchId != null) return@count false
                tx.updateNote(note.copy(folderId = note.folderId?.takeIf { hierarchy.isActiveLocation(it) }, deletedAt = null))
                true
            }
            is LibraryUndo.FolderMoved -> {
                val folder = hierarchy.folder(undo.folderId)
                val from = undo.from?.takeIf { hierarchy.isActiveLocation(it) }
                if (folder == null || folder.deletedAt != null || folder.parentId != undo.to || folder.parentId == from) return@transaction 0
                // The folder it came from may have been moved, even into this one.
                // As in moveFolder, folders in Trash do not count.
                val active = FolderHierarchy(noteDao.getAllFoldersSnapshot().filter { it.deletedAt == null })
                if (active.wouldExceedDepthLimit(undo.folderId, from, MAX_FOLDER_DEPTH)) return@transaction 0
                tx.updateFolder(folder.copy(parentId = from))
                1
            }
            is LibraryUndo.FolderTrashed -> {
                val folder = hierarchy.folder(undo.folderId)
                if (folder?.deletedAt == null || folder.deletionBatchId != undo.batchId) return@transaction 0
                restoreFolderSubtree(undo.folderId)
                1
            }
        }
    }

    /**
     * Copies the folder with its subfolders and active notes. Every note is copied to a staging
     * directory first; then one transaction inserts all folders and notes and puts the copies in
     * place, so a crash leaves either the whole copy or nothing of it.
     */
    suspend fun duplicateFolder(folderId: Long): Long? {
        val hierarchy = FolderHierarchy(noteDao.getAllFoldersSnapshot().filter { it.deletedAt == null })
        val sourceFolders = hierarchy.subtree(folderId)
        if (sourceFolders.isEmpty()) return null

        val sourceRoot = sourceFolders.first()
        val sourceFolderIds = sourceFolders.map(FolderEntity::id)
        val sourceNotes = noteDao.getActiveNotesInFolders(sourceFolderIds)
        val staged = mutableListOf<Pair<NoteEntity, StagedNoteDir>>()
        try {
            sourceNotes.forEach { staged += it to stageNoteCopy(it.id) }
            return database.withNoteDirAdoption(contentFileStore) { tx, adoption ->
                val targetFolderIdsBySource = linkedMapOf<Long, Long>()
                sourceFolders.forEach { sourceFolder ->
                    val targetParentId = if (sourceFolder.id == sourceRoot.id) {
                        sourceRoot.parentId
                    } else {
                        targetFolderIdsBySource[sourceFolder.parentId]
                            ?: error("Missing duplicated parent for folder ${sourceFolder.id}")
                    }
                    requireActiveDestination(targetParentId)
                    targetFolderIdsBySource[sourceFolder.id] = tx.insertFolder(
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
                            // The sync marks stay: next to the original, each copy then syncs exactly when its original does.
                            modifiedAt = null,
                        )
                    )
                }
                staged.forEach { (sourceNote, stagedNote) ->
                    val targetFolderId = sourceNote.folderId?.let(targetFolderIdsBySource::get)
                        ?: error("Missing duplicated folder for note ${sourceNote.id}")
                    insertNoteCopy(tx, sourceNote, stagedNote, targetFolderId, sourceNote.title, adoption)
                }
                targetFolderIdsBySource[sourceRoot.id]
            }
        } finally {
            closeStaged(staged.map { it.second })
        }
    }

    suspend fun deleteFolderSubtree(folderId: Long): Set<Long> = trashFolder(folderId)?.folderIds.orEmpty()

    /** Moves the folder with all it holds to Trash. Null when it is gone or there already. */
    suspend fun trashFolder(folderId: Long): TrashedFolder? = library.transaction { tx ->
        val subtree = FolderHierarchy(noteDao.getAllFoldersSnapshot()).subtree(folderId)
        if (subtree.isEmpty() || subtree.first().deletedAt != null) return@transaction null
        val ids = subtree.map { it.id }.toSet()
        val batch = newBatchId()
        val deletedAt = now()
        subtree.filter { it.deletedAt == null }.forEach {
            tx.updateFolder(it.copy(deletedAt = deletedAt, deletionBatchId = batch))
        }
        noteDao.getActiveNotesInFolders(ids.toList()).forEach {
            tx.updateNote(it.copy(deletedAt = deletedAt, deletionBatchId = batch))
        }
        TrashedFolder(ids, LibraryUndo.FolderTrashed(folderId, batch))
    }

    /** Default restoration preserves the original location when valid, otherwise safely falls back to root. */
    /** Restores to the folder it was in, or the top level when that is gone or too deep; returns where, null being the top level. */
    suspend fun restoreFolderSubtree(folderId: Long): Long? = restoreFolder(folderId, null, useOriginal = true)
    suspend fun restoreFolderSubtree(folderId: Long, targetParentId: Long?): Long? = restoreFolder(folderId, targetParentId, useOriginal = false)

    private suspend fun restoreFolder(folderId: Long, requestedParentId: Long?, useOriginal: Boolean) = library.transaction { tx ->
        val hierarchy = FolderHierarchy(noteDao.getAllFoldersSnapshot())
        val root = requireNotNull(hierarchy.folder(folderId)) { "Folder no longer exists" }
        require(root.deletedAt != null) { "Folder is not in Trash" }
        val original = root.parentId?.takeIf { hierarchy.isActiveLocation(it) }
        val restoredFolders = hierarchy.restorableSubtree(folderId)
        val restoredIds = restoredFolders.map { it.id }.toSet()
        // What stays in Trash does not count towards the depth.
        val afterwards = FolderHierarchy(noteDao.getAllFoldersSnapshot().filter { it.deletedAt == null || it.id in restoredIds })
        val parent = if (useOriginal && !afterwards.wouldExceedDepthLimit(folderId, original, MAX_FOLDER_DEPTH)) original
            else if (useOriginal) null else requestedParentId
        requireActiveDestination(parent)
        require(!afterwards.wouldExceedDepthLimit(folderId, parent, MAX_FOLDER_DEPTH)) { "Restore destination creates a cycle or exceeds ten folder levels" }
        val batch = root.deletionBatchId
        tx.updateFolder(root.copy(parentId = parent, deletedAt = null, deletionBatchId = null))
        restoredFolders.drop(1).forEach { child ->
            tx.updateFolder(child.copy(deletedAt = null, deletionBatchId = null))
        }
        if (batch != null) noteDao.getAllNotesSnapshot().filter { it.folderId in restoredIds && it.deletedAt != null && it.deletionBatchId == batch }.forEach {
            tx.updateNote(it.copy(deletedAt = null, deletionBatchId = null))
        }
        parent
    }

    suspend fun permanentlyDeleteFolderSubtree(folderId: Long) { purgeFolderSubtree(folderId, expiredBefore = null) }

    /**
     * Removes the folder tree and its notes, returning how many rows went. With [expiredBefore] the tree is re-read and
     * re-checked inside the transaction and left untouched unless every folder and note in it expired by then.
     */
    private suspend fun purgeFolderSubtree(folderId: Long, expiredBefore: Long?, unfinishedCleanup: MutableSet<Long>? = null): Int {
        fun expired(deletedAt: Long?) = deletedAt != null && (expiredBefore == null || deletedAt <= expiredBefore)
        val none = emptyList<Long>() to 0
        val (noteIds, folderCount) = library.transaction { tx ->
            val hierarchy = FolderHierarchy(noteDao.getAllFoldersSnapshot())
            val subtree = hierarchy.subtree(folderId)
            if (expiredBefore == null) require(subtree.isNotEmpty() && subtree.all { it.deletedAt != null }) { "Folder tree is not in Trash" }
            if (subtree.isEmpty() || !subtree.all { expired(it.deletedAt) }) return@transaction none
            // A folder deleted together with its parent is restored with, and therefore purged with, that parent.
            if (expiredBefore != null && hierarchy.sharesTrashBatchWithParent(subtree.first())) return@transaction none
            val folderIds = subtree.map { it.id }.toSet()
            val notes = folderIds.chunked(SQL_VARIABLE_BATCH).flatMap { noteDao.getNotesInFolders(it) }
            require(expiredBefore != null || notes.all { it.deletedAt != null }) { "An active note cannot be permanently deleted through Trash" }
            if (!notes.all { expired(it.deletedAt) }) return@transaction none
            targetLifecycle.invalidateAll(notes.map { ObjectIdentity(ObjectKinds.NOTE, it.uuid) })
            subtree.forEach { targetLifecycle.invalidate(ObjectIdentity(ObjectKinds.FOLDER, it.uuid)) }
            notes.forEach { database.workspaceDao().deleteNoteLastSession(it.id) }
            notes.map { it.id }.chunked(SQL_VARIABLE_BATCH).forEach { tx.deleteNotes(it) }
            folderIds.chunked(SQL_VARIABLE_BATCH).forEach { tx.deleteFolders(it) }
            notes.map { it.id } to subtree.size
        }
        cleanupAfterPurge(noteIds, unfinishedCleanup)
        return folderCount + noteIds.size
    }

    /** The paper that the settings give a new note. */
    val defaultPaper: Flow<NotePageDefaults> =
        combine(appPreferences.defaultCanvasConfig, appPreferences.gridType, appPreferences.lineSpacingPx) { config, gridType, spacing ->
            NotePageDefaults(
                defaultPageSize = PageSizeData(
                    width = config.dimensions?.width?.toFloat()?.takeIf { it > 0f } ?: DEFAULT_PAGE_WIDTH_PX,
                    height = config.dimensions?.height?.toFloat()?.takeIf { it > 0f } ?: DEFAULT_PAGE_HEIGHT_PX,
                ),
                defaultBackground = PageBackgroundData(
                    kind = when (PaperStyle.fromStored(gridType)) {
                        PaperStyle.Blank -> PageBackgroundKind.BLANK
                        PaperStyle.Lined -> PageBackgroundKind.LINED
                        PaperStyle.Grid -> PageBackgroundKind.GRID
                        PaperStyle.Dots -> PageBackgroundKind.DOT
                    },
                    // Only when it is not the usual one, so that most notes stay as they always were.
                    params = if (spacing == DEFAULT_LINE_SPACING_PX) emptyMap() else mapOf(LINE_SPACING_PARAM to spacing.toString()),
                ),
            )
        }

    val defaultCanvasConfig: Flow<CanvasConfig> = appPreferences.defaultCanvasConfig

    /** Makes [paper], of a size with a name or on an infinite canvas, the paper of later notes. */
    suspend fun setDefaultPaper(paper: NotePageDefaults, config: CanvasConfig) = appPreferences.setDefaultPaper(
        style = when (paper.defaultBackground.kind) {
            PageBackgroundKind.LINED -> PaperStyle.Lined
            PageBackgroundKind.GRID -> PaperStyle.Grid
            PageBackgroundKind.DOT -> PaperStyle.Dots
            else -> PaperStyle.Blank
        },
        config = config,
        spacing = paper.defaultBackground.lineSpacingPx(),
    )

    override suspend fun createNote(title: String, folderId: Long?): Long {
        val dimensions = appPreferences.defaultCanvasConfig.first().dimensions
        return createNote(title, folderId, defaultPaper.first(), dimensions?.width?.toFloat(), dimensions?.height?.toFloat())
    }

    /** [infinite]: the canvas has no bounds, as in the settings; [paper] is then that of its pages. */
    suspend fun createNote(title: String, folderId: Long?, paper: NotePageDefaults, infinite: Boolean = false): Long =
        createNote(title, folderId, paper, paper.defaultPageSize.width.takeUnless { infinite }, paper.defaultPageSize.height.takeUnless { infinite })

    /** [width] and [height] are null for the unbounded canvas of the settings. */
    private suspend fun createNote(title: String, folderId: Long?, defaults: NotePageDefaults, width: Float?, height: Float?): Long {
        val noteId = library.transaction { tx ->
            requireActiveDestination(folderId)
            tx.insertNote(
                NoteEntity(
                    title = title,
                    folderId = folderId,
                    canvasWidth = width,
                    canvasHeight = height,
                    canvasPageHeight = height,
                )
            ).also { NoteDirAdoption(contentFileStore).claim(it) }
        }
        try {
            withContext(ioDispatcher) {
                PageMetadataStore(contentFileStore).initializeNote(noteId, defaults)
            }
        } catch (failure: Throwable) {
            withContext(NonCancellable) {
                try {
                    library.transaction { tx ->
                        invalidateNote(noteId)
                        database.workspaceDao().deleteNoteLastSession(noteId)
                        tx.deleteNotes(listOf(noteId))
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

    /** Moves an active note to Trash, which can be undone, and deletes one from Trash for good, which returns null. */
    suspend fun deleteNote(note: NoteEntity): LibraryUndo.NotesTrashed? {
        if (note.deletedAt != null) { permanentlyDeleteNote(note.id); return null }
        return library.transaction { tx ->
            // A repeated action from a stale active card must never become permanent deletion.
            val current = noteDao.getNoteById(note.id)?.takeIf { it.deletedAt == null } ?: return@transaction null
            val deletedAt = now()
            tx.updateNote(current.copy(deletedAt = deletedAt, deletionBatchId = null))
            LibraryUndo.NotesTrashed(setOf(note.id), deletedAt)
        }
    }

    suspend fun permanentlyDeleteNote(noteId: Long) { purgeNote(noteId, expiredBefore = null) }

    /** Removes a Trash note; with [expiredBefore] it is re-read and skipped inside the transaction unless it still expired by then. */
    private suspend fun purgeNote(noteId: Long, expiredBefore: Long?, unfinishedCleanup: MutableSet<Long>? = null): Int {
        val deleted = library.transaction { tx ->
            val current = noteDao.getNoteById(noteId) ?: return@transaction false
            if (expiredBefore == null) require(current.deletedAt != null) { "Note is not in Trash" }
            else {
                if (current.deletedAt == null || current.deletedAt > expiredBefore) return@transaction false
                // A note deleted together with its folder is restored with, and therefore purged with, that folder.
                val folder = current.folderId?.let { noteDao.getFolderById(it) }
                if (current.deletionBatchId != null && folder?.deletedAt != null && folder.deletionBatchId == current.deletionBatchId)
                    return@transaction false
            }
            targetLifecycle.invalidate(ObjectIdentity(ObjectKinds.NOTE, current.uuid))
            database.workspaceDao().deleteNoteLastSession(noteId)
            tx.deleteNotes(listOf(current.id))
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
        attempt { sweepMovedAsideNoteDirs(cutoff); 0 }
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

    /**
     * Removes the directories moved aside when a new note found files at its directory
     * ([NoteDirAdoption.claim]), once they are older than [cutoff]. Their names end in the time they were moved.
     */
    private suspend fun sweepMovedAsideNoteDirs(cutoff: Long) = withContext(ioDispatcher) {
        contentFileStore.noteOrphansRoot().listFiles().orEmpty().forEach { dir ->
            val movedAt = dir.name.split('-').getOrNull(1)?.toLongOrNull() ?: return@forEach
            if (movedAt <= cutoff && !dir.deleteRecursively()) throw java.io.IOException("Unable to remove ${dir.path}")
        }
    }

    /** Removes what copies and restores of a process that died left unfinished; see [NoteDirStaging]. */
    suspend fun removeUnfinishedNoteDirs(): Int = withContext(ioDispatcher) {
        NoteDirStaging.removeLeftovers(contentFileStore) { noteDao.getNoteById(it) != null }
    }

    /** Removes a note created by an unfinished coordinator operation; it never enters Trash. */
    override suspend fun discardCreatedNote(noteId: Long) = withContext(NonCancellable) {
        library.transaction { tx ->
            invalidateNote(noteId)
            database.workspaceDao().deleteNoteLastSession(noteId)
            tx.deleteNotes(listOf(noteId))
        }
        cleanupCommittedNotes(listOf(noteId))
    }

    override suspend fun publishPreview(noteId: Long, result: NotePreviewGenerationResult) {
        library.transaction { it.publishPreview(noteId, result) }
    }

    override suspend fun recordOpened(noteId: Long) = appPreferences.recordNoteOpened(noteId)

    /** As [restoreFolderSubtree], for a note. */
    suspend fun restoreNote(noteId: Long): Long? = restoreNoteAt(noteId, null, useOriginal = true)
    suspend fun restoreNote(noteId: Long, targetFolderId: Long?): Long? = restoreNoteAt(noteId, targetFolderId, useOriginal = false)

    private suspend fun restoreNoteAt(noteId: Long, requestedFolderId: Long?, useOriginal: Boolean) = library.transaction { tx ->
        val current = requireNotNull(noteDao.getNoteById(noteId)) { "Note no longer exists" }
        require(current.deletedAt != null) { "Note is not in Trash" }
        val target = if (useOriginal) current.folderId?.takeIf { FolderHierarchy(noteDao.getAllFoldersSnapshot()).isActiveLocation(it) }
            else requestedFolderId
        requireActiveDestination(target)
        tx.updateNote(current.copy(folderId = target, deletedAt = null, deletionBatchId = null))
        target
    }

    suspend fun renameNote(note: NoteEntity, title: String) = renameNote(note.id, title)

    /** A blank title, or a note that is gone or in Trash, changes nothing. */
    suspend fun renameNote(noteId: Long, title: String) {
        val trimmedTitle = title.trim()
        if (trimmedTitle.isBlank()) return
        library.transaction { tx ->
            val current = noteDao.getNoteById(noteId)?.takeIf { it.deletedAt == null } ?: return@transaction
            tx.updateNote(current.copy(title = trimmedTitle))
        }
    }

    suspend fun duplicateNote(note: NoteEntity) {
        copyNote(note, targetFolderId = note.folderId, title = "${note.title} (Copy)")
    }

    /** Null when the note is there already. */
    suspend fun moveNote(note: NoteEntity, targetFolderId: Long?): LibraryUndo.NotesMoved? = library.transaction { tx ->
        requireActiveDestination(targetFolderId)
        val current = requireNotNull(noteDao.getNoteById(note.id)) { "Note no longer exists" }
        require(current.deletedAt == null) { "Restore the note before moving it" }
        if (current.folderId == targetFolderId) return@transaction null
        tx.updateNote(current.copy(folderId = targetFolderId))
        LibraryUndo.NotesMoved(mapOf(note.id to current.folderId), targetFolderId)
    }

    suspend fun moveNote(noteId: Long, targetFolderId: Long?): Boolean {
        val note = noteDao.getNoteById(noteId) ?: return false
        moveNote(note, targetFolderId)
        return true
    }

    /** The undo holds only the notes that were not there already. */
    suspend fun moveNotes(noteIds: Set<Long>, targetFolderId: Long?): LibraryUndo.NotesMoved = library.transaction { tx ->
        if (targetFolderId != null && !FolderHierarchy(noteDao.getAllFoldersSnapshot()).isActiveLocation(targetFolderId)) {
            throw NoteBatchException(NoteBatchFailure.DESTINATION_UNAVAILABLE)
        }
        val moved = activeBatchNotes(noteIds).filter { it.folderId != targetFolderId }
        moved.forEach { tx.updateNote(it.copy(folderId = targetFolderId)) }
        LibraryUndo.NotesMoved(moved.associate { it.id to it.folderId }, targetFolderId)
    }

    suspend fun trashNotes(noteIds: Set<Long>): LibraryUndo.NotesTrashed = library.transaction { tx ->
        val current = activeBatchNotes(noteIds)
        val timestamp = now()
        current.forEach { tx.updateNote(it.copy(deletedAt = timestamp, deletionBatchId = null)) }
        LibraryUndo.NotesTrashed(noteIds, timestamp)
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

    /**
     * Copies the note with local ID [noteId], its files as they are on disk, into its own folder as
     * [title]. For a note about to be recovered: strokes that cannot be saved before that are not in it.
     */
    suspend fun copyNoteAs(noteId: Long, title: String): Long {
        val note = noteDao.getNoteById(noteId)?.takeIf { it.deletedAt == null }
            ?: throw NoteBatchException(NoteBatchFailure.NOTE_UNAVAILABLE)
        return copyNote(note, targetFolderId = note.folderId, title = title, asOnDisk = true)
    }

    suspend fun noteTitle(noteId: Long): String? = noteDao.getNoteById(noteId)?.title

    /** The identity task references use for the note with local ID [noteId], or null when there is no such note. */
    suspend fun noteIdentity(noteId: Long): ObjectIdentity? = noteDao.noteIdentity(noteId)

    /** Invalidates references to the note before its row goes; call inside the deleting transaction. */
    private suspend fun invalidateNote(noteId: Long) {
        noteDao.noteIdentity(noteId)?.let { targetLifecycle.invalidate(it) }
    }

    /**
     * Copies the note to a staging directory, then inserts the copy and puts its files in place in
     * one transaction: a crash leaves either a complete copy or none.
     */
    private suspend fun copyNote(
        note: NoteEntity,
        targetFolderId: Long?,
        title: String,
        asOnDisk: Boolean = false,
    ): Long {
        val staged = stageNoteCopy(note.id, asOnDisk)
        try {
            return database.withNoteDirAdoption(contentFileStore) { tx, adoption ->
                requireActiveDestination(targetFolderId)
                insertNoteCopy(tx, note, staged, targetFolderId, title, adoption)
            }
        } finally {
            closeStaged(listOf(staged))
        }
    }

    /** The source's files, captured under its lock, in a sealed staging directory. */
    private suspend fun stageNoteCopy(sourceNoteId: Long, asOnDisk: Boolean = false): StagedNoteDir = withContext(ioDispatcher) {
        val staged = NoteDirStaging.newDir(contentFileStore)
        try {
            noteFiles.copyNoteFilesTo(sourceNoteId, staged.dir, asOnDisk)
            staged.seal(directoriesSynced = true)
            staged
        } catch (failure: Throwable) {
            runCatching { staged.close() }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
    }

    private suspend fun closeStaged(staged: List<StagedNoteDir>) = withContext(NonCancellable + ioDispatcher) {
        staged.forEach { dir -> runCatching { dir.close() }.onFailure { Log.w("LavaNote", "Unable to remove ${dir.dir}", it) } }
    }

    /** Inside a transaction: inserts a copy of [note] and puts [staged] in place as its files. */
    private suspend fun insertNoteCopy(
        tx: LibraryTransaction,
        note: NoteEntity,
        staged: StagedNoteDir,
        targetFolderId: Long?,
        title: String,
        adoption: NoteDirAdoption,
    ): Long {
        val source = noteDao.getNoteById(note.id)
        require(source != null && source.deletedAt == null) { "Source note is unavailable" }
        val draftNote = note.copy(
            id = 0,
            // A copy is a different note: sharing the identity would also fail the unique index.
            uuid = newLibraryUuid(),
            title = title,
            folderId = targetFolderId,
            createdAt = System.currentTimeMillis(),
            deletedAt = null,
            deletionBatchId = null,
            modifiedAt = null,
            previewPath = null,
            canvasWidth = note.canvasWidth,
            canvasHeight = note.canvasHeight,
            canvasPageHeight = note.canvasPageHeight ?: note.canvasHeight,
        )
        val newId = tx.insertNote(draftNote)
        adoption.adopt(staged, newId)
        contentFileStore.previewFile(newId).takeIf { it.exists() }?.let { preview ->
            tx.updateNote(draftNote.copy(id = newId, previewPath = preview.absolutePath))
        }
        return newId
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
