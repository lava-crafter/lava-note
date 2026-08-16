package com.lavacrafter.notes.canvas.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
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
                LavaSegment(CanvasSidebarMode.Notes, stringResource(R.string.canvas_sidebar_notes)),
                LavaSegment(CanvasSidebarMode.Pages, stringResource(R.string.canvas_sidebar_pages)),
                LavaSegment(CanvasSidebarMode.Branches, stringResource(R.string.canvas_sidebar_branches)),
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
