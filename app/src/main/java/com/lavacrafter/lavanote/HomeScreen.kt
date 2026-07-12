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


import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.*
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteEntity
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onNavigateToCanvas: (Long) -> Unit,
    onNavigateToSettings: () -> Unit,
    windowWidthSizeClass: WindowWidthSizeClass,
    viewModel: LibraryViewModel = viewModel()
) {
    val folders by viewModel.folders.collectAsState()
    val notes by viewModel.notes.collectAsState()
    val selectedFolderId by viewModel.selectedFolderId.collectAsState()
    val scope = rememberCoroutineScope()
    val configuration = LocalConfiguration.current

    var isSidebarExpanded by remember { mutableStateOf(true) }
    var noteForOptions by remember { mutableStateOf<NoteEntity?>(null) }
    var showFolderPicker by remember { mutableStateOf(false) }
    var folderPickerMode by remember { mutableStateOf<PickerMode>(PickerMode.Move) }

    val isCompact = windowWidthSizeClass == WindowWidthSizeClass.Compact
    val compactDrawerWidth = (configuration.screenWidthDp.dp * 0.9f).coerceAtMost(320.dp)

    if (isCompact) {
        val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                ModalDrawerSheet(
                    modifier = Modifier.fillMaxWidth(0.9f).widthIn(max = compactDrawerWidth),
                    drawerContainerColor = MaterialTheme.colorScheme.surface
                ) {
                    AppSidebar(
                        folders = folders,
                        selectedFolderId = selectedFolderId,
                        isExpanded = true,
                        onFolderSelected = {
                            viewModel.selectFolder(it)
                            scope.launch { drawerState.close() }
                        },
                        onAddFolder = { name, parentId, iconName, iconColor -> viewModel.addFolder(name, parentId, iconName, iconColor) },
                        onSettingsClick = onNavigateToSettings
                    )
                }
            }
        ) {
            HomeScreenContent(
                folders = folders,
                notes = notes,
                selectedFolderId = selectedFolderId,
                onToggleSidebar = { scope.launch { drawerState.open() } },
                onNavigateToCanvas = onNavigateToCanvas,
                viewModel = viewModel,
                scope = scope,
                noteForOptions = noteForOptions,
                setNoteForOptions = { noteForOptions = it },
                showFolderPicker = showFolderPicker,
                setShowFolderPicker = { showFolderPicker = it },
                folderPickerMode = folderPickerMode,
                setFolderPickerMode = { folderPickerMode = it }
            )
        }
    } else {
        PermanentNavigationDrawer(
            drawerContent = {
                PermanentDrawerSheet(
                    modifier = Modifier.width(if (isSidebarExpanded) 300.dp else 80.dp),
                    drawerContainerColor = MaterialTheme.colorScheme.surface
                ) {
                    AppSidebar(
                        folders = folders,
                        selectedFolderId = selectedFolderId,
                        isExpanded = isSidebarExpanded,
                        onFolderSelected = { viewModel.selectFolder(it) },
                        onAddFolder = { name, parentId, iconName, iconColor -> viewModel.addFolder(name, parentId, iconName, iconColor) },
                        onSettingsClick = onNavigateToSettings
                    )
                }
            }
        ) {
            HomeScreenContent(
                folders = folders,
                notes = notes,
                selectedFolderId = selectedFolderId,
                onToggleSidebar = { isSidebarExpanded = !isSidebarExpanded },
                onNavigateToCanvas = onNavigateToCanvas,
                viewModel = viewModel,
                scope = scope,
                noteForOptions = noteForOptions,
                setNoteForOptions = { noteForOptions = it },
                showFolderPicker = showFolderPicker,
                setShowFolderPicker = { showFolderPicker = it },
                folderPickerMode = folderPickerMode,
                setFolderPickerMode = { folderPickerMode = it }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreenContent(
    folders: List<FolderEntity>,
    notes: List<NoteEntity>,
    selectedFolderId: Long?,
    onToggleSidebar: () -> Unit,
    onNavigateToCanvas: (Long) -> Unit,
    viewModel: LibraryViewModel,
    scope: kotlinx.coroutines.CoroutineScope,
    noteForOptions: NoteEntity?,
    setNoteForOptions: (NoteEntity?) -> Unit,
    showFolderPicker: Boolean,
    setShowFolderPicker: (Boolean) -> Unit,
    folderPickerMode: PickerMode,
    setFolderPickerMode: (PickerMode) -> Unit
) {
    var showCreateNoteDialog by remember { mutableStateOf(false) }
    var noteForRename by remember { mutableStateOf<NoteEntity?>(null) }

    Scaffold(
        topBar = {
            LargeTopAppBar(
                title = {
                    Text(
                        text = when (selectedFolderId) {
                            null -> "All Notes"
                            -1L -> "Recent"
                            -2L -> "Trash"
                            else -> folders.find { it.id == selectedFolderId }?.name ?: "Folder"
                        }
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onToggleSidebar) {
                        Icon(Icons.Default.Menu, contentDescription = "Toggle Sidebar")
                    }
                },
                colors = TopAppBarDefaults.largeTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = {
                showCreateNoteDialog = true
            }) {
                Icon(Icons.Default.Add, contentDescription = "New Note")
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .padding(padding)
                .background(MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 160.dp),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    items(notes) { note ->
                        NoteCard(
                            note = note,
                            onClick = { 
                                if (note.deletedAt == null) {
                                    onNavigateToCanvas(note.id)
                                }
                            },
                            onLongClick = { setNoteForOptions(note) }
                        )
                    }
                }

                if (selectedFolderId == -2L) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Notes in Trash will be permanently deleted after 7 days.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            if (noteForOptions != null) {
                NoteOptionsDialog(
                    note = noteForOptions!!,
                    onDismiss = { setNoteForOptions(null) },
                    onDuplicate = {
                        viewModel.duplicateNote(noteForOptions!!)
                        setNoteForOptions(null)
                    },
                    onRename = {
                        noteForRename = noteForOptions
                        setNoteForOptions(null)
                    },
                    onDelete = {
                        viewModel.deleteNote(noteForOptions!!)
                        setNoteForOptions(null)
                    },
                    onRestore = {
                        viewModel.restoreNote(noteForOptions!!)
                        setNoteForOptions(null)
                    },
                    onMove = {
                        setFolderPickerMode(PickerMode.Move)
                        setShowFolderPicker(true)
                    },
                    onCopy = {
                        setFolderPickerMode(PickerMode.Copy)
                        setShowFolderPicker(true)
                    }
                )
            }

            if (showCreateNoteDialog) {
                NoteNameDialog(
                    title = "New Note",
                    initialName = "New Note",
                    confirmLabel = "Create",
                    onDismiss = { showCreateNoteDialog = false },
                    onConfirm = { noteTitle ->
                        showCreateNoteDialog = false
                        scope.launch {
                            val targetFolderId = selectedFolderId?.takeIf { it >= 0L }
                            viewModel.createNote(noteTitle, targetFolderId).collect { noteId ->
                                onNavigateToCanvas(noteId)
                            }
                        }
                    }
                )
            }

            noteForRename?.let { note ->
                NoteNameDialog(
                    title = "Rename Note",
                    initialName = note.title,
                    confirmLabel = "Rename",
                    onDismiss = { noteForRename = null },
                    onConfirm = { noteTitle ->
                        viewModel.renameNote(note, noteTitle)
                        noteForRename = null
                    }
                )
            }

            if (showFolderPicker && noteForOptions != null) {
                FolderPickerDialog(
                    folders = folders,
                    onDismiss = { 
                        setShowFolderPicker(false)
                        setNoteForOptions(null) 
                    },
                    onFolderSelected = { targetFolderId ->
                        if (folderPickerMode == PickerMode.Move) {
                            viewModel.moveNote(noteForOptions!!, targetFolderId)
                        } else {
                            viewModel.copyNoteToFolder(noteForOptions!!, targetFolderId)
                        }
                        setShowFolderPicker(false)
                        setNoteForOptions(null)
                    }
                )
            }
        }
    }
}

enum class PickerMode { Move, Copy }

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NoteCard(note: NoteEntity, onClick: () -> Unit, onLongClick: () -> Unit) {
    val previewBitmap = remember(note.previewPath) {
        note.previewPath?.let { previewPath ->
            BitmapFactory.decodeFile(previewPath)
        }
    }

    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            ),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp),
        shape = MaterialTheme.shapes.medium
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            ) {
                if (previewBitmap != null) {
                    Image(
                        bitmap = previewBitmap.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Icon(
                        Icons.Default.Folder, 
                        contentDescription = null, 
                        modifier = Modifier.align(Alignment.Center).size(48.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                    )
                }
            }
            Column(
                modifier = Modifier
                    .padding(12.dp)
                    .fillMaxWidth()
            ) {
                Text(
                    text = note.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
fun NoteOptionsDialog(
    note: NoteEntity,
    onDismiss: () -> Unit,
    onDuplicate: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onRestore: () -> Unit,
    onMove: () -> Unit,
    onCopy: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (note.deletedAt != null) "Trash Options" else "Note Options") },
        text = {
            Column {
                if (note.deletedAt == null) {
                    ListItem(
                        headlineContent = { Text("Rename") },
                        modifier = Modifier.clickable { onRename() }
                    )
                    ListItem(
                        headlineContent = { Text("Duplicate") },
                        modifier = Modifier.clickable { onDuplicate() }
                    )
                    ListItem(
                        headlineContent = { Text("Move") },
                        modifier = Modifier.clickable { onMove() }
                    )
                    ListItem(
                        headlineContent = { Text("Copy to folder") },
                        modifier = Modifier.clickable { onCopy() }
                    )
                    ListItem(
                        headlineContent = { Text("Move to Trash", color = MaterialTheme.colorScheme.error) },
                        modifier = Modifier.clickable { onDelete() }
                    )
                } else {
                    ListItem(
                        headlineContent = { Text("Restore") },
                        modifier = Modifier.clickable { onRestore() }
                    )
                    ListItem(
                        headlineContent = { Text("Delete Permanently", color = MaterialTheme.colorScheme.error) },
                        modifier = Modifier.clickable { onDelete() }
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun NoteNameDialog(
    title: String,
    initialName: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var noteName by remember(initialName) { mutableStateOf(initialName) }
    val trimmedName = noteName.trim()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = noteName,
                onValueChange = { noteName = it },
                label = { Text("Note name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(trimmedName) },
                enabled = trimmedName.isNotBlank()
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun FolderPickerDialog(
    folders: List<FolderEntity>,
    onDismiss: () -> Unit,
    onFolderSelected: (Long?) -> Unit
) {
    val folderTree = remember(folders) { buildFolderTree(folders) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Select Target Folder") },
        text = {
            Box(modifier = Modifier.heightIn(max = 400.dp)) {
                LazyColumn {
                    item {
                        ListItem(
                            headlineContent = { Text("None (All Notes)") },
                            leadingContent = { Icon(Icons.Default.Folder, null) },
                            modifier = Modifier.clickable { onFolderSelected(null) }
                        )
                    }
                    items(folderTree, key = { it.folder.id }) { node ->
                        val folder = node.folder
                        ListItem(
                            headlineContent = { Text(folder.name) },
                            leadingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (node.depth > 0) {
                                        Spacer(modifier = Modifier.width((node.depth * 16).dp))
                                    }
                                    Icon(
                                        folderIconOption(folder.iconName).icon,
                                        contentDescription = null,
                                        tint = folderIconColor(folder.iconColor),
                                    )
                                }
                            },
                            modifier = Modifier.clickable { onFolderSelected(folder.id) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
