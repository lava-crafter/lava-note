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

internal typealias CanvasSidebarContent = @Composable BoxScope.() -> Unit

/**
 * The editor sidebar's state, one per workspace and shared by its panes. The frame only draws it;
 * every way of closing the sidebar goes through [close].
 */
@Stable
internal class CanvasSidebarHostState {
    var visible by mutableStateOf(false)
        private set

    /** Kept composed while hidden, for a note dragged out of it: the drag gesture lives in the sidebar. */
    var keepComposed by mutableStateOf(false)
    var mode by mutableStateOf(CanvasSidebarMode.Notes)

    /** Set with a close that hides the sidebar at once: the frame removes it in the same frame. */
    var closedWithoutAnimation by mutableStateOf(false)
        private set

    fun open() {
        if (visible) return
        closedWithoutAnimation = false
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
