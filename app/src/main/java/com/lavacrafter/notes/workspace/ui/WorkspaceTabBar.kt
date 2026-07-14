package com.lavacrafter.notes.workspace.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.workspace.WorkspaceState
import com.lavacrafter.notes.workspace.WorkspaceTabRef
import com.lavacrafter.notes.workspace.leafPaneIdsInVisualOrder

private val workspaceTabPaneColors = listOf(Color(0xFF4EA3FF), Color(0xFFFF8A4E), Color(0xFF70D68C))

@Composable
internal fun WorkspaceTabBar(
    state: WorkspaceState,
    collapsed: Boolean,
    onActivate: (WorkspaceTabRef) -> Unit,
    onClose: (WorkspaceTabRef) -> Unit,
    onCollapsedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (collapsed) {
        Surface(modifier = modifier.padding(top = 6.dp), shape = MaterialTheme.shapes.large, tonalElevation = 6.dp) {
            IconButton(onClick = { onCollapsedChange(false) }) {
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = "展开标签栏")
            }
        }
        return
    }
    val tabs = state.layout.leafPaneIdsInVisualOrder().flatMap { paneId ->
        state.panes[paneId]?.tabs.orEmpty().map { WorkspaceTabRef(paneId, it) }
    }
    Surface(modifier = modifier.fillMaxWidth(), tonalElevation = 6.dp) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            tabs.forEach { tab ->
                val pane = state.panes.getValue(tab.paneId)
                val visible = pane.activeNoteId == tab.noteId
                val focused = visible && state.focusedPaneId == tab.paneId
                val color = workspaceTabPaneColors[pane.colorSlot.mod(workspaceTabPaneColors.size)]
                Row(
                    modifier = Modifier
                        .widthIn(min = 100.dp, max = 210.dp)
                        .background(
                            when {
                                focused -> color.copy(alpha = 0.35f)
                                visible -> color.copy(alpha = 0.18f)
                                else -> MaterialTheme.colorScheme.surfaceVariant
                            },
                            MaterialTheme.shapes.small,
                        )
                        .border(2.dp, color.copy(alpha = if (visible) 0.9f else 0.45f), MaterialTheme.shapes.small)
                        .clickable { onActivate(tab) }
                        .padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(state.documents[tab.noteId]?.title ?: "笔记 ${tab.noteId}", maxLines = 1, modifier = Modifier.weight(1f))
                    IconButton(onClick = { onClose(tab) }) {
                        Icon(Icons.Default.Close, contentDescription = "关闭标签")
                    }
                }
            }
            IconButton(onClick = { onCollapsedChange(true) }) {
                Icon(Icons.Default.KeyboardArrowUp, contentDescription = "折叠标签栏")
            }
        }
    }
}
