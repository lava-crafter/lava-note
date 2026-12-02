// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class WorkspaceTabPresentationTest {
    @Test
    fun `tab presentation uses actual width thresholds`() {
        assertEquals(WorkspaceTabPresentation.COMPACT, resolveWorkspaceTabPresentation(360.dp))
        assertEquals(WorkspaceTabPresentation.MEDIUM, resolveWorkspaceTabPresentation(600.dp))
        assertEquals(WorkspaceTabPresentation.MEDIUM, resolveWorkspaceTabPresentation(839.dp))
        assertEquals(WorkspaceTabPresentation.EXPANDED, resolveWorkspaceTabPresentation(840.dp))
        assertEquals(WorkspaceTabPresentation.EXPANDED, resolveWorkspaceTabPresentation(1200.dp))
    }

    @Test
    fun `tab presentation keeps its width and action contracts`() {
        assertEquals(104.dp, WorkspaceTabPresentation.COMPACT.minTabWidth)
        assertEquals(160.dp, WorkspaceTabPresentation.COMPACT.maxTabWidth)
        assertEquals(false, WorkspaceTabPresentation.COMPACT.showCloseForInactiveTabs)
        assertEquals(false, WorkspaceTabPresentation.COMPACT.showMoreAction)

        assertEquals(120.dp, WorkspaceTabPresentation.MEDIUM.minTabWidth)
        assertEquals(210.dp, WorkspaceTabPresentation.MEDIUM.maxTabWidth)
        assertEquals(true, WorkspaceTabPresentation.MEDIUM.showCloseForInactiveTabs)
        assertEquals(false, WorkspaceTabPresentation.MEDIUM.showMoreAction)

        assertEquals(140.dp, WorkspaceTabPresentation.EXPANDED.minTabWidth)
        assertEquals(240.dp, WorkspaceTabPresentation.EXPANDED.maxTabWidth)
        assertEquals(true, WorkspaceTabPresentation.EXPANDED.showCloseForInactiveTabs)
        assertEquals(true, WorkspaceTabPresentation.EXPANDED.showMoreAction)
    }
}
