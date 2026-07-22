package com.lavacrafter.notes.library

import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteDao
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.data.PaperStyle
import com.lavacrafter.notes.data.PageBackgroundData
import com.lavacrafter.notes.data.PageBackgroundKind
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.data.PageSizeData
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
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
) {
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
        iconName: String = "folder",
        iconColor: String = "#1976D2",
    ) {
        val trimmedName = name.trim()
        if (trimmedName.isBlank() || trimmedName.codePointCount() > MAX_FOLDER_NAME_CODE_POINTS) return
        if (folderDepth(parentId) + 1 > MAX_FOLDER_DEPTH) return
        noteDao.insertFolder(
            FolderEntity(
                name = trimmedName,
                parentId = parentId,
                iconName = iconName.takeIf { it.isNotBlank() } ?: "folder",
                iconColor = iconColor.takeIf { it.matches(HEX_COLOR_PATTERN) } ?: "#1976D2",
            )
        )
    }

    suspend fun deleteFolder(folder: FolderEntity) {
        noteDao.detachChildFolders(folder.id)
        noteDao.detachNotesFromFolder(folder.id)
        noteDao.deleteFolder(folder)
    }

    suspend fun createNote(title: String, folderId: Long?): Long {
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
        withContext(ioDispatcher) {
            PageMetadataStore(contentFileStore).initializeNote(noteId, defaults)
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

    suspend fun copyNoteToFolder(note: NoteEntity, targetFolderId: Long?) {
        copyNote(note, targetFolderId = targetFolderId, title = note.title)
    }

    suspend fun noteTitle(noteId: Long): String? = noteDao.getNoteById(noteId)?.title

    private suspend fun copyNote(note: NoteEntity, targetFolderId: Long?, title: String) {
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
        val previewPath = withContext(ioDispatcher) {
            contentFileStore.copyNoteFiles(note.id, newId)
            contentFileStore.previewFile(newId).takeIf { it.exists() }?.absolutePath
        }
        noteDao.getNoteById(newId)?.let { insertedNote ->
            noteDao.updateNote(insertedNote.copy(previewPath = previewPath))
        }
    }

    private companion object {
        const val RECENT_FOLDER_ID = -1L
        const val TRASH_FOLDER_ID = -2L
        val HEX_COLOR_PATTERN = Regex("#[0-9A-Fa-f]{6}")
        const val MAX_FOLDER_DEPTH = 10
        const val MAX_FOLDER_NAME_CODE_POINTS = 30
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

    private fun String.codePointCount(): Int = codePointCount(0, length)
}
