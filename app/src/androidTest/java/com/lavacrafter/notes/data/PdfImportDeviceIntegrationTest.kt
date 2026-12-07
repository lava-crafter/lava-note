// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.automation.DebugTestDiagnostics
import com.lavacrafter.notes.automation.DeviceTestFixture
import com.lavacrafter.notes.automation.TestRun
import com.lavacrafter.notes.manager.StrokeManager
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
        val pageStore = BranchPageContentStore(context, fixture.fileStore, metadataStore, ProtoBuf)
        val result = requireNotNull(
            PdfImportService(
                context = context,
                fileStore = fixture.fileStore,
                pageMetadataStore = metadataStore,
                branchPageContentStore = pageStore,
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

    private fun generatePdf(destination: File, sizes: List<Pair<Int, Int>> = listOf(612 to 792, 842 to 595)) {
        val document = PdfDocument()
        try {
            sizes.forEachIndexed { index, (width, height) ->
                val page = document.startPage(PdfDocument.PageInfo.Builder(width, height, index + 1).create())
                page.canvas.drawColor(android.graphics.Color.WHITE)
                document.finishPage(page)
            }
            destination.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
    }
}
