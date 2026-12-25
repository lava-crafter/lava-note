// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.lavacrafter.notes.workspace.PaneId
import com.lavacrafter.notes.workspace.SplitDirection

internal sealed interface WorkspaceDropHit {
    data object None : WorkspaceDropHit
    data object Cancel : WorkspaceDropHit
    data class Pane(
        val paneId: PaneId,
        val direction: SplitDirection,
        val enabled: Boolean,
        val paneBounds: Rect,
        val previewBounds: Rect,
    ) : WorkspaceDropHit
}

internal fun resolveWorkspaceDropTarget(
    pointer: Offset,
    workspaceBounds: Rect,
    paneBounds: Map<PaneId, Rect>,
    cancelAreaHeightPx: Float,
    /** The tab bar, which lies over the page: letting go of a tab there is no split. */
    tabBarBounds: Rect? = null,
    allowedDirections: (PaneId) -> Set<SplitDirection>,
): WorkspaceDropHit {
    if (pointer.x !in workspaceBounds.left..workspaceBounds.right || pointer.y !in workspaceBounds.top..workspaceBounds.bottom) {
        return WorkspaceDropHit.None
    }
    if (pointer.y >= workspaceBounds.bottom - cancelAreaHeightPx) return WorkspaceDropHit.Cancel
    if (tabBarBounds?.contains(pointer) == true) return WorkspaceDropHit.None
    val pane = paneBounds.entries.firstOrNull { (_, bounds) -> bounds.contains(pointer) } ?: return WorkspaceDropHit.None
    val bounds = pane.value
    if (bounds.width <= 0f || bounds.height <= 0f) return WorkspaceDropHit.None
    val distances = mapOf(
        SplitDirection.Left to ((pointer.x - bounds.left) / bounds.width),
        SplitDirection.Right to ((bounds.right - pointer.x) / bounds.width),
        SplitDirection.Top to ((pointer.y - bounds.top) / bounds.height),
        SplitDirection.Bottom to ((bounds.bottom - pointer.y) / bounds.height),
    )
    val direction = distances.minBy { it.value }.key
    val preview = when (direction) {
        SplitDirection.Left -> Rect(bounds.left, bounds.top, bounds.center.x, bounds.bottom)
        SplitDirection.Right -> Rect(bounds.center.x, bounds.top, bounds.right, bounds.bottom)
        SplitDirection.Top -> Rect(bounds.left, bounds.top, bounds.right, bounds.center.y)
        SplitDirection.Bottom -> Rect(bounds.left, bounds.center.y, bounds.right, bounds.bottom)
    }
    return WorkspaceDropHit.Pane(
        paneId = pane.key,
        direction = direction,
        enabled = direction in allowedDirections(pane.key),
        paneBounds = bounds,
        previewBounds = preview,
    )
}
