package com.lavacrafter.notes

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteEntity
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class LibraryViewModel(application: Application) : AndroidViewModel(application) {
    private val dao = AppDatabase.getDatabase(application).noteDao()
    private val contentFileStore = NoteContentFileStore(application)

    val folders: StateFlow<List<FolderEntity>> = dao.getAllFolders()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _selectedFolderId = MutableStateFlow<Long?>(null)
    val selectedFolderId: StateFlow<Long?> = _selectedFolderId.asStateFlow()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val notes: StateFlow<List<NoteEntity>> = _selectedFolderId.flatMapLatest { folderId ->
        when (folderId) {
            null -> dao.getAllNotes()
            -1L -> dao.getRecentNotes()
            -2L -> dao.getTrashNotes()
            else -> dao.getNotesInFolder(folderId)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun selectFolder(folderId: Long?) {
        _selectedFolderId.value = folderId
    }

    fun addFolder(name: String) {
        viewModelScope.launch {
            dao.insertFolder(FolderEntity(name = name))
        }
    }

    fun deleteFolder(folder: FolderEntity) {
        viewModelScope.launch {
            dao.deleteFolder(folder)
        }
    }

    private fun fallbackCanvasSize(): Pair<Float, Float> {
        val displayMetrics = getApplication<Application>().resources.displayMetrics
        return displayMetrics.widthPixels.coerceAtLeast(1).toFloat() to displayMetrics.heightPixels.coerceAtLeast(1).toFloat()
    }

    fun createNote(title: String, folderId: Long?): Flow<Long> = flow {
        val prefs = com.lavacrafter.notes.data.AppPreferences(getApplication())
        val config = prefs.defaultCanvasConfig.first()
        val (fallbackWidth, fallbackHeight) = fallbackCanvasSize()
        val width = config.dimensions?.width?.toFloat() ?: fallbackWidth
        val height = config.dimensions?.height?.toFloat() ?: fallbackHeight

        val id = dao.insertNote(
            NoteEntity(
                title = title,
                folderId = folderId,
                canvasWidth = width,
                canvasHeight = height,
                canvasPageHeight = height
            )
        )
        emit(id)
    }

    fun deleteNote(note: NoteEntity) {
        viewModelScope.launch {
            if (note.deletedAt == null) {
                dao.updateNote(note.copy(deletedAt = System.currentTimeMillis()))
            } else {
                dao.deleteNote(note)
                contentFileStore.deleteNoteFiles(note.id)
            }
        }
    }

    fun restoreNote(note: NoteEntity) {
        viewModelScope.launch {
            dao.updateNote(note.copy(deletedAt = null))
        }
    }

    fun duplicateNote(note: NoteEntity) {
        viewModelScope.launch {
            val (fallbackWidth, fallbackHeight) = fallbackCanvasSize()
            val resolvedWidth = note.canvasWidth ?: fallbackWidth
            val resolvedHeight = note.canvasHeight ?: fallbackHeight
            val draftNote = note.copy(
                id = 0,
                title = "${note.title} (Copy)",
                createdAt = System.currentTimeMillis(),
                deletedAt = null,
                previewPath = null,
                canvasWidth = resolvedWidth,
                canvasHeight = resolvedHeight,
                canvasPageHeight = note.canvasPageHeight ?: resolvedHeight
            )
            val newId = dao.insertNote(draftNote)
            contentFileStore.copyNoteFiles(note.id, newId)
            val previewPath = contentFileStore.previewFile(newId).takeIf { it.exists() }?.absolutePath
            dao.getNoteById(newId)?.let { insertedNote ->
                dao.updateNote(insertedNote.copy(previewPath = previewPath))
            }
        }
    }

    fun moveNote(note: NoteEntity, targetFolderId: Long?) {
        viewModelScope.launch {
            dao.updateNote(note.copy(folderId = targetFolderId))
        }
    }

    fun copyNoteToFolder(note: NoteEntity, targetFolderId: Long?) {
        viewModelScope.launch {
            val (fallbackWidth, fallbackHeight) = fallbackCanvasSize()
            val resolvedWidth = note.canvasWidth ?: fallbackWidth
            val resolvedHeight = note.canvasHeight ?: fallbackHeight
            val draftNote = note.copy(
                id = 0,
                folderId = targetFolderId,
                createdAt = System.currentTimeMillis(),
                deletedAt = null,
                previewPath = null,
                canvasWidth = resolvedWidth,
                canvasHeight = resolvedHeight,
                canvasPageHeight = note.canvasPageHeight ?: resolvedHeight
            )
            val newId = dao.insertNote(draftNote)
            contentFileStore.copyNoteFiles(note.id, newId)
            val previewPath = contentFileStore.previewFile(newId).takeIf { it.exists() }?.absolutePath
            dao.getNoteById(newId)?.let { insertedNote ->
                dao.updateNote(insertedNote.copy(previewPath = previewPath))
            }
        }
    }
}
