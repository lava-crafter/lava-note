package com.lavacrafter.notes.canvas.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Note
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Description
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.ui.design.component.LavaSegment
import com.lavacrafter.notes.ui.design.component.LavaSegmentedSelector

internal enum class CanvasSidebarMode {
    Notes,
    Pages,
    Branches,
}

internal typealias CanvasSidebarContent = @Composable BoxScope.() -> Unit

@Stable
internal class CanvasSidebarHostState {
    var visible by mutableStateOf(false)
    var keepComposed by mutableStateOf(false)
    var mode by mutableStateOf(CanvasSidebarMode.Notes)
}

@Composable
internal fun CanvasSidebar(
    mode: CanvasSidebarMode,
    onModeChange: (CanvasSidebarMode) -> Unit,
    notesContent: @Composable () -> Unit,
    pagesContent: @Composable () -> Unit,
    branchesContent: @Composable () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        LavaSegmentedSelector(
            options = listOf(
                LavaSegment(
                    value = CanvasSidebarMode.Notes,
                    label = stringResource(R.string.canvas_sidebar_notes),
                    icon = Icons.AutoMirrored.Filled.Note,
                    labelStyle = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                ),
                LavaSegment(
                    value = CanvasSidebarMode.Pages,
                    label = stringResource(R.string.canvas_sidebar_pages),
                    icon = Icons.Default.Description,
                    labelStyle = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                ),
                LavaSegment(
                    value = CanvasSidebarMode.Branches,
                    label = stringResource(R.string.canvas_sidebar_branches),
                    icon = Icons.Default.AccountTree,
                    labelStyle = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                ),
            ),
            selected = mode,
            onSelectionChange = onModeChange,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
        )

        Box(modifier = Modifier.fillMaxSize()) {
            when (mode) {
                CanvasSidebarMode.Notes -> notesContent()
                CanvasSidebarMode.Pages -> pagesContent()
                CanvasSidebarMode.Branches -> branchesContent()
            }
        }
    }
}
