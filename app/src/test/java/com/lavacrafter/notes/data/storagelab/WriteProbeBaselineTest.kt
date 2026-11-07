package com.lavacrafter.notes.data.storagelab

import android.content.Context
import com.lavacrafter.notes.data.PageBackgroundData
import com.lavacrafter.notes.data.PageBackgroundKind
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.storagelab.KnownStorageIssues.expectInvariant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Deterministic write accounting per operation (files, bytes, fsyncs, and whether pages the
 * operation does not touch get rewritten). Numbers go to stdout as `BASELINE ...` lines, which
 * docs/storage-pr1-baseline.md copies.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WriteProbeBaselineTest {
    private val labs = mutableListOf<StorageLab>()

    @After
    fun tearDown() {
        labs.forEach(StorageLab::close)
    }

    /** A note with [pageCount] pages, [strokesPerPage] strokes on each, page store active. */
    private fun noteWithPages(pageCount: Int, strokesPerPage: Int = 20): Triple<StorageLab, com.lavacrafter.notes.data.NoteContentRepository, ModelState> {
        val context: Context = RuntimeEnvironment.getApplication()
        val lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE).also(labs::add)
        lab.initializeNote()
        lab.activatePageStore()
        val repository = lab.newRepository()
        var state = ModelState(lab.observe().pages, emptyMap())
        runBlocking {
            repeat(pageCount - 1) { state = AddPage(null).let { op -> op.expected(state, op.run(repository, lab, state)) } }
            repeat(pageCount) { page ->
                val ids = (1..strokesPerPage).map { page * 1000 + it }
                state = AddStrokes(page, ids).let { op -> op.expected(state, op.run(repository, lab, state)) }
            }
        }
        return Triple(lab, repository, state)
    }

    private fun measure(label: String, pageCount: Int, touched: Set<Int>, op: (ModelState) -> Op) {
        val (lab, repository, state) = noteWithPages(pageCount)
        val operation = op(state)
        val (_, stats) = lab.recording { runBlocking { operation.run(repository, lab, state) } }
        val untouchedWrites = state.pages.filterIndexed { i, _ -> i !in touched }.sumOf { stats.shardWrites(it) }
        println("BASELINE $label pages=$pageCount: $stats untouchedPageShardWrites=$untouchedWrites")
        expectInvariant("P1", untouchedWrites == 0) { "$label on $pageCount pages rewrote $untouchedWrites shard files of pages it did not touch" }
    }

    @Test
    fun strokeBatchWritesOnlyItsPageAndFourFsyncs() {
        val (lab, repository, state) = noteWithPages(8)
        val op = AddStrokes(3, listOf(777))
        val (_, stats) = lab.recording { runBlocking { op.run(repository, lab, state) } }
        println("BASELINE stroke-batch pages=8: $stats")
        val others = state.pages.filterIndexed { i, _ -> i != 3 }.sumOf { stats.shardWrites(it) }
        assertEquals("a stroke batch must not touch other pages' shards", 0, others)
        // Plan section 6: sync marker, staged tx, committed tx, manifest. Appended logs are not fsynced (A6).
        assertEquals(4, stats.fsyncs)
    }

    @Test fun insertPageInMiddle() = measure("insert-page", 8, emptySet()) { AddPage(4) }
    @Test fun movePage() = measure("move-page", 8, setOf(0, 6)) { MovePage(0, 6) }
    @Test fun deletePage() = measure("delete-page", 8, setOf(3)) { DeletePage(3) }
    @Test fun copyPage() = measure("copy-page", 8, setOf(3)) { CopyPage(3) }

    @Test
    fun costOfInsertingAPageGrowsWithPageCount() {
        val writes = listOf(4, 8, 16).map { pages ->
            val (lab, repository, state) = noteWithPages(pages)
            val op = AddPage(pages / 2)
            lab.recording { runBlocking { op.run(repository, lab, state) } }.second.also {
                println("BASELINE insert-page-scaling pages=$pages: $it")
            }.writes
        }
        // While P1 is open this grows with N; once fixed it is constant.
        expectInvariant("P1", writes.distinct().size == 1) { "writes for 4/8/16 pages: $writes" }
    }

    /** Importing k PDF pages is a page-list change: k pages with no ink, appended at the end. */
    @Test
    fun appendingPdfPagesToANote() {
        val (lab, repository, state) = noteWithPages(8)
        val existing = runBlocking { repository.loadPageContents(lab.noteId, lab.branchId) }
        val pdfPages = (0 until 20).map { index ->
            PageContentData(
                pageId = 0L, pageIndex = existing.size + index,
                pageKind = com.lavacrafter.notes.data.NotePageKind.PDF,
                background = PageBackgroundData(
                    kind = PageBackgroundKind.PDF_PAGE, assetPath = "pdf/a.pdf", pdfSourcePageIndex = index,
                    pdfSourceWidth = 595f, pdfSourceHeight = 842f, pdfSourceMetricsVersion = 1,
                ),
            )
        }
        val (_, stats) = lab.recording { runBlocking { repository.savePageContents(lab.noteId, lab.branchId, existing + pdfPages) } }
        val untouched = state.pages.sumOf { stats.shardWrites(it) }
        println("BASELINE append-20-pdf-pages pages=8: $stats untouchedPageShardWrites=$untouched")
        assertTrue(lab.observe().pages.size == 28)
        expectInvariant("P1", untouched == 0) { "appending PDF pages rewrote $untouched shard files of existing pages" }
    }
}
