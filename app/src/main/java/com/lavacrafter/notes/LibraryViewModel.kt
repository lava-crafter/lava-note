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
import com.lavacrafter.notes.library.LibraryCleanupFailure
import com.lavacrafter.notes.library.RECENT_FOLDER_ID
import com.lavacrafter.notes.library.TRASH_FOLDER_ID
import com.lavacrafter.notes.library.libraryBackNavigation
import com.lavacrafter.notes.library.toFolderRootScopeOrNull
import com.lavacrafter.notes.library.toLibrarySelectionId
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow

class LibraryViewModel(
    private val repository: LibraryRepository,
    private val appPreferences: AppPreferences,
) : ViewModel() {
    val folders: StateFlow<List<FolderEntity>> = repository.folders
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _selectedFolderId = MutableStateFlow<Long?>(HOME_FOLDER_ID)
    val selectedFolderId: StateFlow<Long?> = _selectedFolderId.asStateFlow()
    private var hasExplicitSelection = false
    private val _sessionLanding = MutableStateFlow<HomeLanding?>(null)
    private val _folderRootScope = MutableStateFlow(FolderRootScope.HOME_FOLDER)
    private val _trashFolderId = MutableStateFlow<Long?>(null)
    val trashFolderId: StateFlow<Long?> = _trashFolderId.asStateFlow()
    private val _trashFolders = MutableStateFlow<List<FolderEntity>>(emptyList())
    val trashFolders: StateFlow<List<FolderEntity>> = _trashFolders.asStateFlow()
    private val _operationErrors = Channel<Throwable>(Channel.BUFFERED)
    val operationErrors = _operationErrors.receiveAsFlow()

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
    val notes: StateFlow<List<NoteEntity>> = combine(_selectedFolderId, _trashFolderId) { selected, trash -> selected to trash }
        .flatMapLatest { (selected, trash) ->
            if (selected == TRASH_FOLDER_ID) repository.notesForTrashFolder(trash)
            else repository.notesForSelection(selected)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val contentMode: StateFlow<LibraryContentMode> = _selectedFolderId
        .flatMapLatest { selectedFolderId ->
            appPreferences.libraryContentMode(selectedFolderId.toLibraryLocationKey())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryContentMode.GRID)

    init {
        viewModelScope.launch {
            repository.trashFolders.catch { failure -> _operationErrors.send(failure) }.collect { next ->
                val previous = _trashFolders.value.associateBy { it.id }
                val currentIds = next.mapTo(hashSetOf()) { it.id }
                if (_selectedFolderId.value in currentIds) _selectedFolderId.value = _folderRootScope.value.selectionId
                var selected = _trashFolderId.value
                if (selected != null && selected !in currentIds && selected in previous) {
                    val visited = hashSetOf<Long>()
                    while (selected != null && selected !in currentIds && visited.add(selected)) {
                        selected = previous[selected]?.parentId
                    }
                    _trashFolderId.value = selected?.takeIf { it in currentIds }
                }
                _trashFolders.value = next
            }
        }
        viewModelScope.launch {
            try {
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
            } catch (failure: Throwable) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                _operationErrors.send(failure)
            }
        }
    }

    fun selectFolder(folderId: Long?) {
        hasExplicitSelection = true
        when (folderId) {
            HOME_FOLDER_ID -> _folderRootScope.value = FolderRootScope.HOME_FOLDER
            null -> _folderRootScope.value = FolderRootScope.ALL_NOTES
        }
        _selectedFolderId.value = if (trashFolders.value.any { it.id == folderId }) _folderRootScope.value.selectionId else folderId
        _trashFolderId.value = null
    }

    /** A navigation entry may recompose after visiting Workspace; don't reset its current child folder. */
    fun selectInitialFolder(folderId: Long) {
        if (!hasExplicitSelection) selectFolder(folderId)
    }

    fun selectTrashFolder(folderId: Long?) {
        hasExplicitSelection = true
        _selectedFolderId.value = TRASH_FOLDER_ID
        _trashFolderId.value = folderId
    }

    fun navigateBackInTrash() {
        val current = _trashFolderId.value ?: return
        val parent = trashFolders.value.firstOrNull { it.id == current }?.parentId
        _trashFolderId.value = parent?.takeIf { id -> trashFolders.value.any { it.id == id } }
    }

    fun navigateBackInLibrary() {
        val navigation = homeBackNavigation.value
        if (navigation is LibraryBackNavigation.Select) {
            selectFolder(navigation.folderId)
        }
    }

    fun setContentMode(mode: LibraryContentMode) {
        val location = _selectedFolderId.value.toLibraryLocationKey()
        launchOperation { appPreferences.setLibraryContentMode(location, mode) }
    }

    fun addFolder(
        name: String,
        parentId: Long? = null,
        iconName: String = DEFAULT_FOLDER_ICON_NAME,
        iconColor: String = DEFAULT_FOLDER_ICON_COLOR,
    ) {
        launchOperation { repository.addFolder(name, parentId, iconName, iconColor) }
    }

    fun renameFolder(folderId: Long, name: String) {
        launchOperation { repository.renameFolder(folderId, name) }
    }

    fun updateFolderAppearance(folderId: Long, iconName: String, iconColor: String) {
        launchOperation {
            repository.updateFolderAppearance(folderId, iconName, iconColor)
        }
    }

    fun moveFolder(folderId: Long, targetParentId: Long?) {
        launchOperation { repository.moveFolder(folderId, targetParentId) }
    }

    fun duplicateFolder(folderId: Long) {
        if (folderId in _duplicatingFolderIds.value) return
        _duplicatingFolderIds.value = _duplicatingFolderIds.value + folderId
        viewModelScope.launch {
            try {
                repository.duplicateFolder(folderId)
            } catch (failure: Throwable) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                _operationErrors.send(failure)
            } finally {
                _duplicatingFolderIds.value = _duplicatingFolderIds.value - folderId
            }
        }
    }

    fun deleteFolder(folder: FolderEntity) {
        launchOperation {
            val deletedFolderIds = repository.deleteFolderSubtree(folder.id)
            _selectedFolderId.value = selectedFolderAfterDeletion(
                selectedFolderId = _selectedFolderId.value,
                deletedFolderIds = deletedFolderIds,
                folderRootScope = _folderRootScope.value,
            )
        }
    }

    fun createNote(title: String, folderId: Long?): Flow<Long> = flow {
        try {
            emit(repository.createNote(title, folderId))
        } catch (failure: Throwable) {
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            _operationErrors.send(failure)
        }
    }

    fun deleteNote(note: NoteEntity) {
        launchOperation { repository.deleteNote(note) }
    }

    fun restoreNote(note: NoteEntity) {
        launchOperation { repository.restoreNote(note) }
    }

    fun restoreNote(note: NoteEntity, targetFolderId: Long?) = launchOperation { repository.restoreNote(note, targetFolderId) }
    fun restoreTrashFolder(folderId: Long) = launchOperation {
        val parentId = trashFolders.value.firstOrNull { it.id == folderId }?.parentId
        repository.restoreFolderSubtree(folderId)
        reconcileTrashSelection(folderId, parentId)
    }
    fun restoreTrashFolder(folderId: Long, targetParentId: Long?) = launchOperation {
        val parentId = trashFolders.value.firstOrNull { it.id == folderId }?.parentId
        repository.restoreFolderSubtree(folderId, targetParentId)
        reconcileTrashSelection(folderId, parentId)
    }
    fun permanentlyDeleteTrashFolder(folderId: Long) = launchOperation {
        val parentId = trashFolders.value.firstOrNull { it.id == folderId }?.parentId
        repository.permanentlyDeleteFolderSubtree(folderId)
        reconcileTrashSelection(folderId, parentId)
    }

    private fun launchOperation(block: suspend () -> Unit) {
        viewModelScope.launch {
            try { block() } catch (failure: Throwable) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                _operationErrors.send(failure)
            }
        }
    }

    fun retryCleanup(noteIds: List<Long>) = launchOperation { repository.cleanupCommittedNotes(noteIds) }

    private fun reconcileTrashSelection(affectedFolderId: Long, parentId: Long?) {
        val current = _trashFolderId.value ?: return
        if (current != affectedFolderId && trashFolders.value.any { it.id == current }) return
        _trashFolderId.value = parentId?.takeIf { id -> trashFolders.value.any { it.id == id } }
    }

    fun renameNote(note: NoteEntity, title: String) {
        launchOperation { repository.renameNote(note, title) }
    }

    fun duplicateNote(note: NoteEntity) {
        launchOperation { repository.duplicateNote(note) }
    }

    fun moveNote(note: NoteEntity, targetFolderId: Long?) {
        launchOperation { repository.moveNote(note, targetFolderId) }
    }

    suspend fun moveNotes(noteIds: Set<Long>, targetFolderId: Long?): Int = repository.moveNotes(noteIds, targetFolderId)

    suspend fun trashNotes(noteIds: Set<Long>): Int = repository.trashNotes(noteIds)

    fun copyNoteToFolder(note: NoteEntity, targetFolderId: Long?) {
        launchOperation { repository.copyNoteToFolder(note, targetFolderId) }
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
