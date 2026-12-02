// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test

class WorkspaceSnapshotCodecTest {
    @Test
    fun mathPagePositionsSurviveSessionEncodingAndRejectInvalidEntries() {
        val first = MathPageViewportSnapshot(7, 128f, 5.25, -8.75, 800f, 600f)
        val state = PaneDocumentViewState(mathNavigation = MathNavigationSnapshot(
            lastPageId = 7,
            viewports = mapOf(7L to first, 8L to first.copy(pageId = 8, scale = Float.NaN)),
        ))
        val restored = WorkspaceSnapshotCodec.decodeTabViewState(WorkspaceSnapshotCodec.encodeTabViewState(state))!!
        assertEquals(MathNavigationSnapshot(7, mapOf(7L to first)), restored.mathNavigation)
        assertEquals(MathNavigationSnapshot(), WorkspaceSnapshotCodec.decodeTabViewState(
            WorkspaceSnapshotCodec.encodeTabViewState(PaneDocumentViewState()),
        )!!.mathNavigation)
    }

    @Test
    fun roundTripPreservesStableIdsLayoutAndTabStateButNotCollapsedChrome() {
        val workspaceId = WorkspaceId("workspace-1")
        val tabId = TabId("tab-1")
        val state = WorkspaceState(
            workspaceId = workspaceId,
            metadata = WorkspaceMetadata(name = "Saved", isPinned = true, createdAtUtcMillis = 1L, updatedAtUtcMillis = 2L, lastActivatedAtUtcMillis = 3L),
            tabs = mapOf(
                tabId to WorkspaceTabState(
                    tabId = tabId,
                    noteId = 9L,
                    title = "Score",
                    persistedViewState = PaneDocumentViewState(
                        activeBranchId = "branch-b",
                        branchInitialized = true,
                        readingViewports = mapOf(
                            17L to ReadingPageViewportState(17L, 2.5f, 12.0, 24.0, fitMode = false)
                        ),
                        canvasViewport = CanvasViewportSnapshot(1.75f, 123.125, 456.875),
                    ),
                    tabOrderKey = 4L,
                )
            ),
            documents = mapOf(9L to WorkspaceDocument(9L, "Score")),
            panes = mapOf(ROOT_PANE_ID to WorkspacePaneState(ROOT_PANE_ID, listOf(tabId), tabId, 0)),
            isTabBarCollapsed = true,
        )

        val restored = WorkspaceSnapshotCodec.decode(WorkspaceSnapshotCodec.encode(state))

        assertNotNull(restored)
        restored!!
        assertEquals(workspaceId, restored.workspaceId)
        assertEquals(listOf(tabId), restored.panes.getValue(ROOT_PANE_ID).tabIds)
        assertEquals("branch-b", restored.tabs.getValue(tabId).persistedViewState.activeBranchId)
        assertEquals(
            ReadingPageViewportState(17L, 2.5f, 12.0, 24.0, fitMode = false),
            restored.tabs.getValue(tabId).persistedViewState.readingViewports[17L],
        )
        assertEquals(
            CanvasViewportSnapshot(1.75f, 123.125, 456.875),
            restored.tabs.getValue(tabId).persistedViewState.canvasViewport,
        )
        assertEquals(true, restored.metadata.isPinned)
        assertFalse(restored.isTabBarCollapsed)
    }

    @Test
    fun missingAndInvalidCanvasViewportDecodeAsAbsent() {
        val state = PaneDocumentViewState(
            canvasViewport = CanvasViewportSnapshot(Float.NaN, Double.POSITIVE_INFINITY, 1.0),
        )

        assertEquals(null, WorkspaceSnapshotCodec.decodeTabViewState(WorkspaceSnapshotCodec.encodeTabViewState(state))?.canvasViewport)
        assertEquals(null, WorkspaceSnapshotCodec.decodeTabViewState(WorkspaceSnapshotCodec.encodeTabViewState(PaneDocumentViewState()))?.canvasViewport)
    }
}
