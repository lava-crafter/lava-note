// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.unit.toSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.LibraryContentMode
import com.lavacrafter.notes.folderIconColor
import com.lavacrafter.notes.folderIconOption
import com.lavacrafter.notes.ui.design.LocalLavaMotion
import com.lavacrafter.notes.folderMenuHeader
import com.lavacrafter.notes.ui.design.component.LavaContextMenuState
import com.lavacrafter.notes.ui.design.component.longPressMenuOrDrag
import com.lavacrafter.notes.ui.design.component.LavaContextActions
import com.lavacrafter.notes.ui.design.component.LavaMenuHeader
import com.lavacrafter.notes.ui.design.component.LavaEmptyState
import com.lavacrafter.notes.ui.design.component.lavaFocusIndicator
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Phones keep two columns from 320dp on. */
internal fun resolveLibraryGridMinCellWidth(maxWidth: Dp): Dp = if (maxWidth < 600.dp) 136.dp else 180.dp

internal data class LibraryGridCellLayout(
    val columns: Int,
    val cellWidth: Dp,
)

/**
 * Mirrors the width that an adaptive grid gives each item after its horizontal content padding.
 * Full-span content receives an already-padded width, so it passes zero [horizontalContentPadding]
 * and avoids subtracting the grid padding a second time.
 */
internal fun resolveLibraryGridCellLayout(
    availableWidth: Dp,
    minCellWidth: Dp,
    horizontalContentPadding: Dp = 16.dp,
    cellSpacing: Dp = 12.dp,
): LibraryGridCellLayout {
    val contentWidth = (availableWidth - horizontalContentPadding * 2).coerceAtLeast(0.dp)
    val columns = ((contentWidth + cellSpacing) / (minCellWidth + cellSpacing))
        .toInt()
        .coerceAtLeast(1)
    return LibraryGridCellLayout(
        columns = columns,
        cellWidth = (contentWidth - cellSpacing * (columns - 1)) / columns,
    )
}

/** Subfolders above the notes: two rows of them, the last place telling how many more there are. */
internal fun shownFolderCount(folderCount: Int, columns: Int, showAll: Boolean): Int =
    if (showAll || folderCount <= columns * 2) folderCount else columns * 2 - 1

/** The proportions of the sheet a note is shown as; extreme pages are cut to a shape that can be seen. */
internal fun libraryPageRatio(width: Float?, height: Float?): Float {
    if (width == null || height == null || !(width > 0f) || !(height > 0f)) return A4_RATIO
    return (width / height).coerceIn(0.3f, 3f)
}

/** The notes that share the first rows of the grid with the large first one, itself included; 0 when there is no room for a large one. */
internal fun largeRowsNoteCount(noteCount: Int, columns: Int): Int =
    if (columns < 3) 0 else minOf(noteCount, 1 + LARGE_NOTE_ROWS * (columns - LARGE_NOTE_COLUMNS))

/** For the pictures of what is in Trash; its text stays as readable as elsewhere. */
private const val DELETED_ALPHA = 0.5f
/** A lower window, as a phone in landscape, would show little but a part of the large note. */
private val LeastWindowHeightForLargeNote = 480.dp
private const val LARGE_NOTE_COLUMNS = 2
private const val LARGE_NOTE_ROWS = 2
private const val A4_RATIO = 210f / 297f
private const val PREVIEW_FRAME_RATIO = 3f / 4f
private val ContentPadding = 16.dp
private val CellSpacing = 12.dp

/**
 * The entries of one place in the library. [header] scrolls with them. A new [location] starts at the top,
 * and so do the results of a new [query].
 */
@Composable
internal fun LibraryContent(
    mode: LibraryContentMode,
    entries: List<LibraryEntryUiModel>,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    isSearchResult: Boolean = false,
    emptyActionLabel: String? = null,
    onEmptyAction: (() -> Unit)? = null,
    location: Any? = null,
    query: String = "",
    onScrolledChange: (Boolean) -> Unit = {},
    /** Room after the last entry for what floats over the bottom. */
    bottomInset: Dp = 0.dp,
    /** With it the entries that [dragItem] gives something for can be dragged, and folders can be dropped on. */
    drag: LibraryDragState? = null,
    dragItem: (LibraryEntryUiModel) -> LibraryDragItem? = { null },
    /** Shows the first note of the grid as large as two rows of two, where there are three columns or more and the window is not low. */
    largeFirstNote: Boolean = false,
    /** The id of a note to bring into view; [onScrolledTo] is called once it is. */
    scrollTo: String? = null,
    onScrolledTo: () -> Unit = {},
    header: (@Composable () -> Unit)? = null,
) {
    if (entries.isEmpty()) {
        LaunchedEffect(Unit) { onScrolledChange(false) }
        if (loading) {
            Box(modifier)
            return
        }
        Column(modifier) {
            header?.invoke()
            LavaEmptyState(
                title = stringResource(
                    if (isSearchResult) R.string.home_library_search_empty_title else R.string.home_library_empty_title,
                ),
                description = stringResource(
                    if (isSearchResult) R.string.home_library_search_empty_description else R.string.home_library_empty_description,
                ),
                actionLabel = emptyActionLabel,
                onAction = onEmptyAction,
            )
        }
        return
    }
    val folders = entries.filter { it.kind == LibraryEntryKind.FOLDER }
    val (importing, notes) = entries.filter { it.kind == LibraryEntryKind.NOTE }.partition { it.importing }
    val motion = LocalLavaMotion.current
    BoxWithConstraints(modifier = modifier) {
        val columns = resolveLibraryGridCellLayout(maxWidth, resolveLibraryGridMinCellWidth(maxWidth), ContentPadding, CellSpacing).columns
        AnimatedContent(
            targetState = mode,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                fadeIn(motion.defaultEffects()) togetherWith fadeOut(motion.fastEffects())
            },
            label = "libraryContentMode",
        ) { currentMode ->
            key(location) {
                LibraryEntries(currentMode, folders, importing, notes, columns, query, header, onScrolledChange.takeIf { currentMode == mode }, bottomInset, drag, dragItem, largeFirstNote, scrollTo.takeIf { currentMode == mode }, onScrolledTo)
            }
        }
    }
}

/** Not that of the note it becomes: the grid would follow the card to the note's place in the list. */
private fun importKey(entry: LibraryEntryUiModel) = "importing:${entry.id}"

/** Calls [onChange] when [place] is another one than before, also before the screen was restored; never while it is not [known]. */
@Composable
internal fun OnPlaceChange(place: Pair<Long?, Long?>, known: Boolean, onChange: () -> Unit) {
    var last by rememberSaveable { mutableStateOf(place) }
    LaunchedEffect(place, known) {
        if (!known) return@LaunchedEffect
        if (last != place) onChange()
        last = place
    }
}

@Composable
private fun LibraryEntries(
    mode: LibraryContentMode,
    folders: List<LibraryEntryUiModel>,
    /** They come before the notes, whatever the order of those. */
    importing: List<LibraryEntryUiModel>,
    notes: List<LibraryEntryUiModel>,
    columns: Int,
    query: String,
    header: (@Composable () -> Unit)?,
    onScrolledChange: ((Boolean) -> Unit)?,
    bottomInset: Dp,
    drag: LibraryDragState?,
    dragItem: (LibraryEntryUiModel) -> LibraryDragItem?,
    largeFirstNote: Boolean,
    scrollTo: String?,
    onScrolledTo: () -> Unit,
) {
    var showAllFolders by rememberSaveable { mutableStateOf(false) }
    // The button of a deleted folder would leave its name no room in a single column.
    val folderSpan = if (folders.any { it.deleted }) minOf(2, columns) else 1
    val shownFolders = shownFolderCount(folders.size, columns / folderSpan, showAllFolders)
    val state = rememberLazyGridState()
    var shownQuery by rememberSaveable { mutableStateOf(query) }
    LaunchedEffect(query) {
        if (shownQuery != query) state.scrollToItem(0)
        shownQuery = query
    }
    // The grid keeps its first entry in place when others come before it; a list at its top stays there instead.
    val firstKey = if (header != null) "header" else (folders.firstOrNull() ?: importing.firstOrNull() ?: notes.firstOrNull())?.id
    val shownFirstKey = remember { arrayOf(firstKey) }
    SideEffect {
        if (shownFirstKey[0] != firstKey && state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0) {
            state.requestScrollToItem(0)
        }
        shownFirstKey[0] = firstKey
    }
    // One item of the grid, whose items cannot take more than one row.
    val lowWindow = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } < LeastWindowHeightForLargeNote
    val inLargeRows = if (largeFirstNote && !lowWindow && mode == LibraryContentMode.GRID) largeRowsNoteCount(notes.size, columns) else 0
    val target = if (scrollTo == null) -1 else notes.indexOfFirst { it.id == scrollTo }
    LaunchedEffect(scrollTo, target >= 0) {
        if (target < 0) return@LaunchedEffect
        // What comes before the notes in the grid below.
        val before = listOf(header != null, shownFolders < folders.size, folders.isNotEmpty() && importing.size + notes.size > 0).count { it } + shownFolders + importing.size
        state.scrollToItem(before + if (inLargeRows == 0) target else (target - inLargeRows + 1).coerceAtLeast(0))
        onScrolledTo()
    }
    if (onScrolledChange != null) ReportScrolled(state, onScrolledChange)
    val wholeRow: LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }
    // The menus are opened from here, where the long press is told from a drag.
    val menus = remember { HashMap<String, LavaContextMenuState>() }
    fun menuOf(entry: LibraryEntryUiModel) = if (drag == null) null else menus.getOrPut(entry.id) { LavaContextMenuState() }
    var pressed by remember { mutableStateOf<LibraryEntryUiModel?>(null) }
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    fun inRoot(position: Offset) = coordinates?.takeIf { it.isAttached }?.localToRoot(position) ?: position
    val startPadding = with(LocalDensity.current) { ContentPadding.toPx() }
    fun entryAt(position: Offset): LibraryEntryUiModel? {
        val layout = state.layoutInfo
        // The grid leaves its own padding out of the places of its items.
        val at = Offset(position.x - startPadding, position.y + layout.viewportStartOffset)
        val key = layout.visibleItemsInfo.firstOrNull { Rect(it.offset.toOffset(), it.size.toSize()).contains(at) }?.key ?: return null
        return folders.firstOrNull { it.id == key } ?: notes.firstOrNull { it.id == key }
    }
    ScrollAtEdgesWhileDragging(drag, state, inPane = false) { coordinates?.takeIf { it.isAttached }?.boundsInRoot() ?: Rect.Zero }
    val dragModifier = if (drag == null) Modifier else Modifier.onGloballyPositioned { coordinates = it }.longPressMenuOrDrag(
        canPress = { !state.isScrollInProgress },
        onLongPress = { position ->
            pressed = entryAt(position)?.takeIf { it.contextActions.isNotEmpty() }
            pressed != null
        },
        // While notes are selected there is no menu, and a slow tap is a tap.
        onMenu = { pressed?.let { if (it.selected == null) menuOf(it)?.open = true else it.onOpen() } },
        onDragStart = { position -> pressed?.let(dragItem)?.let { drag.start(it, inRoot(position), paneOnly = false) } },
        onDrag = { drag.move(inRoot(it)) },
        onDragEnd = drag::end,
        onDragCancel = drag::cancel,
    )
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        state = state,
        contentPadding = PaddingValues(start = ContentPadding, top = ContentPadding, end = ContentPadding, bottom = ContentPadding + bottomInset),
        horizontalArrangement = Arrangement.spacedBy(CellSpacing),
        verticalArrangement = Arrangement.spacedBy(if (mode == LibraryContentMode.GRID) CellSpacing else 4.dp),
        modifier = Modifier.fillMaxSize().then(dragModifier),
    ) {
        header?.let { item(key = "header", span = wholeRow) { Box(Modifier.outsidePadding(ContentPadding)) { it() } } }
        items(folders.take(shownFolders), key = LibraryEntryUiModel::id, span = { GridItemSpan(folderSpan) }) { entry -> LibraryFolderTile(entry, menuOf(entry), drag) }
        if (shownFolders < folders.size) item(key = "more-folders", span = { GridItemSpan(folderSpan) }) {
            MoreFoldersTile(folders.size - shownFolders) { showAllFolders = true }
        }
        if (folders.isNotEmpty() && importing.size + notes.size > 0) item(key = "folders-end", span = wholeRow) { Spacer(Modifier.height(4.dp)) }
        if (mode == LibraryContentMode.GRID) {
            items(importing, key = ::importKey) { entry -> LibraryGridCard(entry, null) }
            if (inLargeRows > 0) item(key = "large-rows", span = wholeRow) { LargeFirstRows(notes.take(inLargeRows), columns, ::menuOf) }
            items(notes.drop(inLargeRows), key = LibraryEntryUiModel::id) { entry -> LibraryGridCard(entry, menuOf(entry)) }
        } else {
            items(importing, key = ::importKey, span = { wholeRow() }) { entry -> LibraryDetailsRow(entry, null) }
            items(notes, key = LibraryEntryUiModel::id, span = { wholeRow() }) { entry -> LibraryDetailsRow(entry, menuOf(entry)) }
        }
    }
}

/**
 * The first of [notes] in the place of two rows of two cards, and the others beside it, in the grid's columns. The
 * large card ends where the second row does; when that has no notes, it has the height its own page asks for.
 */
@Composable
private fun LargeFirstRows(notes: List<LibraryEntryUiModel>, columns: Int, menuOf: (LibraryEntryUiModel) -> LavaContextMenuState?) {
    val perRow = columns - LARGE_NOTE_COLUMNS
    val rowsFull = notes.size > 1 + perRow
    Layout(content = {
        notes.forEachIndexed { index, entry ->
            key(entry.id) { LibraryGridCard(entry, menuOf(entry), large = index == 0, fillHeight = index == 0 && rowsFull) }
        }
    }) { measurables, constraints ->
        val gap = CellSpacing.roundToPx()
        val forCells = constraints.maxWidth - gap * (columns - 1)
        // As the grid does: what is left of the division goes to the first columns.
        val widths = List(columns) { forCells / columns + if (it < forCells % columns) 1 else 0 }
        val starts = widths.runningFold(0) { start, width -> start + width + gap }
        val beside = measurables.drop(1).mapIndexed { index, card -> card.measure(Constraints.fixedWidth(widths[LARGE_NOTE_COLUMNS + index % perRow])) }
        val rows = beside.chunked(perRow)
        val rowHeights = rows.map { row -> row.maxOf { it.height } }
        val besideHeight = rowHeights.sum() + gap * (rows.size - 1).coerceAtLeast(0)
        val largeWidth = starts[LARGE_NOTE_COLUMNS] - gap
        val large = measurables.first().measure(if (rowsFull) Constraints.fixed(largeWidth, besideHeight) else Constraints.fixedWidth(largeWidth))
        layout(constraints.maxWidth, maxOf(large.height, besideHeight)) {
            large.placeRelative(0, 0)
            var top = 0
            rows.forEachIndexed { row, cards ->
                cards.forEachIndexed { index, card -> card.placeRelative(starts[LARGE_NOTE_COLUMNS + index], top) }
                top += rowHeights[row] + gap
            }
        }
    }
}

/** Scrolled only counts from a distance, and until the very top: the title bar's change of height must not undo itself. */
@Composable
private fun ReportScrolled(state: LazyGridState, onScrolledChange: (Boolean) -> Unit) {
    val report by rememberUpdatedState(onScrolledChange)
    val threshold = with(LocalDensity.current) { 24.dp.toPx() }
    LaunchedEffect(state, threshold) {
        var scrolled = false
        snapshotFlow { state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset }.collect { (index, offset) ->
            scrolled = index > 0 || offset > if (scrolled) 0f else threshold
            report(scrolled)
        }
    }
}

/** Lets a row that scrolls sideways reach the edges in spite of the grid's padding. */
private fun Modifier.outsidePadding(padding: Dp): Modifier = layout { measurable, constraints ->
    val extra = padding.roundToPx()
    val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = constraints.maxWidth + extra * 2))
    layout(constraints.maxWidth, placeable.height) { placeable.placeRelative(-extra, 0) }
}

@Composable
private fun LibraryFolderTile(entry: LibraryEntryUiModel, menuState: LavaContextMenuState?, drag: LibraryDragState?) {
    val folder = requireNotNull(entry.folder) { "Folder entries must include their folder data." }
    LavaContextActions(
        actions = entry.contextActions,
        overflowContentDescription = stringResource(R.string.home_entry_actions_for, entry.title),
        menuHeader = entryMenuHeader(entry),
        menuState = menuState,
        onClick = entry.onOpen,
        // A tap goes into a deleted folder, so its actions need a button of their own.
        showOverflow = entry.deleted,
        modifier = Modifier
            .fillMaxWidth()
            .libraryDropTarget(drag, LibraryDropTarget.Folder(folder.id), inPane = false)
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .testTag("library-entry:${entry.id}"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val icon = folderIconOption(folder.iconName)
            Icon(
                imageVector = icon.icon,
                contentDescription = null,
                tint = folderIconColor(folder.iconColor),
                modifier = Modifier.size(24.dp).alpha(if (entry.deleted) DELETED_ALPHA else 1f).testTag("library-folder-icon:${folder.id}:${icon.name}"),
            )
            Column(Modifier.padding(start = 10.dp)) {
                Text(
                    entry.title,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("library-folder-title:${entry.id}"),
                )
                EntryDetails(entry, Modifier)
                EntryPath(entry, Modifier)
            }
        }
    }
}

private fun entryMenuHeader(entry: LibraryEntryUiModel): LavaMenuHeader = entry.folder?.let(::folderMenuHeader)
    ?: LavaMenuHeader(entry.title) { NoteSheet(entry, Modifier.size(width = 36.dp, height = 48.dp), Alignment.Center) }

@Composable
private fun MoreFoldersTile(count: Int, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .lavaFocusIndicator()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .testTag("library-more-folders"),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            pluralStringResource(R.plurals.home_more_folders, count, count),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun LibraryGridCard(
    entry: LibraryEntryUiModel,
    menuState: LavaContextMenuState?,
    large: Boolean = false,
    /** The height comes from outside, and the page takes what the title leaves of it. */
    fillHeight: Boolean = false,
) {
    LavaContextActions(
        actions = if (entry.selected == null) entry.contextActions else emptyList(),
        overflowContentDescription = stringResource(R.string.home_entry_actions_for, entry.title),
        menuHeader = entryMenuHeader(entry),
        menuState = menuState,
        onClick = entry.onOpen.takeUnless { entry.importing },
        showOverflow = false,
        openOnClick = entry.deleted,
        modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
            .testTag("library-entry:${entry.id}").semantics { entry.selected?.let { selected = it } },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(if (fillHeight) Modifier.weight(1f) else Modifier) {
                NoteSheet(
                    entry,
                    Modifier.fillMaxWidth().then(if (fillHeight) Modifier.fillMaxHeight() else Modifier.aspectRatio(PREVIEW_FRAME_RATIO)).testTag("library-note-preview:${entry.id}"),
                    Alignment.BottomCenter,
                )
                if (entry.selected != null) androidx.compose.material3.Surface(
                    modifier = Modifier.align(Alignment.TopStart).padding(4.dp), shape = MaterialTheme.shapes.small,
                ) { LibrarySelectionCheckbox(entry) }
            }
            Text(
                entry.title,
                style = if (large) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(start = 4.dp, top = 8.dp, end = 4.dp)
                    .testTag("library-grid-title:${entry.id}"),
            )
            EntryDetails(entry, Modifier.padding(horizontal = 4.dp))
            EntryPath(entry, Modifier.padding(horizontal = 4.dp))
            Spacer(Modifier.height(4.dp))
        }
    }
}

/**
 * The note's first page as a sheet of its own proportions inside [modifier]'s frame. Without a preview it
 * is a sheet with an icon: the page can be empty, but also one whose preview could not be made or read.
 */
@Composable
private fun NoteSheet(entry: LibraryEntryUiModel, modifier: Modifier, alignment: Alignment) {
    val note = entry.note
    val previewPath = note?.previewPath
    val previewRevision = note?.previewRevision
    // With whether it was looked for, so that the icon does not flash before the picture.
    val preview = produceState(
        previewPath?.let { NotePreviewCache.get(it, previewRevision) }.let { it to (it != null || previewPath == null) },
        previewPath, previewRevision,
    ) {
        value = previewPath?.let { path -> withContext(Dispatchers.IO) { NotePreviewCache.load(path, previewRevision) } } to true
    }
    val (image, lookedFor) = preview.value
    val ratio = if (image != null) libraryPageRatio(image.width.toFloat(), image.height.toFloat())
    else libraryPageRatio(note?.canvasWidth, note?.canvasPageHeight)
    Box(modifier = modifier.alpha(if (entry.deleted) DELETED_ALPHA else 1f), contentAlignment = alignment) {
        Box(
            Modifier
                .aspectRatio(ratio, matchHeightConstraintsFirst = ratio < PREVIEW_FRAME_RATIO)
                .clip(MaterialTheme.shapes.extraSmall)
                .background(Color.White)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.extraSmall)
                .testTag("library-note-sheet:${entry.id}"),
            contentAlignment = Alignment.Center,
        ) {
            if (entry.importing) CircularProgressIndicator(Modifier.fillMaxWidth(0.4f).aspectRatio(1f).testTag("library-note-importing:${entry.id}"))
            else if (image != null) androidx.compose.foundation.Image(
                bitmap = image.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            ) else if (lookedFor) Icon(
                Icons.Default.Description,
                contentDescription = null,
                // The sheet is white in the dark theme too.
                tint = Color.Black.copy(alpha = 0.38f),
                modifier = Modifier.fillMaxWidth(0.4f).aspectRatio(1f).testTag("library-note-no-preview:${entry.id}"),
            )
        }
    }
}

@Composable
private fun LibraryDetailsRow(entry: LibraryEntryUiModel, menuState: LavaContextMenuState?) {
    LavaContextActions(
        actions = if (entry.selected == null) entry.contextActions else emptyList(),
        overflowContentDescription = stringResource(R.string.home_entry_actions_for, entry.title),
        menuHeader = entryMenuHeader(entry),
        menuState = menuState,
        onClick = entry.onOpen.takeUnless { entry.importing },
        showOverflow = false,
        openOnClick = entry.deleted,
        modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
            .testTag("library-entry:${entry.id}").semantics { entry.selected?.let { selected = it } },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LibrarySelectionCheckbox(entry)
            NoteSheet(entry, Modifier.size(width = 45.dp, height = 60.dp).testTag("library-details-icon:${entry.id}"), Alignment.Center)
            Column(modifier = Modifier.weight(1f).padding(start = 16.dp)) {
                Text(
                    entry.title,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("library-details-title:${entry.id}"),
                )
                EntryDetails(entry, Modifier.testTag("library-details-date:${entry.id}"))
                EntryPath(entry, Modifier)
            }
        }
    }
}

/** The date, and the folder where that is not the one shown; in Trash the days that are left. */
@Composable
private fun EntryDetails(entry: LibraryEntryUiModel, modifier: Modifier) {
    val date = entry.createdAt?.let { remember(it) { DateFormat.getDateInstance().format(Date(it)) } }
    val details = listOfNotNull(date, entry.secondaryInfo?.takeIf(String::isNotBlank))
    if (details.isEmpty()) return
    Text(
        details.joinToString(stringResource(R.string.home_details_separator)),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/** A long path shows its end, the folders nearest to the entry. */
@Composable
private fun EntryPath(entry: LibraryEntryUiModel, modifier: Modifier) {
    Text(
        entry.path ?: return,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.StartEllipsis,
        modifier = modifier.testTag("library-entry-path:${entry.id}"),
    )
}

@Composable
private fun LibrarySelectionCheckbox(entry: LibraryEntryUiModel) {
    entry.selected?.let { checked ->
        Checkbox(checked = checked, onCheckedChange = { entry.onOpen() }, enabled = entry.selectionEnabled,
            modifier = Modifier.testTag("library-select:${entry.id}"))
    }
}
