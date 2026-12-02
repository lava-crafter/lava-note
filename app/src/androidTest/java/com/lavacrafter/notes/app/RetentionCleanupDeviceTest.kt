// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.data.tasks.*
import com.lavacrafter.notes.library.LibraryRepository
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.editor.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Real Room, real note files and real draft files on the device, isolated from the app's own data. */
@RunWith(AndroidJUnit4::class)
class RetentionCleanupDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val day = 24L * 60 * 60 * 1000
    private lateinit var db: AppDatabase
    private lateinit var files: NoteContentFileStore
    private lateinit var root: File
    private lateinit var drafts: FileTaskDraftStore
    private lateinit var library: LibraryRepository
    private lateinit var tasks: TaskRepository
    private var libraryNow = 0L
    private var tasksNow = 0L

    @Before fun before() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).addCallback(object : androidx.room.RoomDatabase.Callback() {
            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) { TaskSchema.initialize(db) }
        }).build()
        root = File(context.cacheDir, "retention-${UUID.randomUUID()}")
        files = NoteContentFileStore(context, File(root, "notes"))
        drafts = FileTaskDraftStore(File(root, "drafts"))
        library = LibraryRepository(db.noteDao(), files, AppPreferences(context), db, TaskTargetLifecycle(db), now = { libraryNow })
        val clock = object : java.time.Clock() {
            override fun getZone() = java.time.ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId) = this
            override fun instant() = java.time.Instant.ofEpochMilli(tasksNow)
        }
        tasks = TaskRepository(RoomTaskStore(db), TaskTime(clock) { java.time.ZoneOffset.UTC }, libraryTargetResolvers(db.noteDao()))
    }
    @After fun after() { db.close(); root.deleteRecursively() }

    private fun draft(id: String) = TaskEditorSession(id, creationId = "c-$id", baseline = TaskEditValues(title = id), value = TaskEditValues(title = id))
    private fun dirtyDraft(id: String) = draft(id).copy(value = TaskEditValues(title = "$id edited"))
    private fun draftFiles(id: String) = File(root, "drafts").listFiles().orEmpty().filter {
        it.name.startsWith(java.security.MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString("") { b -> "%02x".format(b.toInt() and 255) })
    }

    @Test fun sevenDayRetentionRemovesExpiredNotesFoldersTasksAndDraftsAndKeepsTheRest() = runBlocking {
        val now = 100 * day
        val oldNote = library.createNote("Old", null); val youngNote = library.createNote("Young", null)
        val activeNote = library.createNote("Active", null)
        val oldFolder = db.noteDao().insertFolder(FolderEntity(name = "OldFolder"))
        val folderNote = library.createNote("InFolder", oldFolder)
        libraryNow = now - 8 * day
        library.deleteNote(requireNotNull(db.noteDao().getNoteById(oldNote)))
        library.deleteFolderSubtree(oldFolder)
        libraryNow = now - 6 * day
        library.deleteNote(requireNotNull(db.noteDao().getNoteById(youngNote)))
        assertTrue(files.noteDir(oldNote).exists() && files.noteDir(folderNote).exists())

        tasksNow = now - 8 * day
        val oldTask = tasks.create(NewTask("Old task")); tasks.delete(setOf(oldTask))
        tasksNow = now - 6 * day
        val youngTask = tasks.create(NewTask("Young task")); tasks.delete(setOf(youngTask))
        val liveTask = tasks.create(NewTask("Live task"))

        drafts.save(draft("old-draft")); drafts.save(draft("fresh-draft")); drafts.save(dirtyDraft("old-edited-draft"))
        draftFiles("old-draft").forEach { assertTrue(it.setLastModified(now - 8 * day)) }
        draftFiles("old-edited-draft").forEach { assertTrue(it.setLastModified(now - 8 * day)) }
        draftFiles("fresh-draft").forEach { assertTrue(it.setLastModified(now - 6 * day)) }

        RetentionCleanup(library, tasks, drafts, now = { now }).run()

        assertNull(db.noteDao().getNoteById(oldNote)); assertFalse(files.noteDir(oldNote).exists())
        assertNull(db.noteDao().getFolderById(oldFolder))
        assertNull(db.noteDao().getNoteById(folderNote)); assertFalse(files.noteDir(folderNote).exists())
        assertNotNull(db.noteDao().getNoteById(youngNote)); assertTrue(files.noteDir(youngNote).exists())
        assertNotNull(db.noteDao().getNoteById(activeNote)); assertTrue(files.noteDir(activeNote).exists())
        val remaining = tasks.snapshot().tasks
        assertFalse(oldTask in remaining); assertTrue(youngTask in remaining); assertTrue(liveTask in remaining)
        assertTrue(draftFiles("old-draft").isEmpty()); assertNull(drafts.load("old-draft"))
        assertEquals("fresh-draft", drafts.load("fresh-draft")!!.sessionId)
        assertTrue(draftFiles("old-edited-draft").isEmpty()); assertNull(drafts.load("old-edited-draft"))
    }
}
