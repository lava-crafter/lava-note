// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.ImageBranchStore
import com.lavacrafter.notes.data.ImageImportAssetPolicy
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.ImageImportResult
import com.lavacrafter.notes.manager.StrokeManager
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Image and math changes start from the page store: the pages they change get the content the
 * page store computes, on both sides, and the legacy content of other pages is left as it is.
 * Each case makes the two sides differ behind the repository's back first.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class ImageMathFromPageStoreTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var lab: StorageLab
    private lateinit var state: ModelState
    private val store get() = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf)
    private val legacyImageStore get() = ImageBranchStore(lab.fileStore, ProtoBuf)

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
        lab.close()
    }

    private fun run(vararg ops: Op) {
        val repository = lab.newRepository()
        runBlocking { ops.forEach { op -> state = op.expected(state, op.run(repository, lab, state)) } }
    }

    private fun image(id: Long, pageIndex: Int) = ImageObjectData(
        id = id, pageIndex = pageIndex, pageId = state.pageAt(pageIndex), sourcePath = "images/stray-$id.png",
        xOnPage = 1f, yOnPage = 1f, width = 10f, height = 10f,
    )

    private fun pageStoreImageIds(pageIndex: Int): List<Long> {
        val manifest = store.readManifest(lab.noteId, lab.branchId)
        return store.readPageImages(lab.noteId, lab.branchId, manifest, state.pageAt(pageIndex)).map { it.id }.sorted()
    }

    private fun legacyImageIds(pageIndex: Int): List<Long> =
        legacyImageStore.readImageObjects(lab.noteId, lab.branchId).filter { it.pageId == state.pageAt(pageIndex) }.map { it.id }.sorted()

    private fun importImage(pageIndex: Int, pageId: Long? = null): ImageImportResult? = runBlocking {
        lab.newRepository().importImage(
            noteId = lab.noteId, branchId = lab.branchId, sourceUri = lab.imageSource(),
            pageIndex = pageIndex, pageWidthPx = 200f, pageHeightPx = 300f, pageId = pageId,
            centerXOnPage = null, centerYOnPage = null, assetPolicy = ImageImportAssetPolicy.PRESERVE_SOURCE, placement = null,
        )
    }

    private fun marker() = lab.fileStore.branchPageLegacySyncFile(lab.noteId, lab.branchId)

    @Test
    fun anImportGetsAnIdAboveThePageStoresImagesOnItsPage() {
        // Above the counter: only the page's own images can keep the new ID clear of it.
        store.replaceImagePages(lab.noteId, lab.branchId, setOf(state.pageAt(1)), listOf(image(500L, 1)))

        val imported = requireNotNull(importImage(1)).imageObject.id

        assertTrue("imported $imported", imported > 500L)
        assertEquals(listOf(500L, imported), pageStoreImageIds(1))
        // The legacy side is written as the page store computed it.
        assertEquals(listOf(500L, imported), legacyImageIds(1))
        assertFalse(marker().exists())
        lab.assertPageStoreMatchesLegacy("import onto a page-store-only image")
    }

    @Test
    fun anImageOnlyTheLegacyFilesHaveOnTheTargetPageIsNotKept() {
        legacyImageStore.writeImageObjects(lab.noteId, lab.branchId, listOf(image(7L, 1)))

        val imported = requireNotNull(importImage(1)).imageObject.id

        assertEquals(listOf(imported), pageStoreImageIds(1))
        assertEquals(listOf(imported), legacyImageIds(1))
        lab.assertPageStoreMatchesLegacy("import over a legacy-only image")
    }

    @Test
    fun legacyImagesOfOtherPagesAreLeftAsTheyAre() {
        legacyImageStore.writeImageObjects(lab.noteId, lab.branchId, listOf(image(7L, 0)))

        val imported = requireNotNull(importImage(1)).imageObject.id

        assertEquals(listOf(7L), legacyImageIds(0))
        assertEquals(emptyList<Long>(), pageStoreImageIds(0))
        assertEquals(listOf(imported), legacyImageIds(1))
    }

    @Test
    fun aTargetPageThePageStoreDoesNotHaveWritesNothing() {
        val gone = state.pageAt(1)
        run(DeletePage(1))
        val before = lab.observe()

        assertNull(importImage(0, pageId = gone))

        assertEquals(before, lab.observe())
        assertFalse(marker().exists())
    }

    @Test
    fun withoutAPageStoreTheLegacyFilesAreTheInputAndTheOutput() {
        val fresh = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        try {
            fresh.initializeNote()
            // Creates the legacy files only; the page store starts with the first open.
            val page = runBlocking { fresh.newRepository().loadPageContents(fresh.noteId, fresh.branchId) }.first()
            assertFalse(BranchPageStore(fresh.fileStore, StrokeManager(), ProtoBuf).isActive(fresh.noteId, fresh.branchId))
            ImageBranchStore(fresh.fileStore, ProtoBuf).writeImageObjects(fresh.noteId, fresh.branchId, listOf(image(40L, 0).copy(pageId = page.pageId)))
            val result = runBlocking {
                fresh.newRepository().importImage(
                    noteId = fresh.noteId, branchId = fresh.branchId, sourceUri = fresh.imageSource(),
                    pageIndex = 0, pageWidthPx = 200f, pageHeightPx = 300f, pageId = null,
                    centerXOnPage = null, centerYOnPage = null, assetPolicy = ImageImportAssetPolicy.PRESERVE_SOURCE, placement = null,
                )
            }
            val imported = requireNotNull(result).imageObject.id
            assertTrue("imported $imported", imported > 40L)
            assertEquals(listOf(40L, imported), ImageBranchStore(fresh.fileStore, ProtoBuf).readImageObjects(fresh.noteId, fresh.branchId).map { it.id }.sorted())
            assertFalse(BranchPageStore(fresh.fileStore, StrokeManager(), ProtoBuf).isActive(fresh.noteId, fresh.branchId))
        } finally {
            fresh.close()
        }
    }
}
