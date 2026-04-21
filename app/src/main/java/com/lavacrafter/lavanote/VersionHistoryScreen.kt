package com.lavacrafter.notes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.VersionEntity
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VersionHistoryScreen(
    noteId: Long,
    contentRepository: DocumentSource,
    onNavigateBack: () -> Unit,
    onRestoreCurrent: (String?) -> Unit,
    onRestoreAsNew: (Long) -> Unit,
    viewModel: VersionHistoryViewModel = viewModel()
) {
    val context = LocalContext.current
    val noteDao = remember(context.applicationContext) { AppDatabase.getDatabase(context.applicationContext).noteDao() }
    val scope = rememberCoroutineScope()
    val versions by remember(noteId) { viewModel.versions(noteId) }.collectAsState(initial = emptyList())
    var noteTitle by remember(noteId) { mutableStateOf<String?>(null) }
    var pendingDeleteVersion by remember { mutableStateOf<VersionEntity?>(null) }

    LaunchedEffect(noteId) {
        noteTitle = noteDao.getNoteById(noteId)?.title
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text(noteTitle ?: "Version History") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (versions.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.Center
                ) {
                    Text("No versions yet.", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Create a manual version or let the auto snapshot run after edits.")
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(versions, key = { it.id }) { version ->
                        VersionCard(
                            version = version,
                            onRestoreCurrent = {
                                scope.launch {
                                    val previewPath = contentRepository.restoreVersionToCurrent(noteId, version.id)
                                    onRestoreCurrent(previewPath)
                                }
                            },
                            onRestoreAsNew = {
                                scope.launch {
                                    val newNoteId = contentRepository.restoreVersionToNewNote(noteId, version.id)
                                    if (newNoteId != null) {
                                        onRestoreAsNew(newNoteId)
                                    }
                                }
                            },
                            onDelete = { pendingDeleteVersion = version }
                        )
                    }
                }
            }
        }
    }

    if (pendingDeleteVersion != null) {
        AlertDialog(
            onDismissRequest = { pendingDeleteVersion = null },
            title = { Text("Delete version?") },
            text = { Text("This version snapshot will be removed from disk and history.") },
            confirmButton = {
                TextButton(onClick = {
                    val version = pendingDeleteVersion ?: return@TextButton
                    pendingDeleteVersion = null
                    scope.launch {
                        contentRepository.deleteVersion(noteId, version.id)
                    }
                }) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteVersion = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun VersionCard(
    version: VersionEntity,
    onRestoreCurrent: () -> Unit,
    onRestoreAsNew: () -> Unit,
    onDelete: () -> Unit
) {
    val dateLabel = remember(version.createdAt) {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(version.createdAt))
    }

    Card(
        colors = CardDefaults.cardColors(),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Text(
                text = version.message?.takeIf { it.isNotBlank() } ?: version.triggerType.name,
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(dateLabel, style = MaterialTheme.typography.bodySmall)
            Spacer(modifier = Modifier.height(8.dp))
            Text("Snapshot ID: ${version.id}", style = MaterialTheme.typography.bodySmall)
            Spacer(modifier = Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onRestoreCurrent) { Text("Restore Current") }
                OutlinedButton(onClick = onRestoreAsNew) { Text("Restore as Copy") }
                TextButton(onClick = onDelete) { Text("Delete") }
            }
        }
    }
}