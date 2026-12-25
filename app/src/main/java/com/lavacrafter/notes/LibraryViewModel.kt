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
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.library.FolderHierarchy
import com.lavacrafter.notes.library.FolderMoveResult
import com.lavacrafter.notes.library.FolderAddResult
import com.lavacrafter.notes.library.FolderRootScope
import com.lavacrafter.notes.library.HOME_FOLDER_ID
import com.lavacrafter.notes.library.LibraryBackNavigation
import com.lavacrafter.notes.library.LibraryContents
import com.lavacrafter.notes.library.LibraryRepository
import com.lavacrafter.notes.library.LibraryUndo
import com.lavacrafter.notes.library.NoteBatchException
import com.lavacrafter.notes.library.NoteBatchFailure
import com.lavacrafter.notes.library.RECENT_FOLDER_ID
import com.lavacrafter.notes.library.TRASH_FOLDER_ID
import com.lavacrafter.notes.library.LibraryRoot
import com.lavacrafter.notes.library.libraryBackNavigation
import com.lavacrafter.notes.model.CanvasConfig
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
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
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
    private val _noteToShow = MutableStateFlow<Long?>(null)
    /** The places that [notes] and [contentMode] are of: they follow [selectedFolderId] a little later. */
    private val notesPlace = MutableStateFlow<Place?>(null)
    private val contentModePlace = MutableStateFlow<Place?>(null)
    /** A note of the open folder that the list should scroll to, until [onNoteShown]. Null until the list is that of the folder. */
    val noteToShow: StateFlow<Long?> = combine(_noteToShow, _selectedFolderId, notesPlace, contentModePlace) { noteId, selected, notes, mode ->
        noteId.takeIf { Place(selected).let { it == notes && it == mode } }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val _endsSearch = MutableStateFlow(false)
    /** Something is to be shown that a search could hide; the screen closes its search and calls [onSearchEnded]. */
    val endsSearch: StateFlow<Boolean> = _endsSearch.asStateFlow()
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
    private val _messages = Channel<LibraryMessage>(Channel.BUFFERED)
    /** What just happened. A new message replaces the one shown, and only the shown one can be undone. */
    val messages = _messages.receiveAsFlow()
    private var noteSelectionScope: Triple<Long?, String, Boolean>? = null
    /** Bumped whenever the selection is discarded so a batch finishing later cannot write into the new scope. */
    private var noteSelectionGeneration = 0

    private val _duplicatingFolderIds = MutableStateFlow<Set<Long>>(emptySet())
    val duplicatingFolderIds: StateFlow<Set<Long>> = _duplicatingFolderIds.asStateFlow()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val notes: StateFlow<List<NoteEntity>> = combine(_selectedFolderId, _trashFolderId) { selected, trash -> selected to trash }
        .flatMapLatest { (selected, trash) ->
            (if (selected == TRASH_FOLDER_ID) repository.notesForTrashFolder(trash) else repository.notesForSelection(selected))
                .map { Place(selected) to it }
        }
        .onEach { (place, _) -> notesLoaded.value = true; notesPlace.value = place }
        .map { (_, notes) -> notes }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _searching = MutableStateFlow(false)
    private val _searchesHere = MutableStateFlow(false)
    /** Whether a search in a folder looks only there and below; it starts with the whole library. */
    val searchesHere: StateFlow<Boolean> = _searchesHere.asStateFlow()

    /** Read only while something is searched for, null until then: the whole library, the open folder, or in Trash all of Trash. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal val searchable: StateFlow<LibraryContents?> = combine(_searching, _selectedFolderId, _searchesHere, ::Triple)
        .distinctUntilChanged()
        .flatMapLatest { (searching, selected, here) ->
            when {
                !searching -> flowOf(null)
                selected == TRASH_FOLDER_ID -> combine(repository.trashFolders, repository.trashNotes, ::LibraryContents)
                else -> combine(repository.folders, repository.allNotes) { folders, notes ->
                    LibraryContents(folders, notes).let { if (here && selected != null && selected >= 0L) it.below(selected) else it }
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** For notes that recent does not have among its own yet, as while they are imported. */
    fun notesWithIds(ids: Set<Long>): Flow<List<NoteEntity>> = repository.notesWithIds(ids)

    /** Tells whether something is searched for. */
    fun setSearching(searching: Boolean) {
        _searching.value = searching
    }

    fun setSearchesHere(here: Boolean) {
        _searchesHere.value = here
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val contentMode: StateFlow<LibraryContentMode> = _selectedFolderId
        .flatMapLatest { selectedFolderId ->
            appPreferences.libraryContentMode(selectedFolderId.toLibraryLocationKey()).map { Place(selectedFolderId) to it }
        }
        .onEach { (place, _) -> contentModePlace.value = place }
        .map { (_, mode) -> mode }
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
        _noteToShow.value = null
    }

    /** Opens a folder, null for the top level, and has the list scroll to the note if there is one. */
    fun showInFolder(folderId: Long?, noteId: Long?) {
        selectFolder(folderId ?: HOME_FOLDER_ID)
        _noteToShow.value = noteId
        _endsSearch.value = true
    }

    fun onSearchEnded() {
        _endsSearch.value = false
    }

    fun onNoteShown() {
        _noteToShow.value = null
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
        _noteToShow.value = null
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

    /** Says so when the tree would get too deep. */
    fun addFolder(
        name: String,
        parentId: Long? = null,
        iconName: String? = null,
        iconColor: String? = null,
    ) {
        launchOperation {
            if (createFolder(name, parentId, iconName, iconColor) == FolderAddResult.TooDeep) _messages.send(LibraryMessage.FolderNotAdded)
        }
    }

    /** Also expands the parent, so the new folder shows in the tree. For a caller that needs the result. */
    suspend fun createFolder(
        name: String,
        parentId: Long?,
        iconName: String? = null,
        iconColor: String? = null,
    ): FolderAddResult = repository.addFolder(name, parentId, iconName, iconColor).also {
        if (it is FolderAddResult.Added) try {
            setFoldersExpanded(listOfNotNull(parentId), expanded = true)
        } catch (failure: Exception) {
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            // The folder is there. A failure would have the caller make it once more.
        }
    }

    fun editFolder(folderId: Long, name: String? = null, iconName: String? = null, iconColor: String? = null) {
        launchOperation { repository.editFolder(folderId, name, iconName, iconColor) }
    }

    fun moveFolder(folderId: Long, targetParentId: Long?) {
        launchOperation {
            when (val result = repository.moveFolder(folderId, targetParentId)) {
                is FolderMoveResult.Moved -> _messages.send(LibraryMessage.Done(LibraryAction.MOVE_FOLDER, 1, result.undo))
                FolderMoveResult.NotAllowed -> _messages.send(LibraryMessage.FolderNotMoved)
                FolderMoveResult.Unchanged -> Unit
            }
        }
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
            val openBefore = _selectedFolderId.value
            val trashed = repository.trashFolder(folder.id) ?: return@launchOperation
            _selectedFolderId.value = selectedFolderAfterDeletion(
                selectedFolderId = _selectedFolderId.value,
                deletedFolderIds = trashed.folderIds,
                folderRootScope = _folderRootScope.value,
            )
            _messages.send(
                LibraryMessage.Done(LibraryAction.TRASH_FOLDER, 1, trashed.undo, reopenFolderId = openBefore?.takeIf { it in trashed.folderIds }),
            )
        }
    }

    /** Null until the settings are read. */
    val defaultPaper: StateFlow<NotePageDefaults?> = repository.defaultPaper
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val defaultCanvasConfig: StateFlow<CanvasConfig?> = repository.defaultCanvasConfig
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** [paper] null takes that of the settings; [keepAs] also makes it that of later notes. */
    fun createNote(
        title: String,
        folderId: Long?,
        paper: NotePageDefaults? = null,
        keepAs: CanvasConfig? = null,
        infinite: Boolean = false,
    ): Flow<Long> = flow {
        try {
            if (paper != null && keepAs != null) repository.setDefaultPaper(paper, keepAs)
            val noteId = if (paper == null) repository.createNote(title, folderId) else repository.createNote(title, folderId, paper, infinite)
            // Also when it cannot be opened, as with too many notes open: recent would not have it otherwise.
            try {
                repository.recordOpened(noteId)
            } catch (failure: java.io.IOException) {
                // The note is there: reported as failed, it would be made again.
                android.util.Log.w("LibraryViewModel", "cannot record the new note as opened noteId=$noteId", failure)
            }
            emit(noteId)
        } catch (failure: Throwable) {
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            _operationErrors.send(failure)
        }
    }

    fun deleteNote(note: NoteEntity) {
        launchOperation {
            repository.deleteNote(note)?.let { _messages.send(LibraryMessage.Done(LibraryAction.TRASH_NOTES, 1, it)) }
        }
    }

    /** Takes back what [message] tells of, and returns to the folder that its deletion closed. */
    fun undo(message: LibraryMessage.Done) = launchOperation {
        if (repository.undo(message.undo) == 0) {
            _messages.send(LibraryMessage.NothingUndone)
            return@launchOperation
        }
        val folderId = message.reopenFolderId ?: return@launchOperation
        // Opening it while it still counts as deleted would open the start instead.
        withTimeoutOrNull(2_000) { trashFolders.first { folders -> folders.none { it.id == folderId } } } ?: return@launchOperation
        if (_selectedFolderId.value == _folderRootScope.value.selectionId) selectFolder(folderId)
    }

    fun restoreNote(noteId: Long) {
        launchOperation { tellRestored(repository.restoreNote(noteId)) }
    }

    fun restoreNote(noteId: Long, targetFolderId: Long?) = launchOperation { tellRestored(repository.restoreNote(noteId, targetFolderId)) }

    private suspend fun tellRestored(folderId: Long?) {
        val folder = folderId?.let { id -> repository.folders.first().firstOrNull { it.id == id } }
        _messages.send(LibraryMessage.Restored(folder?.name))
    }

    fun restoreTrashFolder(folderId: Long) = launchOperation {
        val parentId = trashFolders.value.firstOrNull { it.id == folderId }?.parentId
        val restoredTo = repository.restoreFolderSubtree(folderId)
        tellRestored(restoredTo)
        reconcileTrashSelection(folderId, parentId)
    }
    fun restoreTrashFolder(folderId: Long, targetParentId: Long?) = launchOperation {
        val parentId = trashFolders.value.firstOrNull { it.id == folderId }?.parentId
        val restoredTo = repository.restoreFolderSubtree(folderId, targetParentId)
        tellRestored(restoredTo)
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

    /** By ID, as the note may be in another place than the one shown. */
    fun renameNote(noteId: Long, title: String) {
        launchOperation { repository.renameNote(noteId, title) }
    }

    /** The note wherever it is, null in Trash. */
    fun note(noteId: Long): Flow<NoteEntity?> = repository.allNotes.map { notes -> notes.firstOrNull { it.id == noteId } }.distinctUntilChanged()

    fun duplicateNote(note: NoteEntity) {
        launchOperation { repository.duplicateNote(note) }
    }

    fun moveNote(note: NoteEntity, targetFolderId: Long?) {
        launchOperation {
            repository.moveNote(note, targetFolderId)?.let { _messages.send(LibraryMessage.Done(LibraryAction.MOVE_NOTES, 1, it)) }
        }
    }

    /** Moves notes that were dragged; the selection has its own [moveSelectedNotes]. */
    fun moveNotes(noteIds: Set<Long>, targetFolderId: Long?) = launchNotesOperation {
        repository.moveNotes(noteIds, targetFolderId).takeIf { it.from.isNotEmpty() }
            ?.let { LibraryMessage.Done(LibraryAction.MOVE_NOTES, it.from.size, it) }
    }

    fun trashNotes(noteIds: Set<Long>) = launchNotesOperation {
        LibraryMessage.Done(LibraryAction.TRASH_NOTES, noteIds.size, repository.trashNotes(noteIds))
    }

    private fun launchNotesOperation(block: suspend () -> LibraryMessage.Done?) = launchOperation {
        try {
            block()?.let { _messages.send(it) }
        } catch (failure: NoteBatchException) {
            _messages.send(LibraryMessage.NotesFailed(failure.failure))
        }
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

    /** Opens or closes the choice of the folder that the selected notes move to. */
    fun setChoosingDestination(choosing: Boolean) {
        _noteSelection.update {
            if (it.busy || (choosing && (!it.active || it.noteIds.isEmpty()))) it
            else it.copy(choosingDestination = choosing, error = null)
        }
    }

    /** Selection belongs to one folder and query, and to where that looks; the same scope after recreation keeps it. */
    fun syncNoteSelectionScope(folderId: Long?, query: String, searchesHere: Boolean = false) {
        val next = Triple(folderId, query, searchesHere)
        val previous = noteSelectionScope
        noteSelectionScope = next
        if (previous == null || previous == next) return
        noteSelectionGeneration++
        _noteSelection.update { NoteSelectionState(busy = it.busy) }
    }

    /** Runs in the caller's scope: leaving Home cancels the transaction, which rolls back. */
    suspend fun moveSelectedNotes(targetFolderId: Long?) = runNoteBatch { noteIds ->
        repository.moveNotes(noteIds, targetFolderId).takeIf { it.from.isNotEmpty() }
            ?.let { LibraryMessage.Done(LibraryAction.MOVE_NOTES, it.from.size, it) }
    }

    suspend fun trashSelectedNotes() = runNoteBatch { noteIds ->
        repository.trashNotes(noteIds).let { LibraryMessage.Done(LibraryAction.TRASH_NOTES, it.noteIds.size, it) }
    }

    private suspend fun runNoteBatch(block: suspend (Set<Long>) -> LibraryMessage.Done?) {
        val state = _noteSelection.value
        if (state.busy || !state.active || state.noteIds.isEmpty()) return
        val generation = noteSelectionGeneration
        _noteSelection.value = state.copy(busy = true, error = null)
        var outcome: NoteSelectionState? = null
        try {
            val done = block(state.noteIds)
            if (generation == noteSelectionGeneration) outcome = NoteSelectionState()
            done?.let { _messages.send(it) }
        } catch (failure: Throwable) {
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            val reason = (failure as? NoteBatchException)?.failure ?: NoteBatchFailure.GENERIC
            if (generation == noteSelectionGeneration) outcome = _noteSelection.value.copy(error = reason)
            else _messages.send(LibraryMessage.NotesFailed(reason))
        } finally {
            _noteSelection.update { (outcome ?: it).copy(busy = false) }
        }
    }

    fun copyNoteToFolder(note: NoteEntity, targetFolderId: Long?) {
        launchOperation {
            repository.copyNoteToFolder(note, targetFolderId)
            _messages.send(LibraryMessage.NoteCopied)
        }
    }
}

/** A selection of the library; its null, All Notes, is a place too. */
private data class Place(val folderId: Long?)

enum class LibraryAction { MOVE_NOTES, TRASH_NOTES, MOVE_FOLDER, TRASH_FOLDER }

data class NoteSelectionState(
    val active: Boolean = false,
    val noteIds: Set<Long> = emptySet(),
    val choosingDestination: Boolean = false,
    val busy: Boolean = false,
    val error: NoteBatchFailure? = null,
)

sealed interface LibraryMessage {
    /** [reopenFolderId]: the open folder that the deletion closed. */
    data class Done(val action: LibraryAction, val count: Int, val undo: LibraryUndo, val reopenFolderId: Long? = null) : LibraryMessage
    data class NotesFailed(val failure: NoteBatchFailure) : LibraryMessage
    /** Out of Trash, into the folder of this name; null is the top level. */
    data class Restored(val folderName: String?) : LibraryMessage
    /** The tree would get too deep. */
    data object FolderNotMoved : LibraryMessage
    /** The same for a new folder. */
    data object FolderNotAdded : LibraryMessage
    data object NoteCopied : LibraryMessage
    /** Everything was changed again after the action. */
    data object NothingUndone : LibraryMessage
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
