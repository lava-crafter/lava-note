// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.MathSnapshot
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.RecoverableCompressedSnapshotStore
import com.lavacrafter.notes.data.SnapshotReadResult
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test

/**
 * Math saved by an older version holds document coordinates. Opened in the canvas, it stays where it
 * was shown and is written again relative to its page, so a later layout change moves it with the page.
 */
@LargeTest
@OptIn(ExperimentalSerializationApi::class)
class MainActivityMathPageBoundsUpgradeE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "math-page-bounds-upgrade")

    @Test fun mathSavedInDocumentCoordinatesIsRewrittenRelativeToItsPageWhenTheNoteOpens() = with(driver) {
        val fixture = DeviceTestFixture()
        val testId = "MATH-PAGE-BOUNDS-UPGRADE-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Math page bounds upgrade")
        val repository = NoteContentRepository(context, StrokeManager())
        val branchId = DEFAULT_NOTE_BRANCH_ID
        val source = File(context.cacheDir, "math-page-bounds-landscape.pdf")
        landscapePdf(source)

        // A note page centered on a wider document (a landscape PDF page after it), with math on it
        // saved as an older version saved it: document bounds, no page placement.
        val page = runBlocking {
            val notePage = repository.loadPageContents(noteId, branchId).single()
            requireNotNull(repository.importPdf(noteId, branchId, Uri.fromFile(source), insertAtPageIndex = 1))
            notePage
        }
        val pages = runBlocking { repository.loadPageContents(noteId, branchId) }
        val pageLeft = (pages.maxOf { it.pageSize.width } - page.pageSize.width) / 2f
        val onPage = RectF(100f, 200f, 300f, 350f)
        val legacy = MathWidget(
            id = 700L,
            bounds = RectF(onPage.left + pageLeft, onPage.top, onPage.right + pageLeft, onPage.bottom),
            storageRole = MathWidgetStorageRole.NOTE_PAGE,
            notePageId = page.pageId,
            pageIndex = notePageIndexToStoredMathPageIndex(0),
        )
        runBlocking { repository.saveMathWidgets(noteId, branchId, listOf(legacy)) }
        // The page's math.bin in the page store's current generation, which a rewrite may replace.
        fun embedFile(): File {
            val manifest = BranchPageStore(fixture.fileStore, StrokeManager(), ProtoBuf).readManifest(noteId, branchId)
            return File(fixture.fileStore.branchPageShardsDir(noteId, branchId), "${page.pageId}/g${manifest.storageGeneration}/math.bin")
        }
        assertEquals("written as an older version writes it", 7, storedVersion(embedFile()))

        openNote(noteId)
        fun stored() = BranchPageStore(fixture.fileStore, StrokeManager(), ProtoBuf).let { store ->
            store.readPageMathWidgets(noteId, branchId, store.readManifest(noteId, branchId), page.pageId).single { it.id == legacy.id }
        }
        try {
            compose.waitUntil(30_000) { runCatching { stored().pagePlacement != null }.getOrDefault(false) }
        } catch (error: Throwable) {
            screenshot("stuck-rewrite.png")
            throw AssertionError("not rewritten: version ${storedVersion(embedFile())} bounds ${stored().bounds}", error)
        }
        screenshot("opened.png")

        assertEquals(13, storedVersion(embedFile()))
        assertEquals("the same place on the page", onPage, stored().bounds)
        val pageMath = runBlocking { repository.loadPage(noteId, branchId, 0) }.mathWidgets.single { it.id == legacy.id }
        assertNotNull("the page store has it relative to the page too", pageMath.pagePlacement)
        assertEquals(onPage, pageMath.bounds)
        DebugTestDiagnostics.record(context, TestRun.runId, testId, "math", "rewritten-relative-to-page",
            mapOf("noteId" to noteId, "pageLeft" to pageLeft, "stored" to stored().bounds.toShortString()))
    }

    private fun storedVersion(file: File): Int =
        (RecoverableCompressedSnapshotStore(ProtoBuf).read(file, MathSnapshot.serializer()) as SnapshotReadResult.Present).value.version

    private fun landscapePdf(destination: File) {
        val document = PdfDocument()
        try {
            val pdfPage = document.startPage(PdfDocument.PageInfo.Builder(1123, 794, 1).create())
            pdfPage.canvas.drawColor(android.graphics.Color.WHITE)
            document.finishPage(pdfPage)
            destination.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
    }
}
