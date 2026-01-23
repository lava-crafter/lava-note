package com.lavacrafter.lavanote

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lavacrafter.lavanote.data.NoteEntity
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(
    onNavigateToCanvas: (Long) -> Unit,
    viewModel: LibraryViewModel = viewModel()
) {
    val folders by viewModel.folders.collectAsState()
    val notes by viewModel.notes.collectAsState()
    val selectedFolderId by viewModel.selectedFolderId.collectAsState()
    val scope = rememberCoroutineScope()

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
            Column(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize()
            ) {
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
                        NoteCard(note = note, onClick = { onNavigateToCanvas(note.id) })
                    }
                }
            }
        }
    }
}

@Composable
fun NoteCard(note: NoteEntity, onClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .height(200.dp)
            .clickable(onClick = onClick),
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
            // Placeholder for note preview
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                color = Color.LightGray.copy(alpha = 0.2f),
                shape = MaterialTheme.shapes.small
            ) {
                // Future ink preview logic goes here
            }
        }
    }
}
