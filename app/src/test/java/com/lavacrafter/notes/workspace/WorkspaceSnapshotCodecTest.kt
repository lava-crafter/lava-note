package com.lavacrafter.notes.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test

class WorkspaceSnapshotCodecTest {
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
        assertEquals(true, restored.metadata.isPinned)
        assertFalse(restored.isTabBarCollapsed)
    }
}
