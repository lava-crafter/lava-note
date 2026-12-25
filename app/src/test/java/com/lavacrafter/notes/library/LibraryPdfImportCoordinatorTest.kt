// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import android.net.Uri
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import com.lavacrafter.notes.data.PdfImportPreview
import com.lavacrafter.notes.data.PdfSourcePageSize
import com.lavacrafter.notes.data.StagedAsset
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryPdfImportCoordinatorTest {
    @Test
    fun importsEachUriIndependentlyAndRollsBackOnlyFailures() = runBlocking {
        val store = FakeStore()
        val failedUri = Uri.parse("content://documents/broken.pdf")
        val gateway = FakeGateway(failedUris = setOf(failedUri))
        val coordinator = LibraryPdfImportCoordinator(
            store = store,
            gateway = gateway,
            displayNameForUri = { it.lastPathSegment },
        )
        val uris = listOf(
            Uri.parse("content://documents/first.pdf"),
            failedUri,
            Uri.parse("content://documents/final.PDF"),
        )

        val summary = coordinator.importPdfs(targetFolderId = 42L, uris = uris)

        assertEquals(2, summary.importedCount)
        assertEquals(1, summary.failedCount)
        assertEquals(uris, gateway.attemptedUris)
        assertEquals(listOf(2L), store.discardedNoteIds)
        assertEquals(listOf("first", "broken", "final"), store.createdTitles)
        assertTrue(store.targetFolderIds.all { it == 42L })
        assertEquals("only what was imported counts as opened", listOf(1L, 3L), store.opened)
        assertEquals(
            listOf(
                1L to "/notes/1/preview.png",
                3L to "/notes/3/preview.png",
            ),
            store.publishedPreviews,
        )
    }

    @Test
    fun preservesImportedNoteWhenPreviewGenerationFails() = runBlocking {
        val uri = Uri.parse("content://documents/preview-failure.pdf")
        val store = FakeStore()
        val coordinator = LibraryPdfImportCoordinator(
            store = store,
            gateway = FakeGateway(
                previewResults = mapOf(
                    uri to NotePreviewGenerationResult.Failed(IllegalStateException("PDF renderer unavailable")),
                ),
            ),
            displayNameForUri = { it.lastPathSegment },
        )

        val summary = coordinator.importPdfs(targetFolderId = null, uris = listOf(uri))

        assertEquals(listOf(1L), summary.importedNoteIds)
        assertTrue(store.discardedNoteIds.isEmpty())
        assertTrue(store.publishedPreviews.isEmpty())
    }

    @Test
    fun preservesImportedNoteWhenPreviewPublicationFails() = runBlocking {
        val uri = Uri.parse("content://documents/publish-failure.pdf")
        val store = FakeStore(publishFailure = IllegalStateException("database unavailable"))
        val coordinator = LibraryPdfImportCoordinator(
            store = store,
            gateway = FakeGateway(),
            displayNameForUri = { it.lastPathSegment },
        )

        val summary = coordinator.importPdfs(targetFolderId = null, uris = listOf(uri))

        assertEquals(listOf(1L), summary.importedNoteIds)
        assertTrue(store.discardedNoteIds.isEmpty())
    }

    @Test
    fun aPreviewedPdfBecomesANoteOfItsChosenPagesNamedAfterTheFile() = runBlocking {
        val store = FakeStore()
        val gateway = FakeGateway()
        val coordinator = LibraryPdfImportCoordinator(store, gateway, displayNameForUri = { error("not asked") })
        val preview = preview(Uri.parse("content://documents/x"), displayName = "Lecture 3.pdf")

        val summary = coordinator.importPreviewedPdf(targetFolderId = 7L, preview = preview, sourcePageIndexes = listOf(1, 3))

        assertEquals(listOf(1L), summary.importedNoteIds)
        assertEquals(listOf("Lecture 3"), store.createdTitles)
        assertEquals(listOf(7L), store.targetFolderIds)
        assertEquals(listOf(listOf(1, 3)), gateway.chosenPages)
        assertFalse("the copy is used up", preview.file.exists())
    }

    @Test
    fun aFailedPreviewedImportDiscardsTheNoteAndTheCopy() = runBlocking {
        val uri = Uri.parse("content://documents/broken.pdf")
        val store = FakeStore()
        val coordinator = LibraryPdfImportCoordinator(store, FakeGateway(failedUris = setOf(uri)), displayNameForUri = { null })
        val preview = preview(uri, displayName = null)

        val summary = coordinator.importPreviewedPdf(targetFolderId = null, preview = preview, sourcePageIndexes = listOf(0))

        assertEquals(1, summary.failedCount)
        assertEquals(uri, summary.failures.single().uri)
        assertEquals(listOf("Imported PDF"), store.createdTitles)
        assertEquals(listOf(1L), store.discardedNoteIds)
        assertFalse(preview.file.exists())
    }

    private fun preview(uri: Uri, displayName: String?): PdfImportPreview {
        val file = File(Files.createTempDirectory("library-preview").toFile(), "copy.tmp").apply { writeText("pdf") }
        return PdfImportPreview(StagedAsset(file, "sha"), List(4) { PdfSourcePageSize(600f, 800f) }, uri, displayName)
    }

    private class FakeStore(
        private val publishFailure: Throwable? = null,
    ) : LibraryPdfImportStore {
        var nextId = 1L
        val createdTitles = mutableListOf<String>()
        val targetFolderIds = mutableListOf<Long?>()
        val discardedNoteIds = mutableListOf<Long>()
        val publishedPreviews = mutableListOf<Pair<Long, String>>()
        val opened = mutableListOf<Long>()

        override suspend fun recordOpened(noteId: Long) {
            opened += noteId
        }

        override suspend fun createNote(title: String, folderId: Long?): Long {
            createdTitles += title
            targetFolderIds += folderId
            return nextId++
        }

        override suspend fun discardCreatedNote(noteId: Long) {
            discardedNoteIds += noteId
        }

        override suspend fun publishPreview(noteId: Long, result: NotePreviewGenerationResult) {
            publishFailure?.let { throw it }
            if (result is NotePreviewGenerationResult.Generated) {
                publishedPreviews += noteId to result.path
            }
        }
    }

    private class FakeGateway(
        private val failedUris: Set<Uri> = emptySet(),
        private val previewResults: Map<Uri, NotePreviewGenerationResult> = emptyMap(),
    ) : LibraryPdfImportGateway {
        val attemptedUris = mutableListOf<Uri>()
        val chosenPages = mutableListOf<List<Int>>()

        override suspend fun activeBranchId(noteId: Long): String = "main"

        override suspend fun importPdf(
            noteId: Long,
            branchId: String,
            sourceUri: Uri,
        ): LibraryPdfImportResult? {
            attemptedUris += sourceUri
            if (sourceUri in failedUris) return null
            return LibraryPdfImportResult(
                previewResults[sourceUri] ?: NotePreviewGenerationResult.Generated("/notes/$noteId/preview.png"),
            )
        }

        override suspend fun importPdfPages(
            noteId: Long,
            branchId: String,
            preview: PdfImportPreview,
            sourcePageIndexes: List<Int>,
        ): LibraryPdfImportResult? = preview.use {
            chosenPages += sourcePageIndexes
            if (preview.sourceUri in failedUris) return null
            LibraryPdfImportResult(NotePreviewGenerationResult.Empty)
        }
    }
}
