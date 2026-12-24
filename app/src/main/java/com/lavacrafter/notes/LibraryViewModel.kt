// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.HomeLanding
import com.lavacrafter.notes.data.LibraryContentMode
import com.lavacrafter.notes.data.LibraryLocationKey
import com.lavacrafter.notes.data.LibrarySort
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.library.DEFAULT_FOLDER_ICON_COLOR
import com.lavacrafter.notes.library.DEFAULT_FOLDER_ICON_NAME
import com.lavacrafter.notes.library.FolderHierarchy
import com.lavacrafter.notes.library.FolderRootScope
import com.lavacrafter.notes.library.HOME_FOLDER_ID
import com.lavacrafter.notes.library.LibraryBackNavigation
import com.lavacrafter.notes.library.LibraryRepository
import com.lavacrafter.notes.library.NoteBatchException
import com.lavacrafter.notes.library.NoteBatchFailure
import com.lavacrafter.notes.library.RECENT_FOLDER_ID
import com.lavacrafter.notes.library.TRASH_FOLDER_ID
import com.lavacrafter.notes.library.LibraryRoot
import com.lavacrafter.notes.library.libraryBackNavigation
import com.lavacrafter.notes.library.toFolderRootScope
import com.lavacrafter.notes.library.toHomeRootSelectionId
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import com.lavacrafter.notes.library.LibraryCleanupFailure

class LibraryViewModel internal constructor(
    private val repository: LibraryRepository,
    private val appPreferences: AppPreferences,
    private val root: LibraryRoot,
) : ViewModel() {
    /** The home destination's library. */
    constructor(repository: LibraryRepository, appPreferences: AppPreferences) :
        this(repository, appPreferences, LibraryRoot.Home)

    private val foldersLoaded = MutableStateFlow(false)
    private val notesLoaded = MutableStateFlow(false)

    /** False until the first folders and notes are read; until then an empty list does not mean an empty library. */
    val contentLoaded: StateFlow<Boolean> = combine(foldersLoaded, notesLoaded) { folders, notes -> folders && notes }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val folders: StateFlow<List<FolderEntity>> = repository.folders
        .onEach { foldersLoaded.value = true }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _selectedFolderId = MutableStateFlow<Long?>(
        when (root) {
            LibraryRoot.Recent -> RECENT_FOLDER_ID
            LibraryRoot.Home -> HOME_FOLDER_ID
            is LibraryRoot.Folder -> root.folderId
        },
    )
    val selectedFolderId: StateFlow<Long?> = _selectedFolderId.asStateFlow()
    private val _folderOpening = MutableStateFlow(0)
    /** Goes up each time a folder is opened, also when it is the open one. */
    val folderOpening: StateFlow<Int> = _folderOpening.asStateFlow()
    private var hasExplicitSelection = root is LibraryRoot.Folder
    private val _sessionLanding = MutableStateFlow<HomeLanding?>(null)
    /** Whether the folder pane lists All Notes: by its setting, or because the library starts there. */
    val showAllNotes: StateFlow<Boolean> = combine(appPreferences.showAllNotes, _sessionLanding) { show, landing ->
        show || landing == HomeLanding.ALL_NOTES
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    /** The folders the tree shows expanded, null until they are read. Remembered, and shared by every library screen. */
    val expandedFolderIds: StateFlow<Set<Long>?> = combine(repository.folders, appPreferences.expandedFolderUuids) { folders, expanded ->
        folders.filter { it.uuid in expanded }.mapTo(hashSetOf()) { it.id }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    /** Whether a wide window shows the folder pane; null until it is read, so that a hidden pane does not flash. */
    val folderPaneShown: StateFlow<Boolean?> = appPreferences.folderPaneShown
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val _folderRootScope = MutableStateFlow(FolderRootScope.HOME_FOLDER)
    private val _trashFolderId = MutableStateFlow<Long?>(null)
    val trashFolderId: StateFlow<Long?> = _trashFolderId.asStateFlow()
    private val _trashFolders = MutableStateFlow<List<FolderEntity>>(emptyList())
    val trashFolders: StateFlow<List<FolderEntity>> = _trashFolders.asStateFlow()
    private val _operationErrors = Channel<Throwable>(Channel.BUFFERED)
    val operationErrors = _operationErrors.receiveAsFlow()

    /** Recent never handles back itself: back there belongs to the navigation. */
    internal val homeBackNavigation: StateFlow<LibraryBackNavigation> = if (root == LibraryRoot.Recent) {
        MutableStateFlow(LibraryBackNavigation.Exit).asStateFlow()
    } else {
        combine(
            _selectedFolderId,
            folders,
            _sessionLanding,
            _folderRootScope,
        ) { selectedFolderId, folders, sessionLanding, folderRootScope ->
            sessionLanding?.let { landing ->
                libraryBackNavigation(selectedFolderId, folders, landing.toHomeRootSelectionId(), folderRootScope)
            } ?: LibraryBackNavigation.Pending
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            LibraryBackNavigation.Pending,
        )
    }

    private val _noteSelection = MutableStateFlow(NoteSelectionState())
    val noteSelection: StateFlow<NoteSelectionState> = _noteSelection.asStateFlow()
    private val _noteBatchEvents = Channel<NoteBatchEvent>(Channel.BUFFERED)
    val noteBatchEvents = _noteBatchEvents.receiveAsFlow()
    private var noteSelectionScope: Pair<Long?, String>? = null
    /** Bumped whenever the selection is discarded so a batch finishing later cannot write into the new scope. */
    private var noteSelectionGeneration = 0

    private val _duplicatingFolderIds = MutableStateFlow<Set<Long>>(emptySet())
    val duplicatingFolderIds: StateFlow<Set<Long>> = _duplicatingFolderIds.asStateFlow()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val notes: StateFlow<List<NoteEntity>> = combine(_selectedFolderId, _trashFolderId) { selected, trash -> selected to trash }
        .flatMapLatest { (selected, trash) ->
            if (selected == TRASH_FOLDER_ID) repository.notesForTrashFolder(trash)
            else repository.notesForSelection(selected)
        }
        .onEach { notesLoaded.value = true }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val contentMode: StateFlow<LibraryContentMode> = _selectedFolderId
        .flatMapLatest { selectedFolderId ->
            appPreferences.libraryContentMode(selectedFolderId.toLibraryLocationKey())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryContentMode.GRID)

    val sort: StateFlow<LibrarySort> = appPreferences.librarySort
        .stateIn(viewModelScope, SharingStarted.Eagerly, LibrarySort.NAME)

    /** The place of each opened note, latest first. */
    val openedOrder: StateFlow<Map<Long, Int>> = appPreferences.recentOpenedNoteIds
        .map { ids -> ids.withIndex().associate { (index, id) -> id to index } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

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
        if (root != LibraryRoot.Recent) viewModelScope.launch {
            // Only when a folder is opened or moves, from whichever screen: the user can still collapse a folder above it.
            combine(_selectedFolderId, _folderOpening, ::Pair).collectLatest { (selected, _) ->
                if (selected == null || selected < 0L) return@collectLatest
                try {
                    repository.folders.filter { all -> all.any { it.id == selected } }
                        .map { all -> FolderHierarchy(all).ancestors(selected).mapTo(hashSetOf()) { it.id } }
                        .distinctUntilChanged()
                        .collect { setFoldersExpanded(it, expanded = true) }
                } catch (failure: Throwable) {
                    if (failure is kotlinx.coroutines.CancellationException) throw failure
                    _operationErrors.send(failure)
                }
            }
        }
        if (root != LibraryRoot.Recent) viewModelScope.launch {
            try {
                val landing = appPreferences.homeLanding.first()
                if (!hasExplicitSelection) {
                    _selectedFolderId.value = selectionAfterInitialLanding(
                        currentSelection = _selectedFolderId.value,
                        hasExplicitSelection = false,
                        landing = landing,
                    )
                    _folderRootScope.value = landing.toFolderRootScope()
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
        _folderOpening.value++
        _trashFolderId.value = null
    }

    /** Goes back to where this library starts, as when its destination is selected again. */
    fun returnToRoot() {
        when (root) {
            LibraryRoot.Recent -> Unit
            // All Notes is the null selection, so no elvis here.
            LibraryRoot.Home -> selectFolder(_sessionLanding.value.let { if (it == null) HOME_FOLDER_ID else it.toHomeRootSelectionId() })
            is LibraryRoot.Folder -> selectFolder(root.folderId)
        }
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

    fun setFolderExpanded(folderId: Long, expanded: Boolean) {
        launchOperation { setFoldersExpanded(listOf(folderId), expanded) }
    }

    private suspend fun setFoldersExpanded(folderIds: Collection<Long>, expanded: Boolean) {
        if (folderIds.isEmpty()) return
        // Read here rather than from the state, which can still be empty: this also forgets deleted folders.
        val uuids = repository.folders.first().associate { it.id to it.uuid }
        val changed = folderIds.mapNotNullTo(hashSetOf()) { uuids[it] }
        val existing = uuids.values.toHashSet()
        appPreferences.updateExpandedFolderUuids { current ->
            val kept = current intersect existing
            if (expanded) kept + changed else kept - changed
        }
    }

    fun setFolderPaneShown(shown: Boolean) {
        launchOperation { appPreferences.setFolderPaneShown(shown) }
    }

    fun setContentMode(mode: LibraryContentMode) {
        val location = _selectedFolderId.value.toLibraryLocationKey()
        launchOperation { appPreferences.setLibraryContentMode(location, mode) }
    }

    fun setSort(sort: LibrarySort) {
        launchOperation { appPreferences.setLibrarySort(sort) }
    }

    /** Also expands the parent, so the new folder shows in the tree. */
    fun addFolder(
        name: String,
        parentId: Long? = null,
        iconName: String = DEFAULT_FOLDER_ICON_NAME,
        iconColor: String = DEFAULT_FOLDER_ICON_COLOR,
    ) {
        launchOperation {
            repository.addFolder(name, parentId, iconName, iconColor)
            setFoldersExpanded(listOfNotNull(parentId), expanded = true)
        }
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

    fun startNoteSelection(noteIds: Set<Long> = emptySet()) {
        _noteSelection.update { if (it.busy) it else it.copy(active = true, noteIds = noteIds, error = null) }
    }

    fun toggleNoteSelected(noteId: Long) {
        _noteSelection.update {
            if (!it.active || it.busy) it
            else it.copy(noteIds = if (noteId in it.noteIds) it.noteIds - noteId else it.noteIds + noteId)
        }
    }

    fun setSelectedNotes(noteIds: Set<Long>) {
        _noteSelection.update { if (!it.active || it.busy) it else it.copy(noteIds = noteIds) }
    }

    /** Drops ids that left the visible results; skipped while a batch is committing so the count stays stable. */
    fun retainSelectableNotes(selectableIds: Set<Long>) {
        _noteSelection.update { state ->
            if (state.busy || state.noteIds.all { it in selectableIds }) state
            else state.copy(noteIds = state.noteIds.filterTo(hashSetOf()) { it in selectableIds })
        }
    }

    fun exitNoteSelection() {
        _noteSelection.update { if (it.busy) it else NoteSelectionState() }
    }

    fun openNoteBatch(action: NoteBatchAction?) {
        _noteSelection.update {
            if (it.busy || (action != null && (!it.active || it.noteIds.isEmpty()))) it
            else it.copy(pendingAction = action, error = null)
        }
    }

    /** Selection belongs to one folder and query; the same scope after recreation keeps it. */
    fun syncNoteSelectionScope(folderId: Long?, query: String) {
        val next = folderId to query
        val previous = noteSelectionScope
        noteSelectionScope = next
        if (previous == null || previous == next) return
        noteSelectionGeneration++
        _noteSelection.update { NoteSelectionState(busy = it.busy) }
    }

    /** Runs in the caller's scope: leaving Home cancels the transaction, which rolls back. */
    suspend fun moveSelectedNotes(targetFolderId: Long?) = runNoteBatch(NoteBatchAction.MOVE) { repository.moveNotes(it, targetFolderId) }

    suspend fun trashSelectedNotes() = runNoteBatch(NoteBatchAction.TRASH) { repository.trashNotes(it) }

    private suspend fun runNoteBatch(action: NoteBatchAction, block: suspend (Set<Long>) -> Int) {
        val state = _noteSelection.value
        if (state.busy || !state.active || state.noteIds.isEmpty()) return
        val generation = noteSelectionGeneration
        _noteSelection.value = state.copy(busy = true, error = null)
        var outcome: NoteSelectionState? = null
        try {
            val count = block(state.noteIds)
            if (generation == noteSelectionGeneration) outcome = NoteSelectionState()
            _noteBatchEvents.send(NoteBatchEvent.Completed(action, count))
        } catch (failure: Throwable) {
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            val reason = (failure as? NoteBatchException)?.failure ?: NoteBatchFailure.GENERIC
            if (generation == noteSelectionGeneration) outcome = _noteSelection.value.copy(error = reason)
            else _noteBatchEvents.send(NoteBatchEvent.Failed(reason))
        } finally {
            _noteSelection.update { (outcome ?: it).copy(busy = false) }
        }
    }

    fun copyNoteToFolder(note: NoteEntity, targetFolderId: Long?) {
        launchOperation { repository.copyNoteToFolder(note, targetFolderId) }
    }
}

enum class NoteBatchAction { MOVE, TRASH }

data class NoteSelectionState(
    val active: Boolean = false,
    val noteIds: Set<Long> = emptySet(),
    val pendingAction: NoteBatchAction? = null,
    val busy: Boolean = false,
    val error: NoteBatchFailure? = null,
)

sealed interface NoteBatchEvent {
    data class Completed(val action: NoteBatchAction, val count: Int) : NoteBatchEvent
    data class Failed(val failure: NoteBatchFailure) : NoteBatchEvent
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
    landing.toHomeRootSelectionId()
}
