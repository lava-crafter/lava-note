package com.lavacrafter.notes
/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/


import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.data.PageSizeData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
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

    fun addFolder(
        name: String,
        parentId: Long? = null,
        iconName: String = "folder",
        iconColor: String = "#1976D2",
    ) {
        val trimmedName = name.trim()
        if (trimmedName.isBlank()) {
            return
        }
        viewModelScope.launch {
            dao.insertFolder(
                FolderEntity(
                    name = trimmedName,
                    parentId = parentId,
                    iconName = iconName.takeIf { it.isNotBlank() } ?: "folder",
                    iconColor = iconColor.takeIf { it.matches(Regex("#[0-9A-Fa-f]{6}")) } ?: "#1976D2",
                )
            )
        }
    }

    fun deleteFolder(folder: FolderEntity) {
        viewModelScope.launch {
            dao.detachChildFolders(folder.id)
            dao.detachNotesFromFolder(folder.id)
            dao.deleteFolder(folder)
            if (_selectedFolderId.value == folder.id) {
                _selectedFolderId.value = null
            }
        }
    }

    fun createNote(title: String, folderId: Long?): Flow<Long> = flow {
        val prefs = com.lavacrafter.notes.data.AppPreferences(getApplication())
        val config = prefs.defaultCanvasConfig.first()
        val width = config.dimensions?.width?.toFloat()
        val height = config.dimensions?.height?.toFloat()
        
        val id = dao.insertNote(NoteEntity(
            title = title, 
            folderId = folderId,
            canvasWidth = width,
            canvasHeight = height,
            canvasPageHeight = height
        ))
        val defaults = NotePageDefaults(
            defaultPageSize = PageSizeData(
                width = width?.takeIf { it > 0f } ?: com.lavacrafter.notes.data.DEFAULT_PAGE_WIDTH_PX,
                height = height?.takeIf { it > 0f } ?: com.lavacrafter.notes.data.DEFAULT_PAGE_HEIGHT_PX,
            ),
        )
        withContext(Dispatchers.IO) {
            PageMetadataStore(contentFileStore).initializeNote(id, defaults)
        }
        emit(id)
    }

    fun deleteNote(note: NoteEntity) {
        viewModelScope.launch {
            if (note.deletedAt == null) {
                // Move to trash
                dao.updateNote(note.copy(deletedAt = System.currentTimeMillis()))
            } else {
                // Permanent delete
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

    fun renameNote(note: NoteEntity, title: String) {
        val trimmedTitle = title.trim()
        if (trimmedTitle.isBlank()) {
            return
        }
        viewModelScope.launch {
            dao.updateNote(note.copy(title = trimmedTitle))
        }
    }

    fun duplicateNote(note: NoteEntity) {
        viewModelScope.launch {
            val draftNote = note.copy(
                id = 0,
                title = "${note.title} (Copy)",
                createdAt = System.currentTimeMillis(),
                deletedAt = null,
                previewPath = null,
                canvasWidth = note.canvasWidth,
                canvasHeight = note.canvasHeight,
                canvasPageHeight = note.canvasPageHeight ?: note.canvasHeight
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
            val draftNote = note.copy(
                id = 0,
                folderId = targetFolderId,
                createdAt = System.currentTimeMillis(),
                deletedAt = null,
                previewPath = null,
                canvasWidth = note.canvasWidth,
                canvasHeight = note.canvasHeight,
                canvasPageHeight = note.canvasPageHeight ?: note.canvasHeight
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
