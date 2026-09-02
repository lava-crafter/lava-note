package com.lavacrafter.notes.canvas.branch

import com.lavacrafter.notes.SelectionController
import com.lavacrafter.notes.StrokeSelectionState
import com.lavacrafter.notes.canvas.CanvasDocumentState
import com.lavacrafter.notes.canvas.CanvasPersistenceController
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.data.DocumentPageSnapshot
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.NoteBranchContent
import com.lavacrafter.notes.data.NoteBranchMeta
import com.lavacrafter.notes.data.NoteLoadResult
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.math.MathWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoteBranchControllerTest {
    @Test
    fun switchRefreshesResolvedBranchInsteadOfCapturedOldState() {
        val mainState = CanvasDocumentState("main").apply {
            noteBranches.addAll(branches(activeBranchId = "main"))
        }
        val featureState = CanvasDocumentState("feature")
        val repository = BranchDocumentSource()
        val refreshedBranches = mutableListOf<String>()
        val controller = controller(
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

    @Test
    fun deletingBranchesRefreshesOnlyWhenActiveBranchChanges() {
        val documentState = CanvasDocumentState("main").apply {
            noteBranches.addAll(branches(activeBranchId = "main"))
        }
        val fallbackState = CanvasDocumentState("feature")
        val repository = BranchDocumentSource()
        val refreshedBranches = mutableListOf<String>()
        val controller = controller(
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
        documentState.noteBranches.addAll(branches(activeBranchId = "main"))
        repository.deletedBranches.clear()
        runBlocking { controller.delete("main") }

        assertEquals(listOf("feature"), refreshedBranches)
    }

    private fun controller(
        documentState: CanvasDocumentState,
        repository: DocumentSource,
        branchDocumentStateProvider: (String) -> CanvasDocumentState,
        refreshPreview: suspend (String, String) -> Unit,
    ): NoteBranchController {
        val persistenceController = CanvasPersistenceController(
            noteId = 1L,
            persistenceScope = CoroutineScope(Dispatchers.Unconfined + Job()),
            contentRepository = repository,
            onPreviewPathUpdated = {},
            currentBranchId = { documentState.activeNoteBranchId },
            currentActiveStrokeId = { null },
            snapshotCurrentStrokes = { emptyList() },
        )
        return NoteBranchController(
            noteId = 1L,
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
            refreshPreview = refreshPreview,
        )
    }

    private class BranchDocumentSource : DocumentSource {
        val deletedBranches = mutableListOf<String>()

        override suspend fun setActiveNoteBranch(noteId: Long, branchId: String): List<NoteBranchMeta> =
            branches(activeBranchId = branchId)

        override suspend fun deleteNoteBranch(noteId: Long, branchId: String): List<NoteBranchMeta> {
            deletedBranches += branchId
            val remainingBranchId = if (branchId == "main") "feature" else "main"
            return listOf(branch(remainingBranchId, isActive = true))
        }

        override suspend fun loadNoteBranchContent(noteId: Long, branchId: String): NoteBranchContent =
            NoteBranchContent(branchId = branchId)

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

        override fun copyNoteFiles(sourceNoteId: Long, targetNoteId: Long) = Unit
    }

    private object NoOpHistoryRedrawScheduler : HistoryRedrawScheduler {
        override fun requestRedraw(reason: String, invalidationScope: HistoryInvalidationScope) = Unit

        override fun requestRedrawAfterInputIdle(reason: String, invalidationScope: HistoryInvalidationScope) = Unit

        override fun flushNow(reason: String, invalidationScope: HistoryInvalidationScope) = Unit

        override fun onRealtimeInputStarted() = Unit

        override fun onRealtimeInputEnded() = Unit
    }

    private companion object {
        fun branches(activeBranchId: String): List<NoteBranchMeta> = listOf(
            branch("main", isActive = activeBranchId == "main"),
            branch("feature", isActive = activeBranchId == "feature"),
        )

        fun branch(branchId: String, isActive: Boolean): NoteBranchMeta = NoteBranchMeta(
            branchId = branchId,
            displayName = branchId,
            createdAt = 1L,
            updatedAt = 1L,
            isActive = isActive,
        )
    }
}
