// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.ImageImportAssetPolicy
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.NotePageKind
import com.lavacrafter.notes.data.OpType
import com.lavacrafter.notes.data.StorageWriteKind
import com.lavacrafter.notes.library.DocumentLibraryPdfImportGateway
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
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

/** Creating a note from a PDF replaces its blank page in one commit. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryPdfImportTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var lab: StorageLab

    @Before
    fun setUp() {
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        lab.initializeNote()
    }

    @After
    fun tearDown() {
        lab.close()
    }

    private fun gateway(repository: NoteContentRepository) = DocumentLibraryPdfImportGateway(
        branchGateway = repository,
        assetImportService = repository,
        pageOperations = repository,
        previewOperations = repository,
    )

    private fun manifestWrites(stats: WriteStats) =
        stats.events.count { it.kind == StorageWriteKind.SNAPSHOT && it.phase.name == "AFTER" && it.file.name == "manifest.bin" }

    private fun assertReplacedInOneCommit(activated: Boolean) {
        if (activated) lab.activatePageStore()
        val repository = lab.newRepository()
        val placeholder = runBlocking { repository.loadPageContents(lab.noteId, lab.branchId) }.single()
        val (result, stats) = lab.recording {
            runBlocking { gateway(repository).importPdf(lab.noteId, lab.branchId, lab.pdfSource(3)) }
        }
        assertNotNull(result)
        // Without a page store the import migrates first, which publishes a manifest of its own.
        if (activated) assertEquals("one page-list write: $stats", 1, manifestWrites(stats))
        assertEquals("no legacy file is written: ${stats.files}", 0,
            stats.writesTo { name -> listOf("/snapshot.bin", "/operation.bin", "/page_content.bin", "/image_objects.bin", "/note_math_embeds.bin").any(name::endsWith) })
        assertFalse("no GC mark", lab.fileStore.assetGcPendingFile(lab.noteId).exists())
        val pages = runBlocking { repository.loadPageContents(lab.noteId, lab.branchId) }
        assertEquals(List(3) { NotePageKind.PDF }, pages.map { it.pageKind })
        assertEquals(listOf(0, 1, 2), pages.map { it.background.pdfSourcePageIndex })
        assertTrue(pages.none { it.pageId == placeholder.pageId })
        if (activated) lab.assertPageStoreConsistent()
        lab.activatePageStore()
        assertEquals(pages.map { it.pageId }, lab.observe().pages)
    }

    @Test
    fun aNewNoteBecomesThePdfInOneCommit() = assertReplacedInOneCommit(activated = false)

    @Test
    fun aNewNoteWithAPageStoreBecomesThePdfInOneCommit() = assertReplacedInOneCommit(activated = true)

    /**
     * The placeholder check reads only. It runs before the page store is marked for the commit, so
     * a stroke the legacy files hold for no page is left for the next mirrored write or open to
     * reconcile, instead of being quarantined and rewritten where the page store never sees it.
     */
    @Test
    fun thePlaceholderCheckRewritesNoLegacyFile() {
        lab.activatePageStore()
        val repository = lab.newRepository()
        val placeholder = runBlocking { repository.loadPageContents(lab.noteId, lab.branchId) }.single()
        runBlocking {
            repository.appendMutations(
                lab.noteId,
                listOf(BranchNoteMutation(lab.branchId, OpType.ADD, StorageLab.stroke(7, placeholder.pageId + 1_000L, 0))),
            )
        }
        val (result, stats) = lab.recording {
            runBlocking { gateway(repository).importPdf(lab.noteId, lab.branchId, lab.pdfSource(2)) }
        }
        assertNotNull(result)
        assertEquals("no legacy stroke rewrite or quarantine: ${stats.files}", 0,
            stats.writesTo { it.endsWith("snapshot.bin") || it.contains("quarantine") })
    }

    @Test
    fun aPlaceholderWithStrokesIsNotReplaced() = assertNotReplaced { repository, pageId ->
        repository.appendMutations(lab.noteId, listOf(BranchNoteMutation(lab.branchId, OpType.ADD, StorageLab.stroke(5, pageId, 0))))
    }

    @Test
    fun aPlaceholderWithAnImageIsNotReplaced() = assertNotReplaced { repository, pageId ->
        requireNotNull(repository.importImage(lab.noteId, lab.branchId, lab.imageSource(), 0, 200f, 300f, pageId, null, null, ImageImportAssetPolicy.PRESERVE_SOURCE, null))
    }

    private fun assertNotReplaced(fill: suspend (NoteContentRepository, Long) -> Unit) {
        lab.activatePageStore()
        val repository = lab.newRepository()
        val placeholder = runBlocking { repository.loadPageContents(lab.noteId, lab.branchId) }.single()
        runBlocking { fill(repository, placeholder.pageId) }
        val result = runBlocking { gateway(repository).importPdf(lab.noteId, lab.branchId, lab.pdfSource(2)) }
        assertNull(result)
        assertEquals(listOf(placeholder.pageId), lab.observe().pages)
        assertTrue(File(lab.noteDir, "pdf").listFiles().orEmpty().isEmpty())
        lab.assertPageStoreConsistent()
    }
}
