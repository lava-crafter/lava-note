// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import android.net.Uri
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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

    private class FakeStore(
        private val publishFailure: Throwable? = null,
    ) : LibraryPdfImportStore {
        var nextId = 1L
        val createdTitles = mutableListOf<String>()
        val targetFolderIds = mutableListOf<Long?>()
        val discardedNoteIds = mutableListOf<Long>()
        val publishedPreviews = mutableListOf<Pair<Long, String>>()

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
    }
}
