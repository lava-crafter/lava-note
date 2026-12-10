// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.BranchPageContentStore
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.ImportStaging
import com.lavacrafter.notes.data.OpType
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.data.StorageWriteEvent
import com.lavacrafter.notes.data.StorageWriteKind
import com.lavacrafter.notes.data.StorageWriteObserver
import com.lavacrafter.notes.data.StorageWritePhase
import com.lavacrafter.notes.data.StorageWriteProbe
import com.lavacrafter.notes.manager.StrokeManager
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * PDF imports start from the page store's page list, ask the page store whether a page can be
 * replaced, and leave a page-list write that failed (and may have landed) to a rebuild.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class PdfImportFromPageStoreTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var lab: StorageLab
    private lateinit var state: ModelState
    private val store get() = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf)
    private val legacyPages get() = BranchPageContentStore(context, lab.fileStore, PageMetadataStore(lab.fileStore), ProtoBuf)

    @Before
    fun setUp() {
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        lab.initializeNote()
        lab.activatePageStore()
        state = ModelState(lab.observe().pages, emptyMap())
        run(AddPage(null))
    }

    @After
    fun tearDown() {
        StorageWriteProbe.observer = null
        lab.close()
    }

    private fun run(vararg ops: Op) {
        val repository = lab.newRepository()
        runBlocking { ops.forEach { op -> state = op.expected(state, op.run(repository, lab, state)) } }
    }

    private fun legacyPageIds(): List<Long> = legacyPages.readPageContents(lab.noteId, lab.branchId).map { it.pageId }

    private fun pageStorePageIds(): List<Long> = store.readManifest(lab.noteId, lab.branchId).pages.map { it.pageId }

    private fun publishedPdfs(): List<String> =
        lab.fileStore.pdfAssetsDir(lab.noteId).listFiles().orEmpty()
            .map(File::getName).filter { it.endsWith(".pdf") && !ImportStaging.isStagingFileName(it) }

    private fun replace(pageIndex: Int) = runBlocking {
        lab.newRepository().importPdfReplacingPage(lab.noteId, lab.branchId, lab.pdfSource(1), state.pageAt(pageIndex))
    }

    private fun marker(): File = lab.fileStore.branchPageLegacySyncFile(lab.noteId, lab.branchId)

    @Test
    fun anImportStartsFromThePageStoresList() {
        val pages = store.readManifest(lab.noteId, lab.branchId).pages
        store.applyPageList(lab.noteId, lab.branchId, pages + pages.last().copy(pageId = 9_000L, pageIndex = pages.size))

        val result = runBlocking { lab.newRepository().importPdf(lab.noteId, lab.branchId, lab.pdfSource(2), null) }

        assertEquals(3, result?.insertedPageStart)
        val ids = pageStorePageIds()
        assertEquals(pages.map { it.pageId } + 9_000L, ids.take(3))
        assertEquals(5, ids.size)
        assertEquals(ids, legacyPageIds())
        lab.assertPageStoreMatchesLegacy("after the import:")
    }

    @Test
    fun withAPendingMarkerTheInsertionPointComesFromTheLegacyList() {
        // The legacy list is the newer one: the commit rebuilds the page store from it, so the
        // insertion point must be read from it too, not from the page store's stale order.
        run(AddPage(null))
        val pages = store.readManifest(lab.noteId, lab.branchId).pages
        store.applyPageList(lab.noteId, lab.branchId, pages.reversed().mapIndexed { index, page -> page.copy(pageIndex = index) })
        marker().apply { parentFile?.mkdirs() }.writeBytes(byteArrayOf(1))

        val result = runBlocking { lab.newRepository().importPdf(lab.noteId, lab.branchId, lab.pdfSource(2), 1) }

        assertEquals(1, result?.insertedPageStart)
        val ids = legacyPageIds()
        assertEquals(listOf(pages.first().pageId), ids.take(1))
        assertEquals(pages.drop(1).map { it.pageId }, ids.takeLast(2))
        assertEquals(ids, pageStorePageIds())
        lab.assertPageStoreMatchesLegacy("after the import:")
    }

    @Test
    fun aPageNeverWrittenIsReplaced() {
        assertNotNull(replace(1))
        assertEquals(2, pageStorePageIds().size)
        assertFalse(state.pageAt(1) in pageStorePageIds())
        lab.assertPageStoreMatchesLegacy("after the replace:")
    }

    @Test
    fun aPageWhoseStrokesWereAllRemovedIsReplaced() {
        run(AddStrokes(1, listOf(5)), RemoveStrokes(listOf(5)))
        assertNotNull(replace(1))
        lab.assertPageStoreMatchesLegacy("after the replace:")
    }

    @Test
    fun aPageWithStrokesIsNotReplaced() {
        run(AddStrokes(1, listOf(5)))
        assertNull(replace(1))
        assertEquals(state.pages, pageStorePageIds())
    }

    @Test
    fun aPageWithOnlyGlobalStrokesIsNotReplaced() {
        run(AddStrokes(1, listOf(5), global = true))
        assertNull(replace(1))
        assertEquals(state.pages, pageStorePageIds())
    }

    @Test
    fun aPageWithOnlyAnImageIsNotReplaced() {
        run(ImportImage(1))
        assertNull(replace(1))
        assertEquals(state.pages, pageStorePageIds())
    }

    @Test
    fun aPageWithOnlyMathIsNotReplaced() {
        run(SaveMath(1, listOf("a")))
        assertNull(replace(1))
        assertEquals(state.pages, pageStorePageIds())
    }

    @Test
    fun aPageWithStrokesOnlyThePageStoreHasIsNotReplaced() {
        store.appendMutations(
            lab.noteId, lab.branchId,
            listOf(BranchNoteMutation(lab.branchId, OpType.ADD, StorageLab.stroke(50, state.pageAt(1), 1))),
        )
        assertNull(replace(1))
    }

    @Test
    fun aPageWithMathOnlyThePageStoreHasIsNotReplaced() {
        store.replaceMathPage(lab.noteId, lab.branchId, 1, listOf(StorageLab.mathWidget(9_999, "stray", state.pageAt(1), 1)))
        assertNull(replace(1))
    }

    /** Fails the legacy page-list write once, at [phase]: BEFORE leaves the old file, AFTER the new one. */
    private fun failingPageListWrite(phase: StorageWritePhase): StorageWriteObserver {
        val target = lab.fileStore.branchPageContentFile(lab.noteId, lab.branchId).absoluteFile
        var fired = false
        return StorageWriteObserver { event: StorageWriteEvent ->
            if (!fired && event.kind == StorageWriteKind.SNAPSHOT && event.phase == phase && event.file.absoluteFile == target) {
                fired = true
                throw IOException("injected page-list write failure at $phase")
            }
        }
    }

    @Test
    fun aPageListWriteThatFailedBeforeLandingKeepsTheMarkerAndDropsThePdf() {
        StorageWriteProbe.observer = failingPageListWrite(StorageWritePhase.BEFORE)
        val result = runBlocking { lab.newRepository().importPdf(lab.noteId, lab.branchId, lab.pdfSource(2), null) }
        StorageWriteProbe.observer = null

        assertNull(result)
        assertTrue("the marker stays", marker().exists())
        assertEquals(emptyList<String>(), publishedPdfs())
        lab.activatePageStore()
        assertFalse(marker().exists())
        assertEquals(state.pages, pageStorePageIds())
        assertEquals(state.pages, legacyPageIds())
        lab.assertPageStoreMatchesLegacy("after reopening:")
    }

    @Test
    fun aPageListWriteThatFailedAfterLandingKeepsTheMarkerAndThePdf() {
        StorageWriteProbe.observer = failingPageListWrite(StorageWritePhase.AFTER)
        val result = runBlocking { lab.newRepository().importPdf(lab.noteId, lab.branchId, lab.pdfSource(2), null) }
        StorageWriteProbe.observer = null

        assertNull(result)
        assertTrue("the marker stays", marker().exists())
        assertEquals(1, publishedPdfs().size)
        lab.activatePageStore()
        assertFalse(marker().exists())
        val ids = pageStorePageIds()
        assertEquals("the pages the legacy list got are in the page store", 4, ids.size)
        assertEquals(ids, legacyPageIds())
        lab.assertPageStoreMatchesLegacy("after reopening:")
    }

    @Test
    fun aFailedReplaceKeepsTheMarker() {
        StorageWriteProbe.observer = failingPageListWrite(StorageWritePhase.AFTER)
        assertNull(replace(1))
        StorageWriteProbe.observer = null

        assertTrue(marker().exists())
        lab.activatePageStore()
        assertEquals(legacyPageIds(), pageStorePageIds())
        assertFalse(state.pageAt(1) in pageStorePageIds())
        lab.assertPageStoreMatchesLegacy("after reopening:")
    }
}
