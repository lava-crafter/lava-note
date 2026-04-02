package com.lavacrafter.lavanote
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
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lavacrafter.lavanote.data.FolderEntity
import com.lavacrafter.lavanote.data.NoteEntity
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onNavigateToCanvas: (Long) -> Unit,
    onNavigateToSettings: () -> Unit,
    viewModel: LibraryViewModel = viewModel()
) {
    val folders by viewModel.folders.collectAsState()
    val notes by viewModel.notes.collectAsState()
    val selectedFolderId by viewModel.selectedFolderId.collectAsState()
    val scope = rememberCoroutineScope()

    var isSidebarExpanded by remember { mutableStateOf(true) }
    var noteForOptions by remember { mutableStateOf<NoteEntity?>(null) }
    var showFolderPicker by remember { mutableStateOf(false) }
    var folderPickerMode by remember { mutableStateOf<PickerMode>(PickerMode.Move) }

    PermanentNavigationDrawer(
        drawerContent = {
            PermanentDrawerSheet(
                modifier = Modifier.width(if (isSidebarExpanded) 300.dp else 80.dp),
                drawerContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.2f)
            ) {
                AppSidebar(
                    folders = folders,
                    selectedFolderId = selectedFolderId,
                    isExpanded = isSidebarExpanded,
                    onFolderSelected = { viewModel.selectFolder(it) },
                    onAddFolder = { viewModel.addFolder(it) },
                    onSettingsClick = onNavigateToSettings
                )
            }
        }
    ) {
        Scaffold(
            topBar = {
                CenterAlignedTopAppBar(
                    title = { },
                    navigationIcon = {
                        IconButton(onClick = { isSidebarExpanded = !isSidebarExpanded }) {
                            Icon(Icons.Default.Menu, contentDescription = "Toggle Sidebar")
                        }
                    },
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                        containerColor = Color.Transparent
                    )
                )
            },
            floatingActionButton = {
                FloatingActionButton(onClick = {
                    scope.launch {
                        viewModel.createNote("New Note", selectedFolderId).collect { noteId ->
                            onNavigateToCanvas(noteId)
                        }
                    }
                }) {
                    Icon(Icons.Default.Add, contentDescription = "New Note")
                }
            }
        ) { padding ->
            Box(modifier = Modifier.padding(padding)) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Text(
                        text = when (selectedFolderId) {
                            null -> "All Notes"
                            -1L -> "Recent"
                            -2L -> "Trash"
                            else -> folders.find { it.id == selectedFolderId }?.name ?: "Folder"
                        },
                        style = MaterialTheme.typography.headlineLarge,
                        modifier = Modifier.padding(16.dp)
                    )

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
                                onLongClick = { noteForOptions = note }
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
                        onDismiss = { noteForOptions = null },
                        onDuplicate = {
                            viewModel.duplicateNote(noteForOptions!!)
                            noteForOptions = null
                        },
                        onDelete = {
                            viewModel.deleteNote(noteForOptions!!)
                            noteForOptions = null
                        },
                        onRestore = {
                            viewModel.restoreNote(noteForOptions!!)
                            noteForOptions = null
                        },
                        onMove = {
                            folderPickerMode = PickerMode.Move
                            showFolderPicker = true
                        },
                        onCopy = {
                            folderPickerMode = PickerMode.Copy
                            showFolderPicker = true
                        }
                    )
                }

                if (showFolderPicker && noteForOptions != null) {
                    FolderPickerDialog(
                        folders = folders,
                        onDismiss = { 
                            showFolderPicker = false
                            noteForOptions = null 
                        },
                        onFolderSelected = { targetFolderId ->
                            if (folderPickerMode == PickerMode.Move) {
                                viewModel.moveNote(noteForOptions!!, targetFolderId)
                            } else {
                                viewModel.copyNoteToFolder(noteForOptions!!, targetFolderId)
                            }
                            showFolderPicker = false
                            noteForOptions = null
                        }
                    )
                }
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

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .height(200.dp)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .padding(16.dp)
                .fillMaxSize()
        ) {
            Text(
                text = note.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                color = Color.LightGray.copy(alpha = 0.2f),
                shape = MaterialTheme.shapes.small
            ) {
                if (previewBitmap != null) {
                    Image(
                        bitmap = previewBitmap.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                }
            }
        }
    }
}

@Composable
fun NoteOptionsDialog(
    note: NoteEntity,
    onDismiss: () -> Unit,
    onDuplicate: () -> Unit,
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
fun FolderPickerDialog(
    folders: List<FolderEntity>,
    onDismiss: () -> Unit,
    onFolderSelected: (Long?) -> Unit
) {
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
                    items(folders) { folder ->
                        ListItem(
                            headlineContent = { Text(folder.name) },
                            leadingContent = { Icon(Icons.Default.Folder, null) },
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
