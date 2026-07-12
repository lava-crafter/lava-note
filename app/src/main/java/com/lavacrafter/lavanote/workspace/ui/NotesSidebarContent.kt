package com.lavacrafter.notes.workspace.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.buildFolderTree
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteEntity

@Composable
fun NotesSidebarContent(
    folders: List<FolderEntity>,
    notes: List<NoteEntity>,
    selectedFolderId: Long?,
    onFolderSelected: (Long?) -> Unit,
    onNoteSelected: (Long) -> Unit,
) {
    val folderTree = remember(folders) { buildFolderTree(folders) }
    val notesByFolder = remember(notes) { notes.groupBy(NoteEntity::folderId) }

    LazyColumn(Modifier.fillMaxSize()) {
        notesByFolder[null].orEmpty().takeIf { it.isNotEmpty() }?.let { unfiledNotes ->
            item { SidebarSectionLabel("未分类笔记") }
            items(unfiledNotes, key = { "note-${it.id}" }) { note ->
                NoteRow(note = note, depth = 0, onClick = { onNoteSelected(note.id) })
            }
        }

        if (folderTree.isNotEmpty()) {
            item { SidebarSectionLabel("文件夹") }
            folderTree.forEach { node ->
                item(key = "folder-${node.folder.id}") {
                    FolderRow(
                        folder = node.folder,
                        depth = node.depth,
                        onClick = { onFolderSelected(node.folder.id) },
                    )
                }
                items(notesByFolder[node.folder.id].orEmpty(), key = { "note-${it.id}" }) { note ->
                    NoteRow(note = note, depth = node.depth + 1, onClick = { onNoteSelected(note.id) })
                }
            }
        }
    }
}

@Composable
private fun SidebarSectionLabel(label: String) {
    Text(
        text = label,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
    )
}

@Composable
private fun FolderRow(
    folder: FolderEntity,
    depth: Int,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp + 16.dp * depth, end = 16.dp, top = 9.dp, bottom = 9.dp),
    ) {
        Icon(Icons.Default.Folder, contentDescription = null)
        Text(text = folder.name, modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun NoteRow(note: NoteEntity, depth: Int, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp + 16.dp * depth, end = 16.dp, top = 9.dp, bottom = 9.dp),
    ) {
        Icon(Icons.Default.Description, contentDescription = null)
        Text(
            text = note.title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 8.dp),
        )
    }
}
