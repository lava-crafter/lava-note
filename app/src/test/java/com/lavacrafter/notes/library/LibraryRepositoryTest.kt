package com.lavacrafter.notes.library

import androidx.room.Room
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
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
}
