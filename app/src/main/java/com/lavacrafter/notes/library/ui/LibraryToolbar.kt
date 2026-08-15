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
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.data.LibraryContentMode
import com.lavacrafter.notes.ui.design.component.LavaIconButton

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
    var showSearch by remember { mutableStateOf(false) }
    var showSort by remember { mutableStateOf(false) }
    if (showSearch) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            label = { Text("Search library") },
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
        LavaIconButton(onClick = { showSearch = !showSearch }, contentDescription = "Search library") {
            Icon(Icons.Default.Search, contentDescription = null)
        }
        LavaIconButton(onClick = { showSort = true }, contentDescription = "Sort library") {
            Icon(Icons.Default.Sort, contentDescription = null)
        }
        DropdownMenu(expanded = showSort, onDismissRequest = { showSort = false }) {
            DropdownMenuItem(text = { Text("Name") }, onClick = { onSortChange(LibrarySort.NAME); showSort = false })
            DropdownMenuItem(text = { Text("Created") }, onClick = { onSortChange(LibrarySort.CREATED); showSort = false })
        }
        LavaIconButton(onClick = { onModeChange(LibraryContentMode.GRID) }, contentDescription = "Grid view") {
            Icon(Icons.Default.GridView, contentDescription = null)
        }
        LavaIconButton(onClick = { onModeChange(LibraryContentMode.DETAILS) }, contentDescription = "Details view") {
            Icon(Icons.Default.ViewList, contentDescription = null)
        }
        var showCreateMenu by remember { mutableStateOf(false) }
        LavaIconButton(
            onClick = { showCreateMenu = true },
            contentDescription = "Create",
            enabled = createEnabled,
            modifier = Modifier.testTag("library-create"),
        ) { Icon(Icons.Default.Add, contentDescription = null) }
        DropdownMenu(expanded = showCreateMenu, onDismissRequest = { showCreateMenu = false }) {
            DropdownMenuItem(text = { Text("New note") }, onClick = { showCreateMenu = false; onNewNote() })
            DropdownMenuItem(text = { Text("Import PDF") }, onClick = { showCreateMenu = false; onImportPdf() })
            DropdownMenuItem(text = { Text("New folder") }, onClick = { showCreateMenu = false; onNewFolder() })
        }
    }
}
