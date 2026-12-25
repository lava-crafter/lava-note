// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import com.lavacrafter.notes.ui.design.component.LavaButton
import com.lavacrafter.notes.ui.design.component.LavaButtonStyle
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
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
    /** Come first, a few of them until all are asked for. Those shown are not repeated among the recent notes. */
    related: List<NoteBrowserRelated> = emptyList(),
    /** Shows the recent notes by their first pages in one row. */
    recentAsCovers: Boolean = false,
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
    val drag = NoteBrowserDrag(onNoteDragStart, onNoteDrag, onNoteDragEnd, onNoteDragCancel)
    val scope = rememberCoroutineScope()
    // For which note: what is saved outlives a change of the note while this is closed.
    var allRelatedFor by rememberSaveable { mutableStateOf<String?>(null) }
    val allRelated = currentNoteId != null && allRelatedFor == currentNoteId
    val notesById = remember(model) { model.notes.associateBy { it.id } }
    val foldersById = remember(model) { model.tree.associate { it.folder.id to it.folder } }
    // Only what can still be opened here.
    val relatedHere = related.filter { item -> item.noteId?.let { it in notesById } ?: (item.folderId in foldersById) }
    val shownRelated = if (allRelated) relatedHere else relatedHere.take(RELATED_SHOWN)
    val relatedNoteIds = shownRelated.mapNotNullTo(hashSetOf()) { it.noteId }
    val recent = model.recent(recentNoteIds.filterNot { it.toString() in relatedNoteIds })
    val searching = query.isNotBlank()
    // Folder search is a flat result list: no indentation or expansion controls that would act on hidden rows.
    val folderResults = if (searching && foldersOnly) model.tree.filter { it.folder.name.contains(query.trim(), ignoreCase = true) } else null
    val visibleKeys = buildList {
        if (foldersOnly && !searching) add("root")
        if (searching && !foldersOnly) model.search(query).forEach { add("search:${it.id}") }
        else {
            if (!foldersOnly && relatedHere.isNotEmpty()) {
                add("related-heading")
                shownRelated.forEach { add(it.key) }
                if (shownRelated.size < relatedHere.size) add("related-more")
            }
            if (!foldersOnly && recent.isNotEmpty()) {
                add("recent-heading")
                if (recentAsCovers) add("recent-covers") else recent.forEach { add("recent:${it.id}") }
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
        // The covers and what is related stay in view at the top.
        if (searching || currentNoteId == null || recentAsCovers) return@LaunchedEffect
        // The effect above un-collapses ancestors, so the row only appears in a later composition.
        val keys = withTimeoutOrNull(1_000) {
            snapshotFlow { latestKeys }.first { "recent:$currentNoteId" in it || "note:$currentNoteId" in it }
        } ?: return@LaunchedEffect
        val recentIndex = keys.indexOf("recent:$currentNoteId")
        listState.scrollToItem(if (recentIndex >= 0) recentIndex else keys.indexOf("note:$currentNoteId"))
    }
    if (recentAsCovers) {
        // The list remembers where it was scrolled to, also for another note and when it was closed meanwhile.
        LaunchedEffect(currentNoteId) { if (query.isBlank()) listState.scrollToItem(0) }
        // Other rows come with another query, and with none again.
        var shownQuery by rememberSaveable { mutableStateOf(query) }
        LaunchedEffect(query) {
            if (shownQuery != query) listState.scrollToItem(0)
            shownQuery = query
        }
        // What is related is known a little later. The list would keep its first row in place and leave it out of sight above.
        val firstKey = visibleKeys.firstOrNull()
        val shownFirstKey = remember { arrayOf(firstKey) }
        SideEffect {
            if (shownFirstKey[0] != firstKey && listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0) {
                listState.requestScrollToItem(0)
            }
            shownFirstKey[0] = firstKey
        }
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
                if (!foldersOnly && relatedHere.isNotEmpty()) {
                    item(key = "related-heading") { SectionLabel(stringResource(R.string.note_browser_related)) }
                    items(shownRelated, key = { it.key }) { item ->
                        val note = item.noteId?.let(notesById::get)
                        if (note != null) {
                            BrowserNoteRow(note, 0, item.caption, false, "related", onNoteSelected,
                                onNoteDragStart, onNoteDrag, onNoteDragEnd, onNoteDragCancel)
                        } else foldersById[item.folderId]?.let { folder ->
                            RelatedFolderRow(folder, item.caption) {
                                expansionState.expand(model.folderAncestors(folder.id) + folder.id)
                                scope.launch {
                                    // Its row is there once the folders above it are expanded.
                                    val key = "folder:${folder.id}"
                                    val keys = withTimeoutOrNull(1_000) { snapshotFlow { latestKeys }.first { key in it } } ?: return@launch
                                    listState.animateScrollToItem(keys.indexOf(key))
                                }
                            }
                        }
                    }
                    if (shownRelated.size < relatedHere.size) item(key = "related-more") {
                        val more = relatedHere.size - shownRelated.size
                        LavaButton(onClick = { allRelatedFor = currentNoteId }, style = LavaButtonStyle.Text, modifier = Modifier.testTag("note-browser-related-more")) {
                            Text(pluralStringResource(R.plurals.note_browser_related_more, more, more))
                        }
                    }
                }
                if (!foldersOnly && recentAsCovers && recent.isNotEmpty()) {
                    item(key = "recent-heading") { SectionLabel(stringResource(R.string.note_browser_recent)) }
                    item(key = "recent-covers") { RecentNoteCovers(recent, currentNoteId, onNoteSelected, drag) }
                } else if (!foldersOnly && recent.isNotEmpty()) {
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
    Row(Modifier.fillMaxWidth().testTag("note-browser-$section:${note.id}")
        .semantics { this.selected = selected }
        .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
        .noteBrowserDrag(note, NoteBrowserDrag(onDragStart, onDrag, onDragEnd, onDragCancel))
        .clickable { onSelect(note.id) }
        .heightIn(min = 48.dp).padding(start = 16.dp + (16 * depth).dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.Description, contentDescription = null, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            Text(note.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            // What a note is related by can be long: every task it shares.
            if (path != null) Text(path.ifEmpty { stringResource(R.string.task_editor_library_root) },
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (section == "related") 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun RelatedFolderRow(folder: FolderEntity, caption: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().testTag("note-browser-related-folder:${folder.id}").clickable(onClick = onClick)
            .heightIn(min = 48.dp).padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(folderIconOption(folder.iconName).icon, contentDescription = null, tint = folderIconColor(folder.iconColor), modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            Text(folder.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(caption, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

private const val RELATED_SHOWN = 5
