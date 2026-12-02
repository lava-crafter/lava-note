// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import com.lavacrafter.notes.manager.StrokeManager
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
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
    fun aReadQueuedOnlyBehindAReadIsMarked() = runBlocking {
        val second = waitBehind(first = { repository.readFrozenNoteFiles(noteId) { } }, queued = listOf { repository.readFrozenNoteFiles(noteId) { } })
        assertEquals(NoteLockMode.READ, second.mode)
        assertTrue(second.waitNanos > 0L)
        assertTrue(second.waitedOnlyBehindReads)
    }

    @Test
    fun aReadQueuedBehindAWriteIsNotMarked() = runBlocking {
        val second = waitBehind(first = { repository.appendClear(noteId, DEFAULT_NOTE_BRANCH_ID) }, queued = listOf { repository.readFrozenNoteFiles(noteId) { } })
        assertEquals(NoteLockMode.READ, second.mode)
        assertFalse(second.waitedOnlyBehindReads)
    }

    @Test
    fun aReadWithAWriteQueuedAheadOfItIsNotMarked() = runBlocking {
        // A read holds the lock; a write queues, then a read: the read waits behind the write too.
        val last = waitBehind(
            first = { repository.readFrozenNoteFiles(noteId) { } },
            queued = listOf({ repository.appendClear(noteId, DEFAULT_NOTE_BRANCH_ID) }, { repository.readFrozenNoteFiles(noteId) { } }),
        )
        assertEquals(NoteLockMode.READ, last.mode)
        assertFalse(last.waitedOnlyBehindReads)
    }

    /**
     * Holds the lock with [first] (its probe callback runs before the release and blocks), queues
     * [queued] in order, lets [first] go, and returns the hold of the last queued holder.
     */
    private suspend fun waitBehind(first: suspend () -> Unit, queued: List<suspend () -> Unit>): NoteLockHold {
        repository.loadPageContents(noteId, DEFAULT_NOTE_BRANCH_ID)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val blocked = AtomicBoolean(false)
        NoteLockProbe.observer = NoteLockObserver { hold ->
            holds.add(hold)
            if (blocked.compareAndSet(false, true)) {
                entered.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        return kotlinx.coroutines.coroutineScope {
            val holder = async(Dispatchers.IO) { first() }
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            val waiters = queued.map { action ->
                async(Dispatchers.IO) { action() }.also { Thread.sleep(200) } // queued in this order
            }
            release.countDown()
            holder.await()
            waiters.forEach { it.await() }
            assertEquals(queued.size + 1, holds.size)
            holds.last()
        }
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
