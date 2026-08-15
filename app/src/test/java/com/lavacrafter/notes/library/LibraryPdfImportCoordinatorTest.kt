package com.lavacrafter.notes.library

import android.net.Uri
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
        val gateway = FakeGateway(failedUri)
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
    }

    private class FakeStore : LibraryPdfImportStore {
        var nextId = 1L
        val createdTitles = mutableListOf<String>()
        val targetFolderIds = mutableListOf<Long?>()
        val discardedNoteIds = mutableListOf<Long>()

        override suspend fun createNote(title: String, folderId: Long?): Long {
            createdTitles += title
            targetFolderIds += folderId
            return nextId++
        }

        override suspend fun discardCreatedNote(noteId: Long) {
            discardedNoteIds += noteId
        }
    }

    private class FakeGateway(private val failedUri: Uri) : LibraryPdfImportGateway {
        val attemptedUris = mutableListOf<Uri>()

        override suspend fun activeBranchId(noteId: Long): String = "main"

        override suspend fun importPdf(noteId: Long, branchId: String, sourceUri: Uri): Boolean {
            attemptedUris += sourceUri
            return sourceUri != failedUri
        }
    }
}
