// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.ui.design.LocalLavaMotion
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.LavaMenu
import com.lavacrafter.notes.ui.design.component.LavaTooltip
import com.lavacrafter.notes.ui.design.component.lavaFocusIndicator
import com.lavacrafter.notes.workspace.WorkspaceManagerState
import com.lavacrafter.notes.workspace.WorkspaceState
import com.lavacrafter.notes.workspace.WorkspaceTabRef
import com.lavacrafter.notes.workspace.leafPaneIdsInVisualOrder

internal enum class WorkspaceTabPresentation(
    val minTabWidth: Dp,
    val maxTabWidth: Dp,
    val workspaceLabelMaxWidth: Dp,
    val showCloseForInactiveTabs: Boolean,
    val showMoreAction: Boolean,
) {
    COMPACT(
        minTabWidth = 104.dp,
        maxTabWidth = 160.dp,
        workspaceLabelMaxWidth = 64.dp,
        showCloseForInactiveTabs = false,
        showMoreAction = false,
    ),
    MEDIUM(
        minTabWidth = 120.dp,
        maxTabWidth = 210.dp,
        workspaceLabelMaxWidth = 96.dp,
        showCloseForInactiveTabs = true,
        showMoreAction = false,
    ),
    EXPANDED(
        minTabWidth = 140.dp,
        maxTabWidth = 240.dp,
        workspaceLabelMaxWidth = 112.dp,
        showCloseForInactiveTabs = true,
        showMoreAction = true,
    ),
}

internal fun resolveWorkspaceTabPresentation(width: Dp): WorkspaceTabPresentation = when {
    width < 600.dp -> WorkspaceTabPresentation.COMPACT
    width < 840.dp -> WorkspaceTabPresentation.MEDIUM
    else -> WorkspaceTabPresentation.EXPANDED
}

private enum class WorkspaceTabMenuSource {
    MORE,
    LONG_PRESS,
}

/** A document-first workspace strip. Workspace names are deliberately secondary grouping labels. */
@Composable
internal fun WorkspaceTabBar(
    state: WorkspaceState,
    managerState: WorkspaceManagerState,
    collapsed: Boolean,
    onActivate: (WorkspaceTabRef) -> Unit,
    onClose: (WorkspaceTabRef) -> Unit,
    onDuplicate: (WorkspaceTabRef) -> Unit,
    onTabReorder: (WorkspaceTabRef, Int) -> Unit = { _, _ -> },
    onTabDragStart: (WorkspaceTabRef, String, Offset) -> Unit,
    onTabDrag: (Offset) -> Unit,
    onTabDragEnd: () -> Unit,
    onTabDragCancel: () -> Unit,
    onCollapsedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuTab by remember { mutableStateOf<WorkspaceTabRef?>(null) }
    var menuSource by remember { mutableStateOf<WorkspaceTabMenuSource?>(null) }
    var draggedReorderTab by remember { mutableStateOf<WorkspaceTabRef?>(null) }
    var reorderTargetIndex by remember { mutableStateOf<Int?>(null) }
    val tabBounds = remember { mutableStateMapOf<String, Rect>() }
    val touchSlop = LocalViewConfiguration.current.touchSlop
    val motion = LocalLavaMotion.current

    fun openMenu(tab: WorkspaceTabRef, source: WorkspaceTabMenuSource) {
        menuTab = tab
        menuSource = source
    }

    fun dismissMenu() {
        menuTab = null
        menuSource = null
    }

    if (managerState.globalTabCount <= 1) return
    if (collapsed) {
        val interaction = remember { MutableInteractionSource() }
        val pressed by interaction.collectIsPressedAsState()
        val focused by interaction.collectIsFocusedAsState()
        val hovered by interaction.collectIsHoveredAsState()
        val emphasized = pressed || focused || hovered
        LavaTooltip(text = stringResource(R.string.workspace_expand_tab_bar)) {
            IconButton(
                onClick = { onCollapsedChange(false) },
                interactionSource = interaction,
                modifier = modifier.size(48.dp).automationTag(AutomationTags.workspaceActionExpandTabs),
            ) {
                Box(
                    modifier = Modifier.size(32.dp).background(
                        MaterialTheme.colorScheme.surface.copy(alpha = if (emphasized) 1f else .35f),
                        MaterialTheme.shapes.large,
                    ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Default.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.workspace_expand_tab_bar),
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (emphasized) 1f else .7f))
                }
            }
        }
        return
    }
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val presentation = resolveWorkspaceTabPresentation(maxWidth)
    val workspaceGroups = managerState.workspaces.values.sortedWith(
        compareByDescending<WorkspaceState> { it.workspaceId == managerState.activeWorkspaceId }
            .thenByDescending { it.metadata.updatedAtUtcMillis },
    ).map { workspace ->
        workspace to workspace.layout.leafPaneIdsInVisualOrder().flatMap { paneId ->
            workspace.panes[paneId]?.tabIds.orEmpty().mapNotNull { tabId ->
                workspace.tabs[tabId]?.let { tab -> WorkspaceTabRef(workspace.workspaceId, paneId, tabId, tab.noteId) }
            }
        }
    }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 1.dp,
        ) {
            Box(Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 8.dp, end = 64.dp, top = 4.dp, bottom = 4.dp)
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    workspaceGroups.forEachIndexed { groupIndex, (workspace, tabs) ->
                if (groupIndex > 0) {
                    Box(
                        Modifier
                            .height(24.dp)
                            .width(1.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant),
                    )
                }
                Row(
                    modifier = Modifier.animateContentSize(motion.defaultCalmSpatial()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val workspaceName = workspace.metadata.name
                        .takeIf(String::isNotBlank)
                        ?: stringResource(R.string.workspace_default_name)
                    Text(
                        workspaceName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = presentation.workspaceLabelMaxWidth),
                    )
                    tabs.forEach { tab ->
                        val pane = workspace.panes.getValue(tab.paneId)
                        val tabIndex = pane.tabIds.indexOf(tab.tabId)
                        val visible = pane.activeTabId == tab.tabId
                        val focused = visible && workspace.focusedPaneId == tab.paneId &&
                            workspace.workspaceId == managerState.activeWorkspaceId
                        val paneColor = workspacePaneColor(pane.colorSlot)
                        // The focused tab sits on the primary color, which a pane marker in the
                        // primary color would vanish into, so its marker takes the text color.
                        val focusedContentColor = MaterialTheme.colorScheme.onPrimary
                        val title = workspace.tabs[tab.tabId]?.title
                            ?.takeIf(String::isNotBlank)
                            ?: stringResource(R.string.workspace_note_fallback, tab.noteId)
                        val interactionSource = remember(tab.tabId) { MutableInteractionSource() }
                        val isDragged = draggedReorderTab == tab
                        val lift by animateDpAsState(
                            targetValue = if (isDragged) 6.dp else 0.dp,
                            animationSpec = motion.fastCalmSpatial(),
                            label = "workspaceTabLift",
                        )
                        val scale by animateFloatAsState(
                            targetValue = if (isDragged) 1.03f else 1f,
                            animationSpec = motion.fastCalmSpatial(),
                            label = "workspaceTabLiftScale",
                        )
                        val remainingIndex = draggedReorderTab?.let { dragged ->
                            pane.tabIds.filterNot { it == dragged.tabId }.indexOf(tab.tabId)
                        }
                        val dropBefore = remainingIndex != null &&
                            draggedReorderTab?.workspaceId == tab.workspaceId &&
                            draggedReorderTab?.paneId == tab.paneId &&
                            reorderTargetIndex == remainingIndex
                        val tabActions = buildList {
                            if (tabIndex > 0) {
                                add(
                                    LavaContextAction(
                                        id = "move-left-${tab.tabId.value}",
                                        label = stringResource(R.string.workspace_move_tab_left),
                                        onClick = { onTabReorder(tab, tabIndex - 1) },
                                    ),
                                )
                            }
                            if (tabIndex >= 0 && tabIndex < pane.tabIds.lastIndex) {
                                add(
                                    LavaContextAction(
                                        id = "move-right-${tab.tabId.value}",
                                        label = stringResource(R.string.workspace_move_tab_right),
                                        onClick = { onTabReorder(tab, tabIndex + 1) },
                                    ),
                                )
                            }
                            add(
                                LavaContextAction(
                                    id = "duplicate-${tab.tabId.value}",
                                    label = stringResource(R.string.workspace_duplicate),
                                    onClick = { onDuplicate(tab) },
                                    modifier = Modifier.automationTag(AutomationTags.workspaceTabDuplicate(tab.tabId.value)),
                                ),
                            )
                            add(
                                LavaContextAction(
                                    id = "close-${tab.tabId.value}",
                                    label = stringResource(R.string.workspace_close_tab),
                                    onClick = { onClose(tab) },
                                ),
                            )
                        }
                        Row(
                            modifier = Modifier
                                .widthIn(min = presentation.minTabWidth, max = presentation.maxTabWidth)
                                .automationTag(AutomationTags.workspaceTab(tab.tabId.value))
                                .graphicsLayer {
                                    scaleX = scale
                                    scaleY = scale
                                }
                                .shadow(lift, MaterialTheme.shapes.small)
                                .background(
                                    // The dark schemes give the secondary container the same grey as
                                    // the surface variant, so hidden tabs take a lower container tone
                                    // to stay apart from the tab each pane shows.
                                    when {
                                        focused -> MaterialTheme.colorScheme.primary
                                        visible -> MaterialTheme.colorScheme.secondaryContainer
                                        else -> MaterialTheme.colorScheme.surfaceContainerHigh
                                    },
                                    MaterialTheme.shapes.small,
                                )
                                .border(
                                    width = if (dropBefore) 2.dp else 1.dp,
                                    color = when {
                                        // A primary drop border would vanish into the focused tab's fill.
                                        dropBefore && focused -> MaterialTheme.colorScheme.onSurface
                                        dropBefore -> MaterialTheme.colorScheme.primary
                                        focused -> MaterialTheme.colorScheme.primary.copy(alpha = 0.72f)
                                        else -> MaterialTheme.colorScheme.outlineVariant
                                    },
                                    shape = MaterialTheme.shapes.small,
                                )
                                .lavaFocusIndicator()
                                .combinedClickable(
                                    interactionSource = interactionSource,
                                    onClick = { onActivate(tab) },
                                    onLongClick = { openMenu(tab, WorkspaceTabMenuSource.LONG_PRESS) },
                                )
                                .semantics {
                                    role = Role.Tab
                                    selected = focused
                                    contentDescription = title
                                }
                                .onGloballyPositioned { tabBounds[tab.tabId.value] = it.boundsInRoot() }
                                .pointerInput(tab, touchSlop, workspace.workspaceId, pane.tabIds) {
                                    var dragPointer = Offset.Zero
                                    var dragDistance = 0f
                                    var dragStarted = false
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = { local ->
                                            dragPointer = tabBounds[tab.tabId.value]?.topLeft?.plus(local) ?: local
                                            dragDistance = 0f
                                            dragStarted = false
                                            // A long press without movement may not dispatch onDragEnd on every
                                            // device. Open the context menu at recognition time; a real drag
                                            // immediately dismisses it once it crosses touch slop below.
                                            openMenu(tab, WorkspaceTabMenuSource.LONG_PRESS)
                                        },
                                        onDrag = { change, amount ->
                                            change.consume()
                                            dragPointer += amount
                                            dragDistance += amount.getDistance()
                                            if (!dragStarted && dragDistance > touchSlop) {
                                                dragStarted = true
                                                dismissMenu()
                                                if (tab.workspaceId == state.workspaceId) {
                                                    draggedReorderTab = tab
                                                } else {
                                                    onTabDragStart(tab, title, dragPointer)
                                                }
                                            }
                                            if (dragStarted) {
                                                if (tab.workspaceId == state.workspaceId) {
                                                    reorderTargetIndex = reorderInsertionIndex(pane.tabIds, tab.tabId, tabBounds, dragPointer)
                                                } else {
                                                    onTabDrag(dragPointer)
                                                }
                                            }
                                        },
                                        onDragEnd = {
                                            if (dragStarted) {
                                                if (tab.workspaceId == state.workspaceId) {
                                                    reorderTargetIndex?.let { onTabReorder(tab, it) }
                                                    draggedReorderTab = null
                                                    reorderTargetIndex = null
                                                } else {
                                                    onTabDragEnd()
                                                }
                                            } else {
                                                openMenu(tab, WorkspaceTabMenuSource.LONG_PRESS)
                                            }
                                        },
                                        onDragCancel = {
                                            if (dragStarted) {
                                                if (tab.workspaceId == state.workspaceId) {
                                                    draggedReorderTab = null
                                                    reorderTargetIndex = null
                                                } else {
                                                    onTabDragCancel()
                                                }
                                            }
                                        },
                                    )
                                }
                                .padding(start = 6.dp, end = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier
                                    .width(3.dp)
                                    .height(22.dp)
                                    .background(if (focused) focusedContentColor else paneColor.copy(alpha = 0.65f)),
                            )
                            Text(
                                title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(start = 6.dp),
                                color = when {
                                    focused -> focusedContentColor
                                    visible -> MaterialTheme.colorScheme.onSecondaryContainer
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                            if (focused || presentation.showCloseForInactiveTabs) {
                                Box(
                                    modifier = Modifier
                                        .width(48.dp)
                                        .height(48.dp)
                                        .testTag("workspace-tab-close-slot:${tab.tabId.value}"),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    LavaTooltip(text = stringResource(R.string.workspace_close_tab)) {
                                        LavaIconButton(
                                            onClick = { onClose(tab) },
                                            contentDescription = stringResource(R.string.workspace_close_tab),
                                            contentColor = if (focused) focusedContentColor else null,
                                            modifier = Modifier
                                                .graphicsLayer { alpha = if (focused) 1f else 0.72f }
                                                .automationTag(AutomationTags.workspaceTabClose(tab.tabId.value)),
                                        ) {
                                            Icon(Icons.Default.Close, contentDescription = null)
                                        }
                                    }
                                }
                            }
                            if (presentation.showMoreAction) {
                                Box(
                                    modifier = Modifier
                                        .width(48.dp)
                                        .height(48.dp)
                                        .testTag("workspace-tab-more-anchor:${tab.tabId.value}"),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    LavaTooltip(text = stringResource(R.string.workspace_tab_actions)) {
                                        LavaIconButton(
                                            onClick = { openMenu(tab, WorkspaceTabMenuSource.MORE) },
                                            contentDescription = stringResource(R.string.workspace_tab_actions),
                                            contentColor = if (focused) focusedContentColor else null,
                                        ) {
                                            Icon(Icons.Default.MoreVert, contentDescription = null)
                                        }
                                    }
                                    LavaMenu(
                                        expanded = menuTab == tab && menuSource == WorkspaceTabMenuSource.MORE,
                                        onDismissRequest = ::dismissMenu,
                                        actions = tabActions,
                                        modifier = Modifier.testTag("workspace-tab-more-menu:${tab.tabId.value}"),
                                    )
                                }
                            }
                            LavaMenu(
                                expanded = menuTab == tab && menuSource == WorkspaceTabMenuSource.LONG_PRESS,
                                onDismissRequest = ::dismissMenu,
                                actions = tabActions,
                                modifier = Modifier.testTag("workspace-tab-long-press-menu:${tab.tabId.value}"),
                            )
                        }
                    }
                    val draggedInGroup = draggedReorderTab?.takeIf {
                        it.workspaceId == workspace.workspaceId && it.paneId in workspace.panes
                    }
                    if (draggedInGroup != null) {
                        val remainingCount = workspace.panes.getValue(draggedInGroup.paneId).tabIds.size - 1
                        if (reorderTargetIndex == remainingCount) {
                            Box(
                                Modifier
                                    .width(3.dp)
                                    .height(30.dp)
                                    .background(MaterialTheme.colorScheme.primary),
                            )
                        }
                    }
                }
                }
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 8.dp)
                        .width(48.dp)
                        .height(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    LavaTooltip(text = stringResource(R.string.workspace_collapse_tab_bar)) {
                        LavaIconButton(
                            onClick = { onCollapsedChange(true) },
                            contentDescription = stringResource(R.string.workspace_collapse_tab_bar),
                            modifier = Modifier.automationTag(AutomationTags.workspaceActionCollapseTabs),
                        ) {
                            Icon(Icons.Default.KeyboardArrowUp, contentDescription = null)
                        }
                    }
                }
            }
        }
    }
}

// Secondary and tertiary repeat primary in the Lava schemes, so the other panes are told apart by
// two greys of different weight rather than by hue. The pane edges use it too, so a tab's marker
// matches the edge of the pane it belongs to.
@Composable
internal fun workspacePaneColor(slot: Int) = with(MaterialTheme.colorScheme) {
    listOf(primary, onSurfaceVariant, outline)[slot.mod(3)]
}

private fun reorderInsertionIndex(
    tabIds: List<com.lavacrafter.notes.workspace.TabId>,
    sourceTabId: com.lavacrafter.notes.workspace.TabId,
    bounds: Map<String, Rect>,
    pointer: Offset,
): Int? {
    val remaining = tabIds.filterNot { it == sourceTabId }
    val rects = remaining.mapNotNull { tabId -> bounds[tabId.value] }
    if (remaining.isEmpty() || rects.size != remaining.size) return null
    val groupBounds = Rect(
        left = rects.minOf { it.left },
        top = rects.minOf { it.top } - 24f,
        right = rects.maxOf { it.right },
        bottom = rects.maxOf { it.bottom } + 24f,
    )
    if (!groupBounds.contains(pointer)) return null
    return remaining.indexOfFirst { tabId -> pointer.x < requireNotNull(bounds[tabId.value]).center.x }
        .let { if (it < 0) remaining.size else it }
}
