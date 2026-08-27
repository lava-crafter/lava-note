package com.lavacrafter.notes.library.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material3.AppBarWithSearch
import androidx.compose.material3.ExpandedDockedSearchBarWithGap
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SearchBarState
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.data.LibraryContentMode
import com.lavacrafter.notes.ui.adaptive.LavaWindowWidthClass
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.LavaMenu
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
    onToggleSidebar: () -> Unit = {},
    onSearch: (String) -> Unit = {},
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
        val showNavigationIcon = windowWidthClass != LavaWindowWidthClass.EXPANDED
        var showSort by remember { mutableStateOf(false) }
        var showCompactActions by remember { mutableStateOf(false) }
        val sortActions = listOf(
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
        val compactSections = listOf(
            LavaMenuSection(
                label = stringResource(R.string.home_library_view_section),
                actions = compactViewActions,
            ),
            LavaMenuSection(
                label = stringResource(R.string.home_library_sort_section),
                actions = sortActions,
            ),
        )

        AppBarWithSearch(
            state = searchBarState,
            inputField = {
                LibrarySearchInput(
                    queryState = queryState,
                    searchBarState = searchBarState,
                    searchPlaceholder = searchPlaceholder,
                    inputTag = "library-search-input",
                    isCompact = isCompact,
                    showNavigationIcon = showNavigationIcon,
                    searchLabel = searchLabel,
                    onCompactActionsClick = { showCompactActions = true },
                    compactActionsExpanded = showCompactActions,
                    compactActionsSections = compactSections,
                    onCompactActionsDismiss = { showCompactActions = false },
                    onToggleSidebar = onToggleSidebar,
                    onSearch = onSearch,
                )
            },
            navigationIcon = if (!isCompact && showNavigationIcon) {
                {
                    LavaTooltip(text = stringResource(R.string.home_toggle_sidebar)) {
                        LavaIconButton(
                            onClick = onToggleSidebar,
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
            actions = if (!isCompact) {
                {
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
                }
            } else {
                null
            },
        )

        if (!isCompact) {
            ExpandedDockedSearchBarWithGap(
                state = searchBarState,
                inputField = {
                    LibrarySearchInput(
                        queryState = queryState,
                        searchBarState = searchBarState,
                        searchPlaceholder = searchPlaceholder,
                        inputTag = "library-search-expanded-input",
                        isCompact = false,
                        showNavigationIcon = showNavigationIcon,
                        searchLabel = searchLabel,
                        onCompactActionsClick = { showCompactActions = true },
                        onToggleSidebar = onToggleSidebar,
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
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibrarySearchInput(
    queryState: TextFieldState,
    searchBarState: SearchBarState,
    searchPlaceholder: String,
    inputTag: String,
    isCompact: Boolean,
    showNavigationIcon: Boolean,
    searchLabel: String,
    onCompactActionsClick: () -> Unit,
    compactActionsExpanded: Boolean = false,
    compactActionsSections: List<LavaMenuSection> = emptyList(),
    onCompactActionsDismiss: () -> Unit = {},
    onToggleSidebar: () -> Unit,
    onSearch: (String) -> Unit,
) {
    SearchBarDefaults.InputField(
        textFieldState = queryState,
        searchBarState = searchBarState,
        onSearch = onSearch,
        placeholder = {
            Text(
                text = searchPlaceholder,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        leadingIcon = {
            if (isCompact && showNavigationIcon) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LavaTooltip(text = stringResource(R.string.home_toggle_sidebar)) {
                        LavaIconButton(
                            onClick = onToggleSidebar,
                            contentDescription = stringResource(R.string.home_toggle_sidebar),
                            modifier = Modifier.automationTag(AutomationTags.homeToggleSidebar),
                        ) {
                            Icon(Icons.Default.Menu, contentDescription = null)
                        }
                    }
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = searchLabel,
                    )
                }
            } else {
                Icon(Icons.Default.Search, contentDescription = searchLabel)
            }
        },
        trailingIcon = if (isCompact) {
            {
                LibraryCompactActionsButton(
                    expanded = compactActionsExpanded,
                    sections = compactActionsSections,
                    onDismissRequest = onCompactActionsDismiss,
                    onClick = onCompactActionsClick,
                )
            }
        } else {
            null
        },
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
        LavaMenu(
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
            LavaMenu(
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
