package com.lavacrafter.notes.canvas.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

internal enum class CanvasSidebarMode {
    Pages,
    Branches,
}

@Composable
internal fun CanvasSidebar(
    mode: CanvasSidebarMode,
    onModeChange: (CanvasSidebarMode) -> Unit,
    showPagesTab: Boolean,
    pagesContent: @Composable () -> Unit,
    branchesContent: @Composable () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF262626))
                .padding(horizontal = 8.dp, vertical = 8.dp)
        ) {
            if (showPagesTab) {
                CanvasSidebarTab(
                    label = "Pages",
                    selected = mode == CanvasSidebarMode.Pages,
                    onClick = { onModeChange(CanvasSidebarMode.Pages) },
                    modifier = Modifier.weight(1f),
                )
            }
            CanvasSidebarTab(
                label = "Branches",
                selected = mode == CanvasSidebarMode.Branches,
                onClick = { onModeChange(CanvasSidebarMode.Branches) },
                modifier = Modifier.weight(1f),
            )
        }

        Box(modifier = Modifier.fillMaxSize()) {
            when (mode) {
                CanvasSidebarMode.Pages -> if (showPagesTab) pagesContent() else branchesContent()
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
                color = if (selected) Color(0xFF4C7DFF) else Color(0xFF3A3A3A),
                shape = MaterialTheme.shapes.small,
            )
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = Color.White,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}
