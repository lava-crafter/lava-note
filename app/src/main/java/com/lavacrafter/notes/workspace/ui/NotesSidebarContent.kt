package com.lavacrafter.notes.workspace.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.lavacrafter.notes.R
import com.lavacrafter.notes.buildFolderTree
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.ui.design.component.lavaFocusIndicator

@Composable
fun NotesSidebarContent(
    folders: List<FolderEntity>,
    notes: List<NoteEntity>,
    selectedFolderId: Long?,
    onFolderSelected: (Long?) -> Unit,
    onNoteSelected: (Long) -> Unit,
    onNoteDragStart: (Long, String, Offset) -> Unit = { _, _, _ -> },
    onNoteDrag: (Offset) -> Unit = {},
    onNoteDragEnd: () -> Unit = {},
    onNoteDragCancel: () -> Unit = {},
) {
    val folderTree = remember(folders) { buildFolderTree(folders) }
    val notesByFolder = remember(notes) { notes.groupBy(NoteEntity::folderId) }

    LazyColumn(Modifier.fillMaxSize()) {
        notesByFolder[null].orEmpty().takeIf { it.isNotEmpty() }?.let { unfiledNotes ->
            item { SidebarSectionLabel(stringResource(R.string.home_unfiled_notes)) }
            items(unfiledNotes, key = { "note-${it.id}" }) { note ->
                NoteRow(note, 0, { onNoteSelected(note.id) }, onNoteDragStart, onNoteDrag, onNoteDragEnd, onNoteDragCancel)
            }
        }

        if (folderTree.isNotEmpty()) {
            item { SidebarSectionLabel(stringResource(R.string.home_folders)) }
            folderTree.forEach { node ->
                item(key = "folder-${node.folder.id}") {
                    FolderRow(
                        folder = node.folder,
                        depth = node.depth,
                        selected = selectedFolderId == node.folder.id,
                        onClick = { onFolderSelected(node.folder.id) },
                    )
                }
                items(notesByFolder[node.folder.id].orEmpty(), key = { "note-${it.id}" }) { note ->
                    NoteRow(note, node.depth + 1, { onNoteSelected(note.id) }, onNoteDragStart, onNoteDrag, onNoteDragEnd, onNoteDragCancel)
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
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .lavaFocusIndicator()
            .semantics {
                role = Role.Button
                contentDescription = folder.name
                this.selected = selected
            }
            .background(
                if (selected) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent,
                MaterialTheme.shapes.small,
            )
            .clickable(onClick = onClick)
            .padding(start = 16.dp + 16.dp * depth, end = 16.dp, top = 9.dp, bottom = 9.dp),
    ) {
        Icon(Icons.Default.Folder, contentDescription = null)
        Text(text = folder.name, modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun NoteRow(
    note: NoteEntity,
    depth: Int,
    onClick: () -> Unit,
    onDragStart: (Long, String, Offset) -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
) {
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var dragPosition by remember { mutableStateOf(Offset.Zero) }
    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDrag by rememberUpdatedState(onDrag)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)
    val currentOnDragCancel by rememberUpdatedState(onDragCancel)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { coordinates = it }
            .lavaFocusIndicator()
            .semantics {
                role = Role.Button
                contentDescription = note.title
            }
            .pointerInput(note.id) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { localOffset ->
                        dragPosition = localOffset
                        coordinates?.localToRoot(localOffset)?.let { currentOnDragStart(note.id, note.title, it) }
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        dragPosition += dragAmount
                        coordinates?.localToRoot(dragPosition)?.let(currentOnDrag)
                    },
                    onDragEnd = currentOnDragEnd,
                    onDragCancel = currentOnDragCancel,
                )
            }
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
