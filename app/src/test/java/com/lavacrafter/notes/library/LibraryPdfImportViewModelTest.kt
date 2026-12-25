// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import android.net.Uri
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.lavacrafter.notes.app.PdfImportPageChoice
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import com.lavacrafter.notes.data.PdfImportPreview
import com.lavacrafter.notes.data.PdfSourcePageSize
import com.lavacrafter.notes.data.StagedAsset
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryPdfImportViewModelTest {
    private val root = Files.createTempDirectory("pdf-import-vm").toFile()
    private val owner = ViewModelStore()
    private val createdIn = CopyOnWriteArrayList<Long?>()
    private val discarded = CopyOnWriteArrayList<Long>()
    private val pagesMayFinish = CompletableDeferred<Boolean>()

    private val coordinator = LibraryPdfImportCoordinator(
        store = object : LibraryPdfImportStore {
            private var nextId = 1L
            override suspend fun createNote(title: String, folderId: Long?) = nextId++.also { createdIn += folderId }
            override suspend fun discardCreatedNote(noteId: Long) { discarded += noteId }
            override suspend fun publishPreview(noteId: Long, result: NotePreviewGenerationResult) = Unit
            override suspend fun recordOpened(noteId: Long) = Unit
        },
        gateway = object : LibraryPdfImportGateway {
            override suspend fun activeBranchId(noteId: Long) = "main"
            override suspend fun importPdf(noteId: Long, branchId: String, sourceUri: Uri) = error("not used")
            override suspend fun importPdfPages(noteId: Long, branchId: String, preview: PdfImportPreview, sourcePageIndexes: List<Int>) =
                if (pagesMayFinish.await()) LibraryPdfImportResult(NotePreviewGenerationResult.Empty) else null
        },
        displayNameForUri = { null },
        ioDispatcher = Dispatchers.Main,
    )

    private fun viewModel() =
        ViewModelProvider(owner, LibraryPdfImportViewModel.factory(coordinator))[LibraryPdfImportViewModel::class.java]

    private fun choice(folderId: Long? = null): PdfImportPageChoice {
        val file = File(root, "${root.list().orEmpty().size}.tmp").apply { writeText("pdf") }
        val uri = Uri.parse("content://documents/a.pdf")
        return PdfImportPageChoice(PdfImportPreview(StagedAsset(file, "sha"), listOf(PdfSourcePageSize(600f, 800f)), uri, "a.pdf"), listOf(0), folderId)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @After
    fun tearDown() {
        owner.clear()
        root.deleteRecursively()
    }

    @Test
    fun anImportOutlivesItsScreenAndReportsOnceWhenTheScreenIsBack() {
        viewModel().import(choice(folderId = 7L))
        idle()
        assertEquals(setOf(1L), coordinator.importingNoteIds.value)
        assertEquals(listOf<Long?>(7L), createdIn)
        assertNull("still running", viewModel().takeOutcome())

        // Nothing observes the view model while another destination shows.
        pagesMayFinish.complete(true)
        idle()

        val back = viewModel()
        assertEquals(emptySet<Long>(), coordinator.importingNoteIds.value)
        assertEquals(LibraryPdfImportViewModel.Outcome(imported = 1, failed = 0), back.takeOutcome())
        assertNull(back.takeOutcome())
        assertEquals(emptyList<Long>(), discarded)
    }

    @Test
    fun failedImportsAndUnreadableFilesAreCountedTogether() {
        val viewModel = viewModel()
        viewModel.countUnreadable()
        viewModel.import(choice())
        pagesMayFinish.complete(false)
        idle()

        assertEquals(LibraryPdfImportViewModel.Outcome(imported = 0, failed = 2), viewModel.takeOutcome())
        assertEquals(listOf(1L), discarded)
    }

    @Test
    fun removingTheScreensEntryCancelsTheImportAndDropsItsNote() {
        val chosen = choice()
        viewModel().import(chosen)
        idle()

        owner.clear()
        idle()

        assertEquals(listOf(1L), discarded)
        assertEquals(emptySet<Long>(), coordinator.importingNoteIds.value)
        assertFalse(chosen.preview.file.exists())
    }
}
