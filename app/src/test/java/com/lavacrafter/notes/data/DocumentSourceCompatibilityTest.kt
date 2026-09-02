package com.lavacrafter.notes.data

import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.math.MathWidget
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentSourceCompatibilityTest {
    @Test
    fun legacyDocumentSourceImplementationRetainsAggregateDefaults() = runBlocking {
        val source = LegacyDocumentSource()

        assertEquals(listOf(2, 3), source.loadPages(1L, 2..3).map(DocumentPageSnapshot::pageIndex))
        assertEquals(
            NotePreviewGenerationResult.Generated("page-2"),
            source.saveMathWidgets(1L, listOf(MathWidget(id = 1L, pageIndex = 2))),
        )
        val created = source.createEmptyNoteBranch(1L, "Scratch")

        assertEquals("Scratch", created.displayName)
        assertEquals(listOf(created.branchId), source.clearedBranches)
        val aggregate: Any = source
        assertTrue(aggregate is NoteDocumentReader)
        assertTrue(aggregate is StrokeMutationStore)
        assertTrue(aggregate is NotePageOperations)
        assertTrue(aggregate is NoteBranchGateway)
        assertTrue(aggregate is MathWorkspaceStore)
        assertTrue(aggregate is NotePreviewOperations)
        assertTrue(aggregate is AssetImportService)
        assertTrue(aggregate is NoteFileOperations)
    }

    private class LegacyDocumentSource : DocumentSource {
        val clearedBranches = mutableListOf<String>()

        override suspend fun loadNote(noteId: Long): NoteLoadResult =
            NoteLoadResult(strokes = emptyList(), pendingOperationCount = 0)

        override suspend fun loadPage(noteId: Long, pageIndex: Int): DocumentPageSnapshot =
            DocumentPageSnapshot(pageIndex = pageIndex)

        override suspend fun saveMathWidgets(
            noteId: Long,
            pageIndex: Int,
            widgets: List<MathWidget>,
        ): NotePreviewGenerationResult = NotePreviewGenerationResult.Generated("page-$pageIndex")

        override suspend fun appendAdd(noteId: Long, stroke: Stroke) = Unit

        override suspend fun appendRemoveMany(noteId: Long, targetIds: List<Int>) = Unit

        override suspend fun appendClear(noteId: Long) = Unit

        override suspend fun appendClear(noteId: Long, branchId: String) {
            clearedBranches += branchId
        }

        override suspend fun compact(noteId: Long, strokes: List<Stroke>): NotePreviewGenerationResult =
            NotePreviewGenerationResult.Empty

        override fun deleteNoteFiles(noteId: Long) = Unit

        override fun copyNoteFiles(sourceNoteId: Long, targetNoteId: Long) = Unit
    }
}
