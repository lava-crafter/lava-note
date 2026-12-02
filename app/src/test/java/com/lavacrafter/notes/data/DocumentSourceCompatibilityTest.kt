// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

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

    @Test
    fun pageScopedMathFallbackDoesNotReplaceOtherPages() = runBlocking {
        val source = LegacyDocumentSource()
        source.saveMathWidgetsForPages(
            1L, DEFAULT_NOTE_BRANCH_ID, setOf(2L),
            listOf(MathWidget(id = 5L, pageIndex = 0), MathWidget(id = 6L, pageIndex = 1)),
        )
        assertEquals(listOf(1 to listOf(6L)), source.savedMathPages)
        source.saveMathWidgetsForPages(1L, DEFAULT_NOTE_BRANCH_ID, setOf(2L), emptyList())
        assertEquals(1 to emptyList<Long>(), source.savedMathPages.last())
    }

    private class LegacyDocumentSource : DocumentSource {
        val clearedBranches = mutableListOf<String>()
        val savedMathPages = mutableListOf<Pair<Int, List<Long>>>()

        override suspend fun loadNote(noteId: Long): NoteLoadResult =
            NoteLoadResult(
                strokes = emptyList(), pendingOperationCount = 0,
                pageContents = listOf(PageContentData(pageId = 1L, pageIndex = 0), PageContentData(pageId = 2L, pageIndex = 1)),
            )

        override suspend fun loadPage(noteId: Long, pageIndex: Int): DocumentPageSnapshot =
            DocumentPageSnapshot(pageIndex = pageIndex)

        override suspend fun saveMathWidgets(
            noteId: Long,
            pageIndex: Int,
            widgets: List<MathWidget>,
        ): NotePreviewGenerationResult {
            savedMathPages += pageIndex to widgets.map(MathWidget::id)
            return NotePreviewGenerationResult.Generated("page-$pageIndex")
        }

        override suspend fun appendAdd(noteId: Long, stroke: Stroke) = Unit

        override suspend fun appendRemoveMany(noteId: Long, targetIds: List<Int>) = Unit

        override suspend fun appendClear(noteId: Long) = Unit

        override suspend fun appendClear(noteId: Long, branchId: String) {
            clearedBranches += branchId
        }

        override suspend fun compact(noteId: Long, strokes: List<Stroke>): NotePreviewGenerationResult =
            NotePreviewGenerationResult.Empty

        override fun deleteNoteFiles(noteId: Long) = Unit
    }
}
