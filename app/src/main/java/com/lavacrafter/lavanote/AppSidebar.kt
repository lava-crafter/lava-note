package com.lavacrafter.lavanote

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lavacrafter.lavanote.data.FolderEntity

@Composable
fun AppSidebar(
    folders: List<FolderEntity>,
    selectedFolderId: Long?,
    isExpanded: Boolean,
    onFolderSelected: (Long?) -> Unit,
    onAddFolder: (String) -> Unit
) {
    var showAddFolderDialog by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxHeight()
            .padding(vertical = 16.dp, horizontal = if (isExpanded) 16.dp else 8.dp),
        horizontalAlignment = if (isExpanded) Alignment.Start else Alignment.CenterHorizontally
    ) {
        if (isExpanded) {
            Text(
                text = "Lava Note",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(bottom = 24.dp)
            )
        } else {
            Icon(
                Icons.Default.Note,
                contentDescription = null,
                modifier = Modifier.padding(bottom = 24.dp).size(32.dp),
                tint = MaterialTheme.colorScheme.primary
            )
        }

        NavigationDrawerItem(
            label = { if (isExpanded) Text("All Notes") },
            selected = selectedFolderId == null,
            onClick = { onFolderSelected(null) },
            icon = { Icon(Icons.Default.Note, contentDescription = null) },
            modifier = Modifier.padding(horizontal = 4.dp)
        )

        NavigationDrawerItem(
            label = { if (isExpanded) Text("Recent") },
            selected = selectedFolderId == -1L,
            onClick = { onFolderSelected(-1L) },
            icon = { Icon(Icons.Default.Schedule, contentDescription = null) },
            modifier = Modifier.padding(horizontal = 4.dp)
        )

        NavigationDrawerItem(
            label = { if (isExpanded) Text("Trash") },
            selected = selectedFolderId == -2L,
            onClick = { onFolderSelected(-2L) },
            icon = { Icon(Icons.Default.Delete, contentDescription = null) },
            modifier = Modifier.padding(horizontal = 4.dp)
        )

        Spacer(modifier = Modifier.height(24.dp))

        if (isExpanded) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp)
            ) {
                Text(
                    text = "Folders",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { showAddFolderDialog = true }) {
                    Icon(Icons.Default.Add, contentDescription = "Add Folder")
                }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            horizontalAlignment = if (isExpanded) Alignment.Start else Alignment.CenterHorizontally
        ) {
            items(folders) { folder ->
                NavigationDrawerItem(
                    label = { if (isExpanded) Text(folder.name) },
                    selected = selectedFolderId == folder.id,
                    onClick = { onFolderSelected(folder.id) },
                    icon = { Icon(Icons.Default.Folder, contentDescription = null) },
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
            if (!isExpanded) {
                item {
                    IconButton(onClick = { showAddFolderDialog = true }) {
                        Icon(Icons.Default.Add, contentDescription = "Add Folder")
                    }
                }
            }
        }

        if (showAddFolderDialog) {
            AlertDialog(
                onDismissRequest = { showAddFolderDialog = false },
                title = { Text("New Folder") },
                text = {
                    TextField(
                        value = newFolderName,
                        onValueChange = { newFolderName = it },
                        placeholder = { Text("Folder name") }
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (newFolderName.isNotBlank()) {
                            onAddFolder(newFolderName)
                            newFolderName = ""
                            showAddFolderDialog = false
                        }
                    }) {
                        Text("Create")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showAddFolderDialog = false }) {
                        Text("Cancel")
                    }
                }
            )
        }
    }
}
