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

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Note
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.library.DEFAULT_FOLDER_ICON_COLOR
import com.lavacrafter.notes.library.DEFAULT_FOLDER_ICON_NAME
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.automation.AutomationTags

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppSidebar(
    folders: List<FolderEntity>,
    selectedFolderId: Long?,
    isExpanded: Boolean,
    onFolderSelected: (Long?) -> Unit,
    onAddFolder: (String, Long?, String, String) -> Unit,
    onSettingsClick: () -> Unit
) {
    var showAddFolderDialog by remember { mutableStateOf(false) }
    var addFolderParentId by remember { mutableStateOf<Long?>(null) }

    Column(
        modifier = Modifier
            .fillMaxHeight()
            .fillMaxWidth()
            .padding(vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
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
                    color = MaterialTheme.colorScheme.onSurface
                )
            } else {
                Icon(
                    Icons.AutoMirrored.Filled.Note,
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                    tint = MaterialTheme.colorScheme.onSurface
                )
            }
        }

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
                IconButton(onClick = {
                    addFolderParentId = null
                    showAddFolderDialog = true
                }) {
                    Icon(Icons.Default.Add, contentDescription = "Add Folder", modifier = Modifier.size(18.dp))
                }
            }
        }

        val folderTree = remember(folders) { buildFolderTree(folders) }
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant)
                .horizontalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            items(folderTree, key = { it.folder.id }) { node ->
                val folder = node.folder
                NavigationDrawerItem(
                    label = { if (isExpanded) Text(folder.name, maxLines = 1, softWrap = false) },
                    selected = selectedFolderId == folder.id,
                    onClick = { onFolderSelected(folder.id) },
                    icon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (isExpanded && node.depth > 0) {
                                Spacer(modifier = Modifier.width((node.depth * 14).dp))
                            }
                            Icon(
                                folderIconOption(folder.iconName).icon,
                                contentDescription = null,
                                tint = folderIconColor(folder.iconColor),
                            )
                        }
                    },
                    badge = {
                        if (isExpanded && node.depth < 9) {
                            IconButton(onClick = {
                                addFolderParentId = folder.id
                                showAddFolderDialog = true
                            }) {
                                Icon(Icons.Default.Add, contentDescription = "Add subfolder", modifier = Modifier.size(16.dp))
                            }
                        }
                    },
                    modifier = itemsPadding.automationTag(AutomationTags.folderItem(folder.id))
                )
            }
            if (!isExpanded) {
                item {
                    IconButton(onClick = {
                        addFolderParentId = null
                        showAddFolderDialog = true
                    }) {
                        Icon(Icons.Default.Add, contentDescription = "Add Folder")
                    }
                }
            }
        }

        NavigationDrawerItem(
            label = { if (isExpanded) Text("Settings") },
            selected = false,
            onClick = onSettingsClick,
            icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
            modifier = itemsPadding.padding(bottom = 8.dp)
        )
    }

    if (showAddFolderDialog) {
        AddFolderDialog(
            folders = folders,
            initialParentId = addFolderParentId,
            onDismiss = { showAddFolderDialog = false },
            onAddFolder = { name, parentId, iconName, iconColor ->
                onAddFolder(name, parentId, iconName, iconColor)
                showAddFolderDialog = false
            },
        )
    }
}

@Composable
private fun AddFolderDialog(
    folders: List<FolderEntity>,
    initialParentId: Long?,
    onDismiss: () -> Unit,
    onAddFolder: (String, Long?, String, String) -> Unit,
) {
    var newFolderName by remember { mutableStateOf("") }
    var selectedParentId by remember(initialParentId) { mutableStateOf(initialParentId) }
    var selectedIconName by remember { mutableStateOf(DEFAULT_FOLDER_ICON_NAME) }
    var selectedIconColor by remember { mutableStateOf(DEFAULT_FOLDER_ICON_COLOR) }
    val folderTree = remember(folders) { buildFolderTree(folders) }
    val trimmedName = newFolderName.trim()
    val nameCodePoints = trimmedName.codePointCount(0, trimmedName.length)
    val selectedParentDepth = folderTree.firstOrNull { it.folder.id == selectedParentId }?.depth ?: -1

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Folder") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                TextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it },
                    placeholder = { Text("Folder name") },
                    singleLine = true,
                    supportingText = { Text("$nameCodePoints / 30") },
                    isError = nameCodePoints > 30,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Parent", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { selectedParentId = null },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = selectedParentId == null, onClick = { selectedParentId = null })
                    Text("Top level")
                }
                folderTree.forEach { node ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = (node.depth * 16).dp)
                            .clickable(enabled = node.depth < 9) { selectedParentId = node.folder.id },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = selectedParentId == node.folder.id,
                            onClick = { if (node.depth < 9) selectedParentId = node.folder.id },
                            enabled = node.depth < 9,
                        )
                        Icon(
                            folderIconOption(node.folder.iconName).icon,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = folderIconColor(node.folder.iconColor),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(node.folder.name)
                    }
                }
                Text("Icon", style = MaterialTheme.typography.labelMedium)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FolderIconOptions.chunked(2).forEach { rowOptions ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            rowOptions.forEach { option ->
                                FilterChip(
                                    selected = selectedIconName == option.name,
                                    onClick = { selectedIconName = option.name },
                                    label = {},
                                    leadingIcon = {
                                        Icon(
                                            option.icon,
                                            contentDescription = option.label,
                                            modifier = Modifier.size(22.dp),
                                            tint = folderIconColor(selectedIconColor),
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
                Text("Color", style = MaterialTheme.typography.labelMedium)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FolderIconColors.chunked(4).forEach { colors ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            colors.forEach { colorValue ->
                                FilterChip(
                                    selected = selectedIconColor == colorValue,
                                    onClick = { selectedIconColor = colorValue },
                                    label = {},
                                    leadingIcon = {
                                        Box(
                                            modifier = Modifier
                                                .size(22.dp)
                                                .background(folderIconColor(colorValue), CircleShape),
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onAddFolder(trimmedName, selectedParentId, selectedIconName, selectedIconColor) },
                enabled = trimmedName.isNotBlank() && nameCodePoints <= 30 && selectedParentDepth < 9,
            ) {
                Text("Create")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
