// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.lavacrafter.notes.workspace.PaneId
import com.lavacrafter.notes.workspace.SplitDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceDropTargetResolverTest {
    private val paneId = PaneId("pane")
    private val workspace = Rect(0f, 0f, 1000f, 800f)
    private val panes = mapOf(paneId to Rect(100f, 100f, 900f, 700f))

    @Test fun `nearest normalized pane edge selects direction`() {
        val hit = resolveWorkspaceDropTarget(
            pointer = Offset(110f, 400f),
            workspaceBounds = workspace,
            paneBounds = panes,
            cancelAreaHeightPx = 50f,
            allowedDirections = { SplitDirection.entries.toSet() },
        ) as WorkspaceDropHit.Pane

        assertEquals(SplitDirection.Left, hit.direction)
        assertEquals(Rect(100f, 100f, 500f, 700f), hit.previewBounds)
    }

    @Test fun `disabled target remains visible but cannot be committed`() {
        val hit = resolveWorkspaceDropTarget(
            pointer = Offset(890f, 400f),
            workspaceBounds = workspace,
            paneBounds = panes,
            cancelAreaHeightPx = 50f,
            allowedDirections = { setOf(SplitDirection.Top) },
        ) as WorkspaceDropHit.Pane

        assertEquals(SplitDirection.Right, hit.direction)
        assertFalse(hit.enabled)
    }

    @Test fun `letting go over the tab bar is no split`() {
        fun hit(pointer: Offset) = resolveWorkspaceDropTarget(
            pointer = pointer, workspaceBounds = workspace, paneBounds = mapOf(paneId to workspace), cancelAreaHeightPx = 50f,
            tabBarBounds = Rect(500f, 6f, 990f, 54f), allowedDirections = { SplitDirection.entries.toSet() },
        )
        assertEquals(WorkspaceDropHit.None, hit(Offset(700f, 30f)))
        assertTrue(hit(Offset(700f, 60f)) is WorkspaceDropHit.Pane)
    }

    @Test fun `bottom cancel area wins over pane hit`() {
        assertEquals(
            WorkspaceDropHit.Cancel,
            resolveWorkspaceDropTarget(
                pointer = Offset(500f, 775f),
                workspaceBounds = workspace,
                paneBounds = mapOf(paneId to workspace),
                cancelAreaHeightPx = 50f,
                allowedDirections = { SplitDirection.entries.toSet() },
            ),
        )
    }

    @Test fun `release position resolves the enabled target independently of an earlier preview`() {
        val hit = resolveWorkspaceDropTarget(
            pointer = Offset(890f, 400f),
            workspaceBounds = workspace,
            paneBounds = panes,
            cancelAreaHeightPx = 50f,
            allowedDirections = { setOf(SplitDirection.Right) },
        ) as WorkspaceDropHit.Pane

        assertEquals(SplitDirection.Right, hit.direction)
        assertTrue(hit.enabled)
    }
}
