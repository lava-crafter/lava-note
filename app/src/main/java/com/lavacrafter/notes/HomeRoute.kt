package com.lavacrafter.notes

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.workspace.WorkspaceId
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HomeRoute(
    onNavigateToCanvas: (Long) -> Unit,
    onNavigateToSettings: () -> Unit,
    windowWidthSizeClass: WindowWidthSizeClass,
    viewModel: LibraryViewModel,
    workspaceViewModel: WorkspaceViewModel,
    onNavigateToWorkspace: (WorkspaceId) -> Unit,
) {
    val folders by viewModel.folders.collectAsState()
    val notes by viewModel.notes.collectAsState()
    val selectedFolderId by viewModel.selectedFolderId.collectAsState()
    val duplicatingFolderIds by viewModel.duplicatingFolderIds.collectAsState()
    val workspaceManager by workspaceViewModel.managerState.collectAsState()
    val scope = rememberCoroutineScope()
    var noteForOptions by remember { mutableStateOf<NoteEntity?>(null) }
    var noteForRename by remember { mutableStateOf<NoteEntity?>(null) }
    var showCreateNoteDialog by remember { mutableStateOf(false) }
    var showFolderPicker by remember { mutableStateOf(false) }
    var folderPickerMode by remember { mutableStateOf(PickerMode.Move) }
    var workspaceForRename by remember { mutableStateOf<com.lavacrafter.notes.workspace.WorkspaceState?>(null) }
    var folderForOptions by remember { mutableStateOf<FolderEntity?>(null) }
    var folderForRename by remember { mutableStateOf<FolderEntity?>(null) }
    var folderForAppearance by remember { mutableStateOf<FolderEntity?>(null) }
    var folderForMove by remember { mutableStateOf<FolderEntity?>(null) }
    var folderForDelete by remember { mutableStateOf<FolderEntity?>(null) }

    HomeSidebar(
        folders = folders,
        selectedFolderId = selectedFolderId,
        windowWidthSizeClass = windowWidthSizeClass,
        onFolderSelected = viewModel::selectFolder,
        onAddFolder = viewModel::addFolder,
        onFolderLongClick = { folderForOptions = it },
        onSettingsClick = onNavigateToSettings,
    ) { onToggleSidebar ->
        Scaffold(
            modifier = Modifier.automationTag(AutomationTags.homeRoot),
            topBar = {
                LargeTopAppBar(
                    title = { Text(homeTitle(selectedFolderId, folders)) },
                    navigationIcon = {
                        IconButton(
                            onClick = onToggleSidebar,
                            modifier = Modifier.automationTag(AutomationTags.homeToggleSidebar),
                        ) {
                            Icon(
                                Icons.Default.Menu,
                                contentDescription = stringResource(R.string.home_toggle_sidebar),
                            )
                        }
                    },
                    colors = TopAppBarDefaults.largeTopAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                    ),
                )
            },
            floatingActionButton = {
                FloatingActionButton(
                    onClick = { showCreateNoteDialog = true },
                    modifier = Modifier.automationTag(AutomationTags.homeNewNote),
                ) {
                    Icon(Icons.Default.Add, contentDescription = stringResource(R.string.home_new_note))
                }
            },
        ) { padding ->
            Box(
                modifier = Modifier
                    .padding(padding)
                    .background(MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    if (selectedFolderId == null && workspaceManager.workspaces.isNotEmpty()) {
                        val orderedWorkspaces = workspaceManager.workspaces.values.sortedWith(
                            compareByDescending<com.lavacrafter.notes.workspace.WorkspaceState> { it.metadata.isPinned }
                                .thenByDescending { it.metadata.updatedAtUtcMillis }
                        )
                        Text(
                            stringResource(R.string.home_workspaces),
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp),
                        )
                        listOf(true to R.string.home_saved, false to R.string.home_recent).forEach { (pinned, headingRes) ->
                            val section = orderedWorkspaces.filter { it.metadata.isPinned == pinned }
                            if (section.isNotEmpty()) {
                                Text(
                                    stringResource(headingRes),
                                    style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                                )
                                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)) {
                                    items(section, key = { it.workspaceId.value }) { workspace ->
                                        val workspaceName = workspace.metadata.name
                                            .takeIf(String::isNotBlank)
                                            ?: stringResource(R.string.workspace_default_name)
                                        Card(
                                            modifier = Modifier
                                                .padding(end = 10.dp)
                                                .automationTag(AutomationTags.workspaceCard(workspace.workspaceId.value))
                                                .clickable { onNavigateToWorkspace(workspace.workspaceId) },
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
                                                androidx.compose.foundation.layout.Row {
                                                    androidx.compose.material3.TextButton(onClick = {
                                                        workspaceViewModel.setWorkspacePinned(workspace.workspaceId, !workspace.metadata.isPinned)
                                                    }) {
                                                        Text(
                                                            stringResource(
                                                                if (workspace.metadata.isPinned) {
                                                                    R.string.home_unpin
                                                                } else {
                                                                    R.string.home_pin
                                                                }
                                                            )
                                                        )
                                                    }
                                                    if (workspace.metadata.isPinned) {
                                                        androidx.compose.material3.TextButton(onClick = { workspaceForRename = workspace }) {
                                                            Text(stringResource(R.string.home_rename))
                                                        }
                                                    }
                                                    androidx.compose.material3.TextButton(onClick = { workspaceViewModel.deleteWorkspace(workspace.workspaceId) }) {
                                                        Text(stringResource(R.string.home_delete))
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    val selectedFolder = selectedFolderId
                    val childFolders = folders
                        .filter { selectedFolder != null && selectedFolder >= 0L && it.parentId == selectedFolder }
                        .sortedBy { it.name.lowercase() }
                    if (childFolders.isNotEmpty()) {
                        Text(
                            stringResource(R.string.home_folders),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp),
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            items(childFolders, key = { it.id }) { folder ->
                                Card(
                                    modifier = Modifier
                                        .padding(end = 8.dp)
                                        .automationTag(AutomationTags.homeFolderCard(folder.id))
                                        .combinedClickable(
                                            onClick = { viewModel.selectFolder(folder.id) },
                                            onLongClick = { folderForOptions = folder },
                                        ),
                                ) {
                                    Text(folder.name, modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp), maxLines = 1)
                                }
                            }
                        }
                    }
                    NoteGrid(
                        notes = notes,
                        onNoteClick = { note ->
                            if (note.deletedAt == null) onNavigateToCanvas(note.id)
                        },
                        onNoteLongClick = { noteForOptions = it },
                        modifier = Modifier.weight(1f),
                    )
                    if (selectedFolderId == TRASH_FOLDER_ID) TrashRetentionNotice()
                }
            }
        }
    }

    folderForOptions?.let { pendingFolder ->
        val folder = folders.firstOrNull { it.id == pendingFolder.id } ?: pendingFolder
        FolderOptionsDialog(
            folder = folder,
            duplicateInProgress = folder.id in duplicatingFolderIds,
            onDismiss = { folderForOptions = null },
            onRename = {
                folderForRename = folder
                folderForOptions = null
            },
            onChangeAppearance = {
                folderForAppearance = folder
                folderForOptions = null
            },
            onMove = {
                folderForMove = folder
                folderForOptions = null
            },
            onDuplicate = {
                viewModel.duplicateFolder(folder.id)
                folderForOptions = null
            },
            onDelete = {
                folderForDelete = folder
                folderForOptions = null
            },
        )
    }

    folderForRename?.let { pendingFolder ->
        val folder = folders.firstOrNull { it.id == pendingFolder.id } ?: pendingFolder
        FolderNameDialog(
            folder = folder,
            onDismiss = { folderForRename = null },
            onConfirm = { name ->
                viewModel.renameFolder(folder.id, name)
                folderForRename = null
            },
        )
    }

    folderForAppearance?.let { pendingFolder ->
        val folder = folders.firstOrNull { it.id == pendingFolder.id } ?: pendingFolder
        FolderAppearanceDialog(
            folder = folder,
            onDismiss = { folderForAppearance = null },
            onConfirm = { iconName, iconColor ->
                viewModel.updateFolderAppearance(folder.id, iconName, iconColor)
                folderForAppearance = null
            },
        )
    }

    folderForMove?.let { pendingFolder ->
        val folder = folders.firstOrNull { it.id == pendingFolder.id } ?: pendingFolder
        MoveFolderDialog(
            folder = folder,
            folders = folders,
            onDismiss = { folderForMove = null },
            onConfirm = { targetParentId ->
                viewModel.moveFolder(folder.id, targetParentId)
                folderForMove = null
            },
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

    noteForOptions?.let { note ->
        NoteOptionsDialog(
            note = note,
            onDismiss = { noteForOptions = null },
            onDuplicate = { viewModel.duplicateNote(note); noteForOptions = null },
            onRename = { noteForRename = note; noteForOptions = null },
            onDelete = { viewModel.deleteNote(note); noteForOptions = null },
            onRestore = { viewModel.restoreNote(note); noteForOptions = null },
            onMove = { folderPickerMode = PickerMode.Move; showFolderPicker = true },
            onCopy = { folderPickerMode = PickerMode.Copy; showFolderPicker = true },
        )
    }

    if (showCreateNoteDialog) {
        NoteNameDialog(
            title = stringResource(R.string.home_new_note),
            initialName = stringResource(R.string.home_new_note),
            confirmLabel = stringResource(R.string.home_create),
            onDismiss = { showCreateNoteDialog = false },
            onConfirm = { noteTitle ->
                showCreateNoteDialog = false
                scope.launch {
                    val targetFolderId = selectedFolderId?.takeIf { it >= 0L }
                    viewModel.createNote(noteTitle, targetFolderId).collect(onNavigateToCanvas)
                }
            },
        )
    }

    noteForRename?.let { note ->
        NoteNameDialog(
            title = stringResource(R.string.home_rename_note),
            initialName = note.title,
            confirmLabel = stringResource(R.string.home_rename),
            onDismiss = { noteForRename = null },
            onConfirm = { title -> viewModel.renameNote(note, title); noteForRename = null },
        )
    }

    if (showFolderPicker) {
        noteForOptions?.let { note ->
            FolderPickerDialog(
                folders = folders,
                onDismiss = { showFolderPicker = false; noteForOptions = null },
                onFolderSelected = { targetFolderId ->
                    if (folderPickerMode == PickerMode.Move) {
                        viewModel.moveNote(note, targetFolderId)
                    } else {
                        viewModel.copyNoteToFolder(note, targetFolderId)
                    }
                    showFolderPicker = false
                    noteForOptions = null
                },
            )
        }
    }
    workspaceForRename?.let { workspace ->
        NoteNameDialog(
            title = stringResource(R.string.home_rename_workspace),
            initialName = workspace.metadata.name,
            confirmLabel = stringResource(R.string.home_rename),
            onDismiss = { workspaceForRename = null },
            onConfirm = { name ->
                workspaceViewModel.renameWorkspace(workspace.workspaceId, name)
                workspaceForRename = null
            },
        )
    }
}

@Composable
private fun homeTitle(selectedFolderId: Long?, folders: List<com.lavacrafter.notes.data.FolderEntity>): String = when (selectedFolderId) {
    null -> stringResource(R.string.home_all_notes)
    RECENT_FOLDER_ID -> stringResource(R.string.home_recent)
    TRASH_FOLDER_ID -> stringResource(R.string.home_trash)
    else -> folders.find { it.id == selectedFolderId }?.name
        ?: stringResource(R.string.home_folder_fallback)
}

private const val RECENT_FOLDER_ID = -1L
private const val TRASH_FOLDER_ID = -2L
