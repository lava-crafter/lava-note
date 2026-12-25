// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.app.AppSettingsButton
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.LibraryContentMode
import com.lavacrafter.notes.data.LibrarySort
import com.lavacrafter.notes.folderIconColor
import com.lavacrafter.notes.folderIconOption
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.LavaMenuSection
import com.lavacrafter.notes.ui.design.component.LavaSelectableIconButton
import com.lavacrafter.notes.ui.design.component.LavaTooltip
import com.lavacrafter.notes.ui.design.component.RecordMenuAnchor
import kotlinx.coroutines.flow.collect

/** A place above the one the library shows. */
data class LibraryPathItem(val name: String, val onOpen: () -> Unit)

/** The narrowest title bar with room for the sort and view buttons beside a name. */
private val InlineActionsMinWidth = 600.dp
private val TitleBarHeight = 72.dp
private val CollapsedTitleBarHeight = 56.dp

/**
 * The library's only bar: the place it shows, below the [path] to it, and what can be done there.
 * [searching] turns the name into the search field, with the results in the content below. It gets lower
 * when [collapsed], once the content is scrolled.
 *
 * The field is typed in where it is. Material's app bar search keeps the keyboard away while it is
 * collapsed, and leaves typing to an expanded search bar that would cover the results.
 */
@Composable
fun LibraryTitleBar(
    title: String,
    queryState: TextFieldState,
    searching: Boolean,
    onSearchingChange: (Boolean) -> Unit,
    searchPlaceholder: String,
    onQueryChange: (String) -> Unit,
    mode: LibraryContentMode,
    onModeChange: (LibraryContentMode) -> Unit,
    sort: LibrarySort,
    /** Null where the order is fixed, as in Trash. */
    onSortChange: ((LibrarySort) -> Unit)?,
    modifier: Modifier = Modifier,
    path: List<LibraryPathItem> = emptyList(),
    /** The folder shown, for its icon and colour; null at the places that are not folders. */
    folder: FolderEntity? = null,
    collapsed: () -> Boolean = { false },
    /** Opens or hides the folder pane; null where there is none, as on recent. */
    onToggleSidebar: (() -> Unit)? = null,
    onSelectNotes: (() -> Unit)? = null,
    /** What can be done with [folder]. */
    folderActions: List<LavaContextAction> = emptyList(),
    /** Opens settings from the top end, where the bottom navigation bar has no room for it. */
    onOpenSettings: (() -> Unit)? = null,
) {
    val focusManager = LocalFocusManager.current
    LaunchedEffect(queryState) {
        snapshotFlow { queryState.text.toString() }.collect(onQueryChange)
    }
    // Read here, so that scrolling does not recompose the caller. Not animated: every step would lay out the
    // content below again, in the middle of the scroll that caused it.
    val isCollapsed = collapsed()
    val height = if (isCollapsed) CollapsedTitleBarHeight else TitleBarHeight
    Surface(modifier = modifier.fillMaxWidth().testTag("library-top-bar"), color = MaterialTheme.colorScheme.surface) {
        BoxWithConstraints(
            Modifier.windowInsetsPadding(
                WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top),
            ),
        ) {
            val inlineActions = maxWidth >= InlineActionsMinWidth
            // The narrowest phones need the width for the name.
            val showIcon = maxWidth >= 360.dp
            // Set by the tap that opens the search, so that a restored search does not open the keyboard.
            var focusSearch by remember { mutableStateOf(false) }
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = height)
                    .padding(start = if (onToggleSidebar == null) 16.dp else 4.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                onToggleSidebar?.let { toggle ->
                    TitleBarButton(Icons.Default.Menu, stringResource(R.string.home_toggle_sidebar), Modifier.automationTag(AutomationTags.homeToggleSidebar)) {
                        // The keyboard would stay over the lower folders.
                        focusManager.clearFocus()
                        toggle()
                    }
                }
                if (searching) {
                    LibrarySearchField(
                        queryState = queryState,
                        placeholder = searchPlaceholder,
                        requestFocus = focusSearch,
                        onFocusRequested = { focusSearch = false },
                        onClose = {
                            focusManager.clearFocus()
                            onSearchingChange(false)
                        },
                        modifier = Modifier.weight(1f).padding(vertical = 4.dp),
                    )
                } else {
                    LibraryTitle(title, path, folder.takeIf { showIcon }, isCollapsed, Modifier.weight(1f).padding(horizontal = 4.dp))
                    TitleBarButton(Icons.Default.Search, stringResource(R.string.home_search_library), Modifier.testTag("library-action-search")) {
                        focusSearch = true
                        onSearchingChange(true)
                    }
                }
                LibraryTitleActions(inlineActions, mode, onModeChange, sort, onSortChange, onSelectNotes, folder, folderActions)
                onOpenSettings?.let { AppSettingsButton(onClick = it) }
            }
        }
    }
}

@Composable
private fun LibraryTitle(title: String, path: List<LibraryPathItem>, folder: FolderEntity?, collapsed: Boolean, modifier: Modifier) {
    Column(modifier) {
        if (path.isNotEmpty() && !collapsed) {
            Row(
                // A long path shows its end, the folders nearest to this one.
                modifier = Modifier.horizontalScroll(rememberScrollState(), reverseScrolling = true).testTag("library-path"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                path.forEachIndexed { index, item ->
                    if (index > 0) PathText("/")
                    PathText(
                        item.name,
                        Modifier.clip(MaterialTheme.shapes.extraSmall).clickable(role = Role.Button, onClick = item.onOpen)
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp)) {
            folder?.let {
                Icon(
                    folderIconOption(it.iconName).icon,
                    contentDescription = null,
                    tint = folderIconColor(it.iconColor),
                    modifier = Modifier.padding(end = 8.dp).size(24.dp),
                )
            }
            Text(
                title,
                style = if (collapsed) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("library-scope-title").semantics { heading() },
            )
        }
    }
}

@Composable
private fun PathText(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibrarySearchField(
    queryState: TextFieldState,
    placeholder: String,
    requestFocus: Boolean,
    onFocusRequested: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier,
) {
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (requestFocus) {
            focusRequester.requestFocus()
            onFocusRequested()
        }
    }
    Surface(modifier, shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        SearchBarDefaults.InputField(
            state = queryState,
            onSearch = { focusManager.clearFocus() },
            expanded = false,
            onExpandedChange = {},
            placeholder = { Text(placeholder, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                TitleBarButton(Icons.Default.Close, stringResource(R.string.home_close_search), Modifier.testTag("library-search-close"), onClose)
            },
            shape = MaterialTheme.shapes.extraLarge,
            modifier = Modifier.fillMaxWidth().focusRequester(focusRequester).testTag("library-search-input"),
        )
    }
}

@Composable
private fun LibraryTitleActions(
    inline: Boolean,
    mode: LibraryContentMode,
    onModeChange: (LibraryContentMode) -> Unit,
    sort: LibrarySort,
    onSortChange: ((LibrarySort) -> Unit)?,
    onSelectNotes: (() -> Unit)?,
    folder: FolderEntity?,
    folderActions: List<LavaContextAction>,
) {
    var showSort by remember(inline) { mutableStateOf(false) }
    var showMore by remember(inline) { mutableStateOf(false) }
    val gridLabel = stringResource(R.string.home_grid_view)
    val detailsLabel = stringResource(R.string.home_details_view)
    @Composable
    fun sortAction(id: String, label: Int, value: LibrarySort) =
        LavaContextAction(id, stringResource(label), { onSortChange?.invoke(value) }, selectable = true, selected = sort == value)
    @Composable
    fun modeAction(id: String, label: String, value: LibraryContentMode) =
        LavaContextAction(id, label, { onModeChange(value) }, selectable = true, selected = mode == value)
    val sortActions = if (onSortChange == null) emptyList() else listOf(
        sortAction("sort-name", R.string.home_sort_name, LibrarySort.NAME),
        sortAction("sort-created", R.string.home_sort_created, LibrarySort.CREATED),
        sortAction("sort-recent-opened", R.string.home_sort_recently_opened, LibrarySort.RECENTLY_OPENED),
    )
    val sections = buildList {
        onSelectNotes?.let {
            add(LavaMenuSection(stringResource(R.string.home_notes), listOf(LavaContextAction("select-notes", stringResource(R.string.home_select_notes), it))))
        }
        if (!inline) {
            add(LavaMenuSection(stringResource(R.string.home_library_view_section),
                listOf(modeAction("view-grid", gridLabel, LibraryContentMode.GRID), modeAction("view-details", detailsLabel, LibraryContentMode.DETAILS))))
            if (sortActions.isNotEmpty()) add(LavaMenuSection(stringResource(R.string.home_library_sort_section), sortActions))
        }
        if (folderActions.isNotEmpty()) add(LavaMenuSection(folder?.name.orEmpty(), folderActions))
    }
    if (inline) LibraryActionButtons(
        mode = mode,
        onModeChange = onModeChange,
        sortLabel = stringResource(R.string.home_sort_library),
        gridLabel = gridLabel,
        detailsLabel = detailsLabel,
        onSortClick = { showSort = true },
        sortExpanded = showSort,
        onSortDismiss = { showSort = false },
        sortActions = sortActions,
    )
    if (sections.isNotEmpty()) Box {
        TitleBarButton(Icons.Default.MoreVert, stringResource(R.string.home_library_actions), Modifier.testTag("library-action-more")) { showMore = true }
        LibraryToolbarMenu(
            expanded = showMore,
            onDismissRequest = { showMore = false },
            sections = sections,
            modifier = Modifier.testTag("library-menu-more"),
        )
    }
}

@Composable
private fun TitleBarButton(icon: ImageVector, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    LavaTooltip(text = label) {
        LavaIconButton(onClick = onClick, contentDescription = label, modifier = modifier) { Icon(icon, contentDescription = null) }
    }
}

@Composable
private fun LibraryActionButtons(
    mode: LibraryContentMode,
    onModeChange: (LibraryContentMode) -> Unit,
    sortLabel: String,
    gridLabel: String,
    detailsLabel: String,
    onSortClick: () -> Unit,
    sortExpanded: Boolean,
    onSortDismiss: () -> Unit,
    sortActions: List<LavaContextAction>,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        if (sortActions.isNotEmpty()) Box(modifier = Modifier.testTag("library-menu-anchor-sort")) {
            LavaTooltip(text = sortLabel) {
                LavaIconButton(
                    onClick = onSortClick,
                    contentDescription = sortLabel,
                    modifier = Modifier.testTag("library-action-sort"),
                ) {
                    Icon(Icons.Default.Sort, contentDescription = null)
                }
            }
            LibraryToolbarMenu(
                expanded = sortExpanded,
                onDismissRequest = onSortDismiss,
                actions = sortActions,
                modifier = Modifier.testTag("library-menu-sort"),
            )
        }
        LavaTooltip(text = gridLabel) {
            LavaSelectableIconButton(
                selected = mode == LibraryContentMode.GRID,
                onClick = { onModeChange(LibraryContentMode.GRID) },
                contentDescription = gridLabel,
                modifier = Modifier.testTag("library-action-grid"),
            ) {
                Icon(Icons.Default.GridView, contentDescription = null)
            }
        }
        LavaTooltip(text = detailsLabel) {
            LavaSelectableIconButton(
                selected = mode == LibraryContentMode.DETAILS,
                onClick = { onModeChange(LibraryContentMode.DETAILS) },
                contentDescription = detailsLabel,
                modifier = Modifier.testTag("library-action-details"),
            ) {
                Icon(Icons.Default.ViewList, contentDescription = null)
            }
        }
    }
}

@Composable
private fun LibraryToolbarMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    actions: List<LavaContextAction> = emptyList(),
    sections: List<LavaMenuSection> = emptyList(),
) {
    val groups = sections.ifEmpty { listOf(LavaMenuSection("", actions)) }
    RecordMenuAnchor(expanded)
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier.widthIn(min = 200.dp, max = 320.dp),
        shape = MaterialTheme.shapes.medium,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 0.dp,
        shadowElevation = 2.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        groups.forEachIndexed { index, group ->
            if (index > 0) HorizontalDivider(Modifier.padding(vertical = 4.dp))
            if (group.label.isNotBlank()) {
                Text(group.label, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
            }
            group.actions.forEach { action ->
                DropdownMenuItem(
                    text = { Text(action.label) },
                    onClick = { onDismissRequest(); action.onClick() },
                    enabled = action.enabled,
                    shape = RectangleShape,
                    leadingIcon = if (!action.selectable) null else ({
                        Icon(if (action.selected) Icons.Default.RadioButtonChecked else Icons.Default.RadioButtonUnchecked,
                            contentDescription = null, modifier = Modifier.size(18.dp),
                            tint = if (action.selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }),
                    colors = if (action.destructive) {
                        MenuDefaults.itemColors(textColor = MaterialTheme.colorScheme.error)
                    } else {
                        MenuDefaults.itemColors()
                    },
                    modifier = Modifier.testTag("lava-menu-item:${action.id}").semantics {
                        if (action.selectable) {
                            role = Role.RadioButton
                            selected = action.selected
                        }
                    },
                )
            }
        }
    }
}
