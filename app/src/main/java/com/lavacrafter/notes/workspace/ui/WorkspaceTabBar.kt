// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.ui.design.component.LavaContextAction
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.LavaMenu
import com.lavacrafter.notes.ui.design.component.LavaTooltip
import com.lavacrafter.notes.ui.design.component.lavaFocusIndicator
import com.lavacrafter.notes.ui.design.component.longPressMenuOrDrag
import com.lavacrafter.notes.ui.design.component.opensContextMenu
import com.lavacrafter.notes.ui.toolbar.ToolbarColors
import com.lavacrafter.notes.workspace.WorkspaceId
import com.lavacrafter.notes.workspace.WorkspaceManagerState
import com.lavacrafter.notes.workspace.WorkspaceState
import com.lavacrafter.notes.workspace.WorkspaceTabRef
import com.lavacrafter.notes.workspace.leafPaneIdsInVisualOrder

internal object WorkspaceTabBarDefaults {
    /** What it takes on the screen; the bar itself is drawn a little lower. */
    val height = 48.dp
    val margin = 6.dp
    val maxWidth = 480.dp

    /** Beside the toolbar only with room for at least this; below it otherwise. */
    val leastWidthBesideToolbar = 200.dp
    internal val collapseButtonWidth = 48.dp
    internal val groupGap = 12.dp
    internal val tabGap = 2.dp
}

/**
 * The widths of [count] tabs in [available]. Two or three share it evenly. Of more the [current] one stays
 * wide and the others give way, down to a width that still shows a few characters; then the bar scrolls.
 */
internal fun workspaceTabWidths(count: Int, current: Int, available: Dp): List<Dp> {
    if (count <= 0) return emptyList()
    val gaps = WorkspaceTabBarDefaults.tabGap * (count - 1)
    if (count <= 3) return List(count) { ((available - gaps) / count).coerceIn(64.dp, 160.dp) }
    val other = ((available - gaps - 96.dp) / (count - 1)).coerceIn(48.dp, 120.dp)
    return List(count) { if (it == current) maxOf(96.dp, other) else other }
}

/** The titles as short tabs show them: without a beginning that another title shares, if that is long. */
internal fun workspaceTabLabels(titles: List<String>): List<String> = titles.mapIndexed { index, title ->
    val shared = titles.filterIndexed { other, _ -> other != index }.maxOfOrNull { it.commonPrefixWith(title).length } ?: 0
    // The same title twice has nothing that differs.
    if (shared < MIN_SHARED_TITLE || shared >= title.length) return@mapIndexed title
    var start = shared
    // Not in the middle of a word or a number: "Lecture 10" and "Lecture 12" end in 10 and 12.
    fun Char.isLatinLetter() = code < 0x2E80 && isLetter()
    while (start > 0 && (title[start - 1].isDigit() || title[start].isLatinLetter() && title[start - 1].isLatinLetter())) start--
    if (start < MIN_SHARED_TITLE) title else "…" + title.substring(start).trimStart()
}

private const val MIN_SHARED_TITLE = 4

/**
 * How much of the top of a pane at [pane] the tab bar at [tabs] lies over, both in the root's coordinates.
 * A canvas runs on under the bar and keeps its place; another page has controls there and starts below it.
 */
internal fun heightUnderTabBar(pane: Rect?, tabs: Rect?): Float =
    if (pane == null || tabs == null || !pane.overlaps(tabs)) 0f else (tabs.bottom - pane.top).coerceAtLeast(0f)

/** Where the tab bar goes, from the top end corner of the editor, and the most width it can take. */
internal data class WorkspaceTabBarPlacement(val top: Dp, val end: Dp, val maxWidth: Dp)

/**
 * The bar is at the top end: beside the toolbar if that leaves room, else below it. [toolbar] is in the
 * editor's own coordinates; null while there is none. An upright toolbar has the bar on its wider side.
 * [insetTop] and [insetEnd] are what a display cutout takes; the toolbar and the page do not mind it.
 */
internal fun workspaceTabBarPlacement(
    editorWidth: Dp,
    regions: CanvasChromeRegions,
    toolbar: DpBounds?,
    insetTop: Dp = 0.dp,
    insetEnd: Dp = 0.dp,
): WorkspaceTabBarPlacement {
    val margin = WorkspaceTabBarDefaults.margin
    val height = WorkspaceTabBarDefaults.height
    val highest = maxOf(margin, insetTop)
    val end = maxOf(regions.rightChromeWidth, insetEnd) + margin
    // The sidebar button floats at the other corner unless it is on a docked toolbar.
    val across = (editorWidth - regions.leftChromeWidth - end - 72.dp).coerceIn(0.dp, WorkspaceTabBarDefaults.maxWidth)
    val besideDock = regions.topChromeHeight > 0.dp
    // In a band that is kept free without a toolbar in it.
    if (toolbar == null) return WorkspaceTabBarPlacement(if (besideDock) ((regions.topChromeHeight - height) / 2).coerceAtLeast(0.dp) else highest, end, across)
    if (!besideDock && toolbar.top >= highest + height) return WorkspaceTabBarPlacement(highest, end, across)
    val free = editorWidth - end - toolbar.right - 8.dp
    val upright = !besideDock && toolbar.bottom - toolbar.top > toolbar.right - toolbar.left
    val endBefore = maxOf(editorWidth - toolbar.left + 8.dp, end)
    val freeBefore = if (upright) editorWidth - regions.leftChromeWidth - endBefore - 72.dp else 0.dp
    if (free >= WorkspaceTabBarDefaults.leastWidthBesideToolbar || upright && free >= freeBefore) {
        val center = if (besideDock) regions.topChromeHeight / 2 else (toolbar.top + minOf(toolbar.bottom, toolbar.top + 56.dp)) / 2
        val top = (center - height / 2).coerceAtLeast(if (besideDock) 0.dp else highest)
        return WorkspaceTabBarPlacement(top, end, free.coerceIn(0.dp, WorkspaceTabBarDefaults.maxWidth))
    }
    if (upright) return WorkspaceTabBarPlacement(highest, endBefore, freeBefore.coerceIn(0.dp, WorkspaceTabBarDefaults.maxWidth))
    val below = if (besideDock) regions.topChromeHeight else toolbar.bottom
    return WorkspaceTabBarPlacement(maxOf(below + margin, highest), end, across)
}

internal data class DpBounds(val left: Dp, val top: Dp, val right: Dp, val bottom: Dp)

/** The tabs of all open workspaces: each workspace's together, its panes in visual order. */
internal fun WorkspaceManagerState.tabGroups(): List<Pair<WorkspaceState, List<WorkspaceTabRef>>> = workspaces.values.map { workspace ->
    workspace to workspace.layout.leafPaneIdsInVisualOrder().flatMap { paneId ->
        workspace.panes[paneId]?.tabIds.orEmpty().mapNotNull { tabId ->
            workspace.tabs[tabId]?.let { tab -> WorkspaceTabRef(workspace.workspaceId, paneId, tabId, tab.noteId) }
        }
    }
}.filter { it.second.isNotEmpty() }

private fun WorkspaceManagerState.focusedTab(): WorkspaceTabRef? {
    val workspace = workspaces[activeWorkspaceId] ?: return null
    val tabId = workspace.panes[workspace.focusedPaneId]?.activeTabId ?: return null
    return workspace.tabs[tabId]?.let { WorkspaceTabRef(workspace.workspaceId, workspace.focusedPaneId, tabId, it.noteId) }
}

/**
 * The open notes in a small bar over the page, [maxWidth] wide at most, or [collapsed] to a button with
 * their number. A tap goes to a tab, or shows it in the focused pane of a split page ([com.lavacrafter.notes.workspace.WorkspaceViewModel.showTab]), a long press opens its menu, and a drag after a long press moves it:
 * within its pane, or, for a tab of another workspace, onto the page to split it.
 */
@Composable
internal fun WorkspaceTabBar(
    state: WorkspaceState,
    managerState: WorkspaceManagerState,
    collapsed: Boolean,
    onActivate: (WorkspaceTabRef) -> Unit,
    /** To the next tab or the one before while collapsed. It must leave the order as it is, or the way back is another one. */
    onStep: (WorkspaceTabRef) -> Unit = onActivate,
    onClose: (WorkspaceTabRef) -> Unit,
    onDuplicate: (WorkspaceTabRef) -> Unit,
    onTabReorder: (WorkspaceTabRef, Int) -> Unit = { _, _ -> },
    onTabDragStart: (WorkspaceTabRef, String, Offset) -> Unit,
    onTabDrag: (Offset) -> Unit,
    onTabDragEnd: () -> Unit,
    onTabDragCancel: () -> Unit,
    onCollapsedChange: (Boolean) -> Unit,
    onSetPinned: (WorkspaceId, Boolean) -> Unit = { _, _ -> },
    maxWidth: Dp = WorkspaceTabBarDefaults.maxWidth,
    modifier: Modifier = Modifier,
) {
    if (managerState.globalTabCount <= 1) return
    val groups = managerState.tabGroups()
    val tabs = groups.flatMap { it.second }
    val focused = managerState.focusedTab()
    Surface(
        modifier = modifier.padding(vertical = 4.dp),
        shape = MaterialTheme.shapes.medium,
        color = ToolbarColors.container,
        contentColor = ToolbarColors.content,
        border = androidx.compose.foundation.BorderStroke(1.dp, ToolbarColors.outline),
    ) {
        if (collapsed) {
            CollapsedTabs(tabs, tabs.indexOf(focused), onStep, onExpand = { onCollapsedChange(false) })
        } else {
            Row(Modifier.height(40.dp).widthIn(max = maxWidth), verticalAlignment = Alignment.CenterVertically) {
                TabRow(
                    state, groups, tabs, focused,
                    available = maxWidth - WorkspaceTabBarDefaults.collapseButtonWidth - WorkspaceTabBarDefaults.groupGap * (groups.size - 1) - 4.dp,
                    onActivate, onClose, onDuplicate, onTabReorder, onTabDragStart, onTabDrag, onTabDragEnd, onTabDragCancel, onSetPinned,
                    Modifier.weight(1f, fill = false),
                )
                LavaTooltip(text = stringResource(R.string.workspace_collapse_tab_bar)) {
                    LavaIconButton(
                        onClick = { onCollapsedChange(true) },
                        contentDescription = stringResource(R.string.workspace_collapse_tab_bar),
                        contentColor = ToolbarColors.content,
                        modifier = Modifier.automationTag(AutomationTags.workspaceActionCollapseTabs),
                    ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) }
                }
            }
        }
    }
}

/** The number of tabs. A tap shows them; a swipe to the side goes to the next one or the one before. */
@Composable
private fun CollapsedTabs(tabs: List<WorkspaceTabRef>, focusedIndex: Int, onStep: (WorkspaceTabRef) -> Unit, onExpand: () -> Unit) {
    val description = stringResource(R.string.workspace_expand_tab_bar)
    val count = stringResource(R.string.workspace_tab_position, focusedIndex + 1, tabs.size)
    val next = stringResource(R.string.workspace_next_tab)
    val previous = stringResource(R.string.workspace_previous_tab)
    fun step(by: Int): Boolean = tabs.getOrNull(focusedIndex + by)?.let { onStep(it); true } ?: false
    // A lambda: a reference to the function would count as the same one with another tab focused.
    val currentStep by rememberUpdatedState { by: Int -> step(by) }
    LavaTooltip(text = description) {
        Box(
            Modifier
                .size(48.dp, 40.dp)
                .automationTag(AutomationTags.workspaceActionExpandTabs)
                .lavaFocusIndicator()
                .pointerInput(Unit) {
                    var distance = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { distance = 0f },
                        onDragEnd = { if (kotlin.math.abs(distance) >= 24.dp.toPx()) currentStep(if (distance < 0f) 1 else -1) },
                    ) { change, amount ->
                        change.consume()
                        distance += amount
                    }
                }
                .clickable(role = Role.Button, onClick = onExpand)
                .semantics {
                    contentDescription = "$description, $count"
                    customActions = listOf(CustomAccessibilityAction(next) { step(1) }, CustomAccessibilityAction(previous) { step(-1) })
                },
            contentAlignment = Alignment.Center,
        ) { Text(tabs.size.toString(), style = MaterialTheme.typography.titleSmall) }
    }
}

@Composable
private fun TabRow(
    state: WorkspaceState,
    groups: List<Pair<WorkspaceState, List<WorkspaceTabRef>>>,
    tabs: List<WorkspaceTabRef>,
    focused: WorkspaceTabRef?,
    available: Dp,
    onActivate: (WorkspaceTabRef) -> Unit,
    onClose: (WorkspaceTabRef) -> Unit,
    onDuplicate: (WorkspaceTabRef) -> Unit,
    onTabReorder: (WorkspaceTabRef, Int) -> Unit,
    onTabDragStart: (WorkspaceTabRef, String, Offset) -> Unit,
    onTabDrag: (Offset) -> Unit,
    onTabDragEnd: () -> Unit,
    onTabDragCancel: () -> Unit,
    onSetPinned: (WorkspaceId, Boolean) -> Unit,
    modifier: Modifier,
) {
    var menuTab by remember { mutableStateOf<WorkspaceTabRef?>(null) }
    var moving by remember { mutableStateOf<WorkspaceTabRef?>(null) }
    var moveIndex by remember { mutableStateOf<Int?>(null) }
    val tabBounds = remember { mutableStateMapOf<String, Rect>() }
    var rowBounds by remember { mutableStateOf(Rect.Zero) }
    // A tab can go while it is dragged.
    LaunchedEffect(tabs) {
        if (moving != null && moving !in tabs) {
            moving = null
            moveIndex = null
        }
    }
    val focusedIndex = tabs.indexOf(focused)
    val widths = workspaceTabWidths(tabs.size, focusedIndex, available)
    val fallback = R.string.workspace_note_fallback
    val titles = groups.flatMap { (workspace, group) ->
        group.map { tab -> workspace.tabs[tab.tabId]?.title?.takeIf(String::isNotBlank) ?: stringResource(fallback, tab.noteId) }
    }
    val shortened = workspaceTabLabels(titles)
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelLarge
    val fullWidths = remember(titles, labelStyle, measurer) { titles.map { measurer.measure(it, labelStyle, maxLines = 1).size.width } }
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    // A tab opened or chosen from elsewhere comes into view.
    LaunchedEffect(focused, tabs.size, widths) {
        if (focusedIndex < 0) return@LaunchedEffect
        val group = groups.indexOfFirst { focused in it.second }
        with(density) {
            val start = (widths.take(focusedIndex).fold(0.dp) { sum, width -> sum + width + WorkspaceTabBarDefaults.tabGap } +
                WorkspaceTabBarDefaults.groupGap * group).roundToPx()
            val end = start + widths[focusedIndex].roundToPx()
            if (start < scroll.value) scroll.animateScrollTo(start) else if (end > scroll.value + scroll.viewportSize) scroll.animateScrollTo(end - scroll.viewportSize)
        }
    }
    Row(modifier.onGloballyPositioned { rowBounds = it.boundsInRoot() }.horizontalScroll(scroll).padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        groups.forEachIndexed { groupIndex, (workspace, group) -> key(workspace.workspaceId.value) {
            if (groupIndex > 0) Spacer(Modifier.width(WorkspaceTabBarDefaults.groupGap))
            Row(
                Modifier.testTag("workspace-tab-group:${workspace.workspaceId.value}"),
                horizontalArrangement = Arrangement.spacedBy(WorkspaceTabBarDefaults.tabGap),
            ) {
                // Keyed: the gesture on a tab stays with it when others come or go.
                group.forEach { tab -> key(tab.tabId.value) {
                    val index = tabs.indexOf(tab)
                    val pane = workspace.panes.getValue(tab.paneId)
                    val indexInPane = pane.tabIds.indexOf(tab.tabId)
                    val shown = pane.activeTabId == tab.tabId && workspace.workspaceId == state.workspaceId
                    val dropBefore = moving?.let { moved ->
                        moved.workspaceId == tab.workspaceId && moved.paneId == tab.paneId && moveIndex != null &&
                            pane.tabIds.filterNot { it == moved.tabId }.indexOf(tab.tabId) == moveIndex
                    } == true
                    WorkspaceTab(
                        tab = tab,
                        title = titles[index],
                        // The whole title where it fits, with room for the padding and the pane's dot.
                        label = if (with(density) { (widths[index] - 24.dp).toPx() } >= fullWidths[index]) titles[index] else shortened[index],
                        width = widths[index],
                        focused = tab == focused,
                        shown = shown,
                        // Only where the page is split does it matter which part a tab is in.
                        paneColor = workspacePaneColor(pane.colorSlot).takeIf { workspace.panes.size > 1 },
                        dropBefore = dropBefore,
                        moving = moving == tab,
                        menuOpen = menuTab == tab,
                        onMenuOpenChange = { menuTab = if (it) tab else null },
                        actions = tabActions(tab, indexInPane, pane.tabIds.lastIndex, workspace.metadata.isPinned, onClose, onDuplicate, onTabReorder, onSetPinned),
                        onActivate = { onActivate(tab) },
                        onBounds = { tabBounds[tab.tabId.value] = it },
                        onDragStart = { pointer ->
                            if (tab.workspaceId == state.workspaceId) moving = tab else onTabDragStart(tab, titles[index], pointer)
                        },
                        onDrag = { pointer ->
                            if (moving == tab) moveIndex = reorderInsertionIndex(pane.tabIds, tab.tabId, tabBounds, rowBounds, pointer) else onTabDrag(pointer)
                        },
                        onDragEnd = {
                            if (moving == tab) {
                                moveIndex?.let { onTabReorder(tab, it) }
                                moving = null
                                moveIndex = null
                            } else {
                                onTabDragEnd()
                            }
                        },
                        onDragCancel = {
                            if (moving == tab) {
                                moving = null
                                moveIndex = null
                            } else {
                                onTabDragCancel()
                            }
                        },
                    )
                } }
                val movedHere = moving?.takeIf { it.workspaceId == workspace.workspaceId && it.paneId in workspace.panes }
                if (movedHere != null && moveIndex == workspace.panes.getValue(movedHere.paneId).tabIds.size - 1) {
                    Box(Modifier.width(3.dp).height(32.dp).background(MaterialTheme.colorScheme.primary))
                }
            }
        } }
    }
}

@Composable
private fun tabActions(
    tab: WorkspaceTabRef,
    index: Int,
    lastIndex: Int,
    pinned: Boolean,
    onClose: (WorkspaceTabRef) -> Unit,
    onDuplicate: (WorkspaceTabRef) -> Unit,
    onTabReorder: (WorkspaceTabRef, Int) -> Unit,
    onSetPinned: (WorkspaceId, Boolean) -> Unit,
): List<LavaContextAction> = listOfNotNull(
    LavaContextAction(
        "close-${tab.tabId.value}", stringResource(R.string.workspace_close_tab), { onClose(tab) },
        modifier = Modifier.automationTag(AutomationTags.workspaceTabClose(tab.tabId.value)),
    ),
    LavaContextAction(
        "duplicate-${tab.tabId.value}", stringResource(R.string.workspace_duplicate), { onDuplicate(tab) },
        modifier = Modifier.automationTag(AutomationTags.workspaceTabDuplicate(tab.tabId.value)),
    ),
    LavaContextAction("move-left-${tab.tabId.value}", stringResource(R.string.workspace_move_tab_left), { onTabReorder(tab, index - 1) })
        .takeIf { index > 0 },
    LavaContextAction("move-right-${tab.tabId.value}", stringResource(R.string.workspace_move_tab_right), { onTabReorder(tab, index + 1) })
        .takeIf { index in 0 until lastIndex },
    LavaContextAction(
        "pin-${tab.tabId.value}", stringResource(if (pinned) R.string.workspace_unpin else R.string.workspace_pin), { onSetPinned(tab.workspaceId, !pinned) },
    ),
)

@Composable
private fun WorkspaceTab(
    tab: WorkspaceTabRef,
    title: String,
    label: String,
    width: Dp,
    focused: Boolean,
    shown: Boolean,
    paneColor: Color?,
    dropBefore: Boolean,
    moving: Boolean,
    menuOpen: Boolean,
    onMenuOpenChange: (Boolean) -> Unit,
    actions: List<LavaContextAction>,
    onActivate: () -> Unit,
    onBounds: (Rect) -> Unit,
    onDragStart: (Offset) -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
) {
    val shape = MaterialTheme.shapes.small
    val actionsLabel = stringResource(R.string.workspace_tab_actions)
    var bounds by remember { mutableStateOf(Rect.Zero) }
    Box(
        modifier = Modifier
            .width(width)
            .height(40.dp)
            .automationTag(AutomationTags.workspaceTab(tab.tabId.value))
            .onGloballyPositioned {
                // Also of a part that is scrolled out of view, which boundsInRoot leaves out.
                bounds = Rect(it.positionInRoot(), it.size.toSize())
                onBounds(bounds)
            }
            .graphicsLayer { alpha = if (moving) 0.5f else 1f }
            .longPressMenuOrDrag(
                onLongPress = { true },
                onMenu = { onMenuOpenChange(true) },
                onDragStart = { onDragStart(bounds.topLeft + it) },
                onDrag = { onDrag(bounds.topLeft + it) },
                onDragEnd = onDragEnd,
                onDragCancel = onDragCancel,
            )
            .padding(vertical = 3.dp)
            .lavaFocusIndicator()
            .clip(shape)
            .background(
                when {
                    focused -> ToolbarColors.selectedContainer
                    shown -> ToolbarColors.selectedContainer.copy(alpha = ToolbarColors.selectedContainer.alpha / 2)
                    else -> Color.Transparent
                },
            )
            .then(if (dropBefore) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, shape) else Modifier)
            .opensContextMenu { onMenuOpenChange(true) }
            .semantics {
                role = Role.Tab
                selected = focused
                contentDescription = title
                onLongClick(actionsLabel) { onMenuOpenChange(true); true }
            }
            .clickable(onClick = onActivate),
        contentAlignment = Alignment.Center,
    ) {
        Row(Modifier.fillMaxSize().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (paneColor != null) Box(Modifier.padding(end = 5.dp).size(6.dp).background(paneColor, androidx.compose.foundation.shape.CircleShape))
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color = if (focused || shown) ToolbarColors.content else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
        }
        LavaMenu(
            expanded = menuOpen,
            onDismissRequest = { onMenuOpenChange(false) },
            actions = actions,
            modifier = Modifier.testTag("workspace-tab-long-press-menu:${tab.tabId.value}"),
        )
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
    /** The part of the row that is in view. */
    visible: Rect,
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
    if (!groupBounds.contains(pointer) || pointer.x < visible.left || pointer.x >= visible.right) return null
    return remaining.indexOfFirst { tabId -> pointer.x < requireNotNull(bounds[tabId.value]).center.x }
        .let { if (it < 0) remaining.size else it }
}
