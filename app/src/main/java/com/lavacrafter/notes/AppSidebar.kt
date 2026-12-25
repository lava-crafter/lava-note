// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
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
import androidx.compose.foundation.lazy.LazyListState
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
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.clickable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.lavacrafter.notes.ui.design.component.clickableWithHeldKey
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.library.HOME_FOLDER_ID
import com.lavacrafter.notes.library.TRASH_FOLDER_ID
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import com.lavacrafter.notes.ui.design.component.LavaMenu
import com.lavacrafter.notes.ui.design.component.LavaMenuHeader
import com.lavacrafter.notes.ui.design.component.opensContextMenu
import com.lavacrafter.notes.library.ui.LibraryDragItem
import com.lavacrafter.notes.library.ui.LibraryDragState
import com.lavacrafter.notes.library.ui.LibraryDropTarget
import com.lavacrafter.notes.library.ui.ScrollAtEdgesWhileDragging
import com.lavacrafter.notes.library.ui.libraryDropTarget
import com.lavacrafter.notes.ui.design.component.longPressMenuOrDrag
import kotlinx.coroutines.delay
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.lavaFocusIndicator

/** The places of the home library above the folder tree: Home, and All Notes when [showAllNotes] is set. */
@Composable
private fun LibraryPlacesTop(
    selectedFolderId: Long?,
    showAllNotes: Boolean,
    onFolderSelected: (Long?) -> Unit,
    drag: LibraryDragState?,
) {
    LibraryPlaceItem(
        label = stringResource(R.string.home_folder),
        icon = Icons.Default.Home,
        selected = selectedFolderId == HOME_FOLDER_ID,
        onClick = { onFolderSelected(HOME_FOLDER_ID) },
        modifier = Modifier.libraryDropTarget(drag, LibraryDropTarget.Folder(null), inPane = true).automationTag(AutomationTags.homeFolder),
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
private fun LibraryTrashItem(selectedFolderId: Long?, onFolderSelected: (Long?) -> Unit, drag: LibraryDragState?) {
    LibraryPlaceItem(
        label = stringResource(R.string.home_trash),
        icon = Icons.Default.Delete,
        selected = selectedFolderId == TRASH_FOLDER_ID,
        onClick = { onFolderSelected(TRASH_FOLDER_ID) },
        modifier = Modifier.libraryDropTarget(drag, LibraryDropTarget.Trash, inPane = true).testTag("home-scope-trash"),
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
private const val FOLDER_HOVER_EXPAND_MILLIS = 600L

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
    actions: List<LavaContextAction> = emptyList(),
    menuOpen: Boolean = false,
    onMenuOpenChange: (Boolean) -> Unit = {},
    drag: LibraryDragState? = null,
    selectedGuideLevels: Int = 0,
    selectedGuideColor: Color = Color.Unspecified,
) {
    val optionsLabel = stringResource(R.string.home_folder_options_for, node.folder.name)
    val colors = MaterialTheme.colorScheme
    val folderColor = folderIconColor(node.folder.iconColor)
    val contentColor = if (selected) colors.onSurface else colors.onSurfaceVariant
    val rowBackground = if (selected) selectedFolderRowColor(folderColor, colors.surfaceContainerLow) else Color.Transparent
    val guideColor = colors.outlineVariant
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .libraryDropTarget(drag, LibraryDropTarget.Folder(node.folder.id), inPane = true)
            .background(rowBackground, MaterialTheme.shapes.large)
            // Before the clip, whose corners would break the lines between two rows.
            .folderTreeGuides(node.depth, guideColor, selectedGuideLevels, selectedGuideColor)
            .clip(MaterialTheme.shapes.large)
            .automationTag(AutomationTags.folderItem(node.folder.id))
            .lavaFocusIndicator()
            .semantics {
                role = Role.Button
                this.selected = selected
            }
            .then(if (actions.isEmpty()) Modifier else Modifier.opensContextMenu { onMenuOpenChange(true) })
            // By touch the tree tells a long press from a drag.
            .semantics { if (actions.isNotEmpty()) onLongClick(optionsLabel) { onMenuOpenChange(true); true } }
            .clickableWithHeldKey(onClick, { onMenuOpenChange(true) }.takeIf { actions.isNotEmpty() })
            .heightIn(min = 48.dp)
            .padding(start = folderTreeRowStart(node.depth)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            Icon(
                folderIconOption(node.folder.iconName).icon,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = folderColor,
            )
            LavaMenu(
                expanded = menuOpen,
                onDismissRequest = { onMenuOpenChange(false) },
                actions = actions,
                header = folderMenuHeader(node.folder),
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = node.folder.name,
            modifier = Modifier.weight(1f).padding(end = if (node.hasChildren) 0.dp else 12.dp),
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (node.hasChildren) {
            FolderExpandButton(node.folder.name, isExpanded, contentColor, onToggleExpanded)
        }
    }
}

/** The lines from the folders above a row at [depth] down through it. */
internal fun Modifier.folderTreeGuides(
    depth: Int,
    color: Color,
    selectedLevels: Int = 0,
    selectedColor: Color = Color.Unspecified,
): Modifier = drawBehind {
    repeat(folderTreeIndentLevels(depth)) { level ->
        val fromStart = folderTreeGuideX(level).toPx()
        val x = if (layoutDirection == LayoutDirection.Rtl) size.width - fromStart else fromStart
        drawLine(
            color = if (level < selectedLevels) selectedColor else color,
            start = Offset(x, 0f),
            end = Offset(x, size.height),
            strokeWidth = FolderTreeGuideStrokeWidth.toPx(),
        )
    }
}

internal fun folderTreeRowStart(depth: Int): Dp = FolderTreeRowPadding + FolderTreeIndent * folderTreeIndentLevels(depth)

@Composable
internal fun FolderExpandButton(folderName: String, expanded: Boolean, contentColor: Color, onClick: () -> Unit, modifier: Modifier = Modifier) {
    LavaIconButton(
        onClick = onClick,
        contentDescription = stringResource(if (expanded) R.string.home_collapse_folder else R.string.home_expand_folder, folderName),
        contentColor = contentColor,
        modifier = modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).lavaFocusIndicator(),
    ) {
        Icon(
            imageVector = if (expanded) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowRight,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
        )
    }
}

internal fun folderMenuHeader(folder: FolderEntity) = LavaMenuHeader(folder.name) {
    Icon(folderIconOption(folder.iconName).icon, contentDescription = null, tint = folderIconColor(folder.iconColor))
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

/** Where the folder tree is scrolled to, and for which open folder. Only the pane's effects use it, so it is no state. */
@Stable
internal class FolderTreePosition(val list: LazyListState) {
    private var folderId: Long? = null
    private var opening = 0
    var window = ""
    var listHasPlaces = false

    fun isFor(folderId: Long?, opening: Int) = folderId != null && this.folderId == folderId && this.opening == opening

    fun set(folderId: Long?, opening: Int, window: String) {
        this.folderId = folderId
        this.opening = opening
        this.window = window
    }

    fun forget() = set(null, 0, "")

    companion object {
        fun saver(list: LazyListState) = listSaver<FolderTreePosition, Any?>(
            save = { listOf(it.folderId, it.opening, it.window, it.listHasPlaces) },
            restore = {
                FolderTreePosition(list).apply {
                    set(it[0] as Long?, it[1] as Int, it[2] as String)
                    listHasPlaces = it[3] as Boolean
                }
            },
        )
    }
}

/** [foldersRead]: whether the expanded folders are; before that the list is short, and a restored place in it is lost. */
@Composable
internal fun rememberFolderTreePosition(foldersRead: Boolean): FolderTreePosition {
    val list = rememberLazyListState()
    val position = rememberSaveable(list, saver = FolderTreePosition.saver(list)) { FolderTreePosition(list) }
    SideEffect { if (!foldersRead) position.forget() }
    return position
}

/**
 * The home library's second level: Home (and All Notes if it is turned on), the folder tree, and
 * Trash. The same pane goes in the drawer, the floating card and the pane beside the library. In a
 * short window everything scrolls together, so the tree keeps some room.
 *
 * Choosing a folder opens it and lists its subfolders; choosing the open folder again only hides or
 * lists them, and does not call [onFolderSelected] unless it has none. A folder opened from anywhere is
 * scrolled into view, once for each [opening] and size of the window. A caller that takes the pane away and
 * brings it back keeps its [position]. [expandedFolderIds] is null until they are read.
 */
@Composable
internal fun FolderPane(
    folders: List<FolderEntity>,
    selectedFolderId: Long?,
    expandedFolderIds: Set<Long>?,
    onFolderExpandedChange: (Long, Boolean) -> Unit,
    onFolderSelected: (Long?) -> Unit,
    modifier: Modifier = Modifier,
    showAllNotes: Boolean = false,
    opening: Int = 0,
    position: FolderTreePosition = rememberFolderTreePosition(expandedFolderIds != null),
    /** What the menu of a folder offers. */
    folderActions: @Composable (FolderEntity) -> List<LavaContextAction> = { emptyList() },
    /** With it folders can be dragged, and dropped on like Home and Trash. */
    drag: LibraryDragState? = null,
    /** The pane lies over the content, so a drag from it stays in it. */
    coversContent: Boolean = false,
    /** A folder of the tree was dropped where it goes. */
    onDropped: () -> Unit = {},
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
        val listState = position.list
        val selectedIndex = folderTree.indexOfFirst { it.folder.id == selectedFolderId }
        val selectedGuideColor = folderTree.getOrNull(selectedIndex)?.let { folderIconColor(it.folder.iconColor) } ?: Color.Unspecified
        // Its place is only known once the expanded folders are, and those above it may still have to be expanded.
        val selectedItem by rememberUpdatedState(if (selectedIndex < 0 || expandedFolderIds == null) -1 else selectedIndex + if (isCompactHeight) 1 else 0)
        val foldersRead = expandedFolderIds != null
        // Not the size of the pane, which the keyboard and hidden system bars change too.
        val window = "${LocalWindowInfo.current.containerSize} ${LocalDensity.current.density} ${LocalDensity.current.fontScale}"
        // The list keeps its first row in place; at its top the places that a short pane puts there come first instead.
        SideEffect {
            if (isCompactHeight && !position.listHasPlaces && listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0) {
                listState.requestScrollToItem(0)
            }
            position.listHasPlaces = isCompactHeight
        }
        LaunchedEffect(selectedFolderId, opening, foldersRead, window, position) {
            if (position.isFor(selectedFolderId, opening)) {
                if (position.window == window) return@LaunchedEffect
                // Another window shows other rows. A folder above it that was collapsed since stays so.
                if (selectedItem < 0) {
                    position.window = window
                    return@LaunchedEffect
                }
            }
            snapshotFlow { selectedItem }.first { it >= 0 }
            // The layout seen before the next frame can be that of the rows, or of the pane, before this one.
            withFrameNanos { }
            val item = snapshotFlow { selectedItem }.first { it >= 0 }
            val layout = listState.layoutInfo
            val shown = layout.visibleItemsInfo.firstOrNull { it.index == item }
            try {
                if (shown == null) {
                    listState.animateScrollToItem(item)
                } else {
                    // A row cut off at an edge, which may just have been tapped, moves only as far as it has to.
                    val above = shown.offset - layout.viewportStartOffset
                    val below = shown.offset + shown.size - layout.viewportEndOffset
                    if (above < 0) listState.animateScrollBy(above.toFloat()) else if (below > 0) listState.animateScrollBy(below.toFloat())
                }
            } catch (_: CancellationException) {
                // The user's own scroll ends this one for good. A pane that goes away does not: it scrolls when it is back.
                currentCoroutineContext().ensureActive()
            }
            position.set(selectedFolderId, opening, window)
        }
        var menuFolderId by remember { mutableStateOf<Long?>(null) }
        var pressed by remember { mutableStateOf<FolderEntity?>(null) }
        var listCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
        fun inRoot(position: Offset) = listCoordinates?.takeIf { it.isAttached }?.localToRoot(position) ?: position
        fun nodeAt(position: Offset): SidebarFolderTreeNode? {
            val layout = listState.layoutInfo
            val y = position.y + layout.viewportStartOffset
            val key = layout.visibleItemsInfo.firstOrNull { y >= it.offset && y < it.offset + it.size }?.key
            return folderTree.firstOrNull { it.folder.id == key }
        }
        // The button that expands a folder, at the end of its row and with the row's own padding.
        val arrowWidth = with(LocalDensity.current) { 56.dp.toPx() }
        val rightToLeft = LocalLayoutDirection.current == LayoutDirection.Rtl
        ScrollAtEdgesWhileDragging(drag, listState, inPane = true) { listCoordinates?.takeIf { it.isAttached }?.boundsInRoot() ?: Rect.Zero }
        // Holding over a collapsed folder shows what is in it.
        val held = drag?.heldPaneFolder
        LaunchedEffect(held) {
            val node = folderTree.firstOrNull { it.folder.id == held } ?: return@LaunchedEffect
            if (!node.hasChildren || node.folder.id in expandedFolderIds.orEmpty()) return@LaunchedEffect
            delay(FOLDER_HOVER_EXPAND_MILLIS)
            onFolderExpandedChange(node.folder.id, true)
        }
        Column(modifier = Modifier.fillMaxSize()) {
            if (!isCompactHeight) {
                LibraryPlacesTop(selectedFolderId, showAllNotes, onFolderSelected, drag)
                Spacer(modifier = Modifier.height(8.dp))
            }
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .onGloballyPositioned { listCoordinates = it }
                    .longPressMenuOrDrag(
                        canPress = { position ->
                            val fromEnd = if (rightToLeft) position.x else (listCoordinates?.size?.width ?: 0) - position.x
                            !listState.isScrollInProgress && !(nodeAt(position)?.hasChildren == true && fromEnd < arrowWidth)
                        },
                        onLongPress = { position ->
                            pressed = nodeAt(position)?.folder
                            pressed != null
                        },
                        onMenu = { menuFolderId = pressed?.id },
                        onDragStart = { position -> pressed?.let { drag?.start(LibraryDragItem.Folder(it), inRoot(position), coversContent) } },
                        onDrag = { drag?.move(inRoot(it)) },
                        onDragEnd = { if (drag?.end() == true) onDropped() },
                        onDragCancel = { drag?.cancel() },
                    )
                    .automationTag(AutomationTags.homeFolderList),
            ) {
                if (isCompactHeight) {
                    item(key = "places") {
                        Column { LibraryPlacesTop(selectedFolderId, showAllNotes, onFolderSelected, drag) }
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
                        actions = folderActions(node.folder),
                        menuOpen = menuFolderId == id,
                        onMenuOpenChange = { menuFolderId = if (it) id else null },
                        drag = drag,
                        selectedGuideLevels = selectedGuideLevels(folderTree, index, selectedIndex),
                        selectedGuideColor = selectedGuideColor,
                    )
                }
                if (isCompactHeight) {
                    item(key = "trash") { LibraryTrashItem(selectedFolderId, onFolderSelected, drag) }
                }
            }
            if (!isCompactHeight) {
                Spacer(modifier = Modifier.height(8.dp))
                LibraryTrashItem(selectedFolderId, onFolderSelected, drag)
            }
        }
    }
}
