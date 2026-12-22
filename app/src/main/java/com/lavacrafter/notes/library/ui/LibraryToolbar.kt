// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.AppBarWithSearch
import androidx.compose.material3.ExpandedDockedSearchBarWithGap
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SearchBarState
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.app.AppSettingsButton
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.data.LibraryContentMode
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.LavaMenuSection
import com.lavacrafter.notes.ui.design.component.LavaSelectableIconButton
import com.lavacrafter.notes.ui.design.component.LavaTooltip
import kotlinx.coroutines.flow.collect

internal enum class LibraryToolbarPresentation {
    COMPACT,
    INLINE,
}

internal fun resolveLibraryToolbarPresentation(maxWidth: Dp): LibraryToolbarPresentation =
    if (maxWidth < 600.dp) {
        LibraryToolbarPresentation.COMPACT
    } else {
        LibraryToolbarPresentation.INLINE
    }

/** The single library chrome node: a persistent, scope-labelled search app bar. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryTopBar(
    queryState: TextFieldState,
    searchBarState: SearchBarState,
    searchPlaceholder: String,
    onQueryChange: (String) -> Unit,
    mode: LibraryContentMode,
    onModeChange: (LibraryContentMode) -> Unit,
    sort: LibrarySort,
    onSortChange: (LibrarySort) -> Unit,
    windowWidthClass: LavaWindowWidthClass,
    /** Opens the folder pane; null where there is none, as on recent and with a permanent pane. */
    onToggleSidebar: (() -> Unit)? = {},
    onSearch: (String) -> Unit = {},
    onSelectNotes: (() -> Unit)? = null,
    showRecentlyOpenedSort: Boolean = false,
    /** Opens settings from the top end, where the bottom navigation bar has no room for it. */
    onOpenSettings: (() -> Unit)? = null,
) {
    val searchLabel = stringResource(R.string.home_search_library)
    val sortLabel = stringResource(R.string.home_sort_library)
    val gridLabel = stringResource(R.string.home_grid_view)
    val detailsLabel = stringResource(R.string.home_details_view)

    LaunchedEffect(queryState) {
        snapshotFlow { queryState.text.toString() }.collect(onQueryChange)
    }

    BoxWithConstraints(modifier = Modifier.fillMaxWidth().testTag("library-top-bar")) {
        val presentation = resolveLibraryToolbarPresentation(maxWidth)
        val isCompact = presentation == LibraryToolbarPresentation.COMPACT
        val toggleSidebar = onToggleSidebar.takeIf { windowWidthClass != LavaWindowWidthClass.EXPANDED }
        var showSort by remember { mutableStateOf(false) }
        var showCompactActions by remember { mutableStateOf(false) }
        LaunchedEffect(isCompact) {
            showSort = false
            showCompactActions = false
        }
        val recentlyOpenedSort = LavaContextAction(
            id = "sort-recent-opened",
            label = stringResource(R.string.home_sort_recently_opened),
            onClick = { onSortChange(LibrarySort.RECENTLY_OPENED) },
            selectable = true,
            selected = sort == LibrarySort.RECENTLY_OPENED,
        )
        val sortActions = listOfNotNull(
            recentlyOpenedSort.takeIf { showRecentlyOpenedSort },
            LavaContextAction(
                id = "sort-name",
                label = stringResource(R.string.home_sort_name),
                onClick = { onSortChange(LibrarySort.NAME) },
                selectable = true,
                selected = sort == LibrarySort.NAME,
            ),
            LavaContextAction(
                id = "sort-created",
                label = stringResource(R.string.home_sort_created),
                onClick = { onSortChange(LibrarySort.CREATED) },
                selectable = true,
                selected = sort == LibrarySort.CREATED,
            ),
        )
        val compactViewActions = listOf(
            LavaContextAction(
                id = "view-grid",
                label = gridLabel,
                onClick = { onModeChange(LibraryContentMode.GRID) },
                selectable = true,
                selected = mode == LibraryContentMode.GRID,
            ),
            LavaContextAction(
                id = "view-details",
                label = detailsLabel,
                onClick = { onModeChange(LibraryContentMode.DETAILS) },
                selectable = true,
                selected = mode == LibraryContentMode.DETAILS,
            ),
        )
        val selectionActions = onSelectNotes?.let { listOf(LavaContextAction("select-notes", stringResource(R.string.home_select_notes), it)) }.orEmpty()
        val compactSections = listOfNotNull(
            selectionActions.takeIf { it.isNotEmpty() }?.let { LavaMenuSection(label = stringResource(R.string.home_notes), actions = it) },
            LavaMenuSection(
                label = stringResource(R.string.home_library_view_section),
                actions = compactViewActions,
            ),
            LavaMenuSection(
                label = stringResource(R.string.home_library_sort_section),
                actions = sortActions,
            ),
        )

        if (isCompact) {
            CompactLibrarySearchBar(
                queryState = queryState,
                searchPlaceholder = searchPlaceholder,
                searchLabel = searchLabel,
                onSearch = onSearch,
                onToggleSidebar = toggleSidebar,
                onOpenSettings = onOpenSettings,
                trailingIcon = {
                    LibraryCompactActionsButton(
                        expanded = showCompactActions,
                        sections = compactSections,
                        onDismissRequest = { showCompactActions = false },
                        onClick = { showCompactActions = true },
                    )
                },
            )
            return@BoxWithConstraints
        }

        AppBarWithSearch(
            state = searchBarState,
            shape = MaterialTheme.shapes.extraLarge,
            inputField = {
                LibrarySearchInput(
                    queryState = queryState,
                    searchBarState = searchBarState,
                    searchPlaceholder = searchPlaceholder,
                    inputTag = "library-search-input",
                    searchLabel = searchLabel,
                    onSearch = onSearch,
                )
            },
            navigationIcon = if (toggleSidebar != null) {
                {
                    LavaTooltip(text = stringResource(R.string.home_toggle_sidebar)) {
                        LavaIconButton(
                            onClick = toggleSidebar,
                            contentDescription = stringResource(R.string.home_toggle_sidebar),
                            modifier = Modifier.automationTag(AutomationTags.homeToggleSidebar),
                        ) {
                            Icon(Icons.Default.Menu, contentDescription = null)
                        }
                    }
                }
            } else {
                null
            },
            actions = {
                onSelectNotes?.let { select ->
                    androidx.compose.material3.IconButton(onClick = select, modifier = Modifier.testTag("home-select-notes")) {
                        Icon(androidx.compose.material.icons.Icons.Default.Checklist, stringResource(R.string.home_select_notes))
                    }
                }
                LibraryActionButtons(
                    mode = mode,
                    onModeChange = onModeChange,
                    sortLabel = sortLabel,
                    gridLabel = gridLabel,
                    detailsLabel = detailsLabel,
                    onSortClick = { showSort = true },
                    sortExpanded = showSort,
                    onSortDismiss = { showSort = false },
                    sortActions = sortActions,
                )
                onOpenSettings?.let { AppSettingsButton(onClick = it) }
            },
        )

        ExpandedDockedSearchBarWithGap(
            state = searchBarState,
            shape = MaterialTheme.shapes.extraLarge,
            inputField = {
                LibrarySearchInput(
                    queryState = queryState,
                    searchBarState = searchBarState,
                    searchPlaceholder = searchPlaceholder,
                    inputTag = "library-search-expanded-input",
                    searchLabel = searchLabel,
                    onSearch = onSearch,
                )
            },
            modifier = Modifier.testTag("library-expanded-search-bar"),
            content = {
                Text(
                    text = searchPlaceholder,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                        .testTag("library-search-expanded-content"),
                )
            },
        )
    }
}

/**
 * The narrow window's search field. It is typed in where it is, with the results below it, so it is
 * not Material's AppBarWithSearch: that one keeps the keyboard away while it is collapsed, and leaves
 * typing to an expanded search bar that would cover the results.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompactLibrarySearchBar(
    queryState: TextFieldState,
    searchPlaceholder: String,
    searchLabel: String,
    onSearch: (String) -> Unit,
    onToggleSidebar: (() -> Unit)?,
    onOpenSettings: (() -> Unit)?,
    trailingIcon: @Composable () -> Unit,
) {
    val colors = SearchBarDefaults.appBarWithSearchColors()
    val focusManager = LocalFocusManager.current
    Surface(color = colors.appBarContainerColor) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(SearchBarDefaults.windowInsets)
                .padding(
                    start = if (onOpenSettings != null) 8.dp else 12.dp,
                    end = if (onOpenSettings != null) 4.dp else 12.dp,
                    top = 4.dp,
                    bottom = 4.dp,
                ),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                modifier = Modifier.weight(1f),
                shape = MaterialTheme.shapes.extraLarge,
                color = colors.searchBarColors.containerColor,
            ) {
                SearchBarDefaults.InputField(
                    state = queryState,
                    onSearch = {
                        onSearch(it)
                        focusManager.clearFocus()
                    },
                    expanded = false,
                    onExpandedChange = {},
                    placeholder = { SearchPlaceholder(searchPlaceholder) },
                    leadingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            onToggleSidebar?.let { toggle ->
                                LavaTooltip(text = stringResource(R.string.home_toggle_sidebar)) {
                                    LavaIconButton(
                                        onClick = {
                                            // The keyboard would stay over the lower folders.
                                            focusManager.clearFocus()
                                            toggle()
                                        },
                                        contentDescription = stringResource(R.string.home_toggle_sidebar),
                                        modifier = Modifier.automationTag(AutomationTags.homeToggleSidebar),
                                    ) {
                                        Icon(Icons.Default.Menu, contentDescription = null)
                                    }
                                }
                            }
                            Icon(Icons.Default.Search, contentDescription = searchLabel)
                        }
                    },
                    trailingIcon = trailingIcon,
                    shape = MaterialTheme.shapes.extraLarge,
                    modifier = Modifier.fillMaxWidth().testTag("library-search-input"),
                )
            }
            onOpenSettings?.let { AppSettingsButton(onClick = it) }
        }
    }
}

@Composable
private fun SearchPlaceholder(text: String) {
    Text(text = text, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibrarySearchInput(
    queryState: TextFieldState,
    searchBarState: SearchBarState,
    searchPlaceholder: String,
    inputTag: String,
    searchLabel: String,
    onSearch: (String) -> Unit,
) {
    SearchBarDefaults.InputField(
        textFieldState = queryState,
        searchBarState = searchBarState,
        onSearch = onSearch,
        placeholder = { SearchPlaceholder(searchPlaceholder) },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = searchLabel) },
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.testTag(inputTag),
    )
}

@Composable
private fun LibraryCompactActionsButton(
    expanded: Boolean,
    sections: List<LavaMenuSection>,
    onDismissRequest: () -> Unit,
    onClick: () -> Unit,
) {
    val actionsLabel = stringResource(R.string.home_library_actions)
    Box(modifier = Modifier.testTag("library-menu-anchor-compact")) {
        LavaTooltip(text = actionsLabel) {
            LavaIconButton(
                onClick = onClick,
                contentDescription = actionsLabel,
                modifier = Modifier.testTag("library-action-compact"),
            ) {
                Icon(Icons.Default.MoreVert, contentDescription = null)
            }
        }
        LibraryToolbarMenu(
            expanded = expanded,
            onDismissRequest = onDismissRequest,
            sections = sections,
            modifier = Modifier.testTag("library-menu-compact"),
        )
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
        Box(modifier = Modifier.testTag("library-menu-anchor-sort")) {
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
                    leadingIcon = {
                        Icon(if (action.selected) Icons.Default.RadioButtonChecked else Icons.Default.RadioButtonUnchecked,
                            contentDescription = null, modifier = Modifier.size(18.dp),
                            tint = if (action.selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    },
                    modifier = Modifier.testTag("lava-menu-item:${action.id}").semantics {
                        role = Role.RadioButton
                        selected = action.selected
                    },
                )
            }
        }
    }
}
