// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import androidx.room.Room
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.StorageWriteKind
import com.lavacrafter.notes.data.StorageWriteObserver
import com.lavacrafter.notes.data.StorageWriteProbe
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.tasks.TaskTargetLifecycle
import java.io.File
import java.io.IOException
import java.nio.file.Files
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryRepositoryTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var database: AppDatabase
    private lateinit var notesRoot: File
    private lateinit var fileStore: NoteContentFileStore
    private lateinit var repository: LibraryRepository

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        notesRoot = Files.createTempDirectory("library-repository-notes").toFile()
        fileStore = NoteContentFileStore(context, notesRoot)
        repository = LibraryRepository(
            noteDao = database.noteDao(),
            contentFileStore = fileStore,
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

    @Test fun batchMoveValidatesEveryNoteBeforeWritingAndKeepsIdentity() = runBlocking {
        val first = repository.createNote("First", null)
        val second = repository.createNote("Second", null)
        val target = database.noteDao().insertFolder(FolderEntity(name = "Target"))
        assertTrue(runCatching { repository.moveNotes(setOf(first, Long.MAX_VALUE), target) }.isFailure)
        assertEquals(null, database.noteDao().getNoteById(first)?.folderId)
        assertEquals(2, repository.moveNotes(setOf(first, second), target).from.size)
        assertEquals(target, database.noteDao().getNoteById(first)?.folderId)
        assertEquals(target, database.noteDao().getNoteById(second)?.folderId)
        assertTrue(fileStore.branchesFile(first).exists())
    }

    @Test fun batchTrashNeverEscalatesToPermanentDeletionAndRestores() = runBlocking {
        val first = repository.createNote("First", null)
        val second = repository.createNote("Second", null)
        assertEquals(setOf(first, second), repository.trashNotes(setOf(first, second)).noteIds)
        assertTrue(runCatching { repository.trashNotes(setOf(first, second)) }.isFailure)
        assertNotNull(database.noteDao().getNoteById(first))
        assertTrue(fileStore.branchesFile(first).exists())
        repository.restoreNote(requireNotNull(database.noteDao().getNoteById(first)))
        assertEquals(null, database.noteDao().getNoteById(first)?.deletedAt)
    }

    @Test fun unavailableDestinationAndTrashedBatchAreAtomic() = runBlocking {
        val first = repository.createNote("First", null)
        val second = repository.createNote("Second", null)
        val target = database.noteDao().insertFolder(FolderEntity(name = "Trash", deletedAt = 1))
        assertTrue(runCatching { repository.moveNotes(setOf(first, second), target) }.isFailure)
        repository.trashNotes(setOf(second))
        assertTrue(runCatching { repository.trashNotes(setOf(first, second)) }.isFailure)
        assertEquals(null, database.noteDao().getNoteById(first)?.deletedAt)
        assertTrue(runCatching { repository.moveNotes(setOf(first, second), null) }.isFailure)
        assertEquals(null, database.noteDao().getNoteById(first)?.folderId)
    }

    @Test fun batchMoveRepairsNotesInBrokenFolderChainsAndReportsTypedFailures() = runBlocking {
        val orphanFolder = database.noteDao().insertFolder(FolderEntity(name = "Orphan", parentId = 9_999))
        val orphan = repository.createNote("Orphan", null)
        database.noteDao().updateNote(requireNotNull(database.noteDao().getNoteById(orphan)).copy(folderId = orphanFolder))
        val healthy = repository.createNote("Healthy", null)
        assertEquals("the healthy one is there already", setOf(orphan), repository.moveNotes(setOf(orphan, healthy), null).from.keys)
        assertEquals(null, database.noteDao().getNoteById(orphan)?.folderId)
        val trashed = database.noteDao().insertFolder(FolderEntity(name = "Trashed", deletedAt = 1))
        assertEquals(NoteBatchFailure.DESTINATION_UNAVAILABLE,
            (runCatching { repository.moveNotes(setOf(orphan), trashed) }.exceptionOrNull() as NoteBatchException).failure)
        assertEquals(NoteBatchFailure.NOTE_UNAVAILABLE,
            (runCatching { repository.trashNotes(setOf(orphan, Long.MAX_VALUE)) }.exceptionOrNull() as NoteBatchException).failure)
    }

    @Test
    fun aNoteTakesTheChosenPaperAndItCanBecomeTheDefault() = runBlocking {
        val paper = com.lavacrafter.notes.data.NotePageDefaults(
            com.lavacrafter.notes.data.PageSizeData(1056f, 816f),
            com.lavacrafter.notes.data.PageBackgroundData(com.lavacrafter.notes.data.PageBackgroundKind.GRID, params = mapOf("spacingPx" to "26.0")),
        )
        val before = repository.defaultPaper.first()
        val chosen = repository.createNote("Chosen", null, paper)
        assertEquals(1056f to 816f, database.noteDao().getNoteById(chosen)?.let { it.canvasWidth to it.canvasPageHeight })
        val metadata = com.lavacrafter.notes.data.PageMetadataStore(fileStore)
        assertEquals(paper, metadata.readDefaults(chosen))
        assertEquals("one note does not change the settings", before, repository.defaultPaper.first())
        val infinite = repository.createNote("Infinite", null, paper, infinite = true)
        assertEquals(null to null, database.noteDao().getNoteById(infinite)?.let { it.canvasWidth to it.canvasPageHeight })
        assertEquals("its pages have the paper", paper, metadata.readDefaults(infinite))

        repository.setDefaultPaper(paper, requireNotNull(com.lavacrafter.notes.ui.paper.paperConfigOf(paper.defaultPageSize)))
        assertEquals(paper, repository.defaultPaper.first())
        assertEquals(paper, metadata.readDefaults(repository.createNote("Later", null)))
        repository.setDefaultPaper(before, requireNotNull(com.lavacrafter.notes.ui.paper.paperConfigOf(before.defaultPageSize)))
    }

    @Test
    fun createNoteInitializesMetadataAndDefaultBranchFiles() = runBlocking {
        val noteId = repository.createNote("Created", folderId = null)
        val note = requireNotNull(database.noteDao().getNoteById(noteId))

        assertEquals("Created", note.title)
        assertTrue(fileStore.branchesFile(noteId).isFile)
        // A page store from the start.
        assertTrue(fileStore.branchPageManifestFile(noteId, DEFAULT_NOTE_BRANCH_ID).isFile)
    }

    @Test
    fun homeSelectionContainsOnlyActiveRootNotesWhileAllNotesRemainsFlattened() = runBlocking {
        val nestedFolderId = database.noteDao().insertFolder(FolderEntity(name = "Nested"))
        val rootNoteId = database.noteDao().insertNote(
            NoteEntity(title = "Root", folderId = null, createdAt = 100L),
        )
        val nestedNoteId = database.noteDao().insertNote(
            NoteEntity(title = "Nested", folderId = nestedFolderId, createdAt = 200L),
        )
        database.noteDao().insertNote(
            NoteEntity(title = "Trashed root", folderId = null, createdAt = 300L, deletedAt = 400L),
        )

        assertEquals(
            listOf(rootNoteId),
            repository.notesForSelection(HOME_FOLDER_ID).first().map(NoteEntity::id),
        )
        assertEquals(
            listOf(nestedNoteId, rootNoteId),
            repository.notesForSelection(null).first().map(NoteEntity::id),
        )
    }

    @Test
    fun duplicateNoteCopiesContentAndRebasesPreviewPath() = runBlocking {
        val sourceId = repository.createNote("Source", folderId = null)
        val sourcePreview = fileStore.previewFile(sourceId)
        val previewBytes = byteArrayOf(1, 3, 5, 7)
        sourcePreview.writeBytes(previewBytes)
        val source = requireNotNull(database.noteDao().getNoteById(sourceId))

        repository.duplicateNote(source)

        val notes = database.noteDao().getAllNotesSnapshot()
        val duplicate = notes.single { it.id != sourceId }
        assertNotEquals(sourceId, duplicate.id)
        assertEquals("Source (Copy)", duplicate.title)
        assertEquals(fileStore.previewFile(duplicate.id).absolutePath, duplicate.previewPath)
        assertArrayEquals(previewBytes, fileStore.previewFile(duplicate.id).readBytes())
    }

    @Test
    fun deletingTrashedNoteRemovesMetadataAndFiles() = runBlocking {
        val noteId = repository.createNote("Trash", folderId = null)
        val active = requireNotNull(database.noteDao().getNoteById(noteId))
        repository.deleteNote(active)
        val trashed = requireNotNull(database.noteDao().getNoteById(noteId))
        assertTrue(fileStore.noteDir(noteId).exists())

        repository.deleteNote(trashed)

        assertEquals(null, database.noteDao().getNoteById(noteId))
        assertFalse(fileStore.noteDir(noteId).exists())
    }

    @Test
    fun folderNamesUseUnicodeCodePointLimit() = runBlocking {
        val thirtyEmoji = "😀".repeat(30)
        val thirtyOneEmoji = "😀".repeat(31)

        repository.addFolder(thirtyEmoji)
        repository.addFolder(thirtyOneEmoji)

        assertEquals(listOf(thirtyEmoji), database.noteDao().getAllFoldersSnapshot().map { it.name })
    }

    @Test
    fun folderDepthStopsAtTenLevels() = runBlocking {
        var parentId: Long? = null
        repeat(11) { index ->
            repository.addFolder("Level ${index + 1}", parentId)
            parentId = database.noteDao().getAllFoldersSnapshot()
                .firstOrNull { it.name == "Level ${index + 1}" }
                ?.id
                ?: parentId
        }

        val folders = database.noteDao().getAllFoldersSnapshot()
        assertEquals(10, folders.size)
        assertFalse(folders.any { it.name == "Level 11" })
    }

    @Test
    fun ensureRootFolderReusesOnlyTheRootFolderWithTheSameName() = runBlocking {
        val parentId = database.noteDao().insertFolder(FolderEntity(name = "Parent"))
        database.noteDao().insertFolder(FolderEntity(name = "Lost+found", parentId = parentId))

        val firstId = repository.ensureRootFolder("Lost+found")
        val secondId = repository.ensureRootFolder("Lost+found")

        assertEquals(firstId, secondId)
        assertEquals(null, database.noteDao().getFolderById(firstId)?.parentId)
        assertEquals(
            1,
            database.noteDao().getAllFoldersSnapshot()
                .count { it.name == "Lost+found" && it.parentId == null },
        )
    }

    @Test
    fun editFolderRenamesInPlaceAndPreservesNoteMembership() = runBlocking {
        val folderId = database.noteDao().insertFolder(FolderEntity(name = "Original"))
        val noteId = repository.createNote("Inside", folderId)

        repository.editFolder(folderId, "  Renamed  ", DEFAULT_FOLDER_ICON_NAME, DEFAULT_FOLDER_ICON_COLOR)

        assertEquals("Renamed", database.noteDao().getFolderById(folderId)?.name)
        assertEquals(folderId, database.noteDao().getNoteById(noteId)?.folderId)
    }

    @Test
    fun editFolderWithABlankOrOverlongNameChangesNothing() = runBlocking {
        val folderId = database.noteDao().insertFolder(FolderEntity(name = "Original"))

        repository.editFolder(folderId, "   ", "math", "#abcdef")
        repository.editFolder(folderId, "😀".repeat(31), "math", "#abcdef")

        val folder = requireNotNull(database.noteDao().getFolderById(folderId))
        assertEquals("Original", folder.name)
        assertEquals(DEFAULT_FOLDER_ICON_NAME, folder.iconName)
    }

    @Test
    fun editFolderLeavesAloneWhatIsNotGiven() = runBlocking {
        // A name of an icon that this version does not know, as from a backup.
        val folderId = database.noteDao().insertFolder(FolderEntity(name = "Original", iconName = "rocket", iconColor = "#ABCDEF"))

        repository.editFolder(folderId, name = "Renamed")
        repository.editFolder(folderId, iconColor = "#D32F2F")

        val folder = requireNotNull(database.noteDao().getFolderById(folderId))
        assertEquals(listOf("Renamed", "rocket", "#D32F2F"), listOf(folder.name, folder.iconName, folder.iconColor))
    }

    @Test
    fun addFolderReturnsTheNewFolderOrWhyThereIsNone() = runBlocking {
        var parent: Long? = null
        repeat(MAX_FOLDER_DEPTH) { level ->
            val added = repository.addFolder("Level $level", parent) as FolderAddResult.Added
            assertEquals(parent, database.noteDao().getFolderById(added.folderId)?.parentId)
            parent = added.folderId
        }

        assertEquals(FolderAddResult.TooDeep, repository.addFolder("Below", parent))
        assertEquals(FolderAddResult.InvalidName, repository.addFolder("  "))
        assertEquals(MAX_FOLDER_DEPTH, database.noteDao().getAllFoldersSnapshot().size)
    }

    @Test
    fun editFolderPreservesIdentityAndMembership() = runBlocking {
        val parentId = database.noteDao().insertFolder(FolderEntity(name = "Parent"))
        val folderId = database.noteDao().insertFolder(
            FolderEntity(name = "Child", parentId = parentId)
        )
        val noteId = repository.createNote("Inside", folderId)

        repository.editFolder(folderId, "Child", "math", "#abcdef")

        val updated = requireNotNull(database.noteDao().getFolderById(folderId))
        assertEquals("Child", updated.name)
        assertEquals(parentId, updated.parentId)
        assertEquals("math", updated.iconName)
        assertEquals("#abcdef", updated.iconColor)
        assertEquals(folderId, database.noteDao().getNoteById(noteId)?.folderId)
    }

    @Test
    fun invalidFolderAppearanceFallsBackToDefaults() = runBlocking {
        val folderId = database.noteDao().insertFolder(
            FolderEntity(name = "Folder", iconName = "school", iconColor = "#ABCDEF")
        )

        repository.editFolder(folderId, "Folder", "unsupported", "blue")

        val updated = requireNotNull(database.noteDao().getFolderById(folderId))
        assertEquals(DEFAULT_FOLDER_ICON_NAME, updated.iconName)
        assertEquals(DEFAULT_FOLDER_ICON_COLOR, updated.iconColor)
    }

    @Test
    fun moveFolderChangesOnlyTheMovedRootParent() = runBlocking {
        val targetId = database.noteDao().insertFolder(FolderEntity(name = "Target"))
        val sourceId = database.noteDao().insertFolder(FolderEntity(name = "Source"))
        val childId = database.noteDao().insertFolder(
            FolderEntity(name = "Child", parentId = sourceId)
        )

        repository.moveFolder(sourceId, targetId)

        assertEquals(targetId, database.noteDao().getFolderById(sourceId)?.parentId)
        assertEquals(sourceId, database.noteDao().getFolderById(childId)?.parentId)
    }

    @Test
    fun moveFolderSupportsTopLevelAndRejectsMissingParents() = runBlocking {
        val parentId = database.noteDao().insertFolder(FolderEntity(name = "Parent"))
        val childId = database.noteDao().insertFolder(
            FolderEntity(name = "Child", parentId = parentId)
        )

        repository.moveFolder(childId, null)
        assertEquals(null, database.noteDao().getFolderById(childId)?.parentId)

        repository.moveFolder(childId, 999_999L)
        assertEquals(null, database.noteDao().getFolderById(childId)?.parentId)
    }

    @Test
    fun moveFolderRejectsSelfAndDescendantTargets() = runBlocking {
        val rootId = database.noteDao().insertFolder(FolderEntity(name = "Root"))
        val childId = database.noteDao().insertFolder(
            FolderEntity(name = "Child", parentId = rootId)
        )
        val grandchildId = database.noteDao().insertFolder(
            FolderEntity(name = "Grandchild", parentId = childId)
        )

        repository.moveFolder(childId, childId)
        repository.moveFolder(rootId, grandchildId)

        assertEquals(rootId, database.noteDao().getFolderById(childId)?.parentId)
        assertEquals(null, database.noteDao().getFolderById(rootId)?.parentId)
    }

    @Test
    fun moveFolderEnforcesDepthLimitForTheWholeSubtree() = runBlocking {
        var targetParentId: Long? = null
        repeat(9) { index ->
            targetParentId = database.noteDao().insertFolder(
                FolderEntity(name = "Target ${index + 1}", parentId = targetParentId)
            )
        }
        val sourceId = database.noteDao().insertFolder(FolderEntity(name = "Source"))
        database.noteDao().insertFolder(FolderEntity(name = "Source Child", parentId = sourceId))

        repository.moveFolder(sourceId, targetParentId)

        assertEquals(null, database.noteDao().getFolderById(sourceId)?.parentId)
    }

    @Test
    fun moveFolderAllowsALeafAtExactlyTheDepthLimit() = runBlocking {
        var targetParentId: Long? = null
        repeat(9) { index ->
            targetParentId = database.noteDao().insertFolder(
                FolderEntity(name = "Target ${index + 1}", parentId = targetParentId)
            )
        }
        val leafId = database.noteDao().insertFolder(FolderEntity(name = "Leaf"))

        repository.moveFolder(leafId, targetParentId)

        assertEquals(targetParentId, database.noteDao().getFolderById(leafId)?.parentId)
    }

    @Test
    fun duplicateFolderCopiesSubtreeActiveNotesAndIndependentMutableState() = runBlocking {
        val outsideParentId = database.noteDao().insertFolder(FolderEntity(name = "Outside"))
        val sourceRootName = "😀".repeat(30)
        val sourceRootId = database.noteDao().insertFolder(
            FolderEntity(
                name = sourceRootName,
                parentId = outsideParentId,
                iconName = "school",
                iconColor = "#123456",
            )
        )
        val sourceChildId = database.noteDao().insertFolder(
            FolderEntity(
                name = "Child",
                parentId = sourceRootId,
                iconName = "palette",
                iconColor = "#654321",
            )
        )
        database.noteDao().insertFolder(
            FolderEntity(name = "Grandchild", parentId = sourceChildId)
        )

        val rootNoteId = repository.createNote("Root note", sourceRootId)
        val childNoteId = repository.createNote("Child note", sourceChildId)
        val trashedNoteId = repository.createNote("Trashed note", sourceChildId)
        repository.deleteNote(requireNotNull(database.noteDao().getNoteById(trashedNoteId)))
        repository.createNote("Outside note", outsideParentId)

        val previewBytes = byteArrayOf(9, 7, 5, 3)
        fileStore.previewFile(rootNoteId).writeBytes(previewBytes)
        fileStore.branchPageCommitLogFile(rootNoteId, DEFAULT_NOTE_BRANCH_ID).writeText("source-state")
        File(fileStore.ensurePdfAssetsDir(rootNoteId), "document.pdf").writeText("pdf")
        File(fileStore.ensureImageAssetsDir(childNoteId), "image.png").writeText("image")

        val copyingStore = NoteContentFileStore(context = context, notesRootOverride = notesRoot)
        val copyingRepository = LibraryRepository(
            noteDao = database.noteDao(),
            contentFileStore = copyingStore,
            appPreferences = AppPreferences(context),
            database = database,
            targetLifecycle = TaskTargetLifecycle(database),
        )

        val duplicatedRootId = requireNotNull(copyingRepository.duplicateFolder(sourceRootId))

        val folders = database.noteDao().getAllFoldersSnapshot()
        val duplicatedRoot = requireNotNull(database.noteDao().getFolderById(duplicatedRootId))
        assertEquals("😀".repeat(23) + " (Copy)", duplicatedRoot.name)
        assertEquals(outsideParentId, duplicatedRoot.parentId)
        assertEquals("school", duplicatedRoot.iconName)
        assertEquals("#123456", duplicatedRoot.iconColor)

        val duplicatedChild = folders.single {
            it.parentId == duplicatedRootId && it.name == "Child"
        }
        assertEquals("palette", duplicatedChild.iconName)
        assertEquals("#654321", duplicatedChild.iconColor)
        val duplicatedGrandchild = folders.single {
            it.parentId == duplicatedChild.id && it.name == "Grandchild"
        }

        val duplicatedFolderIds = setOf(
            duplicatedRootId,
            duplicatedChild.id,
            duplicatedGrandchild.id,
        )
        val allNotes = database.noteDao().getAllNotesSnapshot()
        val duplicatedNotes = allNotes.filter { it.folderId in duplicatedFolderIds }
        assertEquals(2, duplicatedNotes.size)
        val duplicatedRootNote = duplicatedNotes.single { it.title == "Root note" }
        val duplicatedChildNote = duplicatedNotes.single { it.title == "Child note" }
        assertEquals(duplicatedRootId, duplicatedRootNote.folderId)
        assertEquals(duplicatedChild.id, duplicatedChildNote.folderId)
        assertEquals(null, duplicatedRootNote.deletedAt)
        assertEquals(
            copyingStore.previewFile(duplicatedRootNote.id).absolutePath,
            duplicatedRootNote.previewPath,
        )
        assertArrayEquals(previewBytes, copyingStore.previewFile(duplicatedRootNote.id).readBytes())
        assertEquals(
            "source-state",
            copyingStore.branchPageCommitLogFile(duplicatedRootNote.id, DEFAULT_NOTE_BRANCH_ID).readText(),
        )

        copyingStore.branchPageCommitLogFile(duplicatedRootNote.id, DEFAULT_NOTE_BRANCH_ID)
            .writeText("target-only-change")
        assertEquals(
            "source-state",
            fileStore.branchPageCommitLogFile(rootNoteId, DEFAULT_NOTE_BRANCH_ID).readText(),
        )
        assertEquals(
            "pdf",
            File(copyingStore.pdfAssetsDir(duplicatedRootNote.id), "document.pdf").readText(),
        )
        assertEquals(
            "image",
            File(copyingStore.imageAssetsDir(duplicatedChildNote.id), "image.png").readText(),
        )
        assertEquals(1, allNotes.count { it.title == "Trashed note" })
    }

    @Test
    fun duplicateFolderRollsBackFoldersNotesAndFilesWhenALaterNoteCopyFails() = runBlocking {
        val sourceRootId = database.noteDao().insertFolder(FolderEntity(name = "Source"))
        val sourceChildId = database.noteDao().insertFolder(
            FolderEntity(name = "Child", parentId = sourceRootId)
        )
        val firstNoteId = repository.createNote("First", sourceRootId)
        val failingNoteId = repository.createNote("Second", sourceChildId)
        File(fileStore.ensurePdfAssetsDir(failingNoteId), "failure.pdf").writeText("pdf")

        val foldersBefore = database.noteDao().getAllFoldersSnapshot()
        val notesBefore = database.noteDao().getAllNotesSnapshot()
        val noteDirectoriesBefore = notesRoot.noteDirectoryIds()
        val failingStore = NoteContentFileStore(context = context, notesRootOverride = notesRoot)
        val failingRepository = LibraryRepository(
            noteDao = database.noteDao(),
            contentFileStore = failingStore,
            appPreferences = AppPreferences(context),
            database = database,
            targetLifecycle = TaskTargetLifecycle(database),
        )

        var failure: IOException? = null
        // Copying a PDF asset fails, as a full disk would.
        StorageWriteProbe.observer = StorageWriteObserver { event ->
            if (event.kind == StorageWriteKind.COPY && event.file.extension == "pdf") throw IOException("copy failed")
        }
        try {
            failingRepository.duplicateFolder(sourceRootId)
        } catch (caught: IOException) {
            failure = caught
        } finally {
            StorageWriteProbe.observer = null
        }

        assertNotNull(failure)
        assertEquals(foldersBefore, database.noteDao().getAllFoldersSnapshot())
        assertEquals(notesBefore, database.noteDao().getAllNotesSnapshot())
        assertEquals(noteDirectoriesBefore, notesRoot.noteDirectoryIds())
        assertTrue(fileStore.noteDir(firstNoteId).isDirectory)
        assertTrue(fileStore.noteDir(failingNoteId).isDirectory)
    }

    @Test
    fun duplicateNoteRemovesPartialDatabaseAndFilesWhenCopyFails() = runBlocking {
        val sourceId = repository.createNote("Source", folderId = null)
        File(fileStore.ensurePdfAssetsDir(sourceId), "failure.pdf").writeText("pdf")
        val source = requireNotNull(database.noteDao().getNoteById(sourceId))
        val failingStore = NoteContentFileStore(context = context, notesRootOverride = notesRoot)
        val failingRepository = LibraryRepository(
            noteDao = database.noteDao(),
            contentFileStore = failingStore,
            appPreferences = AppPreferences(context),
            database = database,
            targetLifecycle = TaskTargetLifecycle(database),
        )

        var failure: IOException? = null
        // Copying a PDF asset fails, as a full disk would.
        StorageWriteProbe.observer = StorageWriteObserver { event ->
            if (event.kind == StorageWriteKind.COPY && event.file.extension == "pdf") throw IOException("copy failed")
        }
        try {
            failingRepository.duplicateNote(source)
        } catch (caught: IOException) {
            failure = caught
        } finally {
            StorageWriteProbe.observer = null
        }

        assertNotNull(failure)
        assertEquals(listOf(source), database.noteDao().getAllNotesSnapshot())
        assertEquals(setOf(sourceId), notesRoot.noteDirectoryIds())
    }

    @Test
    fun duplicateFolderReturnsNullForMissingSourceWithoutChangingData() = runBlocking {
        val foldersBefore = database.noteDao().getAllFoldersSnapshot()
        val notesBefore = database.noteDao().getAllNotesSnapshot()

        val duplicatedId = repository.duplicateFolder(999_999L)

        assertEquals(null, duplicatedId)
        assertEquals(foldersBefore, database.noteDao().getAllFoldersSnapshot())
        assertEquals(notesBefore, database.noteDao().getAllNotesSnapshot())
    }

    @Test
    fun deleteFolderSubtreeDeletesAllFoldersAndMovesActiveNotesToTrash() = runBlocking {
        val outsideFolderId = database.noteDao().insertFolder(FolderEntity(name = "Outside"))
        val rootId = database.noteDao().insertFolder(FolderEntity(name = "Root"))
        val childId = database.noteDao().insertFolder(
            FolderEntity(name = "Child", parentId = rootId)
        )
        val grandchildId = database.noteDao().insertFolder(
            FolderEntity(name = "Grandchild", parentId = childId)
        )
        val rootNoteId = repository.createNote("Root note", rootId)
        val childNoteId = repository.createNote("Child note", childId)
        val grandchildNoteId = repository.createNote("Grandchild note", grandchildId)
        val outsideNoteId = repository.createNote("Outside note", outsideFolderId)
        val deletedAtLowerBound = System.currentTimeMillis()

        val deletedFolderIds = repository.deleteFolderSubtree(rootId)

        val deletedAtUpperBound = System.currentTimeMillis()
        assertEquals(setOf(rootId, childId, grandchildId), deletedFolderIds)
        assertEquals(
            listOf(outsideFolderId, rootId, childId, grandchildId),
            database.noteDao().getAllFoldersSnapshot().map(FolderEntity::id),
        )
        listOf(rootNoteId, childNoteId, grandchildNoteId).forEach { noteId ->
            val trashed = requireNotNull(database.noteDao().getNoteById(noteId))
            assertEquals(if (noteId == rootNoteId) rootId else if (noteId == childNoteId) childId else grandchildId, trashed.folderId)
            assertTrue(requireNotNull(trashed.deletedAt) in deletedAtLowerBound..deletedAtUpperBound)
            assertTrue(fileStore.noteDir(noteId).isDirectory)
        }
        val outside = requireNotNull(database.noteDao().getNoteById(outsideNoteId))
        assertEquals(outsideFolderId, outside.folderId)
        assertEquals(null, outside.deletedAt)
        assertTrue(fileStore.noteDir(outsideNoteId).isDirectory)
    }

    @Test
    fun deleteFolderSubtreePreservesExistingTrashTimestampAndFiles() = runBlocking {
        val rootId = database.noteDao().insertFolder(FolderEntity(name = "Root"))
        val childId = database.noteDao().insertFolder(
            FolderEntity(name = "Child", parentId = rootId)
        )
        val activeNoteId = repository.createNote("Active", rootId)
        val alreadyTrashedNoteId = repository.createNote("Already trashed", childId)
        repository.deleteNote(requireNotNull(database.noteDao().getNoteById(alreadyTrashedNoteId)))
        val trashedBefore = requireNotNull(database.noteDao().getNoteById(alreadyTrashedNoteId))
        val marker = File(fileStore.noteDir(alreadyTrashedNoteId), "keep-me").apply {
            writeText("preserved")
        }

        repository.deleteFolderSubtree(rootId)

        val activeAfter = requireNotNull(database.noteDao().getNoteById(activeNoteId))
        assertEquals(rootId, activeAfter.folderId)
        assertNotNull(activeAfter.deletedAt)
        assertTrue(fileStore.noteDir(activeNoteId).isDirectory)

        val trashedAfter = requireNotNull(database.noteDao().getNoteById(alreadyTrashedNoteId))
        assertEquals(childId, trashedAfter.folderId)
        assertEquals(trashedBefore.deletedAt, trashedAfter.deletedAt)
        assertEquals("preserved", marker.readText())
        assertTrue(fileStore.noteDir(alreadyTrashedNoteId).isDirectory)
    }

    @Test
    fun deleteFolderSubtreeReturnsEmptyForMissingFolderWithoutChangingData() = runBlocking {
        val folderId = database.noteDao().insertFolder(FolderEntity(name = "Existing"))
        val noteId = repository.createNote("Existing note", folderId)
        val foldersBefore = database.noteDao().getAllFoldersSnapshot()
        val notesBefore = database.noteDao().getAllNotesSnapshot()

        val deletedFolderIds = repository.deleteFolderSubtree(999_999L)

        assertTrue(deletedFolderIds.isEmpty())
        assertEquals(foldersBefore, database.noteDao().getAllFoldersSnapshot())
        assertEquals(notesBefore, database.noteDao().getAllNotesSnapshot())
        assertTrue(fileStore.noteDir(noteId).isDirectory)
    }

    @Test
    fun recentSelectionListsOpenedNotesInOpenOrderThenFillsWithCreated() = runBlocking {
        val preferencesScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val preferences = AppPreferences(
                context,
                PreferenceDataStoreFactory.create(scope = preferencesScope) { File(notesRoot, "recent.preferences_pb") },
            )
            val recentRepository = LibraryRepository(
                noteDao = database.noteDao(),
                contentFileStore = fileStore,
                appPreferences = preferences,
                database = database,
                targetLifecycle = TaskTargetLifecycle(database),
            )
            val first = recentRepository.createNote("First", null)
            val second = recentRepository.createNote("Second", null)
            val neverOpened = recentRepository.createNote("Never opened", null)
            val trashed = recentRepository.createNote("Trashed", null)
            preferences.recordNoteOpened(trashed)
            preferences.recordNoteOpened(first)
            preferences.recordNoteOpened(second)
            recentRepository.trashNotes(setOf(trashed))

            val recent = recentRepository.notesForSelection(RECENT_FOLDER_ID).first().map(NoteEntity::id)
            assertEquals(listOf(second, first, neverOpened), recent)

            preferences.recordNoteOpened(first)
            assertEquals(
                listOf(first, second, neverOpened),
                recentRepository.notesForSelection(RECENT_FOLDER_ID).first().map(NoteEntity::id),
            )

            // An opened note older than the 20 newest is still listed; the newest unopened fill the rest.
            val newer = (1..25).map { recentRepository.createNote("Newer $it", null) }
            val recentAfterMore = recentRepository.notesForSelection(RECENT_FOLDER_ID).first().map(NoteEntity::id)
            assertEquals(RECENT_NOTES_LIMIT, recentAfterMore.size)
            assertEquals(listOf(first, second), recentAfterMore.take(2))
            assertTrue(neverOpened !in recentAfterMore)
            assertTrue(recentAfterMore.drop(2).all { it in newer })
        } finally {
            preferencesScope.cancel()
        }
    }

    private fun File.noteDirectoryIds(): Set<Long> {
        return listFiles().orEmpty()
            .filter(File::isDirectory)
            .mapNotNull { directory -> directory.name.toLongOrNull() }
            .toSet()
    }

}
