// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.folderIconOption
import com.lavacrafter.notes.folderIconColor
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.library.BrowserNote
import com.lavacrafter.notes.library.NoteBrowserModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

@Composable
fun NoteBrowser(
    folders: List<FolderEntity>,
    notes: List<BrowserNote>,
    onNoteSelected: (String) -> Unit,
    modifier: Modifier = Modifier,
    recentNoteIds: List<Long> = emptyList(),
    currentNoteId: String? = null,
    selectedFolderId: Long? = null,
    folderSelectionMade: Boolean = true,
    onFolderSelected: ((Long?) -> Unit)? = null,
    foldersOnly: Boolean = false,
    onNoteDragStart: ((String, String, Offset) -> Unit)? = null,
    onNoteDrag: (Offset) -> Unit = {},
    onNoteDragEnd: () -> Unit = {},
    onNoteDragCancel: () -> Unit = {},
    openNoteIds: Set<String> = setOfNotNull(currentNoteId),
    revealNoteId: String? = currentNoteId,
    activationKey: String? = revealNoteId,
    expansionState: NoteBrowserExpansionState = rememberNoteBrowserExpansionState(),
) {
    val model = remember(folders, notes) { NoteBrowserModel(folders, notes) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var query by rememberSaveable { mutableStateOf("") }
    val ancestors = remember(model, currentNoteId) { model.ancestors(currentNoteId) }
    val paths = remember(model, openNoteIds) { openNoteIds.associateWith { model.ancestors(it).toList() } }
    LaunchedEffect(paths, activationKey) { expansionState.update(paths, revealNoteId, activationKey) }
    fun expanded(id: Long) = expansionState.isExpanded(id)
    val listState = rememberLazyListState()
    val notesByFolder = remember(model) { model.notes.groupBy { it.folderId } }
    val visibleTree = model.tree.filter { node -> node.ancestorIds.all { id -> expanded(id) } }
    val recent = model.recent(recentNoteIds)
    val searching = query.isNotBlank()
    // Folder search is a flat result list: no indentation or expansion controls that would act on hidden rows.
    val folderResults = if (searching && foldersOnly) model.tree.filter { it.folder.name.contains(query.trim(), ignoreCase = true) } else null
    val visibleKeys = buildList {
        if (foldersOnly && !searching) add("root")
        if (searching && !foldersOnly) model.search(query).forEach { add("search:${it.id}") }
        else {
            if (!foldersOnly && recent.isNotEmpty()) {
                add("recent-heading")
                recent.forEach { add("recent:${it.id}") }
            }
            if (!searching) add("tree-heading")
            if (!foldersOnly) model.notes.filter { it.folderId == null }.forEach { add("note:${it.id}") }
            visibleTree.forEach { node ->
                add("folder:${node.folder.id}")
                if (!foldersOnly && expanded(node.folder.id)) {
                    model.notes.filter { it.folderId == node.folder.id }.forEach { add("note:${it.id}") }
                }
            }
        }
    }
    val latestKeys by rememberUpdatedState(visibleKeys)
    // Run when the selected identity or its hierarchy changes, never on a user's scroll.
    LaunchedEffect(currentNoteId, ancestors, model.notes.firstOrNull { it.id == currentNoteId }?.folderId) {
        if (searching || currentNoteId == null) return@LaunchedEffect
        // The effect above un-collapses ancestors, so the row only appears in a later composition.
        val keys = withTimeoutOrNull(1_000) {
            snapshotFlow { latestKeys }.first { "recent:$currentNoteId" in it || "note:$currentNoteId" in it }
        } ?: return@LaunchedEffect
        val recentIndex = keys.indexOf("recent:$currentNoteId")
        listState.scrollToItem(if (recentIndex >= 0) recentIndex else keys.indexOf("note:$currentNoteId"))
    }
    Column(modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus(); keyboard?.hide() }),
            label = { Text(stringResource(if (foldersOnly) R.string.note_browser_search_folders else R.string.note_browser_search)) },
            trailingIcon = { if (query.isNotEmpty()) TextButton(onClick = { query = "" }) { Text(stringResource(R.string.task_editor_clear)) } },
            modifier = Modifier.fillMaxWidth().padding(8.dp).testTag("note-browser-search"),
        )
        LazyColumn(state = listState, modifier = Modifier.weight(1f).testTag("note-browser-list")) {
            if (foldersOnly && !searching) item(key = "root") {
                TextButton(onClick = { onFolderSelected?.invoke(null) }, modifier = Modifier.testTag("note-browser-root")) {
                    Text(stringResource(R.string.task_editor_library_root) + if (folderSelectionMade && selectedFolderId == null) " ✓" else "")
                }
            }
            if (searching && !foldersOnly) {
                val results = model.search(query)
                if (results.isEmpty()) item { Text(stringResource(R.string.note_browser_empty), Modifier.padding(16.dp)) }
                items(results, key = { "search:${it.id}" }) { note ->
                    BrowserNoteRow(note, 0, model.path(note), note.id == currentNoteId, "search", onNoteSelected,
                        onNoteDragStart, onNoteDrag, onNoteDragEnd, onNoteDragCancel)
                }
            } else {
                if (!foldersOnly && recent.isNotEmpty()) {
                    item(key = "recent-heading") { SectionLabel(stringResource(R.string.note_browser_recent)) }
                    items(recent, key = { "recent:${it.id}" }) { note ->
                        BrowserNoteRow(note, 0, model.path(note), note.id == currentNoteId, "recent", onNoteSelected,
                            onNoteDragStart, onNoteDrag, onNoteDragEnd, onNoteDragCancel)
                    }
                }
                if (!searching) item(key = "tree-heading") { SectionLabel(stringResource(R.string.home_folders)) }
                if (!foldersOnly) items(notesByFolder[null].orEmpty(), key = { "note:${it.id}" }) { note ->
                    BrowserNoteRow(note, 0, null, note.id == currentNoteId, "tree", onNoteSelected,
                        onNoteDragStart, onNoteDrag, onNoteDragEnd, onNoteDragCancel)
                }
                if (folderResults?.isEmpty() == true) item { Text(stringResource(R.string.note_browser_empty), Modifier.padding(16.dp)) }
                (folderResults ?: visibleTree).forEach { node ->
                    val id = node.folder.id
                    val open = expanded(id)
                    item(key = "folder:$id") {
                        Row(Modifier.fillMaxWidth().padding(start = if (folderResults != null) 8.dp else (node.depth * 16).dp), verticalAlignment = Alignment.CenterVertically) {
                            when {
                                folderResults != null -> Unit
                                node.hasChildren || (!foldersOnly && notesByFolder[id].orEmpty().isNotEmpty()) -> IconButton(onClick = {
                                    expansionState.toggle(id)
                                }, modifier = Modifier.testTag("note-browser-toggle:$id")) {
                                    Icon(if (open) Icons.Default.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        stringResource(if (open) R.string.note_browser_collapse else R.string.note_browser_expand, node.folder.name))
                                }
                                else -> Spacer(Modifier.width(48.dp))
                            }
                            // Only folder pickers (which confirm separately) select on a name tap; mixed pickers link immediately, so the radio is the sole selector there.
                            val selectOnTap = onFolderSelected != null && foldersOnly
                            Row(Modifier.weight(1f).clickable { if (selectOnTap) onFolderSelected?.invoke(id) else expansionState.toggle(id) }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(folderIconOption(node.folder.iconName).icon, contentDescription = null,
                                    tint = folderIconColor(node.folder.iconColor), modifier = Modifier.size(20.dp).testTag("note-browser-folder-icon:$id:${folderIconOption(node.folder.iconName).name}"))
                                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                                    Text(node.folder.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    if (foldersOnly && searching) Text(model.folderParentPath(id).ifEmpty { stringResource(R.string.task_editor_library_root) }, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            if (onFolderSelected != null) {
                                val description = stringResource(R.string.note_browser_select_folder, node.folder.name)
                                RadioButton(selected = folderSelectionMade && selectedFolderId == id, onClick = { onFolderSelected(id) },
                                    modifier = Modifier.testTag("note-browser-select-folder:$id").semantics { contentDescription = description })
                            }
                        }
                    }
                    if (!foldersOnly && open) items(notesByFolder[id].orEmpty(), key = { "note:${it.id}" }) { note ->
                        BrowserNoteRow(note, node.depth + 1, null, note.id == currentNoteId, "tree", onNoteSelected,
                            onNoteDragStart, onNoteDrag, onNoteDragEnd, onNoteDragCancel)
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun BrowserNoteRow(
    note: BrowserNote, depth: Int, path: String?, selected: Boolean, section: String,
    onSelect: (String) -> Unit,
    onDragStart: ((String, String, Offset) -> Unit)?, onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit, onDragCancel: () -> Unit,
) {
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val currentStart by rememberUpdatedState(onDragStart)
    val currentDrag by rememberUpdatedState(onDrag)
    val currentEnd by rememberUpdatedState(onDragEnd)
    val currentCancel by rememberUpdatedState(onDragCancel)
    Row(Modifier.fillMaxWidth().testTag("note-browser-$section:${note.id}")
        .semantics { this.selected = selected }
        .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
        .onGloballyPositioned { coordinates = it }
        .then(if (onDragStart == null) Modifier else Modifier.pointerInput(note.id) {
            var position = Offset.Zero
            detectDragGesturesAfterLongPress(
                onDragStart = { position = it; coordinates?.localToRoot(it)?.let { point -> currentStart?.invoke(note.id, note.title, point) } },
                onDrag = { change, amount -> change.consume(); position += amount; coordinates?.localToRoot(position)?.let(currentDrag) },
                onDragEnd = { currentEnd() }, onDragCancel = { currentCancel() },
            )
        })
        .clickable { onSelect(note.id) }
        .heightIn(min = 48.dp).padding(start = 16.dp + (16 * depth).dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.Description, contentDescription = null, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            Text(note.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (path != null) Text(path.ifEmpty { stringResource(R.string.task_editor_library_root) },
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
