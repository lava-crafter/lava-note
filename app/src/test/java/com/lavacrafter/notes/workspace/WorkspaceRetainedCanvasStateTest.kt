// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace

import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.data.NoteBranchContent
import com.lavacrafter.notes.data.NoteBranchMeta
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.math.MathEditorDraft
import com.lavacrafter.notes.math.MathEditorOperation
import com.lavacrafter.notes.math.MathEditorRequest
import com.lavacrafter.notes.math.MathMeasurementDisplayMode
import com.lavacrafter.notes.math.MathPointSettingsDraft
import com.lavacrafter.notes.math.MathPoint
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceRetainedCanvasStateTest {
    @Test
    fun `unload retires preview owner and reopening uses a new live session`() = runBlocking {
        val document = WorkspaceRetainedDocumentState()
        val old = document.mathWorkspaceSession(1, 2)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val generation = async { runCatching { old.refreshPreviewLatest {
            entered.complete(Unit); release.await(); NotePreviewGenerationResult.Empty
        } } }
        entered.await()
        document.unloadHeavyweightState()
        try {
            assertTrue(withTimeout(2_000) { generation.await() }.exceptionOrNull() is CancellationException)
            val reopened = document.mathWorkspaceSession(1, 2)
            assertNotSame(old, reopened)
            assertEquals(NotePreviewGenerationResult.Empty,
                reopened.refreshPreviewLatest { NotePreviewGenerationResult.Empty })
        } finally { release.complete(Unit) }
    }

    @Test
    fun `hiding math float keeps draft input and preview state`() {
        val state = MathPaneDraftState()
        val request = MathEditorRequest(
            operation = MathEditorOperation.FUNCTION,
            center = MathPoint(0.0, 0.0),
            dependencyGroupId = 1L,
            expression = "x^2 + 1",
        )
        val editorDraft = MathEditorDraft.fromRequest(request).copy(
            pointX = "not-a-number",
            expression = "x + ???",
        )
        val settingsDraft = MathPointSettingsDraft(
            xText = "still-editing",
            yText = "2",
            displayMode = MathMeasurementDisplayMode.OFF,
        )
        state.editorDraft = editorDraft
        state.editorRequest = editorDraft.request
        state.editorDraftKey = "operation:FUNCTION"
        state.editorDrafts[state.editorDraftKey!!] = editorDraft
        state.editorVisible = true
        state.pointSettingsWidgetId = 7L
        state.pointSettingsDrafts[7L] = settingsDraft
        state.pointSettingsDraft = settingsDraft
        state.pointSettingsVisible = true
        state.embedSelectionStartMathPoint = Offset(1f, 2f)
        state.embedSelectionCurrentMathPoint = Offset(3f, 4f)
        state.embedSelectionModeEnabled = true

        state.hideFloatingUi()

        assertFalse(state.editorVisible)
        assertFalse(state.pointSettingsVisible)
        assertFalse(state.embedSelectionModeEnabled)
        state.editorDraft = state.editorDrafts[state.editorDraftKey!!]
        state.pointSettingsDraft = state.pointSettingsDrafts[state.pointSettingsWidgetId!!]
        state.editorVisible = true
        state.pointSettingsVisible = true
        assertTrue(state.editorVisible)
        assertTrue(state.pointSettingsVisible)
        assertEquals(editorDraft, state.editorDraft)
        assertEquals(settingsDraft, state.pointSettingsDraft)
        assertEquals(editorDraft.request, state.editorRequest)
        assertEquals(Offset(1f, 2f), state.embedSelectionStartMathPoint)
        assertEquals(Offset(3f, 4f), state.embedSelectionCurrentMathPoint)
    }

    @Test
    fun `math drafts are retained per page in a tab`() {
        val state = WorkspaceRetainedPaneState()

        assertSame(state.mathDraft(10L, 20L, 30L), state.mathDraft(10L, 20L, 30L))
        assertNotSame(state.mathDraft(10L, 20L, 30L), state.mathDraft(10L, 20L, 31L))
    }

    @Test
    fun `shared branch metadata refresh preserves each pane branch content`() {
        val (workspace, secondPane) = sameNoteInTwoPanes()
        val document = WorkspaceRetainedDocumentState()
        val stateA = document.branchDocumentState(BRANCH_A)
        val stateB = document.branchDocumentState(BRANCH_B)
        val pageA = PageContentData(pageId = 101L, pageIndex = 0)
        val pageB = PageContentData(pageId = 202L, pageIndex = 0)
        val initialBranches = listOf(
            branch(BRANCH_A, "A", isActive = true),
            branch(BRANCH_B, "B", isActive = false),
            branch(BRANCH_C, "C", isActive = false),
        )

        stateA.applyNoteBranchContent(
            NoteBranchContent(branchId = BRANCH_A, pageContents = listOf(pageA)),
            initialBranches,
        )
        stateB.applyNoteBranchContent(
            NoteBranchContent(branchId = BRANCH_B, pageContents = listOf(pageB)),
            initialBranches,
        )
        assertEquals(BRANCH_A, activeBranchId(workspace, ROOT_PANE_ID))
        assertEquals(BRANCH_B, activeBranchId(workspace, secondPane))

        val renamedBranches = listOf(
            branch(BRANCH_A, "A", isActive = false),
            branch(BRANCH_B, "Renamed B", isActive = true),
            branch(BRANCH_C, "C", isActive = false),
        )
        document.updateBranchMetadata(renamedBranches)
        assertRetainedBranchState(stateA, BRANCH_A, pageA, renamedBranches)
        assertRetainedBranchState(stateB, BRANCH_B, pageB, renamedBranches)

        val remainingBranches = listOf(
            branch(BRANCH_A, "A", isActive = false),
            branch(BRANCH_B, "Renamed B", isActive = true),
        )
        document.updateBranchMetadata(remainingBranches)
        assertRetainedBranchState(stateA, BRANCH_A, pageA, remainingBranches)
        assertRetainedBranchState(stateB, BRANCH_B, pageB, remainingBranches)
    }

    private fun assertRetainedBranchState(
        state: com.lavacrafter.notes.canvas.CanvasDocumentState,
        activeBranchId: String,
        page: PageContentData,
        branches: List<NoteBranchMeta>,
    ) {
        assertEquals(activeBranchId, state.activeNoteBranchId)
        assertSame(page, state.pageContents.single())
        assertEquals(branches, state.noteBranches)
    }

    private fun sameNoteInTwoPanes(): Pair<WorkspaceController, PaneId> {
        val controller = WorkspaceController().also { it.openNote(NOTE_ID) }
        val secondPane = requireNotNull(controller.splitPaneWithNote(ROOT_PANE_ID, SplitDirection.Right, NOTE_ID))
        assertTrue(controller.switchPaneBranch(ROOT_PANE_ID, NOTE_ID, BRANCH_A))
        assertTrue(controller.switchPaneBranch(secondPane, NOTE_ID, BRANCH_B))
        return controller to secondPane
    }

    private fun activeBranchId(controller: WorkspaceController, paneId: PaneId): String {
        val tabId = requireNotNull(controller.state.panes.getValue(paneId).activeTabId)
        return controller.state.tabs.getValue(tabId).persistedViewState.activeBranchId
    }

    private fun branch(branchId: String, displayName: String, isActive: Boolean): NoteBranchMeta = NoteBranchMeta(
        branchId = branchId,
        displayName = displayName,
        createdAt = 0L,
        updatedAt = 0L,
        isActive = isActive,
    )

    private companion object {
        const val NOTE_ID = 42L
        const val BRANCH_A = "branch-a"
        const val BRANCH_B = "branch-b"
        const val BRANCH_C = "branch-c"
    }
}
