// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** #141 PR6: the asset scan reads the page store (A8) and runs only when a note unloads (P4, I6). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class StorageGcDeferralTest {
    private lateinit var context: Context
    private lateinit var repository: NoteContentRepository
    private lateinit var fileStore: NoteContentFileStore
    private val branch = DEFAULT_NOTE_BRANCH_ID
    private var noteId = 0L

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        repository = NoteContentRepository(context, StrokeManager())
        fileStore = NoteContentFileStore(context)
        noteId = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
    }

    @After
    fun tearDown() {
        fileStore.deleteNoteFiles(noteId)
    }

    private val marker get() = fileStore.assetGcPendingFile(noteId)

    private fun asset(name: String) = File(fileStore.ensureImageAssetsDir(noteId), name).apply { writeText(name) }

    private fun image(id: Long, page: PageContentData, path: String, x: Float = 0f) = ImageObjectData(
        id = id, pageIndex = page.pageIndex, pageId = page.pageId, sourcePath = path,
        xOnPage = x, yOnPage = 0f, width = 10f, height = 10f,
    )

    private suspend fun noteWithImage(name: String): Pair<PageContentData, File> {
        val page = repository.loadPageContents(noteId, branch).single()
        // A first session open builds the branch's page store.
        repository.openDocumentSession(noteId, branch).apply { manifest(); close() }
        val file = asset(name)
        repository.saveImageObjectsForPages(noteId, branch, setOf(page.pageId), listOf(image(1L, page, "images/$name")))
        assertTrue("page store holds the branch", fileStore.branchPageManifestFile(noteId, branch).isFile)
        marker.delete()
        return page to file
    }

    @Test
    fun a8_anAssetOnlyThePageStoreStillReferencesSurvives() = runBlocking {
        val (_, kept) = noteWithImage("kept.png")
        val orphan = asset("orphan.png")
        // The legacy copy stops being updated (what PR11 does on purpose): it no longer lists the image.
        ImageBranchStore(fileStore, ProtoBuf).writeImageObjects(noteId, branch, emptyList())
        marker.createNewFile()

        val result = repository.runPendingAssetGc(noteId)

        assertNotNull(result)
        assertNull(result!!.skippedReason)
        assertTrue("the page store's reference keeps the asset", kept.exists())
        assertFalse("the GC did run", orphan.exists())
        assertFalse(marker.exists())
    }

    @Test
    fun anUnreadablePageStoreSkipsTheWholeRunAndKeepsTheMarker() = runBlocking {
        noteWithImage("kept.png")
        val orphan = asset("orphan.png")
        fileStore.branchPageManifestFile(noteId, branch).writeText("corrupt")
        marker.createNewFile()

        val result = repository.runPendingAssetGc(noteId)

        assertTrue(result!!.skippedReason!!.startsWith("page_store_unreadable"))
        assertTrue(orphan.exists())
        assertTrue(marker.exists())
    }

    @Test
    fun movingAnImageDoesNotMarkButDroppingItsLastReferenceDoes() = runBlocking {
        val (page, file) = noteWithImage("moved.png")

        repository.saveImageObjectsForPages(noteId, branch, setOf(page.pageId), listOf(image(1L, page, "images/moved.png", x = 40f)))
        assertFalse("a move keeps every source path (I6)", marker.exists())

        repository.saveImageObjectsForPages(noteId, branch, setOf(page.pageId), emptyList())
        assertTrue(marker.exists())
        assertTrue("nothing is deleted before the note unloads, so undo can restore it", file.exists())

        repository.runPendingAssetGc(noteId)
        assertFalse(file.exists())
        assertFalse(marker.exists())
    }

    @Test
    fun anOpenSessionDefersTheRunUntilItCloses() = runBlocking {
        val (page, file) = noteWithImage("held.png")
        val session = repository.openDocumentSession(noteId, branch)
        repository.saveImageObjectsForPages(noteId, branch, setOf(page.pageId), emptyList())

        assertNull(repository.runPendingAssetGc(noteId))
        assertTrue(file.exists())
        assertTrue(marker.exists())

        session.close()
        assertNotNull(repository.runPendingAssetGc(noteId))
        assertFalse(file.exists())
    }

    @Test
    fun pageSavesMarkOnlyWhenABackgroundAssetDisappears() = runBlocking {
        val page = repository.loadPageContents(noteId, branch).single()
        marker.delete()
        repository.savePageContents(noteId, branch, listOf(page.copy(updatedAt = page.updatedAt + 1)))
        assertFalse(marker.exists())

        val pdfPage = page.copy(
            pageKind = NotePageKind.PDF,
            background = PageBackgroundData(PageBackgroundKind.PDF_PAGE, assetPath = "pdf/a.pdf", pdfSourcePageIndex = 0),
        )
        repository.savePageContents(noteId, branch, listOf(pdfPage))
        assertFalse("a reference was added, none removed", marker.exists())

        repository.savePageContents(noteId, branch, listOf(page))
        assertTrue(marker.exists())
    }

    @Test
    fun deletingAPageOrABranchMarks() = runBlocking {
        val first = repository.loadPageContents(noteId, branch).single()
        repository.addStandardPage(noteId, branch, null)
        marker.delete()
        repository.deletePage(noteId, branch, first.pageId)
        assertTrue(marker.exists())

        marker.delete()
        val copy = repository.duplicateNoteBranch(noteId, branch, "Copy")
        repository.setActiveNoteBranch(noteId, branch)
        repository.deleteNoteBranch(noteId, copy.branchId)
        assertTrue(marker.exists())
    }

    @Test
    fun withoutAMarkerNothingRuns() = runBlocking {
        noteWithImage("idle.png")
        val orphan = asset("orphan.png")
        assertNull(repository.runPendingAssetGc(noteId))
        assertTrue(orphan.exists())
        assertEquals(false, marker.exists())
    }
}
