// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Note
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Checklist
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
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.ui.design.component.LavaSegment
import com.lavacrafter.notes.ui.design.component.LavaSegmentedSelector

internal enum class CanvasSidebarMode {
    Notes,
    Pages,
    Branches,
    Tasks,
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
    tasksContent: @Composable () -> Unit = {},
) {
    Column(modifier = Modifier.fillMaxSize()) {
        // Keep all four labels reachable at narrow widths / enlarged font.
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val selectorWidth = maxWidth
            val options = listOf(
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
                LavaSegment(
                    value = CanvasSidebarMode.Tasks,
                    label = stringResource(R.string.canvas_sidebar_tasks),
                    icon = Icons.Default.Checklist,
                    labelStyle = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                ),
            )
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                val rows = if (selectorWidth < 500.dp * LocalDensity.current.fontScale) options.chunked(2) else listOf(options)
                rows.forEach { row ->
                    LavaSegmentedSelector(
                        options = row,
                        selected = mode,
                        onSelectionChange = onModeChange,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        optionModifier = { Modifier.automationTag("canvas-sidebar-action-show-${it.name.lowercase()}") },
                    )
                }
            }
        }

        Box(modifier = Modifier.fillMaxSize()) {
            when (mode) {
                CanvasSidebarMode.Notes -> notesContent()
                CanvasSidebarMode.Pages -> pagesContent()
                CanvasSidebarMode.Branches -> branchesContent()
                CanvasSidebarMode.Tasks -> tasksContent()
            }
        }
    }
}
