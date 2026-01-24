package com.lavacrafter.lavanote

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lavacrafter.lavanote.data.FolderEntity
import com.lavacrafter.lavanote.data.NoteEntity
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    onNavigateToCanvas: (Long) -> Unit,
    viewModel: LibraryViewModel = viewModel()
) {
    val folders by viewModel.folders.collectAsState()
    val notes by viewModel.notes.collectAsState()
    val selectedFolderId by viewModel.selectedFolderId.collectAsState()
    val scope = rememberCoroutineScope()

    var noteForOptions by remember { mutableStateOf<NoteEntity?>(null) }
    var showFolderPicker by remember { mutableStateOf(false) }
    var folderPickerMode by remember { mutableStateOf<PickerMode>(PickerMode.Move) }

    PermanentNavigationDrawer(
        drawerContent = {
            PermanentDrawerSheet(modifier = Modifier.width(300.dp)) {
                AppSidebar(
                    folders = folders,
                    selectedFolderId = selectedFolderId,
                    onFolderSelected = { viewModel.selectFolder(it) },
                    onAddFolder = { viewModel.addFolder(it) }
                )
            }
        }
    ) {
        Scaffold(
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
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(notes) { note ->
                            NoteCard(
                                note = note,
                                onClick = { onNavigateToCanvas(note.id) },
                                onLongClick = { noteForOptions = note }
                            )
                        }
                    }
                }

                if (noteForOptions != null) {
                    NoteOptionsDialog(
                        onDismiss = { noteForOptions = null },
                        onDuplicate = {
                            viewModel.duplicateNote(noteForOptions!!)
                            noteForOptions = null
                        },
                        onDelete = {
                            viewModel.deleteNote(noteForOptions!!)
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
            }
        }
    }
}

@Composable
fun NoteOptionsDialog(
    onDismiss: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    onMove: () -> Unit,
    onCopy: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Note Options") },
        text = {
            Column {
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
                    headlineContent = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                    modifier = Modifier.clickable { onDelete() }
                )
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
