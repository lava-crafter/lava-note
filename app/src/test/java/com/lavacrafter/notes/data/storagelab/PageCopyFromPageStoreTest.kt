// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.BranchPageContentStore
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.OpType
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.data.StrokeBranchStore
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.manager.StrokeManager
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * A page copy starts from the page store: the copy gets the content the page store has on the
 * source page, on both sides, and its stroke IDs come from the counter opening a note reserves.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class PageCopyFromPageStoreTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var lab: StorageLab
    private lateinit var state: ModelState
    private val store get() = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf)
    private val legacyPages get() = BranchPageContentStore(context, lab.fileStore, PageMetadataStore(lab.fileStore), ProtoBuf)

    @Before
    fun setUp() {
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        lab.initializeNote()
    }

    @After
    fun tearDown() {
        lab.close()
    }

    private fun withPageStore() {
        lab.activatePageStore()
        state = ModelState(lab.observe().pages, emptyMap())
    }

    private fun run(vararg ops: Op) {
        val repository = lab.newRepository()
        runBlocking { ops.forEach { op -> state = op.expected(state, op.run(repository, lab, state)) } }
    }

    /** Copies the page at [pageIndex] as the page store lists it, or the legacy files without one. */
    private fun copy(pageIndex: Int): Long = runBlocking {
        val pages = if (store.isActive(lab.noteId, lab.branchId)) store.readManifest(lab.noteId, lab.branchId).pages
        else legacyPages.readPageContents(lab.noteId, lab.branchId)
        requireNotNull(lab.newRepository().copyPage(lab.noteId, lab.branchId, pages[pageIndex].pageId, null)).affectedPageId
    }

    private fun add(id: Int, pageIndex: Int, branchId: String = lab.branchId): BranchNoteMutation {
        val page = store.readManifest(lab.noteId, lab.branchId).pages[pageIndex]
        return BranchNoteMutation(branchId, OpType.ADD, StorageLab.stroke(id, page.pageId, page.pageIndex))
    }

    private fun pageStorePageIds(): List<Long> = store.readManifest(lab.noteId, lab.branchId).pages.map { it.pageId }

    @Test
    fun theCopyHasWhatThePageStoreHasOnTheSourcePage() {
        withPageStore()
        run(AddStrokes(0, listOf(1)))
        // Stroke 2 only in the page store: the two sides differ behind the repository's back.
        store.appendMutations(lab.noteId, lab.branchId, listOf(add(2, 0)))

        val copy = copy(0)

        val observed = lab.observe()
        val pageStoreCopies = observed.strokes.filterValues { it == copy }.keys
        assertEquals("both strokes copied: ${observed.strokes}", 2, pageStoreCopies.size)
        assertTrue("past every ID: $pageStoreCopies", pageStoreCopies.all { it > 2 })
        assertEquals(pageStoreCopies, requireNotNull(observed.legacyStrokes).filterValues { it == copy }.keys)
    }

    @Test
    fun aCopyTakesStrokeIdsPastEveryBranchWithoutTheNoteBeingOpened() {
        withPageStore()
        run(AddStrokes(0, listOf(1, 2)))
        val other = runBlocking { lab.newRepository().duplicateNoteBranch(lab.noteId, lab.branchId, "other") }.branchId
        runBlocking { lab.newRepository().appendMutations(lab.noteId, listOf(add(500, 0, other))) }

        val copy = copy(0)

        val copies = lab.observe().strokes.filterValues { it == copy }.keys
        assertEquals(2, copies.size)
        assertTrue("past the other branch's 500: $copies", copies.all { it > 500 })
        lab.assertPageStoreMatchesLegacy("after the copy:")
    }

    @Test
    fun anUnreadableOtherBranchDoesNotStopACopy() {
        withPageStore()
        run(AddStrokes(0, listOf(1)))
        val other = runBlocking { lab.newRepository().createEmptyNoteBranch(lab.noteId, "other") }.branchId
        assertFalse("precondition: only legacy files", store.isActive(lab.noteId, other))
        lab.fileStore.branchSnapshotFile(lab.noteId, other).writeBytes(byteArrayOf(1, 2, 3))

        val copy = copy(0)

        assertEquals(1, lab.observe().strokes.count { it.value == copy })
        lab.assertPageStoreMatchesLegacy("after the copy:")
    }

    @Test
    fun aCopyWritesThePageStoresListOverAnUnreadableLegacyList() {
        withPageStore()
        run(AddPage(null), AddStrokes(1, listOf(1)))
        lab.fileStore.branchPageContentFile(lab.noteId, lab.branchId).writeBytes(byteArrayOf(1, 2, 3))

        val copy = copy(1)

        assertEquals(state.pages + copy, pageStorePageIds())
        assertEquals(pageStorePageIds(), legacyPages.readPageContents(lab.noteId, lab.branchId).map { it.pageId })
        lab.assertPageStoreMatchesLegacy("after the copy:")
    }

    @Test
    fun legacyContentOnNoPageIsLeftAsItIs() {
        withPageStore()
        run(AddStrokes(0, listOf(1)))
        // A legacy stroke on a page neither list has: a copy neither moves it to quarantine nor drops it.
        val legacyOnly = StorageLab.stroke(8, STRAY_PAGE_ID, 5)
        StrokeBranchStore(lab.fileStore, StrokeManager(), ProtoBuf).let { legacy ->
            val current = legacy.readMergedStrokeData(lab.noteId, lab.branchId).values.toList()
            legacy.writeSnapshot(lab.noteId, lab.branchId, current + StrokeManager().toStrokeData(legacyOnly))
        }

        copy(0)

        val legacy = requireNotNull(lab.observe().legacyStrokes)
        assertEquals(STRAY_PAGE_ID, legacy[8])
    }

    @Test
    fun legacyContentNamedOnlyByIndexStaysOnItsPage() {
        withPageStore()
        run(AddPage(null))
        // A legacy stroke that names its page only by index (1). The copy of page 0 goes to index 1.
        val byIndex = StrokeManager().toStrokeData(StorageLab.stroke(8, 0L, 1))
        StrokeBranchStore(lab.fileStore, StrokeManager(), ProtoBuf).writeSnapshot(lab.noteId, lab.branchId, listOf(byIndex))

        copy(0)

        assertEquals(state.pageAt(1), requireNotNull(lab.observe().legacyStrokes)[8])
    }

    @Test
    fun legacyContentOnNoPageNamedOnlyByIndexGoesToQuarantine() {
        withPageStore()
        assertEquals("precondition: one page", 1, state.pages.size)
        // Index 1 is on no page now; after the copy it would be the copy's index.
        val stray = StrokeManager().toStrokeData(StorageLab.stroke(8, 0L, 1))
        StrokeBranchStore(lab.fileStore, StrokeManager(), ProtoBuf).writeSnapshot(lab.noteId, lab.branchId, listOf(stray))

        copy(0)

        val observed = lab.observe()
        assertFalse("not in the legacy files: $observed", 8 in requireNotNull(observed.legacyStrokes))
        assertFalse("not on a page: $observed", 8 in observed.strokes)
        val entry = File(lab.noteDir, "quarantine").listFiles().orEmpty().single { it.name.endsWith("-orphans") }
        assertTrue(File(entry, "strokes.bin").isFile)
        lab.assertPageStoreMatchesLegacy("after the copy:")
    }

    @Test
    fun aCopyTakesStrokeIdsPastLegacyStrokesOnNoPage() {
        withPageStore()
        run(AddStrokes(0, listOf(1)))
        // Stroke 2 is on a page neither list has, so the page store's stroke index, which a new
        // process reserves past, stops at 1.
        StrokeBranchStore(lab.fileStore, StrokeManager(), ProtoBuf).let { legacy ->
            val current = legacy.readMergedStrokeData(lab.noteId, lab.branchId).values.toList()
            legacy.writeSnapshot(lab.noteId, lab.branchId, current + StrokeManager().toStrokeData(StorageLab.stroke(2, STRAY_PAGE_ID, 5)))
        }

        val copy = copy(0)

        val legacy = requireNotNull(lab.observe().legacyStrokes)
        assertEquals("the stray is kept: $legacy", STRAY_PAGE_ID, legacy[2])
        val copies = legacy.filterValues { it == copy }.keys
        assertEquals(1, copies.size)
        assertTrue("past the stray's 2: $copies", copies.all { it > 2 })
    }

    @Test
    fun aCopyThePageStoreWouldRefuseWritesNothing() {
        withPageStore()
        run(AddPage(null), AddStrokes(0, listOf(1)))
        val strokeManager = StrokeManager()
        val repository = lab.newRepository(strokeManager)
        val source = store.readManifest(lab.noteId, lab.branchId).pages.first().pageId
        // The first copy reserves the branch's stroke IDs in this process.
        runBlocking { repository.copyPage(lab.noteId, lab.branchId, source, null) }
        // A stroke only the page store has, with the ID the counter gives next: the page store
        // refuses a copy that takes it.
        val taken = strokeManager.allocateStrokeId() + 1
        store.appendMutations(lab.noteId, lab.branchId, listOf(add(taken, 2)))
        val pagesBefore = legacyPages.readPageContents(lab.noteId, lab.branchId)
        val strokesBefore = lab.observe().legacyStrokes
        val manifestPagesBefore = store.readManifest(lab.noteId, lab.branchId).pages

        try {
            runBlocking { repository.copyPage(lab.noteId, lab.branchId, source, null) }
            fail("copied")
        } catch (expected: IllegalStateException) {
            assertNotNull(expected.message)
        }

        assertEquals(pagesBefore, legacyPages.readPageContents(lab.noteId, lab.branchId))
        assertEquals(strokesBefore, lab.observe().legacyStrokes)
        assertEquals(manifestPagesBefore, store.readManifest(lab.noteId, lab.branchId).pages)
        assertFalse("no marker", lab.fileStore.branchPageLegacySyncFile(lab.noteId, lab.branchId).exists())
    }

    @Test
    fun withoutAPageStoreACopyUsesTheLegacyFiles() {
        val repository = lab.newRepository()
        val first = runBlocking { repository.loadPageContents(lab.noteId, lab.branchId) }.single()
        runBlocking { repository.appendMutations(lab.noteId, listOf(BranchNoteMutation(lab.branchId, OpType.ADD, StorageLab.stroke(1, first.pageId, 0)))) }

        val copy = copy(0)

        assertFalse("no page store is created by a copy", store.isActive(lab.noteId, lab.branchId))
        assertEquals(listOf(first.pageId, copy), legacyPages.readPageContents(lab.noteId, lab.branchId).map { it.pageId })
        val legacy = requireNotNull(lab.observe().legacyStrokes)
        assertEquals(1, legacy.count { it.value == copy })
    }

    @Test
    fun thePageStoreRefusesACopyThatDoesNotMatchItsManifest() {
        withPageStore()
        run(AddPage(null), AddStrokes(0, listOf(1)))
        val manifest = store.readManifest(lab.noteId, lab.branchId)
        val source = manifest.pages.first()
        val target = source.copy(pageId = STRAY_PAGE_ID, pageIndex = 1)
        fun stroke(id: Int) = StrokeManager().toStrokeData(StorageLab.stroke(id, STRAY_PAGE_ID, 1))

        fun refused(what: String, pages: List<PageContentData>, strokes: List<StrokeData>) {
            try {
                store.copyPage(lab.noteId, lab.branchId, pages, source.pageId, STRAY_PAGE_ID, strokes, emptyList(), emptyList(), manifest)
                fail("$what: copied")
            } catch (expected: IllegalStateException) {
                assertNotNull(expected.message)
            }
            assertEquals("$what: nothing published", manifest.pages, store.readManifest(lab.noteId, lab.branchId).pages)
        }
        // Drops the second page as it adds the copy.
        refused("a list without a page", listOf(source, target), listOf(stroke(10)))
        // Stroke 1 is the source's: the index would move it to the copy.
        refused("an ID in use", listOf(source, target) + manifest.pages.drop(1).map { it.copy(pageIndex = 2) }, listOf(stroke(1)))
    }

    private companion object {
        const val STRAY_PAGE_ID = 9_000L
    }
}
