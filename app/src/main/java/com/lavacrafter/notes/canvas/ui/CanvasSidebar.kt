package com.lavacrafter.notes.canvas.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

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
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 8.dp, vertical = 8.dp)
        ) {
            CanvasSidebarMode.entries.forEach { item ->
                val icon = when (item) {
                    CanvasSidebarMode.Notes -> Icons.Default.FolderOpen
                    CanvasSidebarMode.Pages -> Icons.Default.Description
                    CanvasSidebarMode.Branches -> Icons.Default.AccountTree
                }
                IconButton(
                    onClick = { onModeChange(item) },
                    modifier = Modifier
                        .weight(1f)
                        .background(
                            if (mode == item) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant,
                            MaterialTheme.shapes.small,
                        ),
                ) {
                    Icon(icon, contentDescription = item.name)
                }
            }
        }

        Text(
            text = when (mode) {
                CanvasSidebarMode.Notes -> "笔记"
                CanvasSidebarMode.Pages -> "页面"
                CanvasSidebarMode.Branches -> "分支"
            },
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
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

@Composable
private fun CanvasSidebarTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .padding(horizontal = 4.dp)
            .background(
                color = if (selected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surface
                },
                shape = MaterialTheme.shapes.small,
            )
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            style = MaterialTheme.typography.labelLarge,
        )
    }
}
