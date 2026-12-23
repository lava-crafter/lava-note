// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Note
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.library.HOME_FOLDER_ID
import com.lavacrafter.notes.library.TRASH_FOLDER_ID
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.lavaFocusIndicator

/** The places of the home library above the folder tree: Home, and All Notes when [showAllNotes] is set. */
@Composable
private fun LibraryPlacesTop(
    selectedFolderId: Long?,
    showAllNotes: Boolean,
    onFolderSelected: (Long?) -> Unit,
) {
    LibraryPlaceItem(
        label = stringResource(R.string.home_folder),
        icon = Icons.Default.Home,
        selected = selectedFolderId == HOME_FOLDER_ID,
        onClick = { onFolderSelected(HOME_FOLDER_ID) },
        modifier = Modifier.automationTag(AutomationTags.homeFolder),
    )
    // Also while it is what the library shows, so the pane always marks the current place.
    if (showAllNotes || selectedFolderId == null) LibraryPlaceItem(
        label = stringResource(R.string.home_all_notes),
        icon = Icons.AutoMirrored.Filled.Note,
        selected = selectedFolderId == null,
        onClick = { onFolderSelected(null) },
        modifier = Modifier.automationTag(AutomationTags.homeAllNotes),
    )
}

@Composable
private fun LibraryTrashItem(selectedFolderId: Long?, onFolderSelected: (Long?) -> Unit) {
    LibraryPlaceItem(
        label = stringResource(R.string.home_trash),
        icon = Icons.Default.Delete,
        selected = selectedFolderId == TRASH_FOLDER_ID,
        onClick = { onFolderSelected(TRASH_FOLDER_ID) },
        modifier = Modifier.testTag("home-scope-trash"),
    )
}

@Composable
private fun LibraryPlaceItem(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    NavigationDrawerItem(
        label = { Text(label) },
        selected = selected,
        onClick = onClick,
        icon = { Icon(icon, contentDescription = null) },
        shape = MaterialTheme.shapes.extraLarge,
        modifier = modifier
            .padding(horizontal = 8.dp)
            .heightIn(min = 48.dp),
    )
}

private val CompactSidebarHeight = 480.dp

/** The open folder's row: its own colour, light enough for the name to stay readable on it. */
internal fun selectedFolderRowColor(folderColor: Color, paneColor: Color): Color =
    folderColor.copy(alpha = 0.18f).compositeOver(paneColor)

/**
 * One folder of the tree. The first [selectedGuideLevels] guide lines lead to the open folder and
 * take [selectedGuideColor].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FolderTreeRow(
    node: SidebarFolderTreeNode,
    isExpanded: Boolean,
    selected: Boolean,
    onToggleExpanded: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    selectedGuideLevels: Int = 0,
    selectedGuideColor: Color = Color.Unspecified,
) {
    val colors = MaterialTheme.colorScheme
    val folderColor = folderIconColor(node.folder.iconColor)
    val contentColor = if (selected) colors.onSurface else colors.onSurfaceVariant
    val rowBackground = if (selected) selectedFolderRowColor(folderColor, colors.surfaceContainerLow) else Color.Transparent
    val guideColor = colors.outlineVariant
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .background(rowBackground, MaterialTheme.shapes.large)
            // Before the clip, whose corners would break the lines between two rows.
            .drawBehind {
                repeat(folderTreeIndentLevels(node.depth)) { level ->
                    val fromStart = folderTreeGuideX(level).toPx()
                    val x = if (layoutDirection == LayoutDirection.Rtl) size.width - fromStart else fromStart
                    drawLine(
                        color = if (level < selectedGuideLevels) selectedGuideColor else guideColor,
                        start = Offset(x, 0f),
                        end = Offset(x, size.height),
                        strokeWidth = FolderTreeGuideStrokeWidth.toPx(),
                    )
                }
            }
            .clip(MaterialTheme.shapes.large)
            .automationTag(AutomationTags.folderItem(node.folder.id))
            .lavaFocusIndicator()
            .semantics {
                role = Role.Button
                this.selected = selected
            }
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
                onLongClickLabel = stringResource(R.string.home_folder_options_for, node.folder.name),
            )
            .heightIn(min = 48.dp)
            .padding(start = FolderTreeRowPadding + FolderTreeIndent * folderTreeIndentLevels(node.depth)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            folderIconOption(node.folder.iconName).icon,
            contentDescription = null,
            modifier = Modifier.size(22.dp),
            tint = folderColor,
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = node.folder.name,
            modifier = Modifier.weight(1f).padding(end = if (node.hasChildren) 0.dp else 12.dp),
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (node.hasChildren) {
            LavaIconButton(
                onClick = onToggleExpanded,
                contentDescription = stringResource(
                    if (isExpanded) R.string.home_collapse_folder else R.string.home_expand_folder,
                    node.folder.name,
                ),
                contentColor = contentColor,
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).lavaFocusIndicator(),
            ) {
                Icon(
                    imageVector = if (isExpanded) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowRight,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/** Deeper rows stop moving to the end, so that their names keep some room. */
internal fun folderTreeIndentLevels(depth: Int): Int {
    require(depth >= 0)
    return depth.coerceAtMost(MAX_FOLDER_TREE_INDENT_LEVELS)
}

/** Under the icon of the folder at [level], clear of the icon one level further in. */
internal fun folderTreeGuideX(level: Int): Dp = FolderTreeRowPadding + 5.dp + FolderTreeIndent * level

private const val MAX_FOLDER_TREE_INDENT_LEVELS = 5
private val FolderTreeRowPadding = 12.dp
private val FolderTreeIndent = 12.dp
private val FolderTreeGuideStrokeWidth = 1.dp

/**
 * The home library's second level: Home (and All Notes if it is turned on), the folder tree, and
 * Trash. The same pane goes in the drawer, the floating card and the pane beside the library. In a
 * short window everything scrolls together, so the tree keeps some room.
 *
 * Choosing a folder opens it and lists its subfolders; choosing the open folder again only hides or
 * lists them, and does not call [onFolderSelected] unless it has none. A folder opened from anywhere is
 * scrolled into view. [expandedFolderIds] is null until they are read.
 */
@Composable
internal fun FolderPane(
    folders: List<FolderEntity>,
    selectedFolderId: Long?,
    expandedFolderIds: Set<Long>?,
    onFolderExpandedChange: (Long, Boolean) -> Unit,
    onFolderSelected: (Long?) -> Unit,
    onFolderLongClick: (FolderEntity) -> Unit,
    modifier: Modifier = Modifier,
    showAllNotes: Boolean = false,
) {
    BoxWithConstraints(
        modifier = modifier
            .fillMaxHeight()
            .fillMaxWidth()
            // The pane's background goes behind the system bars, its items stay clear of them. The
            // drawer and the bottom bar consume what they already keep clear.
            .windowInsetsPadding(
                WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Vertical),
            )
            .padding(vertical = 16.dp),
    ) {
        val isCompactHeight = maxHeight < CompactSidebarHeight
        val folderTree = remember(folders, expandedFolderIds) { buildSidebarFolderTree(folders, expandedFolderIds.orEmpty()) }
        val selectedIndex = folderTree.indexOfFirst { it.folder.id == selectedFolderId }
        val selectedGuideColor = folderTree.getOrNull(selectedIndex)?.let { folderIconColor(it.folder.iconColor) } ?: Color.Unspecified
        val listState = rememberLazyListState()
        // Its place is only known once the expanded folders are, and those above it may still have to be expanded.
        val selectedItem by rememberUpdatedState(if (selectedIndex < 0 || expandedFolderIds == null) -1 else selectedIndex + if (isCompactHeight) 1 else 0)
        LaunchedEffect(selectedFolderId, listState) {
            val item = snapshotFlow { selectedItem }.first { it >= 0 }
            val layout = snapshotFlow { listState.layoutInfo }.first { it.totalItemsCount > item }
            val shown = layout.visibleItemsInfo.firstOrNull { it.index == item }
            val inView = shown != null && shown.offset >= layout.viewportStartOffset &&
                shown.offset + shown.size <= layout.viewportEndOffset
            if (!inView) listState.animateScrollToItem(item)
        }
        Column(modifier = Modifier.fillMaxSize()) {
            if (!isCompactHeight) {
                LibraryPlacesTop(selectedFolderId, showAllNotes, onFolderSelected)
                Spacer(modifier = Modifier.height(8.dp))
            }
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .automationTag(AutomationTags.homeFolderList),
            ) {
                if (isCompactHeight) {
                    item(key = "places") {
                        Column { LibraryPlacesTop(selectedFolderId, showAllNotes, onFolderSelected) }
                    }
                }
                itemsIndexed(folderTree, key = { _, node -> node.folder.id }) { index, node ->
                    val id = node.folder.id
                    val isExpanded = id in expandedFolderIds.orEmpty()
                    FolderTreeRow(
                        node = node,
                        isExpanded = isExpanded,
                        selected = index == selectedIndex,
                        onToggleExpanded = { onFolderExpandedChange(id, !isExpanded) },
                        onClick = {
                            if (index != selectedIndex) {
                                onFolderSelected(id)
                                if (node.hasChildren && !isExpanded) onFolderExpandedChange(id, true)
                            } else if (node.hasChildren) {
                                onFolderExpandedChange(id, !isExpanded)
                            } else {
                                onFolderSelected(id)
                            }
                        },
                        onLongClick = { onFolderLongClick(node.folder) },
                        selectedGuideLevels = selectedGuideLevels(folderTree, index, selectedIndex),
                        selectedGuideColor = selectedGuideColor,
                    )
                }
                if (isCompactHeight) {
                    item(key = "trash") { LibraryTrashItem(selectedFolderId, onFolderSelected) }
                }
            }
            if (!isCompactHeight) {
                Spacer(modifier = Modifier.height(8.dp))
                LibraryTrashItem(selectedFolderId, onFolderSelected)
            }
        }
    }
}
