// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import android.net.Uri
import androidx.room.Room
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import com.lavacrafter.notes.data.PdfImportPreview
import com.lavacrafter.notes.data.PdfSourcePageSize
import com.lavacrafter.notes.data.StagedAsset
import com.lavacrafter.notes.data.tasks.TaskTargetLifecycle
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExternalPdfOpenCoordinatorTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var database: AppDatabase
    private lateinit var notesRoot: File
    private lateinit var repository: LibraryRepository

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        notesRoot = Files.createTempDirectory("external-pdf-open-notes").toFile()
        repository = LibraryRepository(
            noteDao = database.noteDao(),
            contentFileStore = NoteContentFileStore(context, notesRoot),
            appPreferences = AppPreferences(context),
            database = database,
            targetLifecycle = TaskTargetLifecycle(database),
        )
    }

    @After
    fun tearDown() {
        database.close()
        notesRoot.deleteRecursively()
    }

    @Test
    fun importUsesRootLostAndFoundAndIgnoresNestedFolderWithSameName() = runBlocking {
        val parentId = database.noteDao().insertFolder(FolderEntity(name = "Parent"))
        database.noteDao().insertFolder(FolderEntity(name = LOST_AND_FOUND_FOLDER_NAME, parentId = parentId))
        val gateway = FakeGateway()
        val coordinator = externalCoordinator(gateway)
        val source = Uri.parse("content://documents/first.pdf")

        val result = coordinator.importToLostAndFound(source)

        val noteId = (result as ExternalPdfOpenResult.Success).noteId
        val rootLostAndFound = database.noteDao().getAllFoldersSnapshot().single {
            it.name == LOST_AND_FOUND_FOLDER_NAME && it.parentId == null
        }
        assertEquals(rootLostAndFound.id, database.noteDao().getNoteById(noteId)?.folderId)
        assertEquals(listOf(source), gateway.importedUris)
    }

    @Test
    fun failedImportLeavesNoPartialNote() = runBlocking {
        val coordinator = externalCoordinator(FakeGateway(importResult = null))

        val result = coordinator.importToLostAndFound(Uri.parse("content://documents/broken.pdf"))

        assertTrue(result is ExternalPdfOpenResult.Failure)
        assertTrue(database.noteDao().getAllNotesSnapshot().isEmpty())
        assertEquals(
            1,
            database.noteDao().getAllFoldersSnapshot()
                .count { it.name == LOST_AND_FOUND_FOLDER_NAME && it.parentId == null },
        )
    }

    @Test
    fun placementMovesImportedNoteWithoutReimportingPdf() = runBlocking {
        val gateway = FakeGateway()
        val coordinator = externalCoordinator(gateway)
        val source = Uri.parse("content://documents/placed.pdf")
        val noteId = (coordinator.importToLostAndFound(source) as ExternalPdfOpenResult.Success).noteId
        val targetFolderId = database.noteDao().insertFolder(FolderEntity(name = "Reading"))

        val placement = coordinator.moveToFolder(noteId, targetFolderId)

        assertEquals(ExternalPdfPlacementResult.Moved, placement)
        assertEquals(targetFolderId, database.noteDao().getNoteById(noteId)?.folderId)
        assertEquals(listOf(source), gateway.importedUris)
    }

    @Test
    fun theChosenPagesOfAPreviewBecomeANoteInLostAndFound() = runBlocking {
        val gateway = FakeGateway()
        val coordinator = externalCoordinator(gateway)
        val copy = File(notesRoot, "copy.tmp").apply { writeText("pdf") }
        val preview = PdfImportPreview(
            StagedAsset(copy, "sha"), List(3) { PdfSourcePageSize(600f, 800f) }, Uri.parse("content://documents/x"), "Paper.pdf",
        )

        val result = coordinator.importToLostAndFound(preview, listOf(2))

        val note = requireNotNull(database.noteDao().getNoteById((result as ExternalPdfOpenResult.Success).noteId))
        assertEquals("Paper", note.title)
        val lostAndFound = database.noteDao().getAllFoldersSnapshot().single { it.name == LOST_AND_FOUND_FOLDER_NAME }
        assertEquals(lostAndFound.id, note.folderId)
        assertEquals(listOf(listOf(2)), gateway.chosenPages)
        assertFalse(copy.exists())
    }

    private fun externalCoordinator(gateway: FakeGateway): ExternalPdfOpenCoordinator {
        return ExternalPdfOpenCoordinator(
            libraryRepository = repository,
            pdfImportCoordinator = LibraryPdfImportCoordinator(
                store = repository,
                gateway = gateway,
                displayNameForUri = { it.lastPathSegment },
            ),
        )
    }

    private class FakeGateway(
        private val importResult: LibraryPdfImportResult? = LibraryPdfImportResult(
            NotePreviewGenerationResult.Empty,
        ),
    ) : LibraryPdfImportGateway {
        val importedUris = mutableListOf<Uri>()
        val chosenPages = mutableListOf<List<Int>>()

        override suspend fun activeBranchId(noteId: Long): String = "main"

        override suspend fun importPdf(
            noteId: Long,
            branchId: String,
            sourceUri: Uri,
        ): LibraryPdfImportResult? {
            importedUris += sourceUri
            return importResult
        }

        override suspend fun importPdfPages(
            noteId: Long,
            branchId: String,
            preview: PdfImportPreview,
            sourcePageIndexes: List<Int>,
        ): LibraryPdfImportResult? = preview.use {
            chosenPages += sourcePageIndexes
            importResult
        }
    }
}
