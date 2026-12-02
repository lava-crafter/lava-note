// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.graphics.Bitmap
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.automation.DeviceTestFixture
import com.lavacrafter.notes.automation.TestRun
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #141 PR7 smoke on a real device (real Pdfium, real filesystem), the three extra items of
 * docs/storage-pr7-import-pipeline.md section 8: a large PDF import while ink keeps landing on
 * another page, an import cancelled mid-copy (what leaving the canvas does to the import's scope),
 * and a library batch of three PDFs. Results also go out as `IMPORT_PIPELINE {json}` logcat lines.
 */
@LargeTest
@RunWith(AndroidJUnit4::class)
class ImportPipelineDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private lateinit var strokeManager: StrokeManager
    private lateinit var repository: NoteContentRepository
    private val fileStore = NoteContentFileStore(context)
    private val noteIds = mutableListOf<Long>()
    private val branch = DEFAULT_NOTE_BRANCH_ID

    @Before
    fun setUp() {
        strokeManager = StrokeManager()
        repository = NoteContentRepository(context, strokeManager)
    }

    @After
    fun tearDown() {
        noteIds.forEach(fileStore::deleteNoteFiles)
    }

    @Test
    fun largePdfImportLetsInkOnAnotherPageLand() = runBlocking {
        val noteId = newNote(pages = 10)
        val pages = repository.loadPageContents(noteId, branch)
        val large = largePdf(100, LARGE_PDF_BYTES)
        val strokeMs = mutableListOf<Double>()
        val readMs = mutableListOf<Double>()
        var nextId = 700_000
        val t0 = System.nanoTime()
        val import = async(Dispatchers.Default) {
            val result = repository.importPdf(noteId, branch, Uri.fromFile(large), insertAtPageIndex = 0)
            result to (System.nanoTime() - t0) / 1e6
        }
        delay(8)
        while (import.isActive) {
            val s = System.nanoTime()
            repository.appendMutations(noteId, listOf(BranchNoteMutation(branch, OpType.ADD, strokeAt(nextId++, pages[3], 40f + strokeMs.size))))
            strokeMs += (System.nanoTime() - s) / 1e6
            val r = System.nanoTime()
            repository.loadPageContents(noteId, branch)
            readMs += (System.nanoTime() - r) / 1e6
            delay(16)
        }
        val (result, importMs) = import.await()
        val after = repository.loadNote(noteId, branch)
        val pdfFiles = fileStore.pdfAssetsDir(noteId).listFiles().orEmpty().map { it.name }
        emit(
            "large-import-while-writing", "bytes" to large.length(), "importMs" to importMs,
            "strokes" to strokeMs.size, "strokeMaxMs" to strokeMs.maxOrNull(), "strokeMedianMs" to median(strokeMs),
            "readMaxMs" to readMs.maxOrNull(), "readMedianMs" to median(readMs), "pdfFiles" to pdfFiles.joinToString(";"),
        )
        assertNotNull(result)
        assertEquals(100, result!!.insertedPageCount)
        assertEquals(110, after.pageContents.size)
        assertEquals(strokeMs.size, after.strokes.count { it.pageId == pages[3].pageId && it.id >= 700_000 })
        assertEquals(1, pdfFiles.size)
        assertTrue("staging file left: $pdfFiles", pdfFiles.none { it.endsWith(".tmp") })
        assertTrue("only ${strokeMs.size} strokes landed during the import", strokeMs.size >= 3)
        assertTrue("stroke max ${strokeMs.max()} ms vs import $importMs ms", strokeMs.max() < importMs / 2)
    }

    @Test
    fun importCancelledMidCopyLeavesNothing() = runBlocking {
        val noteId = newNote(pages = 3)
        val before = repository.loadPageContents(noteId, branch).map { it.pageId }
        val large = largePdf(100, LARGE_PDF_BYTES)
        val pdfDir = fileStore.pdfAssetsDir(noteId)
        repeat(3) { round ->
            val import = async(Dispatchers.Default) {
                repository.importPdf(noteId, branch, Uri.fromFile(large), insertAtPageIndex = 0)
            }
            // Cancel once the staging file holds at least 1 MiB: the copy is under way.
            val seenBytes = withTimeout(10_000) {
                while (true) {
                    val staging = pdfDir.listFiles().orEmpty().firstOrNull { it.name.startsWith("import-") && it.name.endsWith(".tmp") }
                    if (staging != null && staging.length() >= 1L shl 20) return@withTimeout staging.length()
                    check(import.isActive) { "import finished before the copy was seen" }
                    delay(1)
                }
                @Suppress("UNREACHABLE_CODE") 0L
            }
            import.cancel()
            val outcome = runCatching { import.await() }
            val pages = repository.loadPageContents(noteId, branch).map { it.pageId }
            val left = pdfDir.listFiles().orEmpty().map { it.name }
            emit(
                "cancel-mid-copy", "round" to round, "seenBytes" to seenBytes,
                "cancelled" to (outcome.exceptionOrNull() is CancellationException), "pages" to pages.size, "pdfFiles" to left.joinToString(";"),
            )
            assertTrue("round $round: ${outcome.exceptionOrNull() ?: outcome.getOrNull()}", outcome.exceptionOrNull() is CancellationException)
            assertEquals("round $round", before, pages)
            assertEquals("round $round: $left", emptyList<String>(), left)
        }
        // Coming back to the canvas: the next import of the same file works.
        val result = repository.importPdf(noteId, branch, Uri.fromFile(large), insertAtPageIndex = 0)
        assertEquals(100, result?.insertedPageCount)
        assertEquals(1, pdfDir.listFiles().orEmpty().size)
    }

    @Test
    fun libraryBatchOfThreeHasNoBlankPage() = runBlocking {
        val fixture = DeviceTestFixture(context)
        fixture.reset(TestRun.runId, "PR7-LIBRARY-BATCH")
        val container = (context.applicationContext as LavaNoteApplication).appContainer
        val counts = listOf(2, 5, 20)
        val uris = counts.map { Uri.fromFile(pdf(it)) }
        val summary = container.libraryPdfImportCoordinator.importPdfs(targetFolderId = null, uris = uris)
        noteIds += summary.importedNoteIds
        val shapes = summary.importedNoteIds.map { id ->
            val pages = container.noteContentRepository.loadPageContents(id, branch)
            val files = fileStore.pdfAssetsDir(id).listFiles().orEmpty().map { it.name }
            Triple(id, pages, files)
        }
        emit(
            "library-batch", "imported" to summary.importedCount, "failures" to summary.failures.joinToString { "${it.uri}:${it.cause}" },
            "shapes" to shapes.joinToString(";") { (id, pages, files) -> "$id=${pages.joinToString(",") { "${it.pageKind}:${it.background.pdfSourcePageIndex}" }}|${files.joinToString(",")}" },
        )
        assertEquals(summary.failures.toString(), 3, summary.importedCount)
        shapes.zip(counts).forEach { (shape, count) ->
            val (id, pages, files) = shape
            assertEquals("note $id", List(count) { NotePageKind.PDF }, pages.map { it.pageKind })
            assertEquals("note $id", (0 until count).toList(), pages.map { it.background.pdfSourcePageIndex })
            assertEquals("note $id: $files", 1, files.size)
            assertTrue("note $id: $files", files.none { it.endsWith(".tmp") })
            assertNotNull("note $id in the library", fixture.database.noteDao().getAllNotesSnapshot().firstOrNull { it.id == id })
        }
        fixture.reset(TestRun.runId, "PR7-LIBRARY-BATCH-END")
    }

    private suspend fun newNote(pages: Int): Long {
        val id = System.nanoTime() and Long.MAX_VALUE
        noteIds += id
        repository.loadPageContents(id)
        repository.loadNote(id, branch)
        repeat(pages - 1) { repository.addStandardPage(id, branch, null) }
        repository.loadPageContents(id, branch).forEachIndexed { index, page ->
            repository.appendMutations(id, (0 until 50).map { BranchNoteMutation(branch, OpType.ADD, strokeAt(1 + index * 1000 + it, page, 50f + it * 20f)) })
        }
        return id
    }

    private fun strokeAt(id: Int, page: PageContentData, y: Float): Stroke = requireNotNull(
        strokeManager.buildStrokeFromData(
            StrokeData(
                id = id,
                points = (0..12).map { PointData(100f + it * 30f, y + (it % 3), 1f, 1L + it) },
                color = 0xFF000000.toInt(), width = 4f, toolType = 0,
                pageIndex = page.pageIndex, pageId = page.pageId,
                coordinateSpace = StrokeCoordinateSpace.PageLocal,
            ),
        ),
    )

    private fun pdf(pages: Int): File {
        val file = File(context.cacheDir, "pr7-$pages.pdf")
        val document = PdfDocument()
        try {
            repeat(pages) { index ->
                val page = document.startPage(PdfDocument.PageInfo.Builder(612, 792, index + 1).create())
                page.canvas.drawColor(android.graphics.Color.WHITE)
                document.finishPage(page)
            }
            file.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
        return file
    }

    /** Same construction as StorageBaselineDeviceTest.largePdf: noise pages until the target size. */
    private fun largePdf(pages: Int, targetBytes: Long): File {
        val file = File(context.cacheDir, "baseline-large-$pages.pdf")
        if (file.isFile && file.length() >= targetBytes) return file
        val random = java.util.Random(7)
        val side = 2000
        val noise = IntArray(side * side)
        val document = PdfDocument()
        try {
            var noisePages = 0
            repeat(pages) { index ->
                val page = document.startPage(PdfDocument.PageInfo.Builder(612, 792, index + 1).create())
                page.canvas.drawColor(android.graphics.Color.WHITE)
                if (noisePages * 12_000_000L < targetBytes) {
                    for (i in noise.indices) noise[i] = random.nextInt() or (0xFF shl 24)
                    val bitmap = Bitmap.createBitmap(noise, side, side, Bitmap.Config.ARGB_8888)
                    page.canvas.drawBitmap(bitmap, null, android.graphics.Rect(0, 0, 612, 792), null)
                    bitmap.recycle()
                    noisePages += 1
                }
                document.finishPage(page)
            }
            file.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
        return file
    }

    private fun median(values: List<Double>): Double? = values.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }

    private fun emit(kind: String, vararg fields: Pair<String, Any?>) {
        val body = (listOf("kind" to kind, "device" to Build.MODEL) + fields)
            .joinToString(",", "{", "}") { (k, v) -> "\"$k\":" + if (v is Number || v is Boolean) v.toString() else "\"${v.toString().replace("\"", "'")}\"" }
        body.chunked(3000).forEach { Log.i(TAG, it) }
    }

    private companion object {
        const val TAG = "IMPORT_PIPELINE"
        const val LARGE_PDF_BYTES = 64L * 1024 * 1024
    }
}
