// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.BranchPageStore
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.OpType
import com.lavacrafter.notes.data.StorageWriteKind
import com.lavacrafter.notes.data.StorageWriteObserver
import com.lavacrafter.notes.data.StorageWritePhase
import com.lavacrafter.notes.data.StorageWriteProbe
import com.lavacrafter.notes.data.UnsavedStrokesException
import com.lavacrafter.notes.manager.StrokeManager
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A stroke save that fails at any of its writes loses nothing and, once retried, leaves what one save leaves. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class FailedStrokeSaveTest {
    private lateinit var lab: StorageLab
    private lateinit var repository: NoteContentRepository
    private var pageId = 0L

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.getApplication()
        lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
        lab.initializeNote()
        lab.activatePageStore()
        repository = lab.newRepository()
        pageId = lab.observe().pages.first()
        runBlocking { repository.saveStrokes(lab.noteId, listOf(add(1), add(2))) }
    }

    @After
    fun tearDown() {
        StorageWriteProbe.observer = null
        lab.close()
    }

    private fun add(id: Int) = BranchNoteMutation(lab.branchId, OpType.ADD, stroke = StorageLab.stroke(id, pageId, 0))
    private fun remove(vararg ids: Int) = BranchNoteMutation(lab.branchId, OpType.REMOVE_MANY, targetIds = ids.toList())

    /** Adds, removes, and removes and adds again: what a repeated batch could get wrong. */
    private val batch get() = listOf(remove(1), add(3), remove(2), add(2), add(4), remove(4))

    private fun storedIds(): List<Int> = 
        BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf).readPageStrokeData(lab.noteId, lab.branchId, pageId).map { it.id }

    @Test
    fun aSaveFailingAtEachWriteIsCompletedByTheRetry() {
        val events = mutableListOf<Pair<StorageWriteKind, StorageWritePhase>>()
        var failAt = 0
        while (true) {
            // Back to strokes 1 and 2, in that order.
            runBlocking { repository.saveStrokes(lab.noteId, listOf(remove(1, 2, 3), add(1), add(2))) }
            assertEquals(listOf(1, 2), storedIds())
            var seen = 0
            var failed = false
            StorageWriteProbe.observer = StorageWriteObserver { event ->
                if (seen++ == failAt) {
                    failed = true
                    events += event.kind to event.phase
                    throw IOException("no space")
                }
            }
            try {
                runBlocking { repository.saveStrokes(lab.noteId, batch) }
                if (failed) fail("save $failAt reported success")
            } catch (_: UnsavedStrokesException) {
                assertTrue(repository.hasUnsavedStrokes(lab.noteId))
            } finally {
                StorageWriteProbe.observer = null
            }
            if (failed) {
                runBlocking { repository.retryUnsavedStrokes(lab.noteId) }
            }
            assertEquals("after a failure at ${events.lastOrNull()}", listOf(3, 2), storedIds())
            assertFalse(repository.hasUnsavedStrokes(lab.noteId))
            assertTrue(repository.notesWithUnsavedStrokes.value.isEmpty())
            lab.assertPageStoreMatchesLegacy()
            if (!failed) break
            failAt++
        }
        // The legacy log, the page log, the commit log and the manifest were all among them.
        assertTrue("$events", events.count { it.first == StorageWriteKind.APPEND } >= 3)
        assertTrue("$events", events.any { it.first == StorageWriteKind.SNAPSHOT })
    }

    @Test
    fun aDeletedNoteIsNotRecreatedByARetry() = runBlocking {
        StorageWriteProbe.observer = StorageWriteObserver { throw IOException("no space") }
        try {
            repository.saveStrokes(lab.noteId, batch)
            fail("the save must fail")
        } catch (_: UnsavedStrokesException) {
        }
        StorageWriteProbe.observer = null
        // As the library does it, past the repository.
        lab.fileStore.deleteNoteFiles(lab.noteId)
        repository.retryUnsavedStrokes(lab.noteId)
        assertFalse(lab.fileStore.noteDir(lab.noteId).exists())
        assertFalse(repository.hasUnsavedStrokes(lab.noteId))
    }
}
