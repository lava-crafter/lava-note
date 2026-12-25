// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.FolderExpandButton
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.folderIconColor
import com.lavacrafter.notes.folderIconOption
import com.lavacrafter.notes.folderTreeGuides
import com.lavacrafter.notes.folderTreeRowStart
import com.lavacrafter.notes.library.FolderAddResult
import com.lavacrafter.notes.library.FolderHierarchy
import com.lavacrafter.notes.library.FolderHierarchyNode
import com.lavacrafter.notes.library.MAX_FOLDER_DEPTH
import com.lavacrafter.notes.library.isValidFolderName
import com.lavacrafter.notes.selectedFolderRowColor
import com.lavacrafter.notes.ui.design.component.LavaButton
import com.lavacrafter.notes.ui.design.component.LavaButtonStyle
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.lavaFocusIndicator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** A place for notes and folders. Null is the top level. */
data class FolderPlace(val folderId: Long?)

/** Makes a folder with that name in the folder with that id, or at the top level. */
typealias CreateFolder = suspend (name: String, parentId: Long?) -> FolderAddResult

/** What a folder picker does with the chosen place. The last one of several is the main one. */
internal data class FolderPickerAction(
    val id: String,
    val label: String,
    /** Whether it does anything there. */
    val enabledFor: (FolderPlace) -> Boolean = { true },
    val onChosen: (Long?) -> Unit,
)

@Stable
internal class FolderPickerState(selected: FolderPlace?, expandedIds: Set<Long>) {
    var selected by mutableStateOf(selected)
    var expandedIds by mutableStateOf(expandedIds)
    var query by mutableStateOf("")

    /** The name of the folder that is being added to the selected place; null when none is. */
    var newName by mutableStateOf<String?>(null)

    /** Scrolled to as soon as its row is there. */
    var reveal by mutableStateOf(selected?.let(::folderRowKey))

    companion object {
        val Saver: Saver<FolderPickerState, Any> = listSaver<FolderPickerState, Any?>(
            save = { listOf(it.selected != null, it.selected?.folderId, it.expandedIds.toLongArray(), it.query, it.newName) },
            restore = {
                FolderPickerState(if (it[0] as Boolean) FolderPlace(it[1] as Long?) else null, (it[2] as LongArray).toSet()).apply {
                    query = it[3] as String
                    newName = it[4] as String?
                }
            },
        )
    }
}

private const val ROOT_KEY = "root"
private const val NEW_KEY = "new"
private fun folderRowKey(place: FolderPlace) = place.folderId?.let { "folder:$it" } ?: ROOT_KEY

/** Starts at [initial], with the folders above it expanded. */
@Composable
internal fun rememberFolderPickerState(folders: List<FolderEntity>, initial: FolderPlace?): FolderPickerState =
    rememberSaveable(saver = FolderPickerState.Saver) {
        val above = initial?.folderId?.let { id -> FolderHierarchy(folders).ancestors(id).mapTo(hashSetOf()) { it.id } }
        FolderPickerState(initial, above.orEmpty())
    }

/** The places something can go: [allowed] for a folder that is moved below another one, or put back from Trash. */
internal fun folderDestinations(folders: List<FolderEntity>, trashFolders: List<FolderEntity>, folderId: Long): (FolderPlace) -> Boolean {
    val restored = FolderHierarchy(folders + trashFolders).restorableSubtree(folderId)
    val hierarchy = FolderHierarchy(folders + restored)
    return { place -> !hierarchy.wouldExceedDepthLimit(folderId, place.folderId, MAX_FOLDER_DEPTH) }
}

/**
 * The folder tree to choose a place from, with a search and, given [onCreateFolder], new folders. Places
 * that are not [allowed] are dimmed.
 */
@Composable
internal fun FolderPicker(
    folders: List<FolderEntity>,
    state: FolderPickerState,
    modifier: Modifier = Modifier,
    /** Where what is moved is now. */
    current: FolderPlace? = null,
    allowed: (FolderPlace) -> Boolean = { true },
    enabled: Boolean = true,
    onCreateFolder: CreateFolder? = null,
) {
    val hierarchy = remember(folders) { FolderHierarchy(folders) }
    val tree = remember(hierarchy) { hierarchy.orderedTree().filter { hierarchy.isActiveLocation(it.folder.id) } }
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    var creating by remember { mutableStateOf(false) }
    var createError by remember { mutableStateOf<String?>(null) }
    val failed = stringResource(R.string.home_operation_failed)
    val tooDeep = stringResource(R.string.home_folder_not_added, MAX_FOLDER_DEPTH)
    val searching = state.query.isNotBlank()
    val shown = if (searching) tree.filter { it.folder.name.contains(state.query.trim(), ignoreCase = true) }
        else tree.filter { state.expandedIds.containsAll(it.ancestorIds) }
    val selectedId = state.selected?.folderId
    val selectedNode = tree.firstOrNull { it.folder.id == selectedId }

    fun stopAdding() {
        state.newName = null
        createError = null
    }
    fun select(place: FolderPlace) {
        // The row for a name belongs to the place it was opened in.
        stopAdding()
        state.selected = place
    }
    fun startAdding() {
        state.query = ""
        createError = null
        if (state.selected == null) state.selected = FolderPlace(null)
        selectedNode?.let { state.expandedIds += it.ancestorIds + it.folder.id }
        state.newName = ""
        state.reveal = NEW_KEY
    }
    fun add(create: CreateFolder) {
        val name = state.newName?.trim().orEmpty()
        if (creating || !name.isValidFolderName()) return
        val parentId = state.selected?.folderId
        creating = true
        scope.launch {
            try {
                when (val result = create(name, parentId)) {
                    is FolderAddResult.Added -> {
                        stopAdding()
                        parentId?.let { state.expandedIds += it }
                        state.selected = FolderPlace(result.folderId)
                        state.reveal = folderRowKey(FolderPlace(result.folderId))
                    }
                    FolderAddResult.TooDeep -> createError = tooDeep
                    FolderAddResult.InvalidName -> createError = failed
                }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                createError = failed
            } finally {
                creating = false
            }
        }
    }

    val keys = buildList {
        val adding = state.newName != null && !searching
        if (!searching) add(ROOT_KEY)
        if (adding && selectedNode == null) add(NEW_KEY)
        shown.forEach {
            add(folderRowKey(FolderPlace(it.folder.id)))
            if (adding && it.folder.id == selectedId) add(NEW_KEY)
        }
    }
    val nodes = shown.associateBy { folderRowKey(FolderPlace(it.folder.id)) }
    LaunchedEffect(state.reveal, keys) {
        val index = keys.indexOf(state.reveal ?: return@LaunchedEffect)
        if (index < 0) return@LaunchedEffect
        // With what is above it, so that it is clear where in the tree it is.
        if (list.layoutInfo.visibleItemsInfo.dropLast(1).none { it.key == state.reveal }) list.scrollToItem((index - 2).coerceAtLeast(0))
        state.reveal = null
    }

    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedTextField(
                value = state.query,
                onValueChange = {
                    if (it.isNotBlank()) stopAdding()
                    state.query = it
                },
                singleLine = true,
                enabled = enabled,
                label = { Text(stringResource(R.string.note_browser_search_folders)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                trailingIcon = if (state.query.isEmpty()) null else ({
                    LavaIconButton(onClick = { state.query = "" }, contentDescription = stringResource(R.string.home_close_search)) {
                        Icon(Icons.Default.Close, contentDescription = null)
                    }
                }),
                modifier = Modifier.weight(1f).testTag("folder-picker-search"),
            )
            if (onCreateFolder != null) LavaIconButton(
                onClick = ::startAdding,
                enabled = enabled && !creating && (selectedNode == null || selectedNode.depth + 1 < MAX_FOLDER_DEPTH),
                contentDescription = stringResource(R.string.home_new_folder),
                modifier = Modifier.testTag("folder-picker-new"),
            ) { Icon(Icons.Default.CreateNewFolder, contentDescription = null) }
        }
        LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp).testTag("folder-picker-list")) {
            if (searching && shown.isEmpty()) item(key = "empty") { Text(stringResource(R.string.home_library_search_empty_title), Modifier.padding(16.dp)) }
            items(keys, key = { it }) { key ->
                val node = nodes[key]
                when {
                    key == NEW_KEY -> NewFolderRow(
                        name = state.newName.orEmpty(),
                        onNameChange = { state.newName = it; createError = null },
                        start = if (selectedNode == null) folderTreeRowStart(0) else folderTreeRowStart(selectedNode.depth + 1),
                        error = createError,
                        enabled = enabled && !creating,
                        onAdd = { onCreateFolder?.let(::add) },
                        onCancel = ::stopAdding,
                    )
                    node == null -> FolderPlaceRow(
                        name = stringResource(R.string.home_folder),
                        icon = Icons.Default.Home,
                        iconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        selected = state.selected == FolderPlace(null),
                        current = current == FolderPlace(null),
                        allowed = allowed(FolderPlace(null)),
                        enabled = enabled,
                        onSelect = { select(FolderPlace(null)) },
                        modifier = Modifier.testTag("folder-picker-root"),
                    )
                    else -> {
                        val place = FolderPlace(node.folder.id)
                        val expanded = node.folder.id in state.expandedIds
                        FolderPlaceRow(
                            name = node.folder.name,
                            icon = folderIconOption(node.folder.iconName).icon,
                            iconColor = folderIconColor(node.folder.iconColor),
                            selected = state.selected == place,
                            current = current == place,
                            allowed = allowed(place),
                            enabled = enabled,
                            onSelect = {
                                select(place)
                                if (node.hasChildren) state.expandedIds += place.folderId!!
                            },
                            depth = if (searching) 0 else node.depth,
                            path = if (searching) node.parentPath(hierarchy) ?: stringResource(R.string.home_folder) else null,
                            // Results are a flat list: there is nothing below them to show.
                            expandButton = if (searching || !node.hasChildren) null else ({ color ->
                                FolderExpandButton(node.folder.name, expanded, color, {
                                    state.expandedIds = if (expanded) state.expandedIds - node.folder.id else state.expandedIds + node.folder.id
                                }, Modifier.testTag("folder-picker-toggle:${node.folder.id}"))
                            }),
                            modifier = Modifier.testTag("folder-picker-folder:${node.folder.id}"),
                        )
                    }
                }
            }
        }
    }
}

private fun FolderHierarchyNode.parentPath(hierarchy: FolderHierarchy): String? =
    hierarchy.ancestors(folder.id).joinToString(" / ") { it.name }.ifEmpty { null }

@Composable
private fun FolderPlaceRow(
    name: String,
    icon: ImageVector,
    iconColor: Color,
    selected: Boolean,
    current: Boolean,
    allowed: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    depth: Int = 0,
    path: String? = null,
    expandButton: (@Composable (Color) -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (selected) selectedFolderRowColor(iconColor, colors.surface) else Color.Transparent, MaterialTheme.shapes.large)
            .folderTreeGuides(depth, colors.outlineVariant)
            .clip(MaterialTheme.shapes.large)
            .lavaFocusIndicator()
            .then(modifier)
            .selectable(selected, enabled = enabled && allowed, role = Role.RadioButton, onClick = onSelect)
            .heightIn(min = 48.dp)
            .padding(start = folderTreeRowStart(depth)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            // Not the button beside it: what is below can still be looked at.
            Modifier.weight(1f).alpha(if (allowed) 1f else 0.38f).padding(end = if (expandButton == null) 12.dp else 0.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(icon, contentDescription = null, tint = iconColor, modifier = Modifier.size(22.dp))
            Column(Modifier.weight(1f)) {
                Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val note = listOfNotNull(path, stringResource(R.string.home_current_place).takeIf { current })
                if (note.isNotEmpty()) Text(
                    note.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        expandButton?.invoke(if (selected) colors.onSurface else colors.onSurfaceVariant)
    }
}

@Composable
private fun NewFolderRow(
    name: String,
    onNameChange: (String) -> Unit,
    start: Dp,
    error: String?,
    enabled: Boolean,
    onAdd: () -> Unit,
    onCancel: () -> Unit,
) {
    val valid = name.trim().isValidFolderName()
    Row(Modifier.fillMaxWidth().padding(start = start, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = name,
            onValueChange = onNameChange,
            singleLine = true,
            label = { Text(stringResource(R.string.home_folder_name)) },
            isError = error != null || (name.isNotBlank() && !valid),
            supportingText = error?.let { { Text(it) } },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onAdd() }),
            modifier = Modifier.weight(1f).focusRequester(rememberInitialFocus()).testTag("folder-picker-new-name"),
        )
        LavaIconButton(onClick = onAdd, enabled = enabled && valid, contentDescription = stringResource(R.string.home_create), modifier = Modifier.testTag("folder-picker-new-add")) {
            Icon(Icons.Default.Check, contentDescription = null)
        }
        LavaIconButton(onClick = onCancel, enabled = enabled, contentDescription = stringResource(R.string.common_cancel)) {
            Icon(Icons.Default.Close, contentDescription = null)
        }
    }
}

/** Asks for a place, starting at the [current] one. */
@Composable
internal fun FolderPickerDialog(
    folders: List<FolderEntity>,
    actions: List<FolderPickerAction>,
    onDismiss: () -> Unit,
    onCreateFolder: CreateFolder?,
    title: String = stringResource(R.string.home_select_target_folder),
    current: FolderPlace? = null,
    allowed: (FolderPlace) -> Boolean = { true },
    busy: Boolean = false,
    error: String? = null,
) {
    val state = rememberFolderPickerState(folders, current)
    val hierarchy = remember(folders) { FolderHierarchy(folders) }
    val chosen = state.selected?.takeIf { hierarchy.isActiveLocation(it.folderId) }
    NoteBrowserDialog(
        title = title,
        onDismiss = onDismiss,
        busy = busy,
        actions = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                LavaButton(onClick = onDismiss, enabled = !busy, style = LavaButtonStyle.Text) { Text(stringResource(R.string.common_cancel)) }
                actions.forEachIndexed { index, action ->
                    LavaButton(
                        onClick = { chosen?.let { action.onChosen(it.folderId) } },
                        // A name that is still being typed would be lost.
                        enabled = !busy && state.newName == null && chosen != null && allowed(chosen) && action.enabledFor(chosen),
                        style = if (index == actions.lastIndex) LavaButtonStyle.Filled else LavaButtonStyle.Tonal,
                        modifier = Modifier.testTag("folder-picker-action:${action.id}"),
                    ) { Text(action.label) }
                }
            }
        },
    ) {
        FolderPicker(folders, state, Modifier.weight(1f), current, allowed, enabled = !busy, onCreateFolder = onCreateFolder)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        // The row can be scrolled away.
        chosen?.folderId?.let { id ->
            Text(
                (hierarchy.ancestors(id) + listOfNotNull(hierarchy.folder(id))).joinToString(" / ") { it.name },
                style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
