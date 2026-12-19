// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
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
 * result to follow the page store, and the page store to match a repair from its own files.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class PageListFromPageStoreTest {
    private lateinit var context: Context
    private lateinit var lab: StorageLab
    private val store get() = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf)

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

    private fun pageStorePageIds(): List<Long> = store.readManifest(lab.noteId, lab.branchId).pages.map { it.pageId }

    @Test
    fun anInsertStartsFromThePageStoresList() {
        val before = noteWithAPageOnlyThePageStoreHas()

        val result = runBlocking { lab.newRepository().addStandardPage(lab.noteId, lab.branchId, null) }

        assertTrue("a new page ID is past every listed one: ${result.affectedPageId}", result.affectedPageId > STRAY_PAGE_ID)
        val expected = before.map { it.pageId } + result.affectedPageId
        assertEquals(expected, result.pageContents.map { it.pageId })
        assertEquals(expected, pageStorePageIds())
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
        lab.assertPageStoreConsistent("after the move:")
    }

    @Test
    fun aMoveOfAPageOnlyThePageStoreHasMovesIt() {
        val before = noteWithAPageOnlyThePageStoreHas().map { it.pageId }

        val result = runBlocking { lab.newRepository().movePage(lab.noteId, lab.branchId, STRAY_PAGE_ID, targetPageIndex = 0) }

        val expected = listOf(STRAY_PAGE_ID) + before.dropLast(1)
        assertEquals(expected, result?.pageContents?.map { it.pageId })
        lab.assertPageStoreConsistent("after the move:")
    }

    @Test
    fun aDeleteStartsFromThePageStoresList() {
        val before = noteWithAPageOnlyThePageStoreHas().map { it.pageId }

        val result = runBlocking { lab.newRepository().deletePage(lab.noteId, lab.branchId, before.first()) }

        val expected = before.drop(1)
        assertEquals(expected, result?.pageContents?.map { it.pageId })
        assertEquals(expected, pageStorePageIds())
        lab.assertPageStoreConsistent("after the delete:")
    }

    @Test
    fun aDeleteOfAPageOnlyThePageStoreHasWritesBothLists() {
        val before = noteWithAPageOnlyThePageStoreHas().map { it.pageId }

        val result = runBlocking { lab.newRepository().deletePage(lab.noteId, lab.branchId, STRAY_PAGE_ID) }

        val expected = before.dropLast(1)
        assertEquals(expected, result?.pageContents?.map { it.pageId })
        assertEquals(expected, pageStorePageIds())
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
    }

    @Test
    fun savingAPageListReplacesThePageStoresListWithoutARebuild() {
        val before = noteWithAPageOnlyThePageStoreHas()
        val generation = store.readManifest(lab.noteId, lab.branchId).storageGeneration
        val saved = before.dropLast(1).reversed().mapIndexed { index, page -> page.copy(pageIndex = index) }

        runBlocking { lab.newRepository().savePageContents(lab.noteId, lab.branchId, saved) }

        assertEquals(saved.map { it.pageId }, pageStorePageIds())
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
    fun aMoveAndADeleteChangeThePageStoresList() {
        val repository = lab.newRepository()
        val ids = runBlocking {
            repository.addStandardPage(lab.noteId, lab.branchId, null)
            repository.addStandardPage(lab.noteId, lab.branchId, null).pageContents.map { it.pageId }
        }

        runBlocking { repository.movePage(lab.noteId, lab.branchId, ids.first(), 99) }
        assertEquals(ids.drop(1) + ids.first(), pageStorePageIds())
        runBlocking { repository.deletePage(lab.noteId, lab.branchId, ids.first()) }
        assertEquals(ids.drop(1), pageStorePageIds())
    }

    private companion object {
        const val STRAY_PAGE_ID = 9_000L
    }
}
