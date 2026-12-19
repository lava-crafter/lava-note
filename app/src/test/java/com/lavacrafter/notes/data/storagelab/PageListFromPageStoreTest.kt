// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import com.lavacrafter.notes.data.BranchPageContentStore
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.PageBackgroundData
import com.lavacrafter.notes.data.PageBackgroundKind
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.manager.StrokeManager
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Page-list operations start from the page store's page list and write only the page store. Each
 * case changes the page store behind the repository's back, runs an operation, and expects the
 * result to follow the page store, no legacy file to be written, and the page store to match a
 * repair from its own files. A branch without a page store is migrated first.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class PageListFromPageStoreTest {
    private lateinit var context: Context
    private lateinit var lab: StorageLab
    private val store get() = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf)
    private val legacyPages get() = BranchPageContentStore(context, lab.fileStore, PageMetadataStore(lab.fileStore), ProtoBuf)

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        lab.initializeNote()
    }

    @After
    fun tearDown() {
        lab.close()
    }

    /** A two-page note with a page store whose list also has [STRAY_PAGE_ID] at the end. */
    private fun noteWithAPageOnlyThePageStoreHas(): List<PageContentData> {
        lab.activatePageStore()
        runBlocking { lab.newRepository().addStandardPage(lab.noteId, lab.branchId, null) }
        val pages = store.readManifest(lab.noteId, lab.branchId).pages
        val stray = pages.last().copy(pageId = STRAY_PAGE_ID, pageIndex = pages.size)
        store.applyPageList(lab.noteId, lab.branchId, pages + stray)
        return pages + stray
    }

    /** After a migration the legacy files are in `legacy_retired/`; no write puts one back. */
    private fun assertLegacyFilesNotWritten() {
        val written = lab.fileStore.branchLegacyFiles(lab.noteId, lab.branchId).filter(File::exists).map(File::getName)
        assertEquals("legacy files written", emptyList<String>(), written)
    }

    private fun retiredPageIds(): List<Long> = legacyPages.readPageContentsForAssetScan(
        File(lab.fileStore.branchLegacyRetiredDir(lab.noteId, lab.branchId), "page_content.bin"),
    ).orEmpty().map { it.pageId }

    private fun pageStorePageIds(): List<Long> = store.readManifest(lab.noteId, lab.branchId).pages.map { it.pageId }

    @Test
    fun anInsertStartsFromThePageStoresList() {
        val before = noteWithAPageOnlyThePageStoreHas()

        val result = runBlocking { lab.newRepository().addStandardPage(lab.noteId, lab.branchId, null) }

        assertTrue("a new page ID is past every listed one: ${result.affectedPageId}", result.affectedPageId > STRAY_PAGE_ID)
        val expected = before.map { it.pageId } + result.affectedPageId
        assertEquals(expected, result.pageContents.map { it.pageId })
        assertEquals(expected, pageStorePageIds())
        assertLegacyFilesNotWritten()
        lab.assertPageStoreConsistent("after the insert:")
    }

    @Test
    fun anInsertTakesThePageSizeThePageStoreHas() {
        lab.activatePageStore()
        val pages = store.readManifest(lab.noteId, lab.branchId).pages
        val wide = pages.single().copy(pageSize = pages.single().pageSize.copy(width = 1_234f))
        store.applyPageList(lab.noteId, lab.branchId, listOf(wide))

        val result = runBlocking { lab.newRepository().addStandardPage(lab.noteId, lab.branchId, null) }

        assertEquals(1_234f, result.pageContents.last().pageSize.width)
        assertLegacyFilesNotWritten()
        lab.assertPageStoreConsistent("after the insert:")
    }

    @Test
    fun thePageStoreTakesTheListAsTheLegacyFilesWroteIt() {
        // A Cornell background, which the legacy page list no longer stores, only in the page store.
        lab.activatePageStore()
        val page = store.readManifest(lab.noteId, lab.branchId).pages.single()
        store.applyPageList(lab.noteId, lab.branchId, listOf(page.copy(background = PageBackgroundData(kind = PageBackgroundKind.CORNELL))))

        runBlocking { lab.newRepository().addStandardPage(lab.noteId, lab.branchId, null) }

        val kinds = store.readManifest(lab.noteId, lab.branchId).pages.map { it.background.kind }
        assertFalse("written as blank: $kinds", PageBackgroundKind.CORNELL in kinds)
        lab.assertPageStoreConsistent("after the insert:")
    }

    @Test
    fun pageOperationsReturnTheListAsWritten() {
        // Cornell backgrounds only in the page store: each operation must return them as the blank
        // backgrounds the legacy files and the page store end up with.
        lab.activatePageStore()
        runBlocking { lab.newRepository().addStandardPage(lab.noteId, lab.branchId, null) }
        fun cornellInThePageStore() {
            val pages = store.readManifest(lab.noteId, lab.branchId).pages
            store.applyPageList(lab.noteId, lab.branchId, pages.map { it.copy(background = PageBackgroundData(kind = PageBackgroundKind.CORNELL)) })
        }

        cornellInThePageStore()
        val inserted = runBlocking { lab.newRepository().addStandardPage(lab.noteId, lab.branchId, 0) }
        cornellInThePageStore()
        val moved = runBlocking { lab.newRepository().movePage(lab.noteId, lab.branchId, inserted.affectedPageId, 99) }
        cornellInThePageStore()
        val deleted = runBlocking { lab.newRepository().deletePage(lab.noteId, lab.branchId, inserted.affectedPageId) }

        listOf("insert" to inserted, "move" to moved, "delete" to deleted).forEach { (operation, result) ->
            val kinds = result?.pageContents?.map { it.background.kind }
            assertEquals("$operation: $kinds", List(kinds?.size ?: -1) { PageBackgroundKind.BLANK }, kinds)
        }
        lab.assertPageStoreConsistent("after the operations:")
    }

    @Test
    fun aMoveStartsFromThePageStoresList() {
        val before = noteWithAPageOnlyThePageStoreHas().map { it.pageId }

        val result = runBlocking { lab.newRepository().movePage(lab.noteId, lab.branchId, before.first(), targetPageIndex = 99) }

        val expected = before.drop(1) + before.first()
        assertEquals(expected, result?.pageContents?.map { it.pageId })
        assertEquals(expected, pageStorePageIds())
        assertLegacyFilesNotWritten()
        lab.assertPageStoreConsistent("after the move:")
    }

    @Test
    fun aMoveOfAPageOnlyThePageStoreHasMovesIt() {
        val before = noteWithAPageOnlyThePageStoreHas().map { it.pageId }

        val result = runBlocking { lab.newRepository().movePage(lab.noteId, lab.branchId, STRAY_PAGE_ID, targetPageIndex = 0) }

        val expected = listOf(STRAY_PAGE_ID) + before.dropLast(1)
        assertEquals(expected, result?.pageContents?.map { it.pageId })
        assertLegacyFilesNotWritten()
        lab.assertPageStoreConsistent("after the move:")
    }

    @Test
    fun aDeleteStartsFromThePageStoresList() {
        val before = noteWithAPageOnlyThePageStoreHas().map { it.pageId }

        val result = runBlocking { lab.newRepository().deletePage(lab.noteId, lab.branchId, before.first()) }

        val expected = before.drop(1)
        assertEquals(expected, result?.pageContents?.map { it.pageId })
        assertEquals(expected, pageStorePageIds())
        assertLegacyFilesNotWritten()
        lab.assertPageStoreConsistent("after the delete:")
    }

    @Test
    fun aDeleteOfAPageOnlyThePageStoreHasWritesBothLists() {
        val before = noteWithAPageOnlyThePageStoreHas().map { it.pageId }

        val result = runBlocking { lab.newRepository().deletePage(lab.noteId, lab.branchId, STRAY_PAGE_ID) }

        val expected = before.dropLast(1)
        assertEquals(expected, result?.pageContents?.map { it.pageId })
        assertEquals(expected, pageStorePageIds())
        assertLegacyFilesNotWritten()
        lab.assertPageStoreConsistent("after the delete:")
    }

    @Test
    fun anUnreadableRetiredListDoesNotMatter() {
        lab.activatePageStore()
        runBlocking { lab.newRepository().addStandardPage(lab.noteId, lab.branchId, null) }
        val before = pageStorePageIds()
        File(lab.fileStore.branchLegacyRetiredDir(lab.noteId, lab.branchId), "page_content.bin").writeBytes(byteArrayOf(1, 2, 3))

        runBlocking { lab.newRepository().deletePage(lab.noteId, lab.branchId, before.first()) }

        assertEquals(before.drop(1), pageStorePageIds())
        assertLegacyFilesNotWritten()
        lab.assertPageStoreConsistent("after the delete:")
    }

    @Test
    fun aPageOnlyTheLegacyFilesHaveIsNotThereToMoveOrDelete() {
        lab.activatePageStore()
        runBlocking { lab.newRepository().addStandardPage(lab.noteId, lab.branchId, null) }
        val pages = store.readManifest(lab.noteId, lab.branchId).pages
        store.applyPageList(lab.noteId, lab.branchId, pages.dropLast(1))
        val legacyOnly = pages.last().pageId

        val repository = lab.newRepository()
        assertEquals(null, runBlocking { repository.movePage(lab.noteId, lab.branchId, legacyOnly, 0) })
        assertEquals(null, runBlocking { repository.deletePage(lab.noteId, lab.branchId, legacyOnly) })
        assertLegacyFilesNotWritten()
        assertFalse(
            "nothing pending",
            lab.fileStore.branchPageLegacySyncFile(lab.noteId, lab.branchId).exists(),
        )
    }

    @Test
    fun savingAPageListReplacesThePageStoresListWithoutARebuild() {
        val before = noteWithAPageOnlyThePageStoreHas()
        val generation = store.readManifest(lab.noteId, lab.branchId).storageGeneration
        val saved = before.dropLast(1).reversed().mapIndexed { index, page -> page.copy(pageIndex = index) }

        runBlocking { lab.newRepository().savePageContents(lab.noteId, lab.branchId, saved) }

        assertEquals(saved.map { it.pageId }, pageStorePageIds())
        assertLegacyFilesNotWritten()
        assertEquals("no rebuild", generation, store.readManifest(lab.noteId, lab.branchId).storageGeneration)
        lab.assertPageStoreConsistent("after the save:")
    }

    @Test
    fun savingAPageListWithoutAPageDropsItsStrokes() {
        lab.activatePageStore()
        var state = ModelState(lab.observe().pages, emptyMap())
        val repository = lab.newRepository()
        runBlocking {
            listOf(AddPage(null), AddStrokes(0, listOf(1)), AddStrokes(1, listOf(2)))
                .forEach { op -> state = op.expected(state, op.run(repository, lab, state)) }
        }
        val pages = store.readManifest(lab.noteId, lab.branchId).pages

        runBlocking { lab.newRepository().savePageContents(lab.noteId, lab.branchId, pages.take(1)) }

        assertEquals(mapOf(1 to pages.first().pageId), lab.observe().strokes)
        lab.assertPageStoreConsistent("after the save:")

        // A stale list that names the page again: it comes back empty.
        runBlocking { lab.newRepository().savePageContents(lab.noteId, lab.branchId, pages) }

        assertEquals(pages.map { it.pageId }, pageStorePageIds())
        assertEquals(mapOf(1 to pages.first().pageId), lab.observe().strokes)
        lab.assertPageStoreConsistent("after listing the page again:")
    }

    @Test
    fun withoutAPageStoreAnInsertMigratesFirst() {
        val legacy = legacyPages.readPageContents(lab.noteId, lab.branchId).map { it.pageId }

        val result = runBlocking { lab.newRepository().addStandardPage(lab.noteId, lab.branchId, null) }

        assertTrue("migrated", store.isActive(lab.noteId, lab.branchId))
        assertEquals(result.pageContents.map { it.pageId }, pageStorePageIds())
        assertEquals(legacy + result.affectedPageId, pageStorePageIds())
        assertEquals("retired as they were", legacy, retiredPageIds())
        assertLegacyFilesNotWritten()
        lab.assertPageStoreConsistent("after the insert:")
    }

    @Test
    fun withoutAPageStoreAMoveAndADeleteMigrateFirst() {
        val repository = lab.newRepository()
        val ids = runBlocking {
            repository.addStandardPage(lab.noteId, lab.branchId, null)
            repository.addStandardPage(lab.noteId, lab.branchId, null).pageContents.map { it.pageId }
        }

        runBlocking { repository.movePage(lab.noteId, lab.branchId, ids.first(), 99) }
        assertEquals(ids.drop(1) + ids.first(), pageStorePageIds())
        runBlocking { repository.deletePage(lab.noteId, lab.branchId, ids.first()) }
        assertEquals(ids.drop(1), pageStorePageIds())
        assertLegacyFilesNotWritten()
    }

    @Test
    fun aBranchWhoseMigrationFailsIsNotWritten() {
        val legacyFile = lab.fileStore.branchPageContentFile(lab.noteId, lab.branchId)
        legacyFile.writeBytes(byteArrayOf(1, 2, 3))
        val pages = listOf(PageContentData(pageId = 77L))

        val failure = runCatching { runBlocking { lab.newRepository().savePageContents(lab.noteId, lab.branchId, pages) } }

        assertTrue("the save fails", failure.isFailure)
        assertFalse("no page store", store.isActive(lab.noteId, lab.branchId))
        assertTrue("the legacy list stays as it was", legacyFile.readBytes().contentEquals(byteArrayOf(1, 2, 3)))
    }

    private companion object {
        const val STRAY_PAGE_ID = 9_000L
    }
}
