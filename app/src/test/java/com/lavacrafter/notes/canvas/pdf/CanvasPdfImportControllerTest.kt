// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.pdf

import android.net.Uri
import com.lavacrafter.notes.PdfImportInsertionPoint
import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.DocumentPageSnapshot
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.NoteLoadResult
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import com.lavacrafter.notes.data.PdfImportResult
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
class CanvasPdfImportControllerTest {
    @Test
    fun importAtPageZeroRefreshesPreviewExactlyOnce() {
        val fixture = fixture(PdfImportResult(insertedPageStart = 0, insertedPageCount = 2, sourcePath = "pdf/a.pdf"))

        runBlocking { fixture.import().join() }

        assertEquals(1, fixture.refreshReasons.size)
        assertEquals(1, fixture.importedMessages.size)
        assertTrue(fixture.errors.isEmpty())
    }

    @Test
    fun importAfterPageZeroDoesNotRefreshPreview() {
        val fixture = fixture(PdfImportResult(insertedPageStart = 1, insertedPageCount = 2, sourcePath = "pdf/a.pdf"))

        runBlocking { fixture.import().join() }

        assertTrue(fixture.refreshReasons.isEmpty())
        assertEquals(1, fixture.importedMessages.size)
        assertTrue(fixture.errors.isEmpty())
    }

    @Test
    fun failedImportDoesNotRefreshPreview() {
        val fixture = fixture(
            result = null,
            importFailure = IllegalStateException("import failed"),
        )

        runBlocking { fixture.import().join() }

        assertTrue(fixture.refreshReasons.isEmpty())
        assertTrue(fixture.importedMessages.isEmpty())
        assertEquals(listOf("import failed"), fixture.errors)
    }

    @Test
    fun previewRefreshFailureDoesNotTurnSuccessfulImportIntoFailure() {
        val fixture = fixture(
            result = PdfImportResult(insertedPageStart = 0, insertedPageCount = 1, sourcePath = "pdf/a.pdf"),
            refreshFailure = IllegalStateException("preview failed"),
        )

        runBlocking { fixture.import().join() }

        assertEquals(1, fixture.refreshReasons.size)
        assertEquals(1, fixture.importedMessages.size)
        assertTrue(fixture.errors.isEmpty())
    }

    private fun fixture(
        result: PdfImportResult?,
        importFailure: Throwable? = null,
        refreshFailure: Throwable? = null,
    ): Fixture {
        val repository = RecordingDocumentSource(result, importFailure)
        val refreshReasons = mutableListOf<String>()
        val importedMessages = mutableListOf<String>()
        val errors = mutableListOf<String>()
        val controller = CanvasPdfImportController(
            noteId = 1L,
            contentRepository = repository,
            currentBranchId = { "main" },
            flushPersistence = {},
            refreshPreview = { reason ->
                refreshReasons += reason
                refreshFailure?.let { throw it }
            },
            scope = CoroutineScope(Dispatchers.Unconfined + Job()),
        )
        return Fixture(controller, refreshReasons, importedMessages, errors)
    }

    private data class Fixture(
        val controller: CanvasPdfImportController,
        val refreshReasons: MutableList<String>,
        val importedMessages: MutableList<String>,
        val errors: MutableList<String>,
    ) {
        fun import(): Job = controller.importPdf(
            sourceUri = Uri.parse("content://test/a.pdf"),
            insertionPoint = PdfImportInsertionPoint.BEFORE_CURRENT_PAGE,
            currentPageIndex = 0,
            pageCount = 1,
            resolveInsertAtPageIndex = { _, _, _ -> 0 },
            onStarted = {},
            onImported = importedMessages::add,
            onError = errors::add,
            onFinished = {},
        )
    }

    private class RecordingDocumentSource(
        private val result: PdfImportResult?,
        private val importFailure: Throwable?,
    ) : DocumentSource {
        override suspend fun importPdf(
            noteId: Long,
            branchId: String,
            sourceUri: Uri,
            insertAtPageIndex: Int?,
        ): PdfImportResult? {
            importFailure?.let { throw it }
            return result
        }

        override suspend fun loadNote(noteId: Long): NoteLoadResult = throw UnsupportedOperationException()

        override suspend fun loadPage(noteId: Long, pageIndex: Int): DocumentPageSnapshot =
            throw UnsupportedOperationException()

        override suspend fun saveMathWidgets(
            noteId: Long,
            pageIndex: Int,
            widgets: List<MathWidget>,
        ): NotePreviewGenerationResult = NotePreviewGenerationResult.Empty

        override suspend fun appendAdd(noteId: Long, stroke: Stroke) = Unit

        override suspend fun appendMutations(noteId: Long, mutations: List<BranchNoteMutation>) = Unit

        override suspend fun appendRemoveMany(noteId: Long, targetIds: List<Int>) = Unit

        override suspend fun appendClear(noteId: Long) = Unit

        override suspend fun compact(noteId: Long, strokes: List<Stroke>): NotePreviewGenerationResult =
            NotePreviewGenerationResult.Empty

        override fun deleteNoteFiles(noteId: Long) = Unit
    }
}
