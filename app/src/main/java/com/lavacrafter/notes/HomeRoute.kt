// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntRect
import com.lavacrafter.notes.app.PdfImportPreviewUiState
import com.lavacrafter.notes.app.PdfImportPreviewViewModel
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.LibrarySort
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.library.FolderHierarchy
import com.lavacrafter.notes.library.HOME_FOLDER_ID
import com.lavacrafter.notes.library.LibraryBackNavigation
import com.lavacrafter.notes.library.LibraryCleanupFailure
import com.lavacrafter.notes.library.LibraryPdfImportCoordinator
import com.lavacrafter.notes.library.LibraryPdfImportViewModel
import com.lavacrafter.notes.library.MAX_FOLDER_DEPTH
import com.lavacrafter.notes.library.NoteBatchFailure
import com.lavacrafter.notes.library.RECENT_FOLDER_ID
import com.lavacrafter.notes.library.TRASH_FOLDER_ID
import com.lavacrafter.notes.library.handlesBackInLibrary
import com.lavacrafter.notes.library.ui.CreateFolder
import com.lavacrafter.notes.library.ui.FolderEditPanel
import com.lavacrafter.notes.library.ui.FolderFormState
import com.lavacrafter.notes.library.ui.FolderPickerAction
import com.lavacrafter.notes.library.ui.FolderPickerDialog
import com.lavacrafter.notes.library.ui.FolderPlace
import com.lavacrafter.notes.library.ui.LibraryDragItem
import com.lavacrafter.notes.library.ui.NameFormState
import com.lavacrafter.notes.library.ui.NamePanel
import com.lavacrafter.notes.library.ui.folderDestinations
import com.lavacrafter.notes.library.ui.FolderDestinations
import com.lavacrafter.notes.library.ui.LibraryDragOverlay
import com.lavacrafter.notes.library.ui.LibraryDragState
import com.lavacrafter.notes.library.ui.LibraryDropTarget
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.library.ui.NewNotePanel
import com.lavacrafter.notes.library.ui.NewNoteFormState
import com.lavacrafter.notes.library.ui.newNoteTitle
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.library.ui.coversLibraryDropTargets
import com.lavacrafter.notes.model.CanvasFormat
import com.lavacrafter.notes.library.ui.HomeNoteSelectionBar
import com.lavacrafter.notes.library.ui.LibraryContent
import com.lavacrafter.notes.library.ui.LibraryEntryKind
import com.lavacrafter.notes.library.ui.LibraryEntryUiModel
import com.lavacrafter.notes.library.ui.LibraryPathItem
import com.lavacrafter.notes.library.ui.LibraryTitleBar
import com.lavacrafter.notes.library.ui.OnPlaceChange
import com.lavacrafter.notes.library.ui.filteredAndSorted
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.ui.design.component.LavaActionConfirmation
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import com.lavacrafter.notes.ui.design.component.LavaFabMenu
import com.lavacrafter.notes.ui.design.component.LavaFabMenuAction
import com.lavacrafter.notes.ui.design.component.LavaMenu
import com.lavacrafter.notes.ui.design.component.LavaMenuAnchor
import com.lavacrafter.notes.ui.design.component.LavaPanelAnchor
import com.lavacrafter.notes.ui.design.component.LocalLavaMenuAnchor
import com.lavacrafter.notes.ui.design.component.lavaFocusIndicator
import com.lavacrafter.notes.workspace.WorkspaceId
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HomeRoute(
    onNavigateToCanvas: (Long) -> Unit,
    windowClass: LavaWindowClass,
    viewModel: LibraryViewModel,
    pdfImportCoordinator: LibraryPdfImportCoordinator,
    stagePdfImportPreview: suspend (android.net.Uri) -> com.lavacrafter.notes.data.PdfImportPreview?,
    workspaceViewModel: WorkspaceViewModel,
    onNavigateToWorkspace: (WorkspaceId) -> Unit,
    initialFolderId: Long? = null,
    onInitialFolderBack: (() -> Unit)? = null,
    /** False on recent, which shows Recent only and has no folder pane. */
    showFolderPane: Boolean = true,
    rootTag: String? = AutomationTags.homeRoot,
    /** Settings at the top end, for windows where the bottom bar has no room for it. */
    onOpenSettings: (() -> Unit)? = null,
    /** Where the empty Recent view sends the user: the home destination. */
    onOpenHome: () -> Unit = {},
    /** Opens a note that was just made, and returns once it is open or cannot be. */
    onOpenNewNote: suspend (Long) -> Unit = { onNavigateToCanvas(it) },
) {
    val folders by viewModel.folders.collectAsState()
    val notes by viewModel.notes.collectAsState()
    val contentLoaded by viewModel.contentLoaded.collectAsState()
    val showAllNotes by viewModel.showAllNotes.collectAsState()
    val expandedFolderIds by viewModel.expandedFolderIds.collectAsState()
    val folderOpening by viewModel.folderOpening.collectAsState()
    val folderPaneShown by viewModel.folderPaneShown.collectAsState()
    val selectedFolderId by viewModel.selectedFolderId.collectAsState()
    val trashFolderId by viewModel.trashFolderId.collectAsState()
    val trashFolders by viewModel.trashFolders.collectAsState()
    val homeBackNavigation by viewModel.homeBackNavigation.collectAsState()
    val contentMode by viewModel.contentMode.collectAsState()
    val duplicatingFolderIds by viewModel.duplicatingFolderIds.collectAsState()
    val catalogWorkspaces by workspaceViewModel.catalogWorkspaces.collectAsState()
    val scope = rememberCoroutineScope()
    val importSummaryTemplate = stringResource(R.string.home_import_summary)
    val cleanupFailureMessage = stringResource(R.string.home_cleanup_committed_failure)
    val retryCleanupLabel = stringResource(R.string.home_retry_cleanup)
    val operationFailureMessage = stringResource(R.string.home_operation_failed)
    val unsavedStrokesMessage = stringResource(R.string.canvas_change_waits_for_strokes)
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(viewModel) {
        viewModel.operationErrors.collect { failure ->
            if (failure is LibraryCleanupFailure) {
                val result = snackbarHostState.showSnackbar(
                    message = cleanupFailureMessage,
                    actionLabel = retryCleanupLabel,
                    withDismissAction = true,
                )
                if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                    viewModel.retryCleanup(failure.failuresByNoteId.keys.toList())
                }
            } else if (failure is com.lavacrafter.notes.data.UnsavedStrokesException) {
                snackbarHostState.showSnackbar(unsavedStrokesMessage)
            } else snackbarHostState.showSnackbar(failure.message ?: operationFailureMessage)
        }
    }
    val menuAnchor = remember { LavaMenuAnchor() }
    // Where the open panel belongs. In a window of another size that is another place.
    val windowSize = LocalWindowInfo.current.containerSize
    var panelBounds by remember(windowSize) { mutableStateOf<IntRect?>(null) }
    var createButtonBounds by remember { mutableStateOf<IntRect?>(null) }
    var noteRename by rememberSaveable(stateSaver = NameFormState.Saver) { mutableStateOf<NameFormState?>(null) }
    var workspaceRename by rememberSaveable(stateSaver = NameFormState.Saver) { mutableStateOf<NameFormState?>(null) }
    var folderForm by rememberSaveable(stateSaver = FolderFormState.Saver) { mutableStateOf<FolderFormState?>(null) }
    var noteToPlaceId by rememberSaveable { mutableStateOf<Long?>(null) }
    var folderToMoveId by rememberSaveable { mutableStateOf<Long?>(null) }
    // Here and saved, as the panel does not outlive a change of the window's form, nor the activity every one.
    var showNewNotePanel by rememberSaveable { mutableStateOf(false) }
    var newNoteForm by rememberSaveable(stateSaver = NewNoteFormState.Saver) { mutableStateOf<NewNoteFormState?>(null) }
    var keepNewNoteForm by rememberSaveable { mutableStateOf(false) }
    // Where the panel puts the note, until another folder is chosen that of the screen.
    var newNoteFolderId by rememberSaveable { mutableStateOf<Long?>(null) }
    var newNoteFolderChosen by rememberSaveable { mutableStateOf(false) }
    var choosingNewNoteFolder by rememberSaveable { mutableStateOf(false) }
    var creatingNote by remember { mutableStateOf(false) }
    var folderForDelete by remember { mutableStateOf<FolderEntity?>(null) }
    var showCreateMenu by remember { mutableStateOf(false) }
    val searchTextFieldState = rememberTextFieldState()
    // Starts with a restored search, whose results then keep their place.
    var searchQuery by remember { mutableStateOf(searchTextFieldState.text.toString()) }
    var searching by rememberSaveable { mutableStateOf(false) }
    val closeSearch = {
        searching = false
        searchTextFieldState.clearText()
        searchQuery = ""
    }
    // A search belongs to the place it was made in. Until the landing place is read, home is not where the user is.
    OnPlaceChange(selectedFolderId to trashFolderId, known = homeBackNavigation != LibraryBackNavigation.Pending, closeSearch)
    var contentScrolled by remember { mutableStateOf(false) }
    // Recent keeps its own sort so it always opens in open order without changing the folders' choice.
    val librarySort by viewModel.sort.collectAsState()
    val openedOrder by viewModel.openedOrder.collectAsState()
    var recentSort by rememberSaveable { mutableStateOf(LibrarySort.RECENTLY_OPENED) }
    val inRecent = selectedFolderId == RECENT_FOLDER_ID
    val sort = if (inRecent) recentSort else librarySort
    val pdfImports: LibraryPdfImportViewModel = androidx.lifecycle.viewmodel.compose.viewModel(
        key = "pdf-import-home",
        factory = LibraryPdfImportViewModel.factory(pdfImportCoordinator),
    )
    val pdfImportState by pdfImports.state.collectAsState()
    val importingNoteIds by pdfImportCoordinator.importingNoteIds.collectAsState()
    var permanentFolder by remember { mutableStateOf<FolderEntity?>(null) }
    var restoreFolderId by rememberSaveable { mutableStateOf<Long?>(null) }
    var restoreNoteId by rememberSaveable { mutableStateOf<Long?>(null) }
    var showRestorePicker by rememberSaveable { mutableStateOf(false) }
    val noteSelection by viewModel.noteSelection.collectAsState()
    val defaultPaper by viewModel.defaultPaper.collectAsState()
    val defaultCanvasConfig by viewModel.defaultCanvasConfig.collectAsState()
    fun emptyNewNoteForm() = defaultPaper?.let { paper -> defaultCanvasConfig?.let { NewNoteFormState(paper, it) } }
    // Opened before the settings were read.
    LaunchedEffect(showNewNotePanel, defaultPaper, defaultCanvasConfig) {
        if (showNewNotePanel && newNoteForm == null) newNoteForm = emptyNewNoteForm()
    }
    val selectingNotes = noteSelection.active
    val batchBusy = noteSelection.busy
    val context = LocalContext.current
    val resources = context.resources
    val selectableNoteIds = remember(notes, importingNoteIds, searchQuery) {
        val query = searchQuery.trim()
        notes.filter { it.deletedAt == null && it.id !in importingNoteIds && it.title.contains(query, ignoreCase = true) }.mapTo(hashSetOf()) { it.id }
    }
    LaunchedEffect(selectedFolderId, searchQuery) { viewModel.syncNoteSelectionScope(selectedFolderId, searchQuery) }
    LaunchedEffect(selectableNoteIds) { viewModel.retainSelectableNotes(selectableNoteIds) }
    LaunchedEffect(viewModel) {
        // The next message takes the place of the one that is showing.
        viewModel.messages.collectLatest { message ->
            when (message) {
                is LibraryMessage.Done -> {
                    val text = when (message.action) {
                        LibraryAction.MOVE_NOTES -> resources.getQuantityString(R.plurals.home_notes_moved, message.count, message.count)
                        LibraryAction.TRASH_NOTES -> resources.getQuantityString(R.plurals.home_notes_trashed, message.count, message.count)
                        LibraryAction.MOVE_FOLDER -> resources.getString(R.string.home_folder_moved)
                        LibraryAction.TRASH_FOLDER -> resources.getString(R.string.home_folder_trashed)
                    }
                    val result = snackbarHostState.showSnackbar(
                        text, actionLabel = resources.getString(R.string.home_undo), duration = SnackbarDuration.Long,
                    )
                    if (result == SnackbarResult.ActionPerformed) viewModel.undo(message)
                }
                is LibraryMessage.NotesFailed -> snackbarHostState.showSnackbar(resources.getString(message.failure.messageRes()))
                LibraryMessage.FolderNotMoved -> snackbarHostState.showSnackbar(resources.getString(R.string.home_folder_not_moved, MAX_FOLDER_DEPTH))
                LibraryMessage.FolderNotAdded -> snackbarHostState.showSnackbar(resources.getString(R.string.home_folder_not_added, MAX_FOLDER_DEPTH))
                LibraryMessage.NoteCopied -> snackbarHostState.showSnackbar(resources.getString(R.string.home_note_copied))
                LibraryMessage.NothingUndone -> snackbarHostState.showSnackbar(resources.getString(R.string.home_nothing_undone))
            }
        }
    }

    BackHandler(enabled = homeBackNavigation.handlesBackInLibrary()) {
        viewModel.navigateBackInLibrary()
    }
    BackHandler(enabled = selectedFolderId == TRASH_FOLDER_ID && trashFolderId != null) {
        viewModel.navigateBackInTrash()
    }
    BackHandler(enabled = onInitialFolderBack != null && selectedFolderId == initialFolderId) {
        onInitialFolderBack?.invoke()
    }

    BackHandler(enabled = searching) { closeSearch() }

    BackHandler(enabled = selectingNotes) { viewModel.exitNoteSelection() }

    // Each picked PDF opens on the page-selection screen; the chosen pages of each become a note.
    val pdfImportPreview: PdfImportPreviewViewModel = androidx.lifecycle.viewmodel.compose.viewModel(
        key = "pdf-import-preview-home",
        factory = PdfImportPreviewViewModel.factory(stagePdfImportPreview),
    )
    val pdfImportPreviewState by pdfImportPreview.state.collectAsState()
    // The folder shown when the picker opened. The navigation stays usable while pages are chosen.
    var pdfTargetFolderId by rememberSaveable { mutableStateOf<Long?>(null) }
    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) pdfImportPreview.open(uris, pdfTargetFolderId)
    }
    fun importChosenPdfPages() {
        val choice = pdfImportPreview.take() ?: return
        pdfImports.import(choice)
    }
    // A file that could not be read counts as failed when the user moves past it.
    fun countUnreadablePdf() {
        if (pdfImportPreviewState is PdfImportPreviewUiState.Failed) pdfImports.countUnreadable()
    }
    LaunchedEffect(pdfImportPreviewState, pdfImportState.running) {
        if (pdfImportPreviewState != PdfImportPreviewUiState.Idle) return@LaunchedEffect
        val outcome = pdfImports.takeOutcome() ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(
            String.format(Locale.getDefault(), importSummaryTemplate, outcome.imported, outcome.failed)
        )
    }

    val folderHierarchy = remember(folders) { FolderHierarchy(folders) }

    @Composable
    fun noteContextActions(note: NoteEntity): List<LavaContextAction> = if (note.deletedAt == null) {
        listOf(
            LavaContextAction("select", stringResource(R.string.home_select_notes), { viewModel.startNoteSelection(setOf(note.id)); showCreateMenu = false }),
            LavaContextAction("rename", stringResource(R.string.home_rename), { panelBounds = menuAnchor.bounds; noteRename = NameFormState(note.id.toString(), note.title) }),
            LavaContextAction("duplicate", stringResource(R.string.home_duplicate), { viewModel.duplicateNote(note) }),
            LavaContextAction("move", stringResource(R.string.home_move_or_copy_to), { noteToPlaceId = note.id }),
            LavaContextAction(
                id = "trash",
                label = stringResource(R.string.home_move_to_trash),
                onClick = { viewModel.deleteNote(note) },
                destructive = true,
                confirmation = null,
            ),
        )
    } else {
        listOf(
            LavaContextAction("restore", stringResource(R.string.home_restore), { restoreNoteId = note.id }),
            LavaContextAction("restore-to", stringResource(R.string.trash_restore_to), { restoreNoteId = note.id; showRestorePicker = true }),
            LavaContextAction(
                id = "delete",
                label = stringResource(R.string.home_delete_permanently),
                onClick = { viewModel.deleteNote(note) },
                destructive = true,
                confirmation = LavaActionConfirmation(
                    title = stringResource(R.string.home_delete_permanently_confirmation_title),
                    message = stringResource(R.string.home_delete_permanently_confirmation_message),
                    confirmLabel = stringResource(R.string.home_delete_permanently_confirmation_confirm),
                ),
            ),
        )
    }
    @Composable
    fun folderContextActions(folder: FolderEntity): List<LavaContextAction> = listOfNotNull(
        LavaContextAction("edit", stringResource(R.string.home_edit), { panelBounds = menuAnchor.bounds; folderForm = FolderFormState.edit(folder) }),
        LavaContextAction("new-subfolder", stringResource(R.string.home_new_subfolder), { panelBounds = menuAnchor.bounds; folderForm = FolderFormState.new(folder) })
            .takeIf { (folderHierarchy.depth(folder.id) ?: 0) < MAX_FOLDER_DEPTH - 1 },
        LavaContextAction("duplicate", stringResource(R.string.home_duplicate), { viewModel.duplicateFolder(folder.id) }, enabled = folder.id !in duplicatingFolderIds),
        LavaContextAction("move", stringResource(R.string.home_move_to), { folderToMoveId = folder.id }),
        LavaContextAction(
            id = "delete",
            label = stringResource(R.string.home_delete),
            onClick = { folderForDelete = folder },
            destructive = true,
            confirmation = null,
        ),
    )

    val drag = remember { LibraryDragState() }
    SideEffect {
        drag.hierarchy = folderHierarchy
        drag.onDrop = { item, target ->
            when (item) {
                is LibraryDragItem.Folder -> when (target) {
                    is LibraryDropTarget.Folder -> viewModel.moveFolder(item.folder.id, target.id)
                    LibraryDropTarget.Trash -> folderForDelete = item.folder
                }
                is LibraryDragItem.Notes -> {
                    // As with the bar's own actions, the selection ends once that is done, and stays if it fails.
                    if (selectingNotes) {
                        viewModel.setSelectedNotes(item.ids)
                        scope.launch {
                            when (target) {
                                is LibraryDropTarget.Folder -> viewModel.moveSelectedNotes(target.id)
                                LibraryDropTarget.Trash -> viewModel.trashSelectedNotes()
                            }
                        }
                    } else when (target) {
                        is LibraryDropTarget.Folder -> viewModel.moveNotes(item.ids, target.id)
                        LibraryDropTarget.Trash -> viewModel.trashNotes(item.ids)
                    }
                }
            }
        }
    }
    // Trash has its own rules for putting things back, and recent has nowhere to drop.
    val dragHere = drag.takeIf { showFolderPane && selectedFolderId != TRASH_FOLDER_ID && !batchBusy }
    fun dragItem(entry: LibraryEntryUiModel): LibraryDragItem? {
        entry.folder?.let { return LibraryDragItem.Folder(it) }
        val note = entry.note ?: return null
        val ids = if (selectingNotes) noteSelection.noteIds + note.id else setOf(note.id)
        return LibraryDragItem.Notes(ids, notes.filter { it.id in ids }.mapTo(hashSetOf()) { it.folderId }, note.title)
    }

    /** Makes the note and opens it. A second tap before it is open makes no second note. One of [onMade] and [onFailed] follows. */
    fun createNote(
        title: String,
        folderId: Long?,
        paper: NotePageDefaults? = null,
        keepAs: CanvasConfig? = null,
        infinite: Boolean = false,
        onMade: () -> Unit = {},
        onFailed: () -> Unit = {},
    ) {
        if (creatingNote) return
        creatingNote = true
        var made = false
        scope.launch {
            try {
                viewModel.createNote(title.ifBlank { newNoteTitle(context) }, folderId, paper, keepAs, infinite).collect {
                    made = true
                    onMade()
                    onOpenNewNote(it)
                }
                if (!made) onFailed()
            } finally {
                creatingNote = false
            }
        }
    }
    fun createNoteHere() = createNote("", selectedFolderId?.takeIf { it >= 0L })

    val canCreateInCurrentLocation = selectedFolderId != RECENT_FOLDER_ID && selectedFolderId != TRASH_FOLDER_ID
    val floatingHeight = if (selectingNotes) FloatingControlsHeight else if (canCreateInCurrentLocation) CreateButtonsHeight else 0.dp

    val screen: @Composable (onToggleSidebar: (() -> Unit)?) -> Unit = { onToggleSidebar ->
        Scaffold(
            modifier = Modifier.automationTag(rootTag),
            topBar = {
                Column {
                val shownFolder = folders.firstOrNull { it.id == selectedFolderId }
                LibraryTitleBar(
                    title = homeScopeTitle(selectedFolderId, folders),
                    path = shownFolder?.let { homePath(it, folders, viewModel::selectFolder) }.orEmpty(),
                    folder = shownFolder,
                    collapsed = { contentScrolled },
                    queryState = searchTextFieldState,
                    searching = searching,
                    onSearchingChange = { if (it) searching = true else closeSearch() },
                    searchPlaceholder = homeSearchPlaceholder(selectedFolderId, folders),
                    onQueryChange = { searchQuery = it },
                    mode = contentMode,
                    onModeChange = viewModel::setContentMode,
                    sort = sort,
                    onSortChange = { if (inRecent) recentSort = it else viewModel.setSort(it) },
                    onToggleSidebar = onToggleSidebar,
                    onOpenSettings = onOpenSettings,
                    onSelectNotes = if (!selectingNotes && selectedFolderId != TRASH_FOLDER_ID && selectableNoteIds.isNotEmpty()) ({ viewModel.startNoteSelection(); showCreateMenu = false }) else null,
                    folderActions = if (selectingNotes) emptyList() else shownFolder?.let { folderContextActions(it) }.orEmpty(),
                )
                }
            },
            // The scaffold already keeps it above the system bars, so only the rest of the keyboard counts.
            snackbarHost = {
                // It would lie over the open create menu; it comes back, with its whole time, once that is closed.
                if (!(showCreateMenu && canCreateInCurrentLocation && !selectingNotes)) SnackbarHost(
                    snackbarHostState,
                    Modifier.consumeWindowInsets(ScaffoldDefaults.contentWindowInsets).imePadding()
                        // Above the create button and the selection bar, which stay in use meanwhile.
                        .padding(bottom = floatingHeight)
                        .coversLibraryDropTargets(drag)
                        .testTag("home-snackbars"),
                )
            },
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .consumeWindowInsets(padding)
                    .background(MaterialTheme.colorScheme.surface),
            ) {
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val compactWorkspaceLayout = maxHeight <= 400.dp
                    val density = LocalDensity.current
                    val ime = WindowInsets.ime
                    val availableHeight = maxHeight
                    val onlyResults by remember(density, ime, availableHeight) {
                        derivedStateOf {
                            showsOnlySearchResults(searchQuery, with(density) { ime.getBottom(density).toDp() }, availableHeight)
                        }
                    }
                    // The search is typed with its results below, so they end above the keyboard.
                    Column(modifier = Modifier.fillMaxSize().imePadding()) {
                    if (selectedFolderId == TRASH_FOLDER_ID && trashFolderId != null) TrashBreadcrumb(
                        folders = trashFolders,
                        folderId = trashFolderId,
                        onSelect = viewModel::selectTrashFolder,
                    )
                    val workspaces = homeWorkspaceScope(selectedFolderId, catalogWorkspaces)
                    val selectedFolder = selectedFolderId
                    val childFolders = folders
                        .filter { folder ->
                            when {
                                selectedFolder == null || selectedFolder == HOME_FOLDER_ID -> folder.parentId == null
                                selectedFolder >= 0L -> folder.parentId == selectedFolder
                                else -> false
                            }
                        }
                    val displayedFolders = if (selectedFolder == TRASH_FOLDER_ID) {
                        trashChildren(trashFolders, trashFolderId)
                    } else childFolders
                    val folderNames = remember(folders) { folders.associate { it.id to it.name } }
                    val entries = (
                        displayedFolders.map { folder ->
                            LibraryEntryUiModel(
                                id = "folder:${folder.id}", kind = LibraryEntryKind.FOLDER, title = folder.name,
                                createdAt = null, secondaryInfo = null, folder = folder,
                                deleted = selectedFolderId == TRASH_FOLDER_ID,
                                contextActions = if (selectedFolderId == TRASH_FOLDER_ID) listOf(
                                    LavaContextAction("restore", stringResource(R.string.home_restore), { restoreFolderId = folder.id }),
                                    LavaContextAction("restore-to", stringResource(R.string.trash_restore_to), { restoreFolderId = folder.id; showRestorePicker = true }),
                                    LavaContextAction("delete-permanently", stringResource(R.string.home_delete_permanently), { permanentFolder = folder }, destructive = true),
                                ) else folderContextActions(folder),
                                onOpen = { if (selectedFolderId == TRASH_FOLDER_ID) viewModel.selectTrashFolder(folder.id) else viewModel.selectFolder(folder.id) },
                            )
                        } + notes.filterNot { it.id in importingNoteIds }.map { note ->
                            LibraryEntryUiModel(
                                id = "note:${note.id}", kind = LibraryEntryKind.NOTE, title = note.title,
                                createdAt = note.createdAt, note = note,
                                // Only where the notes come from different folders.
                                secondaryInfo = if (selectedFolderId == null || inRecent) folderNames[note.folderId] else null,
                                contextActions = noteContextActions(note),
                                onOpen = {
                                    if (selectingNotes) viewModel.toggleNoteSelected(note.id)
                                    else if (canOpenLibraryNote(note, selectedFolderId)) onNavigateToCanvas(note.id)
                                },
                                selected = if (selectingNotes) note.id in noteSelection.noteIds else null,
                                selectionEnabled = !batchBusy,
                                deleted = selectedFolderId == TRASH_FOLDER_ID,
                            )
                        }
                    ).filteredAndSorted(searchQuery, sort, openedOrder.takeUnless { inRecent })
                    LibraryContent(
                        mode = contentMode,
                        entries = entries,
                        modifier = Modifier.weight(1f).testTag("library-content"),
                        loading = !contentLoaded,
                        isSearchResult = searchQuery.isNotBlank(),
                        location = selectedFolderId to trashFolderId,
                        query = searchQuery,
                        onScrolledChange = { contentScrolled = it },
                        bottomInset = floatingHeight,
                        drag = dragHere,
                        dragItem = { dragItem(it) },
                        header = if (onlyResults || searchQuery.isNotBlank() || workspaces.none { it.tabs.isNotEmpty() }) null else ({
                            Column {
                                HomeWorkspaceSection(
                                    workspaces = workspaces,
                                    compact = compactWorkspaceLayout,
                                    onOpen = onNavigateToWorkspace,
                                    onSetPinned = workspaceViewModel::setWorkspacePinned,
                                    onRename = { panelBounds = null; workspaceRename = NameFormState(it.workspaceId.value, it.metadata.name) },
                                    onDelete = workspaceViewModel::deleteWorkspace,
                                )
                            }
                        }),
                        emptyActionLabel = stringResource(
                            when {
                                canCreateInCurrentLocation -> R.string.home_new_note
                                inRecent -> R.string.app_nav_home
                                else -> R.string.home_folder
                            },
                        ),
                        onEmptyAction = when {
                            canCreateInCurrentLocation -> { { createNoteHere() } }
                            inRecent -> onOpenHome
                            else -> { { viewModel.selectFolder(HOME_FOLDER_ID) } }
                        },
                    )
                    if (selectedFolderId == TRASH_FOLDER_ID) TrashRetentionNotice()
                }
                }
                if (selectingNotes) HomeNoteSelectionBar(
                    count = noteSelection.noteIds.size,
                    allSelected = noteSelection.noteIds.size == selectableNoteIds.size,
                    busy = batchBusy,
                    error = noteSelection.error?.takeUnless { noteSelection.choosingDestination }?.let { stringResource(it.messageRes()) },
                    onSelectAll = { viewModel.setSelectedNotes(selectableNoteIds) },
                    onClear = { viewModel.setSelectedNotes(emptySet()) },
                    onMove = { viewModel.setChoosingDestination(true) },
                    onDelete = { scope.launch { viewModel.trashSelectedNotes() } },
                    onClose = viewModel::exitNoteSelection,
                    modifier = Modifier.align(Alignment.BottomCenter).imePadding().padding(horizontal = 12.dp, vertical = 12.dp).coversLibraryDropTargets(drag),
                )
                if (canCreateInCurrentLocation && !selectingNotes) {
                    Box(Modifier.align(Alignment.BottomEnd).padding(16.dp).onGloballyPositioned { createButtonBounds = it.boundsInWindow().roundToIntRect() }) {
                    LavaFabMenu(
                        expanded = showCreateMenu,
                        onExpandedChange = { showCreateMenu = it },
                        actions = listOf(
                            LavaFabMenuAction(
                                id = "new-note",
                                label = stringResource(R.string.home_new_note_with),
                                icon = Icons.Default.NoteAdd,
                                onClick = {
                                    // A folder that is gone by now is left out when the note is made.
                                    if (!keepNewNoteForm) {
                                        newNoteFolderChosen = false
                                        newNoteForm = emptyNewNoteForm()
                                    }
                                    if (!newNoteFolderChosen) newNoteFolderId = selectedFolderId?.takeIf { it >= 0L }
                                    keepNewNoteForm = false
                                    showNewNotePanel = true
                                },
                                modifier = Modifier.testTag("library-create-action:new-note"),
                            ),
                            LavaFabMenuAction(
                                id = "new-folder",
                                label = stringResource(R.string.home_new_folder),
                                icon = Icons.Default.CreateNewFolder,
                                onClick = {
                                    panelBounds = createButtonBounds
                                    folderForm = FolderFormState.new(folders.firstOrNull { it.id == selectedFolderId })
                                },
                                modifier = Modifier.testTag("library-create-action:new-folder"),
                            ),
                            LavaFabMenuAction(
                                id = "import-pdf",
                                label = stringResource(R.string.home_import_pdf),
                                icon = Icons.Default.PictureAsPdf,
                                onClick = {
                                    pdfTargetFolderId = selectedFolderId?.takeIf { it >= 0L }
                                    pdfPicker.launch(arrayOf("application/pdf"))
                                },
                                modifier = Modifier.testTag("library-create-action:import-pdf"),
                            ),
                        ),
                        fabContentDescription = stringResource(R.string.home_create_more),
                        expandedStateDescription = stringResource(R.string.home_create_menu_expanded),
                        collapsedStateDescription = stringResource(R.string.home_create_menu_collapsed),
                        modifier = Modifier.coversLibraryDropTargets(drag),
                        fabTestTag = "library-create-more",
                        primary = LavaFabMenuAction(
                            id = "create",
                            label = stringResource(R.string.home_new_note),
                            icon = Icons.Default.Add,
                            onClick = { createNoteHere() },
                            modifier = Modifier.testTag("library-create-fab"),
                        ),
                    )
                    newNoteForm?.let { form ->
                        NewNotePanel(
                            expanded = showNewNotePanel,
                            state = form,
                            folderName = folders.firstOrNull { it.id == newNoteFolderId }?.name ?: stringResource(R.string.home_folder),
                            onChooseFolder = { choosingNewNoteFolder = true },
                            onDismiss = { showNewNotePanel = false },
                            creating = creatingNote,
                            onCreate = { title, chosen, keep ->
                                val config = form.picker.config
                                createNote(
                                    title,
                                    // It may have been deleted since.
                                    newNoteFolderId?.takeIf { id -> folders.any { it.id == id } },
                                    chosen,
                                    config.takeIf { keep },
                                    infinite = config?.format == CanvasFormat.INFINITE,
                                    onMade = { showNewNotePanel = false },
                                    // The message is behind the panel. What was typed is there again when it is opened next.
                                    onFailed = { showNewNotePanel = false; keepNewNoteForm = true },
                                )
                            },
                        )
                    }
                    }
                }
            }
        }
    }
    var origin by remember { mutableStateOf(Offset.Zero) }
    CompositionLocalProvider(LocalLavaMenuAnchor provides menuAnchor) { Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() }) {
        if (showFolderPane) HomeSidebar(
            folders = folders,
            selectedFolderId = selectedFolderId,
            windowClass = windowClass,
            expandedFolderIds = expandedFolderIds,
            onFolderExpandedChange = viewModel::setFolderExpanded,
            paneShown = folderPaneShown,
            onPaneShownChange = viewModel::setFolderPaneShown,
            onFolderSelected = viewModel::selectFolder,
            folderActions = { folderContextActions(it) },
            drag = drag,
            showAllNotes = showAllNotes,
            opening = folderOpening,
            content = screen,
        ) else screen(null)
        if (showFolderPane) LibraryDragOverlay(drag) { origin }
        LavaPanelAnchor(panelBounds) {
            NamePanel(
                state = noteRename,
                title = stringResource(R.string.home_rename_note),
                onDismiss = { noteRename = null },
                onConfirm = { title ->
                    noteRename?.let { viewModel.renameNote(it.id.toLong(), title) }
                    noteRename = null
                },
            )
            NamePanel(
                state = workspaceRename,
                title = stringResource(R.string.home_rename_workspace),
                onDismiss = { workspaceRename = null },
                onConfirm = { name ->
                    workspaceRename?.let { workspaceViewModel.renameWorkspace(WorkspaceId(it.id), name) }
                    workspaceRename = null
                },
            )
            FolderEditPanel(
                state = folderForm,
                onDismiss = { folderForm = null },
                onSave = { form ->
                    val id = form.folderId
                    if (id == null) viewModel.addFolder(form.name, form.parentId, form.iconName, form.iconColor)
                    else viewModel.editFolder(id, form.changedName, form.changedIconName, form.changedIconColor)
                    folderForm = null
                },
            )
        }
    } }
    val createFolder: CreateFolder = { name, parentId -> viewModel.createFolder(name, parentId) }

    val batchErrorMessage = noteSelection.error?.let { stringResource(it.messageRes()) }
    if (noteSelection.choosingDestination && selectingNotes) {
        val from = notes.filter { it.id in noteSelection.noteIds }.mapTo(hashSetOf()) { FolderPlace(it.folderId) }.singleOrNull()
        FolderPickerDialog(
            folders = folders,
            actions = listOf(
                FolderPickerAction("move", stringResource(R.string.home_move_here), { it != from }) { scope.launch { viewModel.moveSelectedNotes(it) } },
            ),
            onDismiss = { viewModel.setChoosingDestination(false) },
            onCreateFolder = createFolder,
            current = from,
            placed = noteSelection.noteIds,
            busy = batchBusy,
            error = batchErrorMessage,
        )
    }
    permanentFolder?.let { folder -> PermanentFolderDeleteDialog(folder, { permanentFolder = null }) {
        viewModel.permanentlyDeleteTrashFolder(folder.id); permanentFolder = null
    } }
    (restoreFolderId != null || restoreNoteId != null).let { pending ->
        if (pending && !showRestorePicker) androidx.compose.material3.AlertDialog(
            onDismissRequest = { restoreFolderId = null; restoreNoteId = null },
            title = { Text(stringResource(R.string.home_restore)) },
            text = { Text(stringResource(R.string.trash_restore_default_prompt)) },
            confirmButton = { androidx.compose.material3.TextButton(onClick = {
                restoreFolderId?.let { viewModel.restoreTrashFolder(it) }
                restoreNoteId?.let { viewModel.restoreNote(it) }
                restoreFolderId = null; restoreNoteId = null
            }) { Text(stringResource(R.string.home_restore)) } },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { showRestorePicker = true }) { Text(stringResource(R.string.trash_restore_to)) } },
        )
    }
    val restorePlaces = remember(folders, trashFolders, restoreFolderId) {
        restoreFolderId?.let { folderDestinations(folders, trashFolders, it) } ?: FolderDestinations { true }
    }
    if (showRestorePicker) TrashRestoreDestinationDialog(
        folders,
        onDismiss = { showRestorePicker = false; restoreFolderId = null; restoreNoteId = null },
        allowed = restorePlaces,
        placed = "$restoreFolderId $restoreNoteId",
        onCreateFolder = createFolder,
    ) { target ->
        restoreFolderId?.let { viewModel.restoreTrashFolder(it, target) }
        restoreNoteId?.let { viewModel.restoreNote(it, target) }
        restoreFolderId = null; restoreNoteId = null; showRestorePicker = false
    }
    // It would open the picker again when it comes back from Trash.
    LaunchedEffect(contentLoaded, folders) { if (contentLoaded && folders.none { it.id == folderToMoveId }) folderToMoveId = null }
    folders.firstOrNull { it.id == folderToMoveId }?.let { folder ->
        val from = FolderPlace(folder.parentId)
        FolderPickerDialog(
            folders = folders,
            actions = listOf(
                FolderPickerAction("move", stringResource(R.string.home_move_here), { it != from }) { target ->
                    viewModel.moveFolder(folder.id, target)
                    folderToMoveId = null
                },
            ),
            onDismiss = { folderToMoveId = null },
            onCreateFolder = createFolder,
            title = stringResource(R.string.home_move_named, folder.name),
            current = from,
            placed = folder.id,
            allowed = remember(folders, folder.id) { folderDestinations(folders, emptyList(), folder.id) },
        )
    }

    folderForDelete?.let { pendingFolder ->
        val folder = folders.firstOrNull { it.id == pendingFolder.id } ?: pendingFolder
        DeleteFolderConfirmationDialog(
            folder = folder,
            onDismiss = { folderForDelete = null },
            onConfirm = {
                viewModel.deleteFolder(folder)
                folderForDelete = null
            },
        )
    }

    if (choosingNewNoteFolder) FolderPickerDialog(
        folders = folders,
        actions = listOf(
            FolderPickerAction("choose", stringResource(R.string.common_confirm)) {
                newNoteFolderId = it
                newNoteFolderChosen = true
                choosingNewNoteFolder = false
            },
        ),
        onDismiss = { choosingNewNoteFolder = false },
        onCreateFolder = createFolder,
        current = FolderPlace(newNoteFolderId),
    )

    // Not from the notes shown: after a restart another place may be open.
    val noteToPlace by remember(noteToPlaceId) {
        noteToPlaceId?.let { id -> viewModel.note(id).onEach { if (it == null) noteToPlaceId = null } } ?: flowOf(null)
    }.collectAsState(null)
    noteToPlace?.let { note ->
        val from = FolderPlace(note.folderId)
        FolderPickerDialog(
            folders = folders,
            actions = listOf(
                FolderPickerAction("copy", stringResource(R.string.home_copy_here)) { viewModel.copyNoteToFolder(note, it); noteToPlaceId = null },
                FolderPickerAction("move", stringResource(R.string.home_move_here), { it != from }) { viewModel.moveNote(note, it); noteToPlaceId = null },
            ),
            onDismiss = { noteToPlaceId = null },
            onCreateFolder = createFolder,
            title = stringResource(R.string.home_move_or_copy_named, note.title),
            current = from,
            placed = note.id,
        )
    }
    if (pdfImportPreviewState != PdfImportPreviewUiState.Idle) {
        PdfImportPreviewScreen(
            state = pdfImportPreviewState,
            importing = false,
            onTogglePage = pdfImportPreview::toggle,
            onSelectAll = pdfImportPreview::selectAll,
            onSelectNone = pdfImportPreview::selectNone,
            onImport = ::importChosenPdfPages,
            onSkip = { countUnreadablePdf(); pdfImportPreview.skip() },
            onCancel = { countUnreadablePdf(); pdfImportPreview.cancelAll() },
        )
    }
}

/** What the selection bar takes at the bottom, with its margins. */
private val FloatingControlsHeight = 80.dp

/** The same for the create button with the small one above it. */
private val CreateButtonsHeight = 132.dp

/** Returns the persisted workspaces belonging to the currently selected Home scope. */
internal fun homeWorkspaceScope(
    selectedFolderId: Long?,
    catalogWorkspaces: List<com.lavacrafter.notes.workspace.WorkspaceState>,
): List<com.lavacrafter.notes.workspace.WorkspaceState> = when (selectedFolderId) {
    null, HOME_FOLDER_ID -> catalogWorkspaces.filter { it.metadata.isPinned }
    RECENT_FOLDER_ID -> catalogWorkspaces.filterNot { it.metadata.isPinned }
    else -> emptyList()
}

/** Presents only the workspace collection supplied by the current Home scope. */
/**
 * Whether a search leaves out the workspaces and the title, which would take the room of its results:
 * with a keyboard over a phone, or in a window that is low by itself.
 */
internal fun showsOnlySearchResults(query: String, keyboardHeight: Dp, availableHeight: Dp): Boolean =
    (query.isNotBlank() || keyboardHeight > 0.dp) && availableHeight - keyboardHeight <= 400.dp

@Composable
internal fun HomeWorkspaceSection(
    workspaces: List<com.lavacrafter.notes.workspace.WorkspaceState>,
    compact: Boolean,
    onOpen: (WorkspaceId) -> Unit,
    onSetPinned: (WorkspaceId, Boolean) -> Unit,
    onRename: (com.lavacrafter.notes.workspace.WorkspaceState) -> Unit,
    onDelete: (WorkspaceId) -> Unit,
) {
    val orderedWorkspaces = workspaces
        .filter { it.tabs.isNotEmpty() }
        .sortedByDescending { it.metadata.updatedAtUtcMillis }
    if (orderedWorkspaces.isEmpty()) return

    Text(
        stringResource(R.string.home_workspaces),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(16.dp, 0.dp, 16.dp, 4.dp),
    )
    if (compact) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            modifier = Modifier.testTag("home-workspaces-compact"),
        ) {
            items(orderedWorkspaces, key = { it.workspaceId.value }) { workspace ->
                CompactWorkspaceCard(
                    workspace = workspace,
                    onOpen = onOpen,
                    onSetPinned = onSetPinned,
                    onRename = onRename,
                    onDelete = onDelete,
                )
            }
        }
    } else {
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)) {
            items(orderedWorkspaces, key = { it.workspaceId.value }) { workspace ->
                FullWorkspaceCard(
                    workspace = workspace,
                    onOpen = onOpen,
                    onSetPinned = onSetPinned,
                    onRename = onRename,
                    onDelete = onDelete,
                )
            }
        }
    }
}

@Composable
private fun FullWorkspaceCard(
    workspace: com.lavacrafter.notes.workspace.WorkspaceState,
    onOpen: (WorkspaceId) -> Unit,
    onSetPinned: (WorkspaceId, Boolean) -> Unit,
    onRename: (com.lavacrafter.notes.workspace.WorkspaceState) -> Unit,
    onDelete: (WorkspaceId) -> Unit,
) {
    val workspaceName = workspace.metadata.name.takeIf(String::isNotBlank)
        ?: stringResource(R.string.workspace_default_name)
    Card(
        modifier = Modifier
            .padding(end = 10.dp)
            .automationTag(AutomationTags.workspaceCard(workspace.workspaceId.value))
            .lavaFocusIndicator()
            .semantics { contentDescription = workspaceName; role = Role.Button }
            .clickable { onOpen(workspace.workspaceId) },
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(workspaceName, style = MaterialTheme.typography.titleMedium)
            Text(DateFormat.getDateTimeInstance().format(Date(workspace.metadata.updatedAtUtcMillis)))
            Text(
                stringResource(
                    R.string.home_workspace_summary,
                    workspace.panes.size,
                    workspace.tabs.values.joinToString { it.title }.take(80),
                ),
                maxLines = 2,
            )
            Row {
                androidx.compose.material3.TextButton(
                    onClick = { onSetPinned(workspace.workspaceId, !workspace.metadata.isPinned) },
                ) {
                    Text(stringResource(if (workspace.metadata.isPinned) R.string.home_unpin else R.string.home_pin))
                }
                if (workspace.metadata.isPinned) {
                    androidx.compose.material3.TextButton(onClick = { onRename(workspace) }) {
                        Text(stringResource(R.string.home_rename))
                    }
                }
                androidx.compose.material3.TextButton(onClick = { onDelete(workspace.workspaceId) }) {
                    Text(stringResource(R.string.home_delete))
                }
            }
        }
    }
}

@Composable
private fun CompactWorkspaceCard(
    workspace: com.lavacrafter.notes.workspace.WorkspaceState,
    onOpen: (WorkspaceId) -> Unit,
    onSetPinned: (WorkspaceId, Boolean) -> Unit,
    onRename: (com.lavacrafter.notes.workspace.WorkspaceState) -> Unit,
    onDelete: (WorkspaceId) -> Unit,
) {
    val workspaceName = workspace.metadata.name.takeIf(String::isNotBlank)
        ?: stringResource(R.string.workspace_default_name)
    var menuExpanded by remember { mutableStateOf(false) }
    Card(
        modifier = Modifier
            .padding(end = 10.dp)
            .automationTag(AutomationTags.workspaceCard(workspace.workspaceId.value))
            .lavaFocusIndicator()
            .semantics { contentDescription = workspaceName; role = Role.Button }
            .clickable { onOpen(workspace.workspaceId) },
    ) {
        Row(modifier = Modifier.padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 4.dp)) {
            Column {
                Text(workspaceName, style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.home_workspace_tab_count, workspace.tabs.size))
            }
            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.testTag("workspace-actions:${workspace.workspaceId.value}"),
                ) {
                    Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.workspace_tab_actions))
                }
                LavaMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    actions = listOf(
                        LavaContextAction(
                            id = "workspace-pin:${workspace.workspaceId.value}",
                            label = stringResource(if (workspace.metadata.isPinned) R.string.home_unpin else R.string.home_pin),
                            onClick = { onSetPinned(workspace.workspaceId, !workspace.metadata.isPinned) },
                        ),
                        LavaContextAction(
                            id = "workspace-rename:${workspace.workspaceId.value}",
                            label = stringResource(R.string.home_rename),
                            onClick = { onRename(workspace) },
                        ),
                        LavaContextAction(
                            id = "workspace-delete:${workspace.workspaceId.value}",
                            label = stringResource(R.string.home_delete),
                            onClick = { onDelete(workspace.workspaceId) },
                            destructive = true,
                        ),
                    ),
                )
            }
        }
    }
}

/** The places above [folder], from Home down. */
@Composable
private fun homePath(folder: FolderEntity, folders: List<FolderEntity>, onSelect: (Long?) -> Unit): List<LibraryPathItem> {
    val home = stringResource(R.string.home_folder)
    return listOf(LibraryPathItem(home) { onSelect(HOME_FOLDER_ID) }) +
        FolderHierarchy(folders).ancestors(folder.id).map { ancestor -> LibraryPathItem(ancestor.name) { onSelect(ancestor.id) } }
}

@Composable
private fun homeScopeTitle(
    selectedFolderId: Long?,
    folders: List<FolderEntity>,
): String = when (selectedFolderId) {
    null -> stringResource(R.string.home_all_notes)
    HOME_FOLDER_ID -> stringResource(R.string.home_folder)
    RECENT_FOLDER_ID -> stringResource(R.string.home_recent)
    TRASH_FOLDER_ID -> stringResource(R.string.home_trash)
    else -> folders.find { it.id == selectedFolderId }?.name
        ?: stringResource(R.string.home_folder_fallback)
}

@Composable
private fun homeSearchPlaceholder(
    selectedFolderId: Long?,
    folders: List<com.lavacrafter.notes.data.FolderEntity>,
): String = when (selectedFolderId) {
    null -> stringResource(R.string.home_search_notes)
    HOME_FOLDER_ID -> stringResource(R.string.home_search_home_folder)
    RECENT_FOLDER_ID -> stringResource(R.string.home_search_recent)
    TRASH_FOLDER_ID -> stringResource(R.string.home_search_trash)
    else -> stringResource(
        R.string.home_search_in_folder,
        folders.find { it.id == selectedFolderId }?.name
            ?: stringResource(R.string.home_folder_fallback),
    )
}

private fun NoteBatchFailure.messageRes(): Int = when (this) {
    NoteBatchFailure.DESTINATION_UNAVAILABLE -> R.string.home_notes_batch_destination_unavailable
    NoteBatchFailure.NOTE_UNAVAILABLE -> R.string.home_notes_batch_note_unavailable
    NoteBatchFailure.GENERIC -> R.string.home_operation_failed
}
