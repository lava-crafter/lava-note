// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import com.lavacrafter.notes.manager.StrokeManager
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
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

/**
 * Reads that write nothing hold the note lock as readers, so an open session keeps the
 * manifest it read; a read that has to write first still takes the lock as a writer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class NoteLockReadTest {
    private lateinit var repository: NoteContentRepository
    private lateinit var fileStore: NoteContentFileStore
    private val holds: MutableList<NoteLockHold> = Collections.synchronizedList(mutableListOf())
    private val branch = DEFAULT_NOTE_BRANCH_ID
    private var noteId = 0L

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.getApplication()
        repository = NoteContentRepository(context, StrokeManager())
        fileStore = NoteContentFileStore(context)
        noteId = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
    }

    @After
    fun tearDown() {
        NoteLockProbe.observer = null
        fileStore.deleteNoteFiles(noteId)
    }

    @Test
    fun readsOfAnOpenedNoteHoldTheLockAsReaders() = runBlocking {
        val workspacePage = openExistingNote()

        val modes = recordModes {
            repository.loadPageContents(noteId)
            repository.loadPageContents(noteId, branch)
            repository.loadMathWidgets(noteId)
            repository.loadPageDefaults(noteId)
            repository.loadNoteBranches(noteId)
            repository.loadMathWorkspaces(noteId)
            repository.loadMathWorkspacePages(noteId, workspacePage.workspaceId)
            repository.loadMathWorkspaceWidgets(noteId, workspacePage.workspaceId, workspacePage.workspacePageId)
        }

        assertEquals(emptyList<Pair<String, NoteLockMode>>(), modes.filter { it.second != NoteLockMode.READ })
    }

    @Test
    fun aSessionKeepsItsManifestThroughThoseReads() = runBlocking {
        openExistingNote()
        val first = repository.loadPageContents(noteId, branch).single()
        val session = repository.openDocumentSession(noteId, branch)
        try {
            val demand = DocumentPageDemand("pane", setOf(first.pageId), motion = DocumentViewportMotion.PowerSaver)
            val opened = session.updateDemand(demand)

            repository.loadPageContents(noteId, branch)
            repository.loadNoteBranches(noteId)
            repository.loadMathWidgets(noteId, branch)

            assertTrue(session.servesFromMemory(setOf(first.pageId)))
            assertTrue(opened.manifest === session.updateDemand(demand).manifest)
        } finally {
            session.close()
        }
    }

    /**
     * Setting aside an unreadable math source changes the note even under the read lock, so a
     * session no longer serves from memory on the generation it read before.
     */
    @Test
    fun settingAsideTheMathSourceInAReadMovesTheWriteGeneration() = runBlocking {
        val workspacePage = openExistingNote()
        val first = repository.loadPageContents(noteId, branch).single()
        val session = repository.openDocumentSession(noteId, branch)
        try {
            session.updateDemand(DocumentPageDemand("pane", setOf(first.pageId), motion = DocumentViewportMotion.PowerSaver))
            assertTrue(session.servesFromMemory(setOf(first.pageId)))
            val source = fileStore.mathSnapshotFile(noteId)
            assertTrue(source.isFile)
            source.writeBytes(byteArrayOf(0x13, 0x37, 0x00, 0x7F))

            val modes = recordModes { repository.loadMathWorkspacePages(noteId, workspacePage.workspaceId) }

            assertEquals(listOf("loadMathWorkspacePages" to NoteLockMode.READ), modes)
            assertTrue(!source.exists())
            val kept = fileStore.quarantineDir(noteId).listFiles().orEmpty().map { it.name }
            assertTrue("$kept", kept.any { "unreadable-math-source" in it })
            assertTrue(!session.servesFromMemory(setOf(first.pageId)))
        } finally {
            session.close()
        }
    }

    @Test
    fun aNewNoteIsStillInitializedByItsFirstRead() = runBlocking {
        val modes = recordModes { repository.loadPageContents(noteId, branch) }

        assertEquals(listOf("loadPageContents" to NoteLockMode.READ, "loadPageContents" to NoteLockMode.WRITE), modes)
        assertTrue(fileStore.branchesFile(noteId).exists())
    }

    @Test
    fun aLostBranchRegistryIsRebuiltUnderTheWriteLock() = runBlocking {
        openExistingNote()
        assertTrue(fileStore.branchesFile(noteId).delete())

        val modes = recordModes { repository.loadNoteBranches(noteId) }

        assertEquals(NoteLockMode.WRITE, modes.last().second)
        assertTrue(fileStore.branchesFile(noteId).exists())
    }

    /**
     * The page store's list needs no page counter: a lost one is left for the next allocation to
     * recover, and the read stays a plain read.
     */
    @Test
    fun aLostPageCounterDoesNotTurnAPageStoreListReadIntoAWrite() = runBlocking {
        openExistingNote()
        assertTrue(fileStore.pageIdAllocatorFile(noteId).delete())

        val modes = recordModes { repository.loadPageContents(noteId, branch) }

        assertEquals(listOf("loadPageContents" to NoteLockMode.READ), modes)
        assertFalse(fileStore.pageIdAllocatorFile(noteId).exists())
    }

    /** Without a page store, recovering the counter may write it, so the read takes the write lock. */
    @Test
    fun aLostPageCounterFallsBackToTheWriteLockWithoutAPageStore() = runBlocking {
        openExistingNote()
        BranchPageStore(fileStore, StrokeManager(), ProtoBuf).delete(noteId, branch)
        assertTrue(fileStore.pageIdAllocatorFile(noteId).delete())

        val modes = recordModes { repository.loadPageContents(noteId, branch) }

        assertEquals(listOf("loadPageContents" to NoteLockMode.READ, "loadPageContents" to NoteLockMode.WRITE), modes)
    }

    /** A note as the app leaves it after the first open: page store migrated, math workspace saved. */
    private suspend fun openExistingNote(): MathWorkspacePageData {
        PageMetadataStore(fileStore).initializeNote(noteId, NotePageDefaults())
        repository.loadPageContents(noteId, branch)
        repository.loadPage(noteId, branch, 0)
        return repository.ensureDefaultMathWorkspacePage(noteId)
    }

    private suspend fun recordModes(block: suspend () -> Unit): List<Pair<String, NoteLockMode>> {
        holds.clear()
        NoteLockProbe.observer = NoteLockObserver(holds::add)
        try {
            block()
        } finally {
            NoteLockProbe.observer = null
        }
        return holds.map { it.holder to it.mode }
    }
}
