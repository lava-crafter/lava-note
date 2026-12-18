// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.branch

import com.lavacrafter.notes.SelectionController
import com.lavacrafter.notes.StrokeSelectionState
import com.lavacrafter.notes.canvas.CanvasDocumentState
import com.lavacrafter.notes.canvas.CanvasPersistenceController
import com.lavacrafter.notes.canvas.PersistenceCallbackDispatcher
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.DocumentPageSnapshot
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.NoteBranchContent
import com.lavacrafter.notes.data.NoteBranchMeta
import com.lavacrafter.notes.data.NoteLoadResult
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import com.lavacrafter.notes.data.OpType
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.workspace.PaneId
import com.lavacrafter.notes.workspace.ROOT_PANE_ID
import com.lavacrafter.notes.workspace.SplitDirection
import com.lavacrafter.notes.workspace.WorkspaceController
import com.lavacrafter.notes.workspace.WorkspaceRetainedDocumentState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoteBranchControllerTest {
    @Test
    fun renameNonCurrentBranchRefreshesMetadataWithoutReplacingCurrentContent() = runBlocking {
        val initialBranches = branches(branchAActive = true)
        val renamedBranches = branches(branchAActive = false, branchBActive = true).map { branch ->
            if (branch.branchId == BRANCH_B) branch.copy(displayName = "Renamed B") else branch
        }
        val repository = RecordingDocumentSource(renamedBranches, branchesAfterDelete = emptyList())
        val state = documentState(initialBranches)
        val currentPage = state.pageContents.single()
        val controller = controller(state, repository)

        controller.rename(BRANCH_B, "Renamed B")

        assertEquals(BRANCH_A, state.activeNoteBranchId)
        assertSame(currentPage, state.pageContents.single())
        assertEquals(listOf(currentPage), state.pageContents)
        assertEquals(renamedBranches, state.noteBranches)
        assertEquals("Renamed B", state.noteBranches.first { it.branchId == BRANCH_B }.displayName)
    }

    @Test
    fun deletingNonCurrentBranchRefreshesMetadataWithoutReplacingCurrentContent() = runBlocking {
        val initialBranches = branches(branchAActive = true)
        val remainingBranches = listOf(
            branch(BRANCH_A, "A", active = false),
            branch(BRANCH_B, "B", active = true),
        )
        val repository = RecordingDocumentSource(remainingBranches, remainingBranches)
        val state = documentState(initialBranches)
        val currentPage = state.pageContents.single()
        val controller = controller(state, repository)

        controller.delete(BRANCH_C)

        assertEquals(BRANCH_A, state.activeNoteBranchId)
        assertSame(currentPage, state.pageContents.single())
        assertEquals(listOf(currentPage), state.pageContents)
        assertEquals(remainingBranches, state.noteBranches)
    }

    @Test
    fun metadataMutationsRefreshBothPaneBranchStatesWithoutReplacingContent() = runBlocking {
        val workspace = WorkspaceController().also { it.openNote(NOTE_ID) }
        val secondPane = requireNotNull(
            workspace.splitPaneWithNote(ROOT_PANE_ID, SplitDirection.Right, NOTE_ID),
        )
        assertTrue(workspace.switchPaneBranch(ROOT_PANE_ID, NOTE_ID, BRANCH_A))
        assertTrue(workspace.switchPaneBranch(secondPane, NOTE_ID, BRANCH_B))

        val initialBranches = branches(branchAActive = true)
        val renamedBranches = branches(branchAActive = false, branchBActive = true).map { branch ->
            if (branch.branchId == BRANCH_B) branch.copy(displayName = "Renamed B") else branch
        }
        val remainingBranches = listOf(
            branch(BRANCH_A, "A", active = false),
            branch(BRANCH_B, "Renamed B", active = true),
        )
        val repository = RecordingDocumentSource(renamedBranches, remainingBranches)
        val retainedDocument = WorkspaceRetainedDocumentState()
        val pageA = PageContentData(pageId = 101L, pageIndex = 0)
        val pageB = PageContentData(pageId = 202L, pageIndex = 0)
        val stateA = retainedDocument.branchDocumentState(BRANCH_A).also {
            it.applyNoteBranchContent(
                NoteBranchContent(branchId = BRANCH_A, pageContents = listOf(pageA)),
                initialBranches,
            )
        }
        val stateB = retainedDocument.branchDocumentState(BRANCH_B).also {
            it.applyNoteBranchContent(
                NoteBranchContent(branchId = BRANCH_B, pageContents = listOf(pageB)),
                initialBranches,
            )
        }
        val branchController = controller(
            state = stateA,
            repository = repository,
            branchDocumentStateProvider = retainedDocument::branchDocumentState,
            onBranchDeleted = { deletedBranchId, fallbackBranchId ->
                workspace.replaceDeletedBranch(NOTE_ID, deletedBranchId, fallbackBranchId)
            },
            onBranchMetadataChanged = retainedDocument::updateBranchMetadata,
        )

        branchController.rename(BRANCH_B, "Renamed B")
        assertPaneBranchState(stateA, BRANCH_A, pageA, renamedBranches)
        assertPaneBranchState(stateB, BRANCH_B, pageB, renamedBranches)

        branchController.delete(BRANCH_C)
        assertPaneBranchState(stateA, BRANCH_A, pageA, remainingBranches)
        assertPaneBranchState(stateB, BRANCH_B, pageB, remainingBranches)
        assertEquals(BRANCH_A, activeBranchId(workspace, ROOT_PANE_ID))
        assertEquals(BRANCH_B, activeBranchId(workspace, secondPane))
    }

    @Test
    fun persistenceUsesCurrentContentBranchWhenRepositoryMetadataMarksAnotherBranchActive() = runBlocking {
        val initialBranches = branches(branchAActive = true)
        val remainingBranches = listOf(
            branch(BRANCH_A, "A", active = false),
            branch(BRANCH_B, "B", active = true),
        )
        val repository = RecordingDocumentSource(remainingBranches, remainingBranches)
        val state = documentState(initialBranches)
        val persistence = persistenceController(state, repository)
        val controller = controller(state, repository, persistence)

        controller.delete(BRANCH_C)
        persistence.persistSelectionMutation(removedIds = listOf(41))
        persistence.flush().join()

        assertEquals(BRANCH_A, state.activeNoteBranchId)
        assertEquals(1, repository.appendMutationCalls.size)
        assertEquals(BRANCH_A, repository.appendMutationCalls.single().single().branchId)
        assertEquals(OpType.REMOVE_MANY, repository.appendMutationCalls.single().single().type)
    }

    @Test
    fun switchRefreshesResolvedBranchInsteadOfCapturedOldState() {
        val mainState = CanvasDocumentState("main").apply {
            noteBranches.addAll(previewBranches(activeBranchId = "main"))
        }
        val featureState = CanvasDocumentState("feature")
        val repository = PreviewBranchDocumentSource()
        val refreshedBranches = mutableListOf<String>()
        val controller = previewController(
            documentState = mainState,
            repository = repository,
            branchDocumentStateProvider = { branchId ->
                if (branchId == "feature") featureState else mainState
            },
            refreshPreview = { branchId, _ -> refreshedBranches += branchId },
        )

        val result = runBlocking { controller.switchTo("feature") }

        assertEquals("feature", result?.activeBranchId)
        assertEquals(listOf("feature"), refreshedBranches)
        assertEquals("main", mainState.activeNoteBranchId)
        assertEquals("feature", featureState.activeNoteBranchId)
    }

    /** The canvas then loads the branch, fails the same way and offers the recovery. */
    @Test
    fun aBranchWhosePageListNeedsRecoveryIsStillActivated() {
        val mainState = CanvasDocumentState("main").apply {
            noteBranches.addAll(previewBranches(activeBranchId = "main"))
        }
        val repository = PreviewBranchDocumentSource(
            loadFailure = java.io.IOException("load", com.lavacrafter.notes.data.PageStoreNeedsDegradedRecovery(java.io.File("manifest.bin"), "unreadable")),
        )
        val activated = mutableListOf<String>()
        val refreshedBranches = mutableListOf<String>()
        val controller = previewController(
            documentState = mainState,
            repository = repository,
            branchDocumentStateProvider = { branchId -> if (branchId == "main") mainState else CanvasDocumentState(branchId) },
            refreshPreview = { branchId, _ -> refreshedBranches += branchId },
            onBranchActivated = { activated += it },
        )

        val result = runBlocking { controller.switchTo("feature") }

        assertEquals("feature", result?.activeBranchId)
        assertEquals(listOf("feature"), activated)
        assertTrue("nothing to preview", refreshedBranches.isEmpty())
    }

    @Test
    fun deletingBranchesRefreshesOnlyWhenActiveBranchChanges() {
        val documentState = CanvasDocumentState("main").apply {
            noteBranches.addAll(previewBranches(activeBranchId = "main"))
        }
        val fallbackState = CanvasDocumentState("feature")
        val repository = PreviewBranchDocumentSource()
        val refreshedBranches = mutableListOf<String>()
        val controller = previewController(
            documentState = documentState,
            repository = repository,
            branchDocumentStateProvider = { branchId ->
                if (branchId == "feature") fallbackState else documentState
            },
            refreshPreview = { branchId, _ -> refreshedBranches += branchId },
        )

        runBlocking { controller.delete("feature") }
        assertTrue(refreshedBranches.isEmpty())

        documentState.noteBranches.clear()
        documentState.noteBranches.addAll(previewBranches(activeBranchId = "main"))
        repository.deletedBranches.clear()
        runBlocking { controller.delete("main") }

        assertEquals(listOf("feature"), refreshedBranches)
    }

    private fun controller(
        state: CanvasDocumentState,
        repository: RecordingDocumentSource,
        persistence: CanvasPersistenceController = persistenceController(state, repository),
        branchDocumentStateProvider: (String) -> CanvasDocumentState = { state },
        onBranchActivated: (String) -> Unit = {},
        onBranchDeleted: (String, String) -> Unit = { _, _ -> },
        onBranchMetadataChanged: (List<NoteBranchMeta>) -> Unit = {},
    ): NoteBranchController {
        return NoteBranchController(
            noteId = NOTE_ID,
            contentRepository = repository,
            documentState = state,
            historyController = CanvasHistoryController(
                drawingData = state.drawingData,
                imageObjects = state.imageObjects,
                mathWidgets = state.mathWidgets,
            ),
            historyRedrawScheduler = NoOpHistoryRedrawScheduler,
            selectionController = SelectionController(),
            strokeSelectionState = StrokeSelectionState(),
            persistenceController = persistence,
            historyCanvasViewProvider = { null },
            branchDocumentStateProvider = branchDocumentStateProvider,
            onBranchActivated = onBranchActivated,
            onBranchDeleted = onBranchDeleted,
            onBranchMetadataChanged = onBranchMetadataChanged,
        )
    }

    private fun previewController(
        documentState: CanvasDocumentState,
        repository: DocumentSource,
        branchDocumentStateProvider: (String) -> CanvasDocumentState,
        refreshPreview: suspend (String, String) -> Unit,
        onBranchActivated: (String) -> Unit = {},
    ): NoteBranchController {
        val persistenceController = CanvasPersistenceController(
            noteId = NOTE_ID,
            persistenceScope = CoroutineScope(Dispatchers.Unconfined + Job()),
            contentRepository = repository,
            onPreviewPathUpdated = {},
            currentBranchId = { documentState.activeNoteBranchId },
            currentActiveStrokeId = { null },
            snapshotCurrentStrokes = { emptyList() },
        )
        return NoteBranchController(
            noteId = NOTE_ID,
            contentRepository = repository,
            documentState = documentState,
            historyController = CanvasHistoryController(
                drawingData = documentState.drawingData,
                imageObjects = documentState.imageObjects,
                mathWidgets = documentState.mathWidgets,
            ),
            historyRedrawScheduler = NoOpHistoryRedrawScheduler,
            selectionController = SelectionController(),
            strokeSelectionState = StrokeSelectionState(),
            persistenceController = persistenceController,
            historyCanvasViewProvider = { null },
            branchDocumentStateProvider = branchDocumentStateProvider,
            onBranchActivated = onBranchActivated,
            refreshPreview = refreshPreview,
        )
    }

    private fun assertPaneBranchState(
        state: CanvasDocumentState,
        activeBranchId: String,
        page: PageContentData,
        branches: List<NoteBranchMeta>,
    ) {
        assertEquals(activeBranchId, state.activeNoteBranchId)
        assertSame(page, state.pageContents.single())
        assertEquals(branches, state.noteBranches)
    }

    private fun activeBranchId(workspace: WorkspaceController, paneId: PaneId): String {
        val tabId = requireNotNull(workspace.state.panes.getValue(paneId).activeTabId)
        return workspace.state.tabs.getValue(tabId).persistedViewState.activeBranchId
    }

    private fun persistenceController(
        state: CanvasDocumentState,
        repository: RecordingDocumentSource,
    ): CanvasPersistenceController {
        return CanvasPersistenceController(
            noteId = NOTE_ID,
            persistenceScope = CoroutineScope(Dispatchers.Unconfined + Job()),
            contentRepository = repository,
            onPreviewPathUpdated = {},
            currentBranchId = { state.activeNoteBranchId },
            currentActiveStrokeId = { null },
            snapshotCurrentStrokes = state::snapshotCurrentStrokes,
            callbackDispatcher = NoOpPersistenceCallbackDispatcher,
            clock = { 0L },
        )
    }

    private fun documentState(branches: List<NoteBranchMeta>): CanvasDocumentState {
        return CanvasDocumentState().also { state ->
            state.applyNoteBranchContent(
                content = NoteBranchContent(
                    branchId = BRANCH_A,
                    pageContents = listOf(PageContentData(pageId = 101L, pageIndex = 0)),
                ),
                branches = branches,
            )
        }
    }

    private fun branches(
        branchAActive: Boolean,
        branchBActive: Boolean = false,
    ): List<NoteBranchMeta> = listOf(
        branch(BRANCH_A, "A", branchAActive),
        branch(BRANCH_B, "B", branchBActive),
        branch(BRANCH_C, "C", active = false),
    )

    private fun branch(branchId: String, name: String, active: Boolean): NoteBranchMeta {
        return NoteBranchMeta(
            branchId = branchId,
            displayName = name,
            createdAt = 1L,
            updatedAt = 1L,
            isActive = active,
        )
    }

    private class RecordingDocumentSource(
        private val branchesAfterRename: List<NoteBranchMeta>,
        private val branchesAfterDelete: List<NoteBranchMeta>,
    ) : DocumentSource {
        val appendMutationCalls = mutableListOf<List<BranchNoteMutation>>()

        override suspend fun loadNote(noteId: Long): NoteLoadResult = error("unused")

        override suspend fun loadPage(noteId: Long, pageIndex: Int): DocumentPageSnapshot = error("unused")

        override suspend fun saveMathWidgets(noteId: Long, pageIndex: Int, widgets: List<MathWidget>): NotePreviewGenerationResult =
            NotePreviewGenerationResult.Empty

        override suspend fun appendAdd(noteId: Long, stroke: Stroke) = Unit

        override suspend fun appendMutations(noteId: Long, mutations: List<BranchNoteMutation>) {
            appendMutationCalls += mutations
        }

        override suspend fun appendRemoveMany(noteId: Long, targetIds: List<Int>) = Unit

        override suspend fun appendClear(noteId: Long) = Unit

        override suspend fun compact(noteId: Long, strokes: List<Stroke>): NotePreviewGenerationResult =
            NotePreviewGenerationResult.Empty

        override suspend fun renameNoteBranch(noteId: Long, branchId: String, displayName: String): List<NoteBranchMeta> =
            branchesAfterRename

        override suspend fun deleteNoteBranch(noteId: Long, branchId: String): List<NoteBranchMeta> =
            branchesAfterDelete

        override fun deleteNoteFiles(noteId: Long) = Unit
    }

    private class PreviewBranchDocumentSource(private val loadFailure: java.io.IOException? = null) : DocumentSource {
        val deletedBranches = mutableListOf<String>()

        override suspend fun setActiveNoteBranch(noteId: Long, branchId: String): List<NoteBranchMeta> =
            previewBranches(activeBranchId = branchId)

        override suspend fun deleteNoteBranch(noteId: Long, branchId: String): List<NoteBranchMeta> {
            deletedBranches += branchId
            val remainingBranchId = if (branchId == "main") "feature" else "main"
            return listOf(previewBranch(remainingBranchId, isActive = true))
        }

        override suspend fun loadNoteBranchContent(noteId: Long, branchId: String): NoteBranchContent =
            loadFailure?.let { throw it } ?: NoteBranchContent(branchId = branchId)

        override suspend fun loadNote(noteId: Long): NoteLoadResult = throw UnsupportedOperationException()

        override suspend fun loadPage(noteId: Long, pageIndex: Int): DocumentPageSnapshot =
            throw UnsupportedOperationException()

        override suspend fun saveMathWidgets(
            noteId: Long,
            pageIndex: Int,
            widgets: List<MathWidget>,
        ): NotePreviewGenerationResult = NotePreviewGenerationResult.Empty

        override suspend fun appendAdd(noteId: Long, stroke: Stroke) = Unit

        override suspend fun appendRemoveMany(noteId: Long, targetIds: List<Int>) = Unit

        override suspend fun appendClear(noteId: Long) = Unit

        override suspend fun compact(noteId: Long, strokes: List<Stroke>): NotePreviewGenerationResult =
            NotePreviewGenerationResult.Empty

        override fun deleteNoteFiles(noteId: Long) = Unit
    }

    private object NoOpHistoryRedrawScheduler : HistoryRedrawScheduler {
        override fun requestRedraw(reason: String, invalidationScope: HistoryInvalidationScope) = Unit

        override fun requestRedrawAfterInputIdle(reason: String, invalidationScope: HistoryInvalidationScope) = Unit

        override fun flushNow(reason: String, invalidationScope: HistoryInvalidationScope) = Unit

        override fun onRealtimeInputStarted() = Unit

        override fun onRealtimeInputEnded() = Unit
    }

    private object NoOpPersistenceCallbackDispatcher : PersistenceCallbackDispatcher {
        override fun postDelayed(runnable: Runnable, delayMs: Long) = Unit

        override fun removeCallbacks(runnable: Runnable) = Unit
    }

    private companion object {
        const val NOTE_ID = 1L
        const val BRANCH_A = "a"
        const val BRANCH_B = "b"
        const val BRANCH_C = "c"

        fun previewBranches(activeBranchId: String): List<NoteBranchMeta> = listOf(
            previewBranch("main", isActive = activeBranchId == "main"),
            previewBranch("feature", isActive = activeBranchId == "feature"),
        )

        fun previewBranch(branchId: String, isActive: Boolean): NoteBranchMeta = NoteBranchMeta(
            branchId = branchId,
            displayName = branchId,
            createdAt = 1L,
            updatedAt = 1L,
            isActive = isActive,
        )
    }
}
