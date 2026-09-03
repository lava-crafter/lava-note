package com.lavacrafter.notes.library

import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import com.lavacrafter.notes.data.PaperStyle
import com.lavacrafter.notes.data.PageBackgroundData
import com.lavacrafter.notes.data.PageBackgroundKind
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.data.PageSizeData
import com.lavacrafter.notes.data.publishPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Shared note-library operations used by both home and workspace surfaces. */
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
class LibraryRepository(
    private val noteDao: NoteDao,
    private val contentFileStore: NoteContentFileStore,
    private val appPreferences: AppPreferences,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clearPdfOverviewCache: (Long) -> Unit = {},
) : LibraryPdfImportStore {
    val folders: Flow<List<FolderEntity>> = noteDao.getAllFolders()
    val allNotes: Flow<List<NoteEntity>> = noteDao.getAllNotes()

    fun notesForSelection(folderId: Long?): Flow<List<NoteEntity>> = when (folderId) {
        null -> noteDao.getAllNotes()
        RECENT_FOLDER_ID -> noteDao.getRecentNotes()
        TRASH_FOLDER_ID -> noteDao.getTrashNotes()
        else -> noteDao.getNotesInFolder(folderId)
    }

    suspend fun addFolder(
        name: String,
        parentId: Long? = null,
        iconName: String = DEFAULT_FOLDER_ICON_NAME,
        iconColor: String = DEFAULT_FOLDER_ICON_COLOR,
    ) {
        val trimmedName = name.trim()
        if (trimmedName.isBlank() || trimmedName.folderNameCodePointCount() > MAX_FOLDER_NAME_CODE_POINTS) return
        if (folderDepth(parentId) + 1 > MAX_FOLDER_DEPTH) return
        noteDao.insertFolder(
            FolderEntity(
                name = trimmedName,
                parentId = parentId,
                iconName = normalizedFolderIconName(iconName),
                iconColor = normalizedFolderIconColor(iconColor),
            )
        )
    }

    /** Returns the existing root-level folder with [name], or atomically creates it. */
    suspend fun ensureRootFolder(name: String): Long = noteDao.ensureRootFolder(name)

    suspend fun renameFolder(folderId: Long, name: String) {
        val trimmedName = name.trim()
        if (trimmedName.isBlank() || trimmedName.folderNameCodePointCount() > MAX_FOLDER_NAME_CODE_POINTS) return
        val folder = noteDao.getFolderById(folderId) ?: return
        if (folder.name == trimmedName) return
        noteDao.updateFolder(folder.copy(name = trimmedName))
    }

    suspend fun updateFolderAppearance(
        folderId: Long,
        iconName: String,
        iconColor: String,
    ) {
        val folder = noteDao.getFolderById(folderId) ?: return
        val updatedFolder = folder.copy(
            iconName = normalizedFolderIconName(iconName),
            iconColor = normalizedFolderIconColor(iconColor),
        )
        if (updatedFolder == folder) return
        noteDao.updateFolder(updatedFolder)
    }

    suspend fun moveFolder(folderId: Long, targetParentId: Long?) {
        val hierarchy = FolderHierarchy(noteDao.getAllFoldersSnapshot())
        val folder = hierarchy.folder(folderId) ?: return
        if (folder.parentId == targetParentId) return
        if (hierarchy.wouldExceedDepthLimit(folderId, targetParentId, MAX_FOLDER_DEPTH)) return
        noteDao.updateFolder(folder.copy(parentId = targetParentId))
    }

    suspend fun duplicateFolder(folderId: Long): Long? {
        val hierarchy = FolderHierarchy(noteDao.getAllFoldersSnapshot())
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
                val targetFolderId = noteDao.insertFolder(
                    sourceFolder.copy(
                        id = 0,
                        name = if (sourceFolder.id == sourceRoot.id) {
                            sourceRoot.name.folderCopyName()
                        } else {
                            sourceFolder.name
                        },
                        parentId = targetParentId,
                    )
                )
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

    suspend fun deleteFolderSubtree(folderId: Long): Set<Long> {
        val folderIds = FolderHierarchy(noteDao.getAllFoldersSnapshot())
            .subtree(folderId)
            .map(FolderEntity::id)
        if (folderIds.isEmpty()) return emptySet()

        noteDao.moveNotesToTrashAndDeleteFolders(
            folderIds = folderIds,
            deletedAt = System.currentTimeMillis(),
        )
        return folderIds.toSet()
    }

    override suspend fun createNote(title: String, folderId: Long?): Long {
        val config = appPreferences.defaultCanvasConfig.first()
        val paperStyle = PaperStyle.fromStored(appPreferences.gridType.first())
        val width = config.dimensions?.width?.toFloat()
        val height = config.dimensions?.height?.toFloat()
        val noteId = noteDao.insertNote(
            NoteEntity(
                title = title,
                folderId = folderId,
                canvasWidth = width,
                canvasHeight = height,
                canvasPageHeight = height,
            )
        )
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
                    noteDao.deleteNotesByIds(listOf(noteId))
                    withContext(ioDispatcher) {
                        contentFileStore.deleteNoteFiles(noteId)
                        clearPdfOverviewCache(noteId)
                    }
                } catch (cleanupFailure: Throwable) {
                    failure.addSuppressed(cleanupFailure)
                }
            }
            throw failure
        }
        return noteId
    }

    suspend fun deleteNote(note: NoteEntity) {
        if (note.deletedAt == null) {
            noteDao.updateNote(note.copy(deletedAt = System.currentTimeMillis()))
        } else {
            noteDao.deleteNote(note)
            withContext(ioDispatcher) {
                contentFileStore.deleteNoteFiles(note.id)
                clearPdfOverviewCache(note.id)
            }
        }
    }

    /** Removes a note created by an unfinished coordinator operation; it never enters Trash. */
    override suspend fun discardCreatedNote(noteId: Long) = withContext(NonCancellable) {
        noteDao.deleteNotesByIds(listOf(noteId))
        withContext(ioDispatcher) {
            contentFileStore.deleteNoteFiles(noteId)
            clearPdfOverviewCache(noteId)
        }
    }

    override suspend fun publishPreview(noteId: Long, result: NotePreviewGenerationResult) {
        noteDao.publishPreview(noteId, result)
    }

    suspend fun restoreNote(note: NoteEntity) {
        noteDao.updateNote(note.copy(deletedAt = null))
    }

    suspend fun renameNote(note: NoteEntity, title: String) {
        val trimmedTitle = title.trim()
        if (trimmedTitle.isBlank()) return
        noteDao.updateNote(note.copy(title = trimmedTitle))
    }

    suspend fun duplicateNote(note: NoteEntity) {
        copyNote(note, targetFolderId = note.folderId, title = "${note.title} (Copy)")
    }

    suspend fun moveNote(note: NoteEntity, targetFolderId: Long?) {
        noteDao.updateNote(note.copy(folderId = targetFolderId))
    }

    suspend fun moveNote(noteId: Long, targetFolderId: Long?): Boolean {
        val note = noteDao.getNoteById(noteId) ?: return false
        moveNote(note, targetFolderId)
        return true
    }

    suspend fun copyNoteToFolder(note: NoteEntity, targetFolderId: Long?) {
        copyNote(note, targetFolderId = targetFolderId, title = note.title)
    }

    suspend fun noteTitle(noteId: Long): String? = noteDao.getNoteById(noteId)?.title

    private suspend fun copyNote(
        note: NoteEntity,
        targetFolderId: Long?,
        title: String,
        onTargetCreated: (Long) -> Unit = {},
    ): Long {
        val draftNote = note.copy(
            id = 0,
            title = title,
            folderId = targetFolderId,
            createdAt = System.currentTimeMillis(),
            deletedAt = null,
            previewPath = null,
            canvasWidth = note.canvasWidth,
            canvasHeight = note.canvasHeight,
            canvasPageHeight = note.canvasPageHeight ?: note.canvasHeight,
        )
        val newId = noteDao.insertNote(draftNote)
        try {
            onTargetCreated(newId)
            val previewPath = withContext(ioDispatcher) {
                contentFileStore.copyNoteFiles(note.id, newId)
                contentFileStore.previewFile(newId).takeIf { it.exists() }?.absolutePath
            }
            val insertedNote = requireNotNull(noteDao.getNoteById(newId)) {
                "Inserted note $newId disappeared before its copy completed."
            }
            noteDao.updateNote(insertedNote.copy(previewPath = previewPath))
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

        if (createdNoteIds.isNotEmpty()) {
            attempt { noteDao.deleteNotesByIds(createdNoteIds) }
        }
        if (createdFolderIds.isNotEmpty()) {
            attempt { noteDao.deleteFoldersByIds(createdFolderIds.asReversed()) }
        }
        if (createdNoteIds.isNotEmpty()) {
            withContext(ioDispatcher) {
                createdNoteIds.asReversed().forEach { noteId ->
                    try {
                        contentFileStore.deleteNoteFiles(noteId)
                    } catch (failure: Exception) {
                        recordFailure(failure)
                    }
                    try {
                        clearPdfOverviewCache(noteId)
                    } catch (failure: Exception) {
                        recordFailure(failure)
                    }
                }
            }
        }

        cleanupFailure?.let { throw it }
    }

    private companion object {
        const val RECENT_FOLDER_ID = -1L
        const val TRASH_FOLDER_ID = -2L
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

}
