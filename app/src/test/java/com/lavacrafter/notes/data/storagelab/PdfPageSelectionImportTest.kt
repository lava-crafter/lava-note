// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import android.net.Uri
import com.lavacrafter.notes.data.NotePageKind
import com.lavacrafter.notes.data.StorageWriteKind
import com.lavacrafter.notes.library.DocumentLibraryPdfImportGateway
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
 * Importing the pages chosen on the page-selection screen: the PDF is copied once for the preview,
 * that copy becomes the note's asset whole, and only the chosen pages enter the page list.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfPageSelectionImportTest {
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

    private val previewDir: File get() = lab.fileStore.pdfImportPreviewDir()

    private fun pdfAssets(): List<File> =
        File(lab.noteDir, "pdf").listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".pdf") }

    private fun sourceBytes(uri: Uri): ByteArray = File(requireNotNull(uri.path)).readBytes()

    @Test
    fun onlyTheChosenPagesEnterThePageListAndTheWholePdfIsKept() {
        lab.activatePageStore()
        val repository = lab.newRepository()
        val source = lab.pdfSource(4)
        val preview = requireNotNull(runBlocking { repository.stagePdfImportPreview(source) })
        assertEquals(4, preview.pageCount)
        assertEquals("the copy waits outside the note", previewDir.absolutePath, preview.file.parentFile?.absolutePath)

        val result = runBlocking {
            repository.importPdfPages(lab.noteId, lab.branchId, preview, insertAtPageIndex = 1, sourcePageIndexes = listOf(0, 2))
        }

        assertEquals(2, requireNotNull(result).insertedPageCount)
        val pages = runBlocking { repository.loadPageContents(lab.noteId, lab.branchId) }
        assertEquals(listOf(NotePageKind.STANDARD, NotePageKind.PDF, NotePageKind.PDF), pages.map { it.pageKind })
        assertEquals(listOf(null, 0, 2), pages.map { it.background.pdfSourcePageIndex })
        val asset = pdfAssets().single()
        assertArrayEquals("the asset is the whole source PDF", sourceBytes(source), asset.readBytes())
        assertEquals(setOf("pdf/${asset.name}"), pages.drop(1).mapTo(mutableSetOf()) { it.background.assetPath })
        assertTrue("no copy left behind", previewDir.listFiles().orEmpty().isEmpty())
        assertFalse("the preview is used up", preview.file.exists())
        lab.assertPageStoreConsistent()
    }

    @Test
    fun aNewNoteBecomesTheChosenPagesInOneCommit() {
        // A note made now: a page store from the start.
        lab.noteDir.deleteRecursively()
        lab.initializeNewNote()
        val repository = lab.newRepository()
        val placeholder = runBlocking { repository.loadPageContents(lab.noteId, lab.branchId) }.single()
        val preview = requireNotNull(runBlocking { repository.stagePdfImportPreview(lab.pdfSource(3)) })
        val gateway = DocumentLibraryPdfImportGateway(
            branchGateway = repository,
            assetImportService = repository,
            pageOperations = repository,
            previewOperations = repository,
        )

        val (result, stats) = lab.recording {
            runBlocking { gateway.importPdfPages(lab.noteId, lab.branchId, preview, listOf(1, 2)) }
        }

        assertNotNull(result)
        val pageListWrites = stats.events.count {
            it.kind == StorageWriteKind.SNAPSHOT && it.phase.name == "AFTER" && it.file.name == "manifest.bin"
        }
        assertEquals("one page-list write: $stats", 1, pageListWrites)
        val pages = runBlocking { repository.loadPageContents(lab.noteId, lab.branchId) }
        assertEquals(listOf(NotePageKind.PDF, NotePageKind.PDF), pages.map { it.pageKind })
        assertEquals(listOf(1, 2), pages.map { it.background.pdfSourcePageIndex })
        assertTrue(pages.none { it.pageId == placeholder.pageId })
        assertTrue(previewDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun aNoteDeletedWhileChoosingGetsNothingAndTheCopyGoes() {
        val repository = lab.newRepository()
        val preview = requireNotNull(runBlocking { repository.stagePdfImportPreview(lab.pdfSource(2)) })
        repository.deleteNoteFiles(lab.noteId)

        val result = runBlocking {
            repository.importPdfPages(lab.noteId, lab.branchId, preview, insertAtPageIndex = 0, sourcePageIndexes = listOf(0))
        }

        assertNull(result)
        assertTrue(previewDir.listFiles().orEmpty().isEmpty())
        assertFalse("no note directory comes back", lab.noteDir.exists() && lab.noteDir.walk().any { it.isFile })
    }

    @Test
    fun aCancelledChoiceLeavesNothing() {
        val repository = lab.newRepository()
        val preview = requireNotNull(runBlocking { repository.stagePdfImportPreview(lab.pdfSource(2)) })

        preview.close()

        assertTrue(previewDir.listFiles().orEmpty().isEmpty())
        assertTrue(pdfAssets().isEmpty())
        assertEquals(1, runBlocking { repository.loadPageContents(lab.noteId, lab.branchId) }.size)
    }

    @Test
    fun aCopyLeftByADeadProcessIsRemovedByTheNextPreview() {
        val leftover = File(previewDir.apply { mkdirs() }, "import-${UUID.randomUUID()}.tmp").apply { writeText("old") }
        val repository = lab.newRepository()

        val preview = requireNotNull(runBlocking { repository.stagePdfImportPreview(lab.pdfSource(1)) })

        assertFalse(leftover.exists())
        assertTrue("the live copy stays", preview.file.exists())
        preview.close()
    }

    @Test
    fun aSourceThatIsNotAPdfGivesNoPreviewAndLeavesNothing() {
        val repository = lab.newRepository()

        assertNull(runBlocking { repository.stagePdfImportPreview(lab.unreadableSource("pdf")) })
        assertTrue(previewDir.listFiles().orEmpty().isEmpty())
    }
}
