package com.lavacrafter.notes.library.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.LibraryContentMode
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.LavaSelectableIconButton
import com.lavacrafter.notes.ui.design.component.LavaTooltip

@Composable
fun LibraryToolbar(
    title: String,
    query: String,
    onQueryChange: (String) -> Unit,
    mode: LibraryContentMode,
    onModeChange: (LibraryContentMode) -> Unit,
    sort: LibrarySort,
    onSortChange: (LibrarySort) -> Unit,
    onNewNote: () -> Unit,
    onImportPdf: () -> Unit,
    onNewFolder: () -> Unit,
    createEnabled: Boolean = true,
) {
    val searchLabel = stringResource(R.string.home_search_library)
    val sortLabel = stringResource(R.string.home_sort_library)
    val gridLabel = stringResource(R.string.home_grid_view)
    val detailsLabel = stringResource(R.string.home_details_view)
    val createLabel = stringResource(R.string.home_create)
    var showSearch by remember { mutableStateOf(false) }
    var showSort by remember { mutableStateOf(false) }
    if (showSearch) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            label = { Text(searchLabel) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("library-search"),
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, modifier = Modifier.weight(1f))
        LavaTooltip(text = searchLabel) {
            LavaIconButton(
                onClick = { showSearch = !showSearch },
                contentDescription = searchLabel,
                modifier = Modifier.testTag("library-action-search"),
            ) {
                Icon(Icons.Default.Search, contentDescription = null)
            }
        }
        LavaTooltip(text = sortLabel) {
            LavaIconButton(
                onClick = { showSort = true },
                contentDescription = sortLabel,
                modifier = Modifier.testTag("library-action-sort"),
            ) {
                Icon(Icons.Default.Sort, contentDescription = null)
            }
        }
        DropdownMenu(
            expanded = showSort,
            onDismissRequest = { showSort = false },
            properties = PopupProperties(focusable = true),
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.home_sort_name)) },
                onClick = { onSortChange(LibrarySort.NAME); showSort = false },
                modifier = Modifier.semantics { selected = sort == LibrarySort.NAME },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.home_sort_created)) },
                onClick = { onSortChange(LibrarySort.CREATED); showSort = false },
                modifier = Modifier.semantics { selected = sort == LibrarySort.CREATED },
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
        var showCreateMenu by remember { mutableStateOf(false) }
        LavaTooltip(text = createLabel) {
            LavaIconButton(
                onClick = { showCreateMenu = true },
                contentDescription = createLabel,
                enabled = createEnabled,
                modifier = Modifier.testTag("library-create"),
            ) { Icon(Icons.Default.Add, contentDescription = null) }
        }
        DropdownMenu(
            expanded = showCreateMenu,
            onDismissRequest = { showCreateMenu = false },
            properties = PopupProperties(focusable = true),
        ) {
            DropdownMenuItem(text = { Text(stringResource(R.string.home_new_note)) }, onClick = { showCreateMenu = false; onNewNote() })
            DropdownMenuItem(text = { Text(stringResource(R.string.home_import_pdf)) }, onClick = { showCreateMenu = false; onImportPdf() })
            DropdownMenuItem(text = { Text(stringResource(R.string.home_new_folder)) }, onClick = { showCreateMenu = false; onNewFolder() })
        }
    }
}
