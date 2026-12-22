// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Note
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Description
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.takeOrElse
import com.lavacrafter.notes.R
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.ui.design.LocalLavaMotion
import com.lavacrafter.notes.ui.design.component.LavaIconButton
import com.lavacrafter.notes.ui.design.component.LavaSegment
import com.lavacrafter.notes.ui.design.component.LavaSegmentedSelector
import com.lavacrafter.notes.ui.toolbar.ToolbarColors

/** The sidebar's tabs, in the order they are shown. */
internal enum class CanvasSidebarMode {
    Pages,
    Notes,
    Tasks,
}

/** Why the sidebar closed. Only a close by a touch that goes on to draw skips the exit motion. */
internal enum class SidebarCloseReason {
    Toggle,
    Back,
    PaperTouch,
    Swipe,
    NoteOpened,
    ReadingMode,
    DragOut,
    OtherPanel,
}

/** The heights a bottom sheet sidebar rests at. */
internal enum class SidebarSheetHeight { Half, Full }

internal typealias CanvasSidebarContent = @Composable BoxScope.() -> Unit

/**
 * The editor sidebar's state, one per workspace and shared by its panes. The frame only draws it;
 * every way of closing the sidebar goes through [close].
 */
@Stable
internal class CanvasSidebarHostState(initialMode: CanvasSidebarMode = CanvasSidebarMode.Pages) {
    var visible by mutableStateOf(false)
        private set

    /** Kept composed while hidden, for a note dragged out of it: the drag gesture lives in the sidebar. */
    var keepComposed by mutableStateOf(false)
    var mode by mutableStateOf(initialMode)

    /** The branch list, opened from the row above the page list, in its place. */
    var showingBranches by mutableStateOf(false)

    /** Only for the bottom sheet: it opens at half height. */
    var sheetHeight by mutableStateOf(SidebarSheetHeight.Half)

    /**
     * The open sidebar covers the button that floats over the page and shows its own in the same place.
     * Only the one in use is there for accessibility and focus. Set by the workspace's frame.
     */
    var holdsToggle by mutableStateOf(false)

    /** Set with a close that hides the sidebar at once: the frame removes it in the same frame. */
    var closedWithoutAnimation by mutableStateOf(false)
        private set

    fun open() {
        if (visible) return
        closedWithoutAnimation = false
        showingBranches = false
        sheetHeight = SidebarSheetHeight.Half
        visible = true
    }

    /**
     * Closes the sidebar. Cheap when it is already closed: the canvas calls it on every touch down.
     * A touch on the page draws at once, and a sidebar sliding out would cover the stroke, so that
     * close, like hiding the sidebar under a dragged note, has no exit motion.
     */
    fun close(reason: SidebarCloseReason) {
        if (!visible) return
        // Set first, in the same snapshot as visible.
        closedWithoutAnimation = reason == SidebarCloseReason.PaperTouch || reason == SidebarCloseReason.DragOut
        visible = false
    }

    fun toggle() {
        if (visible) close(SidebarCloseReason.Toggle) else open()
    }

    companion object {
        /** Keeps the tab only: after a restore the sidebar starts closed. */
        val Saver: Saver<CanvasSidebarHostState, String> = Saver(
            save = { it.mode.name },
            restore = { saved ->
                CanvasSidebarHostState(CanvasSidebarMode.entries.firstOrNull { it.name == saved } ?: CanvasSidebarMode.Pages)
            },
        )
    }
}

/** The sidebar state of a workspace; it remembers the tab across configuration changes and process death. */
@Composable
internal fun rememberCanvasSidebarHostState(): CanvasSidebarHostState =
    rememberSaveable(saver = CanvasSidebarHostState.Saver) { CanvasSidebarHostState() }

/** The header, the tabs and the page row would leave a lower sidebar less than half its height for the list. */
private val COMPACT_HEADER_BELOW_HEIGHT = 360.dp

/**
 * The same limit for a card that holds the sidebar button. It starts 60dp higher, which a phone held
 * sideways should gain for the list, not for the page row.
 */
private val COMPACT_HEADER_WITH_TOGGLE_BELOW_HEIGHT = 420.dp

/**
 * The height the sidebar comes to rest at, where that differs from the one it is laid out at while it
 * moves. The header goes by it, or it would change its rows and back when the sheet springs open.
 */
internal val LocalSidebarRestingHeight = compositionLocalOf { Dp.Unspecified }

/** From the card's edges to its sidebar button, which lies exactly over the one floating on the page. */
private val TOGGLE_INSET = 4.dp

@Composable
internal fun CanvasSidebar(
    mode: CanvasSidebarMode,
    onModeChange: (CanvasSidebarMode) -> Unit,
    notesContent: @Composable () -> Unit,
    pagesContent: @Composable () -> Unit,
    branchesContent: @Composable () -> Unit,
    showingBranches: Boolean,
    onShowingBranchesChange: (Boolean) -> Unit,
    tasksContent: @Composable () -> Unit = {},
    /** Above the tabs; asked to be compact where the sidebar is low. */
    header: @Composable (compact: Boolean) -> Unit = {},
    /** Above the page list, unless the header is compact and shows the same. */
    pageRow: @Composable () -> Unit = {},
    /** The sidebar button at the start of the header, in a card that covers the floating one. */
    toggle: (@Composable BoxScope.() -> Unit)? = null,
) {
    val motion = LocalLavaMotion.current
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val compactHeader = LocalSidebarRestingHeight.current.takeOrElse { maxHeight } < if (toggle != null) COMPACT_HEADER_WITH_TOGGLE_BELOW_HEIGHT else COMPACT_HEADER_BELOW_HEIGHT
        Column(modifier = Modifier.fillMaxSize()) {
            Row {
                if (toggle != null) Box(Modifier.padding(start = TOGGLE_INSET, top = TOGGLE_INSET), content = toggle)
                Box(Modifier.weight(1f)) { header(compactHeader) }
            }
            val options = listOf(
                LavaSegment(
                    value = CanvasSidebarMode.Pages,
                    label = stringResource(R.string.canvas_sidebar_pages),
                    icon = Icons.Default.Description,
                    labelStyle = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                ),
                LavaSegment(
                    value = CanvasSidebarMode.Notes,
                    label = stringResource(R.string.canvas_sidebar_notes),
                    icon = Icons.AutoMirrored.Filled.Note,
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
            // Three tabs fit one row in the card and in a phone's sheet; long labels end in an ellipsis.
            LavaSegmentedSelector(
                options = options,
                selected = mode,
                onSelectionChange = onModeChange,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                optionModifier = { Modifier.automationTag("canvas-sidebar-action-show-${it.name.lowercase()}") },
                // Neutral like the toolbar's selected tool.
                selectedContainerColor = ToolbarColors.selectedContainer,
                selectedContentColor = ToolbarColors.content,
                selectedBorderColor = Color.Transparent,
            )

            AnimatedContent(
                targetState = mode,
                transitionSpec = { fadeIn(motion.fastEffects()) togetherWith fadeOut(motion.fastEffects()) },
                modifier = Modifier.fillMaxSize(),
                label = "canvas-sidebar-tab",
            ) { shownMode ->
                Box(modifier = Modifier.fillMaxSize()) {
                    when (shownMode) {
                        CanvasSidebarMode.Pages -> PagesTab(
                            pageRow = { if (!compactHeader) pageRow() },
                            pagesContent = pagesContent,
                            branchesContent = branchesContent,
                            showingBranches = showingBranches,
                            onShowingBranchesChange = onShowingBranchesChange,
                        )
                        CanvasSidebarMode.Notes -> notesContent()
                        CanvasSidebarMode.Tasks -> tasksContent()
                    }
                }
            }
        }
    }
}

/** The page list, or the note's branches in its place with a way back. */
@Composable
private fun PagesTab(
    pageRow: @Composable () -> Unit,
    pagesContent: @Composable () -> Unit,
    branchesContent: @Composable () -> Unit,
    showingBranches: Boolean,
    onShowingBranchesChange: (Boolean) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        if (showingBranches) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LavaIconButton(
                    onClick = { onShowingBranchesChange(false) },
                    contentDescription = stringResource(R.string.canvas_sidebar_back_to_pages),
                    modifier = Modifier.automationTag(AutomationTags.canvasSidebarBackToPages),
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                }
                Text(
                    text = stringResource(R.string.canvas_sidebar_pages),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(Modifier.fillMaxSize()) { branchesContent() }
        } else {
            pageRow()
            Box(Modifier.fillMaxSize()) { pagesContent() }
        }
    }
}
