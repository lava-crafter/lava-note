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
import com.lavacrafter.notes.data.PdfImportPreview
import com.lavacrafter.notes.data.PdfImportResult
import com.lavacrafter.notes.data.PdfSourcePageSize
import com.lavacrafter.notes.data.StagedAsset
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.math.MathWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertFalse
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
    fun theChosenPagesAndInsertionIndexReachTheRepositoryAndTheCopyIsReleased() {
        val fixture = fixture(PdfImportResult(insertedPageStart = 3, insertedPageCount = 2, sourcePath = "pdf/a.pdf"))

        runBlocking { fixture.import(pages = listOf(1, 4), insertAt = 3).join() }

        assertEquals(listOf(Triple(3, listOf(1, 4), true)), fixture.repository.calls)
        assertFalse(fixture.preview.file.exists())
    }

    @Test
    fun aSecondImportWhileOneRunsIsRefusedAndItsCopyReleased() {
        val fixture = fixture(PdfImportResult(insertedPageStart = 1, insertedPageCount = 1, sourcePath = "pdf/a.pdf"))
        fixture.repository.gate = kotlinx.coroutines.CompletableDeferred()
        val running = fixture.import()
        val second = fixture.newPreview()

        runBlocking { fixture.import(preview = second).join() }
        fixture.repository.gate?.complete(Unit)
        runBlocking { running.join() }

        assertEquals(listOf("PDF import is already in progress."), fixture.errors)
        assertFalse(second.file.exists())
        assertEquals(1, fixture.repository.calls.size)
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
        return Fixture(controller, repository, refreshReasons, importedMessages, errors)
    }

    private class Fixture(
        val controller: CanvasPdfImportController,
        val repository: RecordingDocumentSource,
        val refreshReasons: MutableList<String>,
        val importedMessages: MutableList<String>,
        val errors: MutableList<String>,
    ) {
        val preview: PdfImportPreview = newPreview()

        fun newPreview(): PdfImportPreview {
            val file = File(Files.createTempDirectory("canvas-preview").toFile(), "copy.tmp").apply { writeText("pdf") }
            return PdfImportPreview(StagedAsset(file, "sha"), List(5) { PdfSourcePageSize(600f, 800f) }, Uri.parse("content://test/a.pdf"), "a.pdf")
        }

        fun import(pages: List<Int> = listOf(0), insertAt: Int = 0, preview: PdfImportPreview = this.preview): Job = controller.importPdf(
            preview = preview,
            sourcePageIndexes = pages,
            insertionPoint = PdfImportInsertionPoint.BEFORE_CURRENT_PAGE,
            currentPageIndex = 0,
            pageCount = 1,
            resolveInsertAtPageIndex = { _, _, _ -> insertAt },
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
        /** (insertion index, pages, whether the copy was still there). */
        val calls = mutableListOf<Triple<Int?, List<Int>, Boolean>>()
        var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

        override suspend fun importPdfPages(
            noteId: Long,
            branchId: String,
            preview: PdfImportPreview,
            insertAtPageIndex: Int?,
            sourcePageIndexes: List<Int>,
        ): PdfImportResult? {
            calls += Triple(insertAtPageIndex, sourcePageIndexes, preview.file.exists())
            gate?.await()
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
