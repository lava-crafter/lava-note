// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.automation.DebugTestDiagnostics
import com.lavacrafter.notes.automation.DeviceTestFixture
import com.lavacrafter.notes.automation.TestRun
import com.lavacrafter.notes.canvas.CanvasDocumentState
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@LargeTest
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalSerializationApi::class)
class PdfImportDeviceIntegrationTest {
    @Test
    fun generatedMultiPagePdfImportsWithVerifiedSourceMetricsOnDevice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = DeviceTestFixture(context)
        val testId = "PDF-DEVICE-IMPORT-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "PDF integration note")
        val source = File(context.cacheDir, "generated-device-test.pdf")
        generatePdf(source)
        val metadataStore = PageMetadataStore(fixture.fileStore, ProtoBuf)
        val pageStore = com.lavacrafter.notes.data.TestPageList(fixture.fileStore)
        val result = requireNotNull(
            PdfImportService(
                context = context,
                fileStore = fixture.fileStore,
                pageMetadataStore = metadataStore,
                branchPageStore = com.lavacrafter.notes.data.BranchPageStore(fixture.fileStore, com.lavacrafter.notes.manager.StrokeManager(), ProtoBuf),
                readPageList = { _, _ -> null },
            ).importBlocking(noteId, DEFAULT_NOTE_BRANCH_ID, Uri.fromFile(source), insertAtPageIndex = 0)
        )

        val pages = pageStore.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
        assertEquals(2, result.insertedPageCount)
        assertEquals(3, pages.size)
        assertEquals(listOf(NotePageKind.PDF, NotePageKind.PDF), pages.take(2).map { it.pageKind })
        assertTrue(pages.take(2).all { it.background.pdfSourceMetricsVersion == 1 })
        assertTrue(File(fixture.fileStore.noteDir(noteId), result.sourcePath).isFile)
        DebugTestDiagnostics.record(
            context,
            TestRun.runId,
            testId,
            "pdf",
            "imported-with-verified-metrics",
            mapOf("noteId" to noteId, "pages" to result.insertedPageCount, "sourcePath" to result.sourcePath),
        )
        fixture.writeStateSnapshot(TestRun.runId, testId, "pdf-device-import")
    }

    @Test
    fun pagesAddedToAPdfNoteTakeThePdfPageSize() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = DeviceTestFixture(context)
        val testId = "PDF-DEVICE-ADD-PAGE-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "PDF add page note")
        val source = File(context.cacheDir, "generated-device-test-a4.pdf")
        generatePdf(source, listOf(595 to 842, 595 to 842))
        val repository = NoteContentRepository(context, StrokeManager())
        val branchId = DEFAULT_NOTE_BRANCH_ID

        val pages = runBlocking {
            val seededPage = repository.loadPageContents(noteId, branchId).single()
            requireNotNull(repository.importPdf(noteId, branchId, Uri.fromFile(source), insertAtPageIndex = 0))
            requireNotNull(repository.deletePage(noteId, branchId, seededPage.pageId))
            requireNotNull(repository.addStandardPage(noteId, branchId))
            requireNotNull(repository.addStandardPage(noteId, branchId, insertAtPageIndex = 1))
            repository.loadPageContents(noteId, branchId)
        }

        val pdfSize = PageSizeData(pages.first().sourcePageWidth, pages.first().sourcePageHeight)
        assertEquals(
            listOf(NotePageKind.PDF, NotePageKind.STANDARD, NotePageKind.PDF, NotePageKind.STANDARD),
            pages.map { it.pageKind },
        )
        assertEquals(PageSizeData(595f, 842f), pdfSize)
        assertEquals(List(4) { pdfSize }, pages.map { it.pageSize })
        DebugTestDiagnostics.record(
            context,
            TestRun.runId,
            testId,
            "pdf",
            "added-pages-match-pdf",
            mapOf("noteId" to noteId, "pageSizes" to pages.joinToString(",") { "${it.pageSize.width}x${it.pageSize.height}" }),
        )
        fixture.writeStateSnapshot(TestRun.runId, testId, "pdf-device-add-page")
    }

    /** Issue: math placed before a wider PDF was imported stayed put while its page moved to the center. */
    @Test
    fun mathStaysOnItsPageWhenAWiderPdfIsImported() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = DeviceTestFixture(context)
        val testId = "PDF-DEVICE-MATH-PLACE-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "PDF math placement note")
        val source = File(context.cacheDir, "generated-device-test-landscape.pdf")
        generatePdf(source, listOf(1123 to 794))
        val repository = NoteContentRepository(context, StrokeManager())
        val branchId = DEFAULT_NOTE_BRANCH_ID
        val pageGapPx = 18f * context.resources.displayMetrics.density
        val onPage = RectF(100f, 200f, 300f, 350f)

        val (before, after) = runBlocking {
            val page = repository.loadPageContents(noteId, branchId).single()
            val widget = MathWidget(
                id = 900L, bounds = RectF(onPage), storageRole = MathWidgetStorageRole.NOTE_PAGE,
                notePageId = page.pageId, pageIndex = notePageIndexToStoredMathPageIndex(0),
            )
            // Placed on the canvas as a new widget is: document bounds of the page at the document's left edge.
            val shown = CanvasDocumentState().apply {
                this.pageGapPx = pageGapPx
                applyLoadResult(repository.loadNote(noteId, branchId))
                mathWidgets.add(widget)
                placeMathWidgets()
            }
            repository.saveMathWidgets(noteId, branchId, shown.mathWidgets.toList())
            val beforeBounds = RectF(shown.mathWidgets.single().bounds)

            requireNotNull(repository.importPdf(noteId, branchId, Uri.fromFile(source), insertAtPageIndex = 1))
            val reloaded = CanvasDocumentState().apply {
                this.pageGapPx = pageGapPx
                applyLoadResult(repository.loadNote(noteId, branchId))
            }
            beforeBounds to RectF(reloaded.mathWidgets.single().bounds)
        }

        val pages = runBlocking { repository.loadPageContents(noteId, branchId) }
        val shift = (pages.maxOf { it.pageSize.width } - pages.first().pageSize.width) / 2f
        assertTrue("the PDF page is wider than the note page", shift > 0f)
        assertEquals(onPage, before)
        assertEquals(RectF(onPage.left + shift, onPage.top, onPage.right + shift, onPage.bottom), after)
        DebugTestDiagnostics.record(
            context,
            TestRun.runId,
            testId,
            "pdf",
            "math-moves-with-its-page",
            mapOf(
                "noteId" to noteId,
                "pageSizes" to pages.joinToString(",") { "${it.pageSize.width}x${it.pageSize.height}" },
                "before" to before.toShortString(),
                "after" to after.toShortString(),
            ),
        )
        fixture.writeStateSnapshot(TestRun.runId, testId, "pdf-device-math-place")
    }

    /** The page-selection path with real Pdfium: preview copy, a thumbnail, then only the chosen pages. */
    @Test
    fun onlyThePagesChosenOnThePreviewAreImported() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = DeviceTestFixture(context)
        val testId = "PDF-DEVICE-PAGE-SELECT-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "PDF page selection note")
        val source = File(context.cacheDir, "generated-device-test-select.pdf")
        generatePdf(source, listOf(612 to 792, 842 to 595, 595 to 842), markPages = true)
        val repository = NoteContentRepository(context, StrokeManager())
        val branchId = DEFAULT_NOTE_BRANCH_ID

        val preview = requireNotNull(runBlocking { repository.stagePdfImportPreview(Uri.fromFile(source)) })
        assertEquals(listOf(612f to 792f, 842f to 595f, 595f to 842f), preview.pageSizes.map { it.width to it.height })
        val darkPixels = darkPixelsOfThumbnail(context, preview.file, pageIndex = 1, size = preview.pageSizes[1])
        assertTrue("the thumbnail shows the page's mark: $darkPixels dark pixels", darkPixels > 100)

        val result = requireNotNull(
            runBlocking { repository.importPdfPages(noteId, branchId, preview, insertAtPageIndex = 1, sourcePageIndexes = listOf(0, 2)) },
        )
        val pages = runBlocking { repository.loadPageContents(noteId, branchId) }
        assertEquals(2, result.insertedPageCount)
        assertEquals(listOf(NotePageKind.STANDARD, NotePageKind.PDF, NotePageKind.PDF), pages.map { it.pageKind })
        assertEquals(listOf(0, 2), pages.drop(1).map { it.background.pdfSourcePageIndex })
        assertEquals(listOf(PageSizeData(612f, 792f), PageSizeData(595f, 842f)), pages.drop(1).map { it.pageSize })
        assertEquals(source.length(), File(fixture.fileStore.noteDir(noteId), result.sourcePath).length())
        assertTrue(fixture.fileStore.pdfImportPreviewDir().listFiles().orEmpty().isEmpty())
        DebugTestDiagnostics.record(
            context,
            TestRun.runId,
            testId,
            "pdf",
            "imported-chosen-pages",
            mapOf("noteId" to noteId, "darkPixels" to darkPixels, "sourcePages" to "0,2"),
        )
        fixture.writeStateSnapshot(TestRun.runId, testId, "pdf-device-page-select")
    }

    private fun darkPixelsOfThumbnail(context: android.content.Context, file: File, pageIndex: Int, size: PdfSourcePageSize): Int {
        val backend = com.lavacrafter.notes.ink.pdf.internal.PdfiumBackend(context)
        val handle = requireNotNull(backend.openDocument(file))
        try {
            val widthPx = 300
            val scale = widthPx / size.width
            val rendered = backend.renderPage(handle, pageIndex, widthPx, (size.height * scale).toInt(), renderScale = scale)
            val bitmap = (rendered as com.lavacrafter.notes.ink.pdf.PdfBackendRenderResult.Success).bitmap
            try {
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                return pixels.count { android.graphics.Color.alpha(it) > 0 && android.graphics.Color.red(it) < 64 }
            } finally {
                bitmap.recycle()
            }
        } finally {
            handle.close()
        }
    }

    private fun generatePdf(
        destination: File,
        sizes: List<Pair<Int, Int>> = listOf(612 to 792, 842 to 595),
        markPages: Boolean = false,
    ) {
        val document = PdfDocument()
        try {
            sizes.forEachIndexed { index, (width, height) ->
                val page = document.startPage(PdfDocument.PageInfo.Builder(width, height, index + 1).create())
                page.canvas.drawColor(android.graphics.Color.WHITE)
                if (markPages) {
                    page.canvas.drawRect(40f, 40f, width / 2f, height / 2f, android.graphics.Paint().apply { color = android.graphics.Color.BLACK })
                }
                document.finishPage(page)
            }
            destination.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
    }
}
