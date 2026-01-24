package com.lavacrafter.lavanote

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lavacrafter.lavanote.data.AppDatabase
import com.lavacrafter.lavanote.data.FolderEntity
import com.lavacrafter.lavanote.data.NoteEntity
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class LibraryViewModel(application: Application) : AndroidViewModel(application) {
    private val dao = AppDatabase.getDatabase(application).noteDao()

    val folders: StateFlow<List<FolderEntity>> = dao.getAllFolders()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _selectedFolderId = MutableStateFlow<Long?>(null)
    val selectedFolderId: StateFlow<Long?> = _selectedFolderId.asStateFlow()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val notes: StateFlow<List<NoteEntity>> = _selectedFolderId.flatMapLatest { folderId ->
        if (folderId == null) {
            dao.getAllNotes()
        } else if (folderId == -1L) {
            dao.getRecentNotes()
        } else {
            dao.getNotesInFolder(folderId)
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

    fun createNote(title: String, folderId: Long?): Flow<Long> = flow {
        val id = dao.insertNote(NoteEntity(title = title, folderId = folderId))
        emit(id)
    }

    fun deleteNote(note: NoteEntity) {
        viewModelScope.launch {
            dao.deleteNote(note)
        }
    }

    fun duplicateNote(note: NoteEntity) {
        viewModelScope.launch {
            val newNote = note.copy(id = 0, title = "${note.title} (Copy)", createdAt = System.currentTimeMillis())
            dao.insertNote(newNote)
        }
    }

    fun moveNote(note: NoteEntity, targetFolderId: Long?) {
        viewModelScope.launch {
            dao.updateNote(note.copy(folderId = targetFolderId))
        }
    }

    fun copyNoteToFolder(note: NoteEntity, targetFolderId: Long?) {
        viewModelScope.launch {
            val newNote = note.copy(id = 0, folderId = targetFolderId, createdAt = System.currentTimeMillis())
            dao.insertNote(newNote)
        }
    }
}
