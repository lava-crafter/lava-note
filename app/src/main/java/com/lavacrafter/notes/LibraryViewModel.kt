package com.lavacrafter.notes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.HomeLanding
import com.lavacrafter.notes.data.LibraryContentMode
import com.lavacrafter.notes.data.LibraryLocationKey
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.library.DEFAULT_FOLDER_ICON_COLOR
import com.lavacrafter.notes.library.DEFAULT_FOLDER_ICON_NAME
import com.lavacrafter.notes.library.HOME_FOLDER_ID
import com.lavacrafter.notes.library.LibraryBackNavigation
import com.lavacrafter.notes.library.LibraryRepository
import com.lavacrafter.notes.library.RECENT_FOLDER_ID
import com.lavacrafter.notes.library.TRASH_FOLDER_ID
import com.lavacrafter.notes.library.libraryBackNavigation
import com.lavacrafter.notes.library.toLibrarySelectionId
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class LibraryViewModel(
    private val repository: LibraryRepository,
    private val appPreferences: AppPreferences,
) : ViewModel() {
    val folders: StateFlow<List<FolderEntity>> = repository.folders
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _selectedFolderId = MutableStateFlow<Long?>(HOME_FOLDER_ID)
    val selectedFolderId: StateFlow<Long?> = _selectedFolderId.asStateFlow()
    private var hasExplicitSelection = false
    private val _homeLanding = MutableStateFlow<HomeLanding?>(null)

    internal val homeBackNavigation: StateFlow<LibraryBackNavigation> = combine(
        _selectedFolderId,
        folders,
        _homeLanding,
    ) { selectedFolderId, folders, homeLanding ->
        homeLanding?.let { landing ->
            libraryBackNavigation(selectedFolderId, folders, landing)
        } ?: LibraryBackNavigation.Pending
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        LibraryBackNavigation.Pending,
    )

    private val _duplicatingFolderIds = MutableStateFlow<Set<Long>>(emptySet())
    val duplicatingFolderIds: StateFlow<Set<Long>> = _duplicatingFolderIds.asStateFlow()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val notes: StateFlow<List<NoteEntity>> = _selectedFolderId
        .flatMapLatest(repository::notesForSelection)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val contentMode: StateFlow<LibraryContentMode> = _selectedFolderId
        .flatMapLatest { selectedFolderId ->
            appPreferences.libraryContentMode(selectedFolderId.toLibraryLocationKey())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryContentMode.GRID)

    init {
        viewModelScope.launch {
            var initialized = false
            appPreferences.homeLanding.collect { landing ->
                if (!initialized) {
                    _selectedFolderId.value = selectionAfterInitialLanding(
                        currentSelection = _selectedFolderId.value,
                        hasExplicitSelection = hasExplicitSelection,
                        landing = landing,
                    )
                    initialized = true
                }
                _homeLanding.value = landing
            }
        }
    }

    fun selectFolder(folderId: Long?) {
        hasExplicitSelection = true
        _selectedFolderId.value = folderId
    }

    fun navigateBackInLibrary() {
        val navigation = homeBackNavigation.value
        if (navigation is LibraryBackNavigation.Select) {
            selectFolder(navigation.folderId)
        }
    }

    fun setContentMode(mode: LibraryContentMode) {
        val location = _selectedFolderId.value.toLibraryLocationKey()
        viewModelScope.launch { appPreferences.setLibraryContentMode(location, mode) }
    }

    fun addFolder(
        name: String,
        parentId: Long? = null,
        iconName: String = DEFAULT_FOLDER_ICON_NAME,
        iconColor: String = DEFAULT_FOLDER_ICON_COLOR,
    ) {
        viewModelScope.launch { repository.addFolder(name, parentId, iconName, iconColor) }
    }

    fun renameFolder(folderId: Long, name: String) {
        viewModelScope.launch { repository.renameFolder(folderId, name) }
    }

    fun updateFolderAppearance(folderId: Long, iconName: String, iconColor: String) {
        viewModelScope.launch {
            repository.updateFolderAppearance(folderId, iconName, iconColor)
        }
    }

    fun moveFolder(folderId: Long, targetParentId: Long?) {
        viewModelScope.launch { repository.moveFolder(folderId, targetParentId) }
    }

    fun duplicateFolder(folderId: Long) {
        if (folderId in _duplicatingFolderIds.value) return
        _duplicatingFolderIds.value = _duplicatingFolderIds.value + folderId
        viewModelScope.launch {
            try {
                repository.duplicateFolder(folderId)
            } finally {
                _duplicatingFolderIds.value = _duplicatingFolderIds.value - folderId
            }
        }
    }

    fun deleteFolder(folder: FolderEntity) {
        viewModelScope.launch {
            val deletedFolderIds = repository.deleteFolderSubtree(folder.id)
            _selectedFolderId.value = selectedFolderAfterDeletion(
                selectedFolderId = _selectedFolderId.value,
                deletedFolderIds = deletedFolderIds,
            )
        }
    }

    fun createNote(title: String, folderId: Long?): Flow<Long> = flow {
        emit(repository.createNote(title, folderId))
    }

    fun deleteNote(note: NoteEntity) {
        viewModelScope.launch { repository.deleteNote(note) }
    }

    fun restoreNote(note: NoteEntity) {
        viewModelScope.launch { repository.restoreNote(note) }
    }

    fun renameNote(note: NoteEntity, title: String) {
        viewModelScope.launch { repository.renameNote(note, title) }
    }

    fun duplicateNote(note: NoteEntity) {
        viewModelScope.launch { repository.duplicateNote(note) }
    }

    fun moveNote(note: NoteEntity, targetFolderId: Long?) {
        viewModelScope.launch { repository.moveNote(note, targetFolderId) }
    }

    fun copyNoteToFolder(note: NoteEntity, targetFolderId: Long?) {
        viewModelScope.launch { repository.copyNoteToFolder(note, targetFolderId) }
    }
}

private fun Long?.toLibraryLocationKey(): LibraryLocationKey = when (this) {
    null -> LibraryLocationKey.All
    HOME_FOLDER_ID -> LibraryLocationKey.Home
    RECENT_FOLDER_ID -> LibraryLocationKey.Recent
    TRASH_FOLDER_ID -> LibraryLocationKey.Trash
    else -> LibraryLocationKey.Folder(requireNotNull(this))
}

internal fun selectedFolderAfterDeletion(
    selectedFolderId: Long?,
    deletedFolderIds: Set<Long>,
): Long? = selectedFolderId?.takeUnless(deletedFolderIds::contains)

internal fun selectionAfterInitialLanding(
    currentSelection: Long?,
    hasExplicitSelection: Boolean,
    landing: HomeLanding,
): Long? = if (hasExplicitSelection) {
    currentSelection
} else {
    landing.toLibrarySelectionId()
}
