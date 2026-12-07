// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.graphics.Bitmap
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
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
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Import pipeline smoke test on a real device (real Pdfium, real filesystem): a large PDF import
 * while ink keeps landing on another page (judged with the import held mid-copy; the free-running
 * version only reports), an import cancelled mid-copy (what leaving the canvas does to the import's scope),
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
        // No timing gate: how many strokes fit, and how long each takes,
        // depends on how long the import runs and on the I/O it shares with the 69 MiB copy and
        // fsync. Reported only; inkLandsWhileAPdfImportIsHeldInStaging is the judged version.
    }

    /**
     * Ink lands while a PDF import is staging. The import's source is a FIFO the test feeds, so the import is
     * held mid-copy for as long as the test wants, and a fixed number of strokes is written while
     * it is provably staging, whatever the device's I/O speed. A stroke waiting for the note lock
     * never finishes while the import is held, so the timeout catches it; the control first shows
     * that a held note lock is caught that way.
     */
    @Test
    fun inkLandsWhileAPdfImportIsHeldInStaging() = runBlocking {
        val noteId = newNote(pages = 10)
        val target = repository.loadPageContents(noteId, branch)[3]
        val large = largePdf(100, LARGE_PDF_BYTES)
        val pdfDir = fileStore.pdfAssetsDir(noteId)

        // Reference: strokes on the same page with nothing else running.
        val baselineMs = List(BASELINE_STROKES) { timedMs { repository.appendMutations(noteId, listOf(addOn(target, BASELINE_STROKE_ID + it))) } }

        // Control: with the note lock held, a stroke must hit the timeout. If it does not, the
        // timeout cannot tell a blocked stroke from a free one, and the run is inconclusive.
        val lockHeld = CountDownLatch(1)
        val releaseLock = CountDownLatch(1)
        val holder = async(Dispatchers.IO) {
            repository.withNoteLockForTest(noteId) {
                lockHeld.countDown()
                releaseLock.await(30, TimeUnit.SECONDS)
            }
        }
        var controlMs = 0.0
        val controlFinished = try {
            assertTrue("SETUP: the control could not take the note lock", lockHeld.await(10, TimeUnit.SECONDS))
            val s = System.nanoTime()
            val done = withTimeoutOrNull(STROKE_TIMEOUT_MS) {
                repository.appendMutations(noteId, listOf(addOn(target, CONTROL_STROKE_ID)))
                true
            }
            controlMs = (System.nanoTime() - s) / 1e6
            done == true
        } finally {
            releaseLock.countDown()
            holder.await()
        }
        assertTrue("CONTROL: a stroke finished in $controlMs ms while the note lock was held", !controlFinished)

        val fifo = File(context.cacheDir, HELD_SOURCE_NAME)
        fifo.delete()
        try {
            Os.mkfifo(fifo.path, OsConstants.S_IRUSR or OsConstants.S_IWUSR)
        } catch (failure: ErrnoException) {
            throw AssertionError("SETUP: mkfifo ${fifo.path} failed", failure)
        }
        val strokeMs = mutableListOf<Double>()
        val readMs = mutableListOf<Double>()
        val source = HeldFifoSource(fifo, large, HOLD_BYTES)
        try {
            val t0 = System.nanoTime()
            val import = async(Dispatchers.Default) {
                repository.importPdf(noteId, branch, Uri.fromFile(fifo), insertAtPageIndex = 0)
            }
            // Wait until the copy has written all the source let through. Any file in pdf/ counts,
            // so the test also runs against a copy that writes the final name directly (main).
            val held = withTimeoutOrNull(HOLD_WAIT_MS) {
                var file: File? = null
                while (file == null) {
                    file = pdfDir.listFiles().orEmpty().firstOrNull { it.length() >= HOLD_BYTES }
                    if (file == null) {
                        check(import.isActive) { "SETUP: the import finished before its copy reached the hold" }
                        delay(1)
                    }
                }
                file
            } ?: throw AssertionError("SETUP: the copy did not reach $HOLD_BYTES bytes within $HOLD_WAIT_MS ms (source: ${source.failure})")
            val heldBytes = held.length()
            val holdStartMs = (System.nanoTime() - t0) / 1e6

            repeat(HELD_STROKES) { round ->
                val s = System.nanoTime()
                withTimeoutOrNull(STROKE_TIMEOUT_MS) {
                    repository.appendMutations(noteId, listOf(addOn(target, HELD_STROKE_ID + round)))
                    true
                } ?: throw AssertionError("stroke $round did not land within $STROKE_TIMEOUT_MS ms while the import was held in staging")
                strokeMs += (System.nanoTime() - s) / 1e6
                val r = System.nanoTime()
                withTimeoutOrNull(STROKE_TIMEOUT_MS) { repository.loadPageContents(noteId, branch) }
                    ?: throw AssertionError("page-list read $round did not finish within $STROKE_TIMEOUT_MS ms while the import was held in staging")
                readMs += (System.nanoTime() - r) / 1e6
                delay(16)
            }
            // The strokes really ran during the hold: the copy has not moved and the import waits.
            val stagedAfter = held.length()
            val stillHeld = import.isActive
            val holdEndMs = (System.nanoTime() - t0) / 1e6

            source.release()
            val r0 = System.nanoTime()
            val result = withTimeoutOrNull(IMPORT_TIMEOUT_MS) { import.await() }
            val afterReleaseMs = (System.nanoTime() - r0) / 1e6
            val after = repository.loadNote(noteId, branch)
            val pdfFiles = pdfDir.listFiles().orEmpty().map { it.name }
            val landed = after.strokes.count { it.pageId == target.pageId && it.id in HELD_STROKE_ID until HELD_STROKE_ID + HELD_STROKES }
            emit(
                "held-import-while-writing", "bytes" to large.length(), "holdBytes" to HOLD_BYTES, "stagingFile" to held.name,
                "heldBytes" to heldBytes, "stagedAfterStrokes" to stagedAfter, "stillHeld" to stillHeld,
                "holdStartMs" to holdStartMs, "holdEndMs" to holdEndMs, "afterReleaseMs" to afterReleaseMs,
                "baselineStrokeMs" to baselineMs.joinToString(";") { "%.1f".format(it) },
                "controlFinished" to controlFinished, "controlMs" to controlMs,
                "strokes" to strokeMs.size, "strokeMs" to strokeMs.joinToString(";") { "%.1f".format(it) },
                "strokeMaxMs" to strokeMs.maxOrNull(), "readMs" to readMs.joinToString(";") { "%.1f".format(it) },
                "landed" to landed, "imported" to result?.insertedPageCount, "pages" to after.pageContents.size,
                "pdfFiles" to pdfFiles.joinToString(";"), "sourceFailure" to source.failure,
            )
            assertEquals("SETUP: the copy moved during the strokes", heldBytes, stagedAfter)
            assertTrue("SETUP: the import was no longer held after the strokes", stillHeld)
            assertTrue("SETUP: the source failed: ${source.failure}", source.failure == null)
            assertNotNull("the import did not finish within $IMPORT_TIMEOUT_MS ms of the release", result)
            assertEquals(100, result!!.insertedPageCount)
            assertEquals(110, after.pageContents.size)
            assertEquals(HELD_STROKES, landed)
            assertEquals(BASELINE_STROKES, after.strokes.count { it.pageId == target.pageId && it.id in BASELINE_STROKE_ID until BASELINE_STROKE_ID + BASELINE_STROKES })
            assertEquals("the control stroke was cancelled before it took the lock", 0, after.strokes.count { it.id == CONTROL_STROKE_ID })
            val digest = MessageDigest.getInstance("SHA-256")
            large.forEachBlock { buffer, count -> digest.update(buffer, 0, count) }
            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            assertEquals(listOf("$sha256.pdf"), pdfFiles)
        } finally {
            source.close()
            fifo.delete()
        }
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

    private fun addOn(page: PageContentData, id: Int) = BranchNoteMutation(branch, OpType.ADD, strokeAt(id, page, 40f + id % 1000))

    private inline fun timedMs(block: () -> Unit): Double {
        val s = System.nanoTime()
        block()
        return (System.nanoTime() - s) / 1e6
    }

    /**
     * Feeds [source] into the FIFO [fifo] from its own thread: the first [holdBytes], then nothing
     * until [release], then the rest. The reader (the import's staging copy) blocks in between.
     * [close] always lets the thread finish, so a failed test does not leave the import blocked.
     */
    private class HeldFifoSource(private val fifo: File, private val source: File, private val holdBytes: Long) : AutoCloseable {
        private val released = CountDownLatch(1)

        @Volatile
        var failure: Throwable? = null
            private set

        private val writer = thread(name = "pr7-held-source", isDaemon = true) {
            try {
                // Blocks until the import opens the FIFO for reading.
                FileOutputStream(fifo).use { output ->
                    FileInputStream(source).use { input ->
                        val buffer = ByteArray(STAGING_COPY_BUFFER)
                        var written = 0L
                        while (written < holdBytes) {
                            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), holdBytes - written).toInt())
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            written += count
                        }
                        released.await()
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                    }
                }
            } catch (error: Throwable) {
                failure = error
            }
        }

        fun release() = released.countDown()

        override fun close() {
            released.countDown()
            writer.join(JOIN_MS)
            if (writer.isAlive) {
                // Still waiting in open() for a reader that never came: a non-blocking reader open
                // lets it through, and its first write fails (EPIPE) once that reader is closed.
                runCatching { Os.close(Os.open(fifo.path, OsConstants.O_RDONLY or OsConstants.O_NONBLOCK, 0)) }
                writer.join(JOIN_MS)
            }
            check(!writer.isAlive) { "the held source thread did not finish" }
        }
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

        // inkLandsWhileAPdfImportIsHeldInStaging.
        const val HELD_SOURCE_NAME = "pr7-held-large.pdf"
        const val HOLD_BYTES = 8L * 1024 * 1024
        const val HOLD_WAIT_MS = 10_000L
        const val BASELINE_STROKES = 3
        const val HELD_STROKES = 5
        const val STROKE_TIMEOUT_MS = 2_000L
        const val IMPORT_TIMEOUT_MS = 60_000L
        const val JOIN_MS = 5_000L
        const val BASELINE_STROKE_ID = 600_000
        const val HELD_STROKE_ID = 700_000
        const val CONTROL_STROKE_ID = 800_000
    }
}
