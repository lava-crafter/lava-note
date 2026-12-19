// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.ImageImportAssetPolicy
import com.lavacrafter.notes.data.ImageImportResult
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.PageMetadataStore
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.nextMathWidgetId
import java.io.File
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
 * Image and math changes start from the page store and write only the page store: the pages they
 * change get the content the page store computes. Cases change the page store behind the
 * repository's back first.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class ImageMathFromPageStoreTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var lab: StorageLab
    private lateinit var state: ModelState
    private val store get() = BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf)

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

    private fun importImage(pageIndex: Int, pageId: Long? = null): ImageImportResult? = runBlocking {
        lab.newRepository().importImage(
            noteId = lab.noteId, branchId = lab.branchId, sourceUri = lab.imageSource(),
            pageIndex = pageIndex, pageWidthPx = 200f, pageHeightPx = 300f, pageId = pageId,
            centerXOnPage = null, centerYOnPage = null, assetPolicy = ImageImportAssetPolicy.PRESERVE_SOURCE, placement = null,
        )
    }

    @Test
    fun anImportGetsAnIdAboveThePageStoresImagesOnItsPage() {
        // Above the counter: only the page's own images can keep the new ID clear of it.
        store.replaceImagePages(lab.noteId, lab.branchId, setOf(state.pageAt(1)), listOf(image(500L, 1)))

        val imported = requireNotNull(importImage(1)).imageObject.id

        assertTrue("imported $imported", imported > 500L)
        assertEquals(listOf(500L, imported), pageStoreImageIds(1))
        lab.assertPageStoreConsistent("import onto a page-store-only image")
    }

    @Test
    fun aTargetPageThePageStoreDoesNotHaveWritesNothing() {
        val gone = state.pageAt(1)
        run(DeletePage(1))
        val before = lab.observe()

        assertNull(importImage(0, pageId = gone))

        assertEquals(before, lab.observe())
    }

    @Test
    fun aPageSaveWritesNormalizedImages() {
        val valid = image(11L, 1)
        val noSize = image(12L, 1).copy(width = 0f)
        val otherPage = image(13L, 0)

        runBlocking {
            lab.newRepository().saveImageObjectsForPages(lab.noteId, lab.branchId, setOf(state.pageAt(1)), listOf(valid, noSize, otherPage))
        }

        assertEquals(listOf(11L), pageStoreImageIds(1))
        // Not a page the save names: it is not taken.
        assertEquals(emptyList<Long>(), pageStoreImageIds(0))
        lab.assertPageStoreConsistent("page image save with an invalid image")
    }

    @Test
    fun aPageSaveReplacesWhatThePageStoreHasOnThePage() {
        store.replaceImagePages(lab.noteId, lab.branchId, setOf(state.pageAt(1)), listOf(image(500L, 1)))

        runBlocking { lab.newRepository().saveImageObjectsForPages(lab.noteId, lab.branchId, setOf(state.pageAt(1)), listOf(image(9L, 1))) }

        assertEquals(listOf(9L), pageStoreImageIds(1))
    }

    @Test
    fun aWholeSaveWritesOnlyThePagesWhoseImagesChange() {
        runBlocking { lab.newRepository().saveImageObjectsForPages(lab.noteId, lab.branchId, setOf(state.pageAt(0)), listOf(image(1L, 0))) }
        val changedPage = lab.pageDir(state.pageAt(1))

        val (_, stats) = lab.recording {
            runBlocking { lab.newRepository().saveImageObjects(lab.noteId, lab.branchId, listOf(image(1L, 0), image(2L, 1))) }
        }

        // Page 1 was never written, so its first write creates all its files; page 0 is not touched.
        val changedDir = "/" + changedPage.relativeTo(lab.fileStore.noteDir(lab.noteId)).path + "/"
        val shardWrites = lab.pageStoreFiles(stats).filter { "/pages/" in it }
        assertTrue("$shardWrites", shardWrites.isNotEmpty() && shardWrites.all { it.startsWith(changedDir) })
        assertEquals(0, stats.shardWrites(state.pageAt(0)))
        assertEquals(listOf(1L), pageStoreImageIds(0))
        assertEquals(listOf(2L), pageStoreImageIds(1))
        lab.assertPageStoreConsistent("whole image save")
    }

    @Test
    fun imagesThatNameTheirPageOnlyByIndexAreSavedOnThatPage() {
        store.replaceImagePages(lab.noteId, lab.branchId, setOf(state.pageAt(1)), listOf(image(5L, 1)))
        val byIndex = image(9L, 1).copy(pageId = 0L)

        runBlocking { lab.newRepository().saveImageObjectsForPages(lab.noteId, lab.branchId, setOf(state.pageAt(1)), listOf(image(5L, 1), byIndex)) }
        assertEquals(listOf(5L, 9L), pageStoreImageIds(1))

        runBlocking { lab.newRepository().saveImageObjects(lab.noteId, lab.branchId, listOf(image(5L, 1), byIndex.copy(id = 10L))) }
        assertEquals(listOf(5L, 10L), pageStoreImageIds(1))
        lab.assertPageStoreConsistent("images saved by page index")
    }


    private fun widget(id: Long, label: String, pageIndex: Int) = StorageLab.mathWidget(id, label, state.pageAt(pageIndex), pageIndex)

    private fun pageStoreMath(pageIndex: Int): List<String> {
        val manifest = store.readManifest(lab.noteId, lab.branchId)
        return store.readPageMathWidgets(lab.noteId, lab.branchId, manifest, state.pageAt(pageIndex)).map(StorageLab::mathLabel).sorted()
    }


    @Test
    fun aPageMathSaveComparesWithThePageStore() {
        // The page store already has what the canvas saves.
        val a = widget(nextMathWidgetId(), "a", 1)
        store.replaceMathPage(lab.noteId, lab.branchId, 1, listOf(a))

        val (_, stats) = lab.recording {
            runBlocking { lab.newRepository().saveMathWidgetsForPages(lab.noteId, lab.branchId, setOf(state.pageAt(1)), listOf(a)) }
        }

        assertEquals("nothing changed in the page store", 0, stats.shardWrites(state.pageAt(1)))
    }

    @Test
    fun aPageMathSaveReplacesWhatThePageStoreHasOnThePage() {
        store.replaceMathPage(lab.noteId, lab.branchId, 1, listOf(widget(nextMathWidgetId(), "stray", 1)))

        runBlocking {
            lab.newRepository().saveMathWidgetsForPages(lab.noteId, lab.branchId, setOf(state.pageAt(1)), listOf(widget(nextMathWidgetId(), "b", 1)))
        }

        assertEquals(listOf("b"), pageStoreMath(1))
        lab.assertPageStoreConsistent("page math save over page-store-only math")
    }

    @Test
    fun aWholeMathSaveWritesThePagesWhoseMathChanges() {
        val a = widget(nextMathWidgetId(), "a", 0)
        runBlocking { lab.newRepository().saveMathWidgetsForPages(lab.noteId, lab.branchId, setOf(state.pageAt(0)), listOf(a)) }

        val (_, stats) = lab.recording {
            runBlocking { lab.newRepository().saveMathWidgets(lab.noteId, lab.branchId, listOf(a, widget(nextMathWidgetId(), "b", 1))) }
        }

        assertEquals(0, stats.shardWrites(state.pageAt(0)))
        assertEquals(listOf("a"), pageStoreMath(0))
        assertEquals(listOf("b"), pageStoreMath(1))
        lab.assertPageStoreConsistent("whole math save")
    }

    @Test
    fun aMathSaveByPageIndexPutsTheWidgetsOnThatPage() {
        // Tied to page 0, saved as page 1's.
        runBlocking { lab.newRepository().saveMathWidgets(lab.noteId, lab.branchId, 1, listOf(widget(nextMathWidgetId(), "moved", 0))) }

        assertEquals(listOf("moved"), pageStoreMath(1))
        lab.assertPageStoreConsistent("math save by page index")
    }

    @Test
    fun deletingAWorkspaceCountsAndRemovesTheReferencesThePageStoreHas() {
        val repository = lab.newRepository()
        val workspace = runBlocking { repository.createMathWorkspace(lab.noteId, "W") }
        val embed = widget(nextMathWidgetId(), "embed", 1).copy(workspaceId = workspace.workspaceId, workspacePageId = 1L)
        // Only the page store has the reference.
        store.replaceMathPage(lab.noteId, lab.branchId, 1, listOf(embed, widget(nextMathWidgetId(), "plain", 1)))

        val (asked, stats) = lab.recording { runBlocking { repository.deleteMathWorkspace(lab.noteId, workspace.workspaceId, confirmReferencedEmbeds = false) } }

        assertTrue(asked.requiresConfirmation)
        assertEquals(1, asked.referenceCount)
        assertEquals("asking writes nothing", 0, stats.writes)

        val deleted = runBlocking { repository.deleteMathWorkspace(lab.noteId, workspace.workspaceId, confirmReferencedEmbeds = true) }

        assertTrue(deleted.deleted)
        assertEquals(listOf("plain"), pageStoreMath(1))
        lab.assertPageStoreConsistent("workspace delete")
    }

    @Test
    fun openingABranchReservesTheMathIdsOfPagesNotReadYet() {
        // Far past anything this process has handed out; written without reading, so nothing moved the counter.
        val farAhead = nextMathWidgetId() + 1_000_000L
        val widget = StorageLab.mathWidget(farAhead, "far", state.pageAt(1), 1)
        store.replaceMathPage(lab.noteId, lab.branchId, 1, listOf(widget))

        val session = lab.newRepository().openDocumentSession(lab.noteId, lab.branchId)
        try {
            runBlocking { session.manifest(refresh = true) }
        } finally {
            session.close()
        }

        assertTrue(nextMathWidgetId() > farAhead)
    }

}
