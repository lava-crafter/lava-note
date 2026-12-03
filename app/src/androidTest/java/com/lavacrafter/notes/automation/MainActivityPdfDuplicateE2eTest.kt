// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.OpType
import com.lavacrafter.notes.data.PointData
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Duplicating a PDF page, at the UI level: import a multi-page PDF, duplicate one of its pages (data layer, as
 * the page menu does), then open the note in the real canvas. A crash on open kills the
 * instrumentation process, which fails the run. The crash needs the duplicated pages in the
 * viewport together (PdfTileDemand rejected the shared raster key twice), so every case keeps
 * the pair at the top of the note: a duplicate placed further down never reproduces it.
 */
@LargeTest
class MainActivityPdfDuplicateE2eTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private fun pdf(pages: Int): File {
        val fixture = DeviceTestFixture()
        val file = File(fixture.context.cacheDir, "dup-$pages.pdf")
        val document = PdfDocument()
        try {
            repeat(pages) { index ->
                val page = document.startPage(PdfDocument.PageInfo.Builder(612, 792, index + 1).create())
                page.canvas.drawColor(android.graphics.Color.WHITE)
                val paint = android.graphics.Paint().apply { textSize = 48f }
                page.canvas.drawText("PDF page ${index + 1}", 80f, 120f, paint)
                document.finishPage(page)
            }
            file.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
        return file
    }

    private fun openAfterDuplicating(
        sourcePages: Int,
        duplicatePageIndex: Int,
        copies: Int,
        withInk: Boolean,
        testId: String,
    ) {
        val fixture = DeviceTestFixture()
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "PDF duplicate $duplicatePageIndex")
        runBlocking {
            val strokeManager = StrokeManager()
            val repository = NoteContentRepository(fixture.context, strokeManager)
            val branch = DEFAULT_NOTE_BRANCH_ID
            repository.loadNote(noteId, branch)
            repository.importPdf(noteId, branch, Uri.fromFile(pdf(sourcePages)), insertAtPageIndex = 0)
            val pages = repository.loadPageContents(noteId, branch)
            val target = pages[duplicatePageIndex]
            if (withInk) {
                repository.appendMutations(noteId, (0 until 12).map { i ->
                    BranchNoteMutation(
                        branch, OpType.ADD,
                        requireNotNull(strokeManager.buildStrokeFromData(StrokeData(
                            id = i + 1,
                            points = (0..10).map { PointData(100f + it * 30f, 80f + i * 80f, 1f, 1L + it) },
                            color = 0xFF000000.toInt(), width = 4f, toolType = 0,
                            pageIndex = target.pageIndex, pageId = target.pageId,
                            coordinateSpace = StrokeCoordinateSpace.PageLocal,
                        ))),
                    )
                })
            }
            repeat(copies) { repository.copyPage(noteId, branch, target.pageId, null) }
        }

        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithContentDescription(moreOptionsLabel()).fetchSemanticsNodes().isNotEmpty()
        }
        // The crash happened while the demand for the shared raster was built, and a draw proves the
        // raster was requested and produced. Wait for that evidence, not for a fixed time.
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            DebugTestDiagnostics.pdfVisibleHighCompletionHistory(noteId).isNotEmpty() &&
                DebugTestDiagnostics.pdfRenderSnapshots(noteId).isNotEmpty()
        }
        assertTrue(composeRule.onAllNodesWithContentDescription(moreOptionsLabel()).fetchSemanticsNodes().isNotEmpty())
        DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "pdf-duplicate", "opened", mapOf("noteId" to noteId))
    }

    // Pairs sit at the top of the note, inside the viewport together.
    @Test fun duplicateFirstPdfPageWithoutInk() = openAfterDuplicating(5, 0, 1, false, "PDF-DUP-E2E-04")
    @Test fun duplicateFirstPdfPageWithInk() = openAfterDuplicating(5, 0, 1, true, "PDF-DUP-E2E-01")
    @Test fun duplicateOnlyPdfPageWithInk() = openAfterDuplicating(1, 0, 1, true, "PDF-DUP-E2E-02")
    @Test fun duplicateOnlyPdfPageTwiceWithoutInk() = openAfterDuplicating(1, 0, 2, false, "PDF-DUP-E2E-03")
}
