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
import java.io.File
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

    private fun generatePdf(destination: File) {
        val document = PdfDocument()
        try {
            listOf(612 to 792, 842 to 595).forEachIndexed { index, (width, height) ->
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
