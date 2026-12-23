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
import org.junit.Assert.assertNotEquals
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
            lab.assertPageStoreConsistent()
            if (!failed) break
            failAt++
        }
        // Before and after each of the page log and the commit log.
        assertEquals("$events", 4, events.count { it.first == StorageWriteKind.APPEND })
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

    @Test
    fun strokesThatAreNotSavedChangeTheVersionOfTheirPage() = runBlocking {
        repository.addStandardPage(lab.noteId, lab.branchId)
        val other = repository.loadPageContents(lab.noteId, lab.branchId).map { it.pageId }.single { it != pageId }
        suspend fun version(page: Long) = repository.storedPageVersion(lab.noteId, lab.branchId, page)
        suspend fun saveFails(mutation: BranchNoteMutation) = try {
            repository.saveStrokes(lab.noteId, listOf(mutation))
            fail("the save must fail")
        } catch (_: UnsavedStrokesException) {
        }
        failSaving()
        saveFails(add(3))
        val first = version(pageId)
        val otherFirst = version(other)
        saveFails(add(4))
        val second = version(pageId)
        assertNotEquals(first.writeGeneration, repository.storedWriteGeneration(lab.noteId))
        assertNotEquals(first.stamp, second.stamp)
        assertEquals(otherFirst.stamp, version(other).stamp)
        assertEquals("nothing happened", second, version(pageId))

        // Saved, the page is the same, but its files are others.
        StorageWriteProbe.observer = null
        repository.retryUnsavedStrokes(lab.noteId)
        assertNotEquals(second.writeGeneration, repository.storedWriteGeneration(lab.noteId))
        assertTrue(version(pageId).stamp.endsWith("|unsaved:"))
    }

    private fun failSaving(branchId: String = lab.branchId) {
        val dir = lab.fileStore.branchDir(lab.noteId, branchId).canonicalFile
        StorageWriteProbe.observer = StorageWriteObserver { event ->
            if (event.kind == StorageWriteKind.APPEND && event.file.canonicalFile.startsWith(dir)) throw IOException("no space")
        }
    }

    private fun saveAndFail(mutations: List<BranchNoteMutation>) = runBlocking {
        failSaving(mutations.first().branchId)
        try {
            repository.saveStrokes(lab.noteId, mutations)
            fail("the save must fail")
        } catch (_: UnsavedStrokesException) {
        }
    }

    @Test
    fun aNoteIsNotCopiedWithoutItsUnsavedStrokes() = runBlocking {
        val copyId = lab.noteId - 1
        saveAndFail(listOf(add(3)))
        assertFalse(repository.trySaveStrokes(lab.noteId))
        try {
            repository.copyNoteFilesTo(lab.noteId, lab.fileStore.noteDir(copyId))
            fail("the copy must fail")
        } catch (_: UnsavedStrokesException) {
        }
        assertFalse(lab.fileStore.noteDir(copyId).exists())

        StorageWriteProbe.observer = null
        try {
            repository.copyNoteFilesTo(lab.noteId, lab.fileStore.noteDir(copyId))
            assertEquals(
                listOf(1, 2, 3),
                BranchPageStore(lab.fileStore, StrokeManager(), ProtoBuf).readPageStrokeData(copyId, lab.branchId, pageId).map { it.id },
            )
            assertTrue(repository.trySaveStrokes(lab.noteId))
        } finally {
            lab.fileStore.deleteNoteFiles(copyId)
        }
    }

    @Test
    fun aDeletedBranchTakesItsUnsavedStrokesAlong() = runBlocking {
        val other = repository.createEmptyNoteBranch(lab.noteId, "other").branchId
        saveAndFail(listOf(BranchNoteMutation(other, OpType.ADD, stroke = StorageLab.stroke(9, 0, 0))))
        // The other branch is not held up.
        repository.saveStrokes(lab.noteId, listOf(add(3)))
        assertEquals(listOf(1, 2, 3), storedIds())

        repository.deleteNoteBranch(lab.noteId, other)

        assertFalse(repository.hasUnsavedStrokes(lab.noteId))
        assertTrue(repository.notesWithUnsavedStrokes.value.isEmpty())
        StorageWriteProbe.observer = null
        repository.retryUnsavedStrokes(lab.noteId)
        assertFalse(lab.fileStore.branchDir(lab.noteId, other).exists())
    }

    @Test
    fun aDeletedPageTakesItsUnsavedStrokesAlong() = runBlocking {
        val second = repository.addStandardPage(lab.noteId, lab.branchId)!!.affectedPageId
        saveAndFail(listOf(add(3), BranchNoteMutation(lab.branchId, OpType.ADD, stroke = StorageLab.stroke(4, second, 1))))
        StorageWriteProbe.observer = null

        repository.deletePage(lab.noteId, lab.branchId, pageId)
        repository.retryUnsavedStrokes(lab.noteId)

        pageId = second
        assertEquals(listOf(4), storedIds())
        lab.assertPageStoreConsistent()
    }
}
