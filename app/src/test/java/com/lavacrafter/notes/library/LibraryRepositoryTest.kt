package com.lavacrafter.notes.library

import androidx.room.Room
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteContentFileStore
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
        )
    }

    @After
    fun tearDown() {
        database.close()
        notesRoot.deleteRecursively()
    }

    @Test
    fun createNoteInitializesMetadataAndDefaultBranchFiles() = runBlocking {
        val noteId = repository.createNote("Created", folderId = null)
        val note = requireNotNull(database.noteDao().getNoteById(noteId))

        assertEquals("Created", note.title)
        assertTrue(fileStore.branchesFile(noteId).isFile)
        assertTrue(fileStore.branchPageContentFile(noteId, DEFAULT_NOTE_BRANCH_ID).isFile)
        assertTrue(fileStore.branchSnapshotFile(noteId, DEFAULT_NOTE_BRANCH_ID).isFile)
        assertTrue(fileStore.branchOperationFile(noteId, DEFAULT_NOTE_BRANCH_ID).isFile)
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
    fun renameFolderUpdatesInPlaceAndPreservesNoteMembership() = runBlocking {
        val folderId = database.noteDao().insertFolder(FolderEntity(name = "Original"))
        val noteId = repository.createNote("Inside", folderId)

        repository.renameFolder(folderId, "  Renamed  ")

        assertEquals("Renamed", database.noteDao().getFolderById(folderId)?.name)
        assertEquals(folderId, database.noteDao().getNoteById(noteId)?.folderId)
    }

    @Test
    fun renameFolderRejectsBlankAndOverlongNames() = runBlocking {
        val folderId = database.noteDao().insertFolder(FolderEntity(name = "Original"))

        repository.renameFolder(folderId, "   ")
        repository.renameFolder(folderId, "😀".repeat(31))

        assertEquals("Original", database.noteDao().getFolderById(folderId)?.name)
    }

    @Test
    fun updateFolderAppearancePreservesIdentityAndMembership() = runBlocking {
        val parentId = database.noteDao().insertFolder(FolderEntity(name = "Parent"))
        val folderId = database.noteDao().insertFolder(
            FolderEntity(name = "Child", parentId = parentId)
        )
        val noteId = repository.createNote("Inside", folderId)

        repository.updateFolderAppearance(folderId, "school", "#abcdef")

        val updated = requireNotNull(database.noteDao().getFolderById(folderId))
        assertEquals("Child", updated.name)
        assertEquals(parentId, updated.parentId)
        assertEquals("school", updated.iconName)
        assertEquals("#abcdef", updated.iconColor)
        assertEquals(folderId, database.noteDao().getNoteById(noteId)?.folderId)
    }

    @Test
    fun invalidFolderAppearanceFallsBackToDefaults() = runBlocking {
        val folderId = database.noteDao().insertFolder(
            FolderEntity(name = "Folder", iconName = "school", iconColor = "#ABCDEF")
        )

        repository.updateFolderAppearance(folderId, "unsupported", "blue")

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
}
