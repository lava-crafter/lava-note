// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import androidx.room.Room
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.data.tasks.*
import com.lavacrafter.notes.library.LibraryRepository
import com.lavacrafter.notes.references.ObjectIdentity
import com.lavacrafter.notes.tasks.MemoryTaskStore
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.editor.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RetentionCleanupTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var db: AppDatabase
    private val root = Files.createTempDirectory("retention-cleanup").toFile()
    private var timestamp = 0L
    private val day = 24L * 60 * 60 * 1000
    @Before fun before() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).addCallback(object : androidx.room.RoomDatabase.Callback() {
            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) { TaskSchema.initialize(db) }
        }).allowMainThreadQueries().build()
    }
    @After fun after() { db.close(); root.deleteRecursively() }
    private class RecordingDrafts(val failure: Exception? = null) : TaskDraftStore {
        var cutoff: Long? = null
        var live: Set<String>? = null
        override suspend fun load(sessionId: String): TaskEditorSession? = null
        override suspend fun recover(taskId: String?, boardId: String?, prefillTarget: ObjectIdentity?, columnKey: String?, excluding: Set<String>, library: TaskSnapshot?): TaskEditorSession? = null
        override suspend fun save(session: TaskEditorSession) = Unit
        override suspend fun clear(sessionId: String, throughRevision: Long) = Unit
        override suspend fun purgeOlderThan(cutoffMillis: Long, liveSessions: () -> Set<String>): Int { cutoff = cutoffMillis; live = liveSessions(); failure?.let { throw it }; return 0 }
    }

    @Test fun usesAFixedSevenDayCutoffAndAFailingStepDoesNotBlockTheOthers() = runBlocking {
        val files = NoteContentFileStore(context, root)
        val library = LibraryRepository(db.noteDao(), files, AppPreferences(context), db, TaskTargetLifecycle(db), now = { timestamp })
        val tasks = TaskRepository(MemoryTaskStore(), targets = com.lavacrafter.notes.references.TargetResolvers(emptyList()))
        val id = db.noteDao().insertNote(NoteEntity(title = "Expired", folderId = null))
        files.ensureNoteDir(id).resolve("data.bin").writeText("x")
        timestamp = 10 * day
        library.deleteNote(requireNotNull(db.noteDao().getNoteById(id)))
        val drafts = RecordingDrafts(failure = IllegalStateException("boom"))
        // Exactly seven days after deletion the note is expired; the draft step throws after the library step ran.
        RetentionCleanup(library, tasks, drafts, now = { 17 * day }, liveDraftSessions = { setOf("open") }).run()
        assertNull(db.noteDao().getNoteById(id))
        assertFalse(files.noteDir(id).exists())
        assertEquals(10 * day, drafts.cutoff)
        assertEquals(setOf("open"), drafts.live)
    }

    @Test fun aClockThatJumpedForwardOnlyAdvancesTheCutoffByOneDay() = runBlocking {
        val files = NoteContentFileStore(context, root)
        val library = LibraryRepository(db.noteDao(), files, AppPreferences(context), db, TaskTargetLifecycle(db), now = { timestamp })
        val tasks = TaskRepository(MemoryTaskStore(), targets = com.lavacrafter.notes.references.TargetResolvers(emptyList()))
        val recent = db.noteDao().insertNote(NoteEntity(title = "Recent", folderId = null))
        val old = db.noteDao().insertNote(NoteEntity(title = "Old", folderId = null))
        timestamp = 2 * day; library.deleteNote(requireNotNull(db.noteDao().getNoteById(old)))
        timestamp = 9 * day; library.deleteNote(requireNotNull(db.noteDao().getNoteById(recent)))
        var saved: Long? = 10 * day
        val drafts = RecordingDrafts()
        // The previous sweep saw day 10; the clock now claims a year later.
        RetentionCleanup(library, tasks, drafts, now = { 375 * day }, lastSweepAt = { saved }, saveSweepAt = { saved = it }).run()
        assertEquals(11 * day - 7 * day, drafts.cutoff)
        assertNull(db.noteDao().getNoteById(old))
        assertNotNull(db.noteDao().getNoteById(recent))
        assertEquals(375 * day, saved)
    }

    @Test fun aClockThatMovedBackwardsSkipsTheSweepAndRestartsTheBaseline() = runBlocking {
        val files = NoteContentFileStore(context, root)
        val library = LibraryRepository(db.noteDao(), files, AppPreferences(context), db, TaskTargetLifecycle(db), now = { timestamp })
        val tasks = TaskRepository(MemoryTaskStore(), targets = com.lavacrafter.notes.references.TargetResolvers(emptyList()))
        val id = db.noteDao().insertNote(NoteEntity(title = "Old", folderId = null))
        timestamp = 1; library.deleteNote(requireNotNull(db.noteDao().getNoteById(id)))
        var saved: Long? = 100 * day
        val drafts = RecordingDrafts()
        RetentionCleanup(library, tasks, drafts, now = { 50 * day }, lastSweepAt = { saved }, saveSweepAt = { saved = it }).run()
        assertNull(drafts.cutoff)
        assertNotNull(db.noteDao().getNoteById(id))
        assertEquals(50 * day, saved)
    }

    @Test fun aNoteDeletedLessThanSevenDaysAgoSurvives() = runBlocking {
        val files = NoteContentFileStore(context, root)
        val library = LibraryRepository(db.noteDao(), files, AppPreferences(context), db, TaskTargetLifecycle(db), now = { timestamp })
        val tasks = TaskRepository(MemoryTaskStore(), targets = com.lavacrafter.notes.references.TargetResolvers(emptyList()))
        val id = db.noteDao().insertNote(NoteEntity(title = "Recent", folderId = null))
        timestamp = 10 * day
        library.deleteNote(requireNotNull(db.noteDao().getNoteById(id)))
        RetentionCleanup(library, tasks, RecordingDrafts(), now = { 17 * day - 1 }).run()
        assertNotNull(db.noteDao().getNoteById(id))
    }
}
