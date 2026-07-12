package com.lavacrafter.notes.workspace.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.workspace.library.WorkspaceLibraryViewModel

@Composable
fun NotesSidebarContent(
    folders: List<FolderEntity>,
    notes: List<NoteEntity>,
    selectedFolderId: Long?,
    onFolderSelected: (Long?) -> Unit,
    onNoteSelected: (Long) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth()) {
            Category("全部笔记", selectedFolderId == null, { onFolderSelected(null) }, Modifier.weight(1f))
            Category("最近笔记", selectedFolderId == WorkspaceLibraryViewModel.RECENT_FOLDER_ID, {
                onFolderSelected(WorkspaceLibraryViewModel.RECENT_FOLDER_ID)
            }, Modifier.weight(1f))
        }
        LazyColumn(Modifier.fillMaxSize()) {
            if (folders.isNotEmpty()) {
                item { Text("文件夹", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(12.dp)) }
                items(folders, key = { "folder-${it.id}" }) { folder ->
                    Text(
                        text = folder.name,
                        color = if (selectedFolderId == folder.id) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth().clickable { onFolderSelected(folder.id) }.padding(horizontal = 16.dp, vertical = 9.dp),
                    )
                }
            }
            item { Text("笔记", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(12.dp)) }
            items(notes, key = { "note-${it.id}" }) { note ->
                Text(
                    text = note.title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().clickable { onNoteSelected(note.id) }.padding(horizontal = 16.dp, vertical = 11.dp),
                )
            }
        }
    }
}

@Composable
private fun Category(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    Text(
        text = label,
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        style = MaterialTheme.typography.labelMedium,
        modifier = modifier.clickable(onClick = onClick).padding(10.dp),
    )
}
