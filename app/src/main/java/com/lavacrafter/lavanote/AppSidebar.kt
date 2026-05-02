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
import com.lavacrafter.notes.data.FolderEntity

@Composable
fun AppSidebar(
    folders: List<FolderEntity>,
    selectedFolderId: Long?,
    isExpanded: Boolean,
    onFolderSelected: (Long?) -> Unit,
    onAddFolder: (String) -> Unit,
    onSettingsClick: () -> Unit
) {
    var showAddFolderDialog by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxHeight()
            .width(if (isExpanded) 240.dp else 72.dp)
            .padding(vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Logo/Title Area
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp, start = if (isExpanded) 16.dp else 0.dp),
            contentAlignment = if (isExpanded) Alignment.CenterStart else Alignment.Center
        ) {
            if (isExpanded) {
                Text(
                    text = "Lava Note",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                Icon(
                    Icons.AutoMirrored.Filled.Note,
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }

        // Navigation Items
        val itemsPadding = if (isExpanded) Modifier.padding(horizontal = 8.dp) else Modifier.padding(horizontal = 4.dp)
        
        NavigationDrawerItem(
            label = { if (isExpanded) Text("All Notes") },
            selected = selectedFolderId == null,
            onClick = { onFolderSelected(null) },
            icon = { Icon(Icons.AutoMirrored.Filled.Note, contentDescription = "All Notes") },
            modifier = itemsPadding
        )

        NavigationDrawerItem(
            label = { if (isExpanded) Text("Recent") },
            selected = selectedFolderId == -1L,
            onClick = { onFolderSelected(-1L) },
            icon = { Icon(Icons.Default.Schedule, contentDescription = "Recent") },
            modifier = itemsPadding
        )

        NavigationDrawerItem(
            label = { if (isExpanded) Text("Trash") },
            selected = selectedFolderId == -2L,
            onClick = { onFolderSelected(-2L) },
            icon = { Icon(Icons.Default.Delete, contentDescription = "Trash") },
            modifier = itemsPadding
        )

        Spacer(modifier = Modifier.height(24.dp))

        if (isExpanded) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 4.dp)
            ) {
                Text(
                    text = "Folders",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { showAddFolderDialog = true }) {
                    Icon(Icons.Default.Add, contentDescription = "Add Folder", modifier = Modifier.size(18.dp))
                }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            items(folders) { folder ->
                NavigationDrawerItem(
                    label = { if (isExpanded) Text(folder.name) },
                    selected = selectedFolderId == folder.id,
                    onClick = { onFolderSelected(folder.id) },
                    icon = { Icon(Icons.Default.Folder, contentDescription = null) },
                    modifier = itemsPadding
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

        Spacer(modifier = Modifier.weight(1f))

        NavigationDrawerItem(
            label = { if (isExpanded) Text("Settings") },
            selected = false,
            onClick = onSettingsClick,
            icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
            modifier = itemsPadding.padding(bottom = 8.dp)
        )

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
