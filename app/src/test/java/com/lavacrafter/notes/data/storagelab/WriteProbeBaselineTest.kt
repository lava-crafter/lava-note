// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import com.lavacrafter.notes.data.StorageWriteKind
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
 * operation does not touch get rewritten). Numbers go to stdout as `BASELINE ...` lines.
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

    private fun measure(label: String, issue: String, pageCount: Int, touched: Set<Int>, op: (ModelState) -> Op) {
        val (lab, repository, state) = noteWithPages(pageCount)
        val operation = op(state)
        val (_, stats) = lab.recording { runBlocking { operation.run(repository, lab, state) } }
        val untouchedWrites = state.pages.filterIndexed { i, _ -> i !in touched }.sumOf { stats.shardWrites(it) }
        println("BASELINE $label pages=$pageCount: $stats untouchedPageShardWrites=$untouchedWrites")
        lab.assertPageStoreConsistent(label)
        expectInvariant(issue, untouchedWrites == 0) { "$label on $pageCount pages rewrote $untouchedWrites shard files of pages it did not touch" }
    }

    /** Shard files of [pageId] that [stats] wrote, by name (strokes.snapshot, objects.bin, ...). */
    private fun shardFilesOf(stats: WriteStats, pageId: Long): Set<String> =
        stats.files.filter { "/pages/$pageId/" in it }.mapTo(sortedSetOf()) { it.substringAfterLast('/') }

    @Test
    fun strokeBatchWritesOnlyItsPageAndTwoFsyncs() {
        val (lab, repository, state) = noteWithPages(8)
        val op = AddStrokes(3, listOf(777))
        val (_, stats) = lab.recording { runBlocking { op.run(repository, lab, state) } }
        println("BASELINE stroke-batch pages=8: $stats")
        val others = state.pages.filterIndexed { i, _ -> i != 3 }.sumOf { stats.shardWrites(it) }
        assertEquals("a stroke batch must not touch other pages' shards", 0, others)
        // Page log and commit log. Not the manifest, and no legacy log any more.
        assertEquals(2, stats.fsyncs)
        assertEquals("no legacy file: ${stats.files}", 0, stats.writesTo { it.endsWith("/operation.bin") || it.endsWith("/snapshot.bin") })
        assertEquals(0, stats.count(StorageWriteKind.SNAPSHOT))
    }

    @Test fun insertPageInMiddle() = measure("insert-page", "P1-insert", 8, emptySet()) { AddPage(4) }
    @Test fun movePage() = measure("move-page", "P1-move", 8, setOf(0, 6)) { MovePage(0, 6) }

    /** 5b-2: a page-list change writes one page-store file, the manifest. */
    @Test fun insertAndMoveWriteOnlyTheManifest() {
        val (lab, repository, start) = noteWithPages(8)
        var state = start
        listOf(AddPage(4), MovePage(0, 6)).forEach { op ->
            val (result, stats) = lab.recording { runBlocking { op.run(repository, lab, state) } }
            state = op.expected(state, result)
            assertEquals(op.label, listOf("/" + lab.fileStore.branchPageManifestFile(lab.noteId, lab.branchId).relativeTo(lab.noteDir).path), lab.pageStoreFiles(stats))
            lab.assertPageStoreConsistent(op.label)
        }
    }
    @Test fun deletePage() = measure("delete-page", "P1-delete", 8, setOf(3)) { DeletePage(3) }
    @Test fun copyPage() = measure("copy-page", "P1-copy", 8, setOf(3)) { CopyPage(3) }

    /** I1: importing an image writes only that page's objects.bin. */
    @Test
    fun importImageWritesOnlyItsPage() {
        val (lab, repository, state) = noteWithPages(8)
        val op = ImportImage(3)
        val (_, stats) = lab.recording { runBlocking { op.run(repository, lab, state) } }
        val untouched = state.pages.filterIndexed { i, _ -> i != 3 }.sumOf { stats.shardWrites(it) }
        val touched = shardFilesOf(stats, state.pageAt(3))
        println("BASELINE import-image pages=8: $stats untouchedPageShardWrites=$untouched touchedPageFiles=$touched")
        lab.assertPageStoreConsistent("import-image")
        expectInvariant("P1-image", untouched == 0 && touched == setOf("objects.bin")) {
            "image import on page 3 of 8 rewrote $untouched shard files of other pages and $touched of its own"
        }
    }

    /** A note whose every page has one math widget, labelled "p<index>". */
    private fun noteWithMath(pageCount: Int): Triple<StorageLab, com.lavacrafter.notes.data.NoteContentRepository, ModelState> {
        val (lab, repository, start) = noteWithPages(pageCount)
        var state = start
        runBlocking {
            repeat(pageCount) { page ->
                state = SaveMath(page, listOf("p$page")).let { op -> op.expected(state, op.run(repository, lab, state)) }
            }
        }
        return Triple(lab, repository, state)
    }

    /** D5: a whole-branch math save that changes one page writes only that page's math.bin. */
    @Test fun fullMathSaveWritesOnlyTheChangedPage() = measureMath("math-save-full", SaveMath(3, listOf("new"), full = true))

    /** D5: a multi-page math save writes only the pages whose math changed. */
    @Test fun pageMathSaveWritesOnlyTheChangedPage() = measureMath("math-save-pages", SaveMath(3, listOf("new")))

    private fun measureMath(label: String, op: Op) {
        val (lab, repository, state) = noteWithMath(8)
        val (_, stats) = lab.recording { runBlocking { op.run(repository, lab, state) } }
        val untouched = state.pages.filterIndexed { i, _ -> i != 3 }.sumOf { stats.shardWrites(it) }
        val touched = shardFilesOf(stats, state.pageAt(3))
        println("BASELINE $label pages=8: $stats untouchedPageShardWrites=$untouched touchedPageFiles=$touched")
        lab.assertPageStoreConsistent(label)
        expectInvariant("P1-math", untouched == 0 && touched == setOf("math.bin")) {
            "$label on page 3 of 8 rewrote $untouched shard files of other pages and $touched of its own"
        }
    }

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
        expectInvariant("P1-insert", writes.distinct().size == 1) { "writes for 4/8/16 pages: $writes" }
    }

    /** Importing k PDF pages is a page-list change: k pages with no ink, appended at the end. */
    @Test
    fun appendingPdfPagesToANote() {
        val (lab, repository, state) = noteWithPages(8)
        val op = ImportPdf(null, pageCount = 20)
        val (_, stats) = lab.recording { runBlocking { op.run(repository, lab, state) } }
        val untouched = state.pages.sumOf { stats.shardWrites(it) }
        println("BASELINE append-20-pdf-pages pages=8: $stats untouchedPageShardWrites=$untouched")
        assertEquals(28, lab.observe().pages.size)
        assertEquals(0, stats.writesTo { "/pages/" in it || "/global/" in it })
        lab.assertPageStoreConsistent("append-20-pdf-pages")
        expectInvariant("P1-import", untouched == 0) { "appending PDF pages rewrote $untouched shard files of existing pages" }
    }
}
