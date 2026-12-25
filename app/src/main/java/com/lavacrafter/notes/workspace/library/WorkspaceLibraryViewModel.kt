// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.library.LibraryRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn

class WorkspaceLibraryViewModel(
    private val repository: LibraryRepository,
    importingNoteIds: Flow<Set<Long>> = flowOf(emptySet()),
) : ViewModel() {
    val folders: StateFlow<List<FolderEntity>> = repository.folders
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private val _selectedFolderId = MutableStateFlow<Long?>(null)
    val selectedFolderId = _selectedFolderId.asStateFlow()
    val notes: StateFlow<List<NoteEntity>> = combine(repository.allNotes, importingNoteIds) { notes, importing -> notes.filterNot { it.id in importing } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun selectFolder(folderId: Long?) {
        _selectedFolderId.value = folderId
    }

    suspend fun createFolder(name: String, parentId: Long?) = repository.addFolder(name, parentId)
}
