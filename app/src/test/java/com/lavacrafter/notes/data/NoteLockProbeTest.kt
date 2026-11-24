package com.lavacrafter.notes.data

import android.content.Context
import com.lavacrafter.notes.manager.StrokeManager
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** #141 PR8: the note-lock timer the storage baseline reads. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class NoteLockProbeTest {
    private lateinit var repository: NoteContentRepository
    private lateinit var fileStore: NoteContentFileStore
    private val holds: MutableList<NoteLockHold> = Collections.synchronizedList(mutableListOf())
    private var noteId = 0L

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.getApplication()
        repository = NoteContentRepository(context, StrokeManager())
        fileStore = NoteContentFileStore(context)
        noteId = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
        PageMetadataStore(fileStore).initializeNote(noteId, NotePageDefaults())
    }

    @After
    fun tearDown() {
        NoteLockProbe.observer = null
        fileStore.deleteNoteFiles(noteId)
    }

    @Test
    fun aWriteIsTimedAndNamedAfterTheRepositoryMethod() = runBlocking {
        repository.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
        NoteLockProbe.observer = NoteLockObserver(holds::add)

        repository.appendClear(noteId, DEFAULT_NOTE_BRANCH_ID)

        val hold = holds.single()
        assertEquals(noteId, hold.noteId)
        assertEquals("appendClear", hold.holder)
        assertEquals(NoteLockMode.WRITE, hold.mode)
        assertTrue(hold.holdNanos >= 0L && hold.waitNanos >= 0L)
    }

    @Test
    fun aReadLockIsRecordedAsARead() = runBlocking {
        repository.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
        NoteLockProbe.observer = NoteLockObserver(holds::add)

        repository.readFrozenNoteFiles(noteId) { }

        assertEquals(listOf("readFrozenNoteFiles" to NoteLockMode.READ), holds.map { it.holder to it.mode })
    }

    @Test
    fun aHolderThatWroteNothingIsARead() = runBlocking {
        repository.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
        NoteLockProbe.observer = NoteLockObserver(holds::add)

        // The active branch again: withLockWritingIf, nothing written.
        repository.setActiveNoteBranch(noteId, DEFAULT_NOTE_BRANCH_ID)

        assertEquals(listOf("setActiveNoteBranch" to NoteLockMode.READ), holds.map { it.holder to it.mode })
    }

    @Test
    fun nothingIsRecordedWithoutAnObserver() = runBlocking {
        repository.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
        val seen = Collections.synchronizedList(mutableListOf<NoteLockHold>())
        NoteLockProbe.observer = NoteLockObserver(seen::add)
        NoteLockProbe.observer = null

        repository.appendClear(noteId, DEFAULT_NOTE_BRANCH_ID)

        assertTrue(seen.isEmpty())
    }
}
