package com.lavacrafter.notes.workspace.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.workspace.WorkspaceState
import com.lavacrafter.notes.workspace.WorkspaceTabRef
import com.lavacrafter.notes.workspace.WorkspaceManagerState
import com.lavacrafter.notes.workspace.leafPaneIdsInVisualOrder
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.automation.AutomationTags

private val workspaceTabPaneColors = listOf(Color(0xFF4EA3FF), Color(0xFFFF8A4E), Color(0xFF70D68C))

@Composable
internal fun WorkspaceTabBar(
    state: WorkspaceState,
    managerState: WorkspaceManagerState,
    collapsed: Boolean,
    onActivate: (WorkspaceTabRef) -> Unit,
    onClose: (WorkspaceTabRef) -> Unit,
    onDuplicate: (WorkspaceTabRef) -> Unit,
    onTabDragStart: (WorkspaceTabRef, String, Offset) -> Unit,
    onTabDrag: (Offset) -> Unit,
    onTabDragEnd: () -> Unit,
    onTabDragCancel: () -> Unit,
    onCollapsedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuTab by remember { mutableStateOf<WorkspaceTabRef?>(null) }
    val touchSlop = LocalViewConfiguration.current.touchSlop
    if (managerState.globalTabCount <= 1) return
    if (collapsed) {
        Surface(modifier = modifier.padding(top = 6.dp), shape = MaterialTheme.shapes.large, tonalElevation = 6.dp) {
            IconButton(
                onClick = { onCollapsedChange(false) },
                modifier = Modifier.automationTag(AutomationTags.workspaceActionExpandTabs),
            ) {
                Icon(
                    Icons.Default.KeyboardArrowDown,
                    contentDescription = stringResource(R.string.workspace_expand_tab_bar),
                )
            }
        }
        return
    }
    val workspaceGroups = managerState.workspaces.values.sortedWith(
        compareByDescending<WorkspaceState> { it.workspaceId == managerState.activeWorkspaceId }
            .thenByDescending { it.metadata.lastActivatedAtUtcMillis }
    ).map { workspace ->
        workspace to workspace.layout.leafPaneIdsInVisualOrder().flatMap { paneId ->
            workspace.panes[paneId]?.tabIds.orEmpty().mapNotNull { tabId ->
                workspace.tabs[tabId]?.let { tab -> WorkspaceTabRef(workspace.workspaceId, paneId, tabId, tab.noteId) }
            }
        }
    }
    Surface(modifier = modifier.fillMaxWidth(), tonalElevation = 6.dp) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            workspaceGroups.forEach { (workspace, tabs) ->
                Surface(
                    color = if (workspace.workspaceId == managerState.activeWorkspaceId) {
                        MaterialTheme.colorScheme.surfaceVariant
                    } else {
                        MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.78f)
                    },
                    shape = MaterialTheme.shapes.large,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val workspaceName = workspace.metadata.name
                        .takeIf(String::isNotBlank)
                        ?: stringResource(R.string.workspace_default_name)
                    Text(
                            workspaceName,
                            color = if (workspace.workspaceId == managerState.activeWorkspaceId) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.inverseOnSurface,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 6.dp),
                        )
                tabs.forEach { tab ->
                val pane = workspace.panes.getValue(tab.paneId)
                val visible = pane.activeTabId == tab.tabId
                val focused = visible && workspace.focusedPaneId == tab.paneId && workspace.workspaceId == managerState.activeWorkspaceId
                val color = workspaceTabPaneColors[pane.colorSlot.mod(workspaceTabPaneColors.size)]
                var tabOrigin by remember(tab.tabId) { mutableStateOf(Offset.Zero) }
                var dragPointer by remember(tab.tabId) { mutableStateOf(Offset.Zero) }
                var dragStarted by remember(tab.tabId) { mutableStateOf(false) }
                var dragDistance by remember(tab.tabId) { mutableStateOf(0f) }
                val title = workspace.tabs[tab.tabId]?.title
                    ?.takeIf(String::isNotBlank)
                    ?: stringResource(R.string.workspace_note_fallback, tab.noteId)
                Row(
                    modifier = Modifier
                        .widthIn(min = 100.dp, max = 210.dp)
                        .automationTag(AutomationTags.workspaceTab(tab.tabId.value))
                        .background(
                            when {
                                focused -> color.copy(alpha = 0.35f)
                                visible -> color.copy(alpha = 0.18f)
                                else -> MaterialTheme.colorScheme.surfaceVariant
                            },
                            MaterialTheme.shapes.small,
                        )
                        .border(2.dp, color.copy(alpha = if (visible) 0.9f else 0.45f), MaterialTheme.shapes.small)
                        .combinedClickable(
                            onClick = { onActivate(tab) },
                            onLongClick = { menuTab = tab },
                        )
                        .onGloballyPositioned { tabOrigin = it.boundsInRoot().topLeft }
                        .pointerInput(tab.tabId, touchSlop) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { local ->
                                    dragPointer = tabOrigin + local
                                    dragDistance = 0f
                                    dragStarted = false
                                },
                                onDrag = { change, amount ->
                                    change.consume()
                                    dragPointer += amount
                                    dragDistance += amount.getDistance()
                                    if (!dragStarted && dragDistance > touchSlop) {
                                        dragStarted = true
                                        menuTab = null
                                        onTabDragStart(tab, title, dragPointer)
                                    }
                                    if (dragStarted) onTabDrag(dragPointer)
                                },
                                onDragEnd = {
                                    if (dragStarted) onTabDragEnd() else menuTab = tab
                                    dragStarted = false
                                },
                                onDragCancel = {
                                    if (dragStarted) onTabDragCancel()
                                    dragStarted = false
                                },
                            )
                        }
                        .padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(title, maxLines = 1, modifier = Modifier.weight(1f))
                    IconButton(
                        onClick = { onClose(tab) },
                        modifier = Modifier.automationTag(AutomationTags.workspaceTabClose(tab.tabId.value)),
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = stringResource(R.string.workspace_close_tab),
                        )
                    }
                }
                DropdownMenu(expanded = menuTab == tab, onDismissRequest = { menuTab = null }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.workspace_duplicate)) },
                        onClick = { menuTab = null; onDuplicate(tab) },
                        modifier = Modifier.automationTag(AutomationTags.workspaceTabDuplicate(tab.tabId.value)),
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.workspace_close_tab)) },
                        onClick = { menuTab = null; onClose(tab) },
                    )
                }
                }
                    }
                }
            }
            IconButton(
                onClick = { onCollapsedChange(true) },
                modifier = Modifier.automationTag(AutomationTags.workspaceActionCollapseTabs),
            ) {
                Icon(
                    Icons.Default.KeyboardArrowUp,
                    contentDescription = stringResource(R.string.workspace_collapse_tab_bar),
                )
            }
        }
    }
}
