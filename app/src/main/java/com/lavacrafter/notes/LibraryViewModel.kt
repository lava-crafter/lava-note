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
import com.lavacrafter.notes.library.FolderRootScope
import com.lavacrafter.notes.library.HOME_FOLDER_ID
import com.lavacrafter.notes.library.LibraryBackNavigation
import com.lavacrafter.notes.library.LibraryRepository
import com.lavacrafter.notes.library.RECENT_FOLDER_ID
import com.lavacrafter.notes.library.TRASH_FOLDER_ID
import com.lavacrafter.notes.library.libraryBackNavigation
import com.lavacrafter.notes.library.toFolderRootScopeOrNull
import com.lavacrafter.notes.library.toLibrarySelectionId
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

class LibraryViewModel(
    private val repository: LibraryRepository,
    private val appPreferences: AppPreferences,
) : ViewModel() {
    val folders: StateFlow<List<FolderEntity>> = repository.folders
        .onEach { folders -> com.lavacrafter.notes.performance.StartupStateObservation.observer?.let {
            it.foldersLoaded(com.lavacrafter.notes.performance.StartupStateObservation.revision(folders))
        } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _selectedFolderId = MutableStateFlow<Long?>(HOME_FOLDER_ID)
    val selectedFolderId: StateFlow<Long?> = _selectedFolderId.asStateFlow()
    private var hasExplicitSelection = false
    private val _sessionLanding = MutableStateFlow<HomeLanding?>(null)
    private val _folderRootScope = MutableStateFlow(FolderRootScope.HOME_FOLDER)

    internal val homeBackNavigation: StateFlow<LibraryBackNavigation> = combine(
        _selectedFolderId,
        folders,
        _sessionLanding,
        _folderRootScope,
    ) { selectedFolderId, folders, sessionLanding, folderRootScope ->
        sessionLanding?.let { landing ->
            libraryBackNavigation(selectedFolderId, folders, landing, folderRootScope)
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
        .flatMapLatest { selection -> repository.notesForSelection(selection).onEach {
            com.lavacrafter.notes.performance.StartupStateObservation.observer?.let { observer ->
                observer.notesLoaded(selection.toString(), com.lavacrafter.notes.performance.StartupStateObservation.revision(it))
            }
        } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val contentMode: StateFlow<LibraryContentMode> = _selectedFolderId
        .flatMapLatest { selectedFolderId ->
            appPreferences.libraryContentMode(selectedFolderId.toLibraryLocationKey())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryContentMode.GRID)

    init {
        viewModelScope.launch {
            val landing = appPreferences.homeLanding.first()
            if (!hasExplicitSelection) {
                _selectedFolderId.value = selectionAfterInitialLanding(
                    currentSelection = _selectedFolderId.value,
                    hasExplicitSelection = false,
                    landing = landing,
                )
                landing.toFolderRootScopeOrNull()?.let { _folderRootScope.value = it }
            }
            _sessionLanding.value = landing
        }
    }

    fun selectFolder(folderId: Long?) {
        hasExplicitSelection = true
        when (folderId) {
            HOME_FOLDER_ID -> _folderRootScope.value = FolderRootScope.HOME_FOLDER
            null -> _folderRootScope.value = FolderRootScope.ALL_NOTES
        }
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
                folderRootScope = _folderRootScope.value,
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
    folderRootScope: FolderRootScope,
): Long? = if (selectedFolderId in deletedFolderIds) {
    folderRootScope.selectionId
} else {
    selectedFolderId
}

internal fun selectionAfterInitialLanding(
    currentSelection: Long?,
    hasExplicitSelection: Boolean,
    landing: HomeLanding,
): Long? = if (hasExplicitSelection) {
    currentSelection
} else {
    landing.toLibrarySelectionId()
}
