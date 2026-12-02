// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.performance.NativeConstructionDiagnosticSink
import com.lavacrafter.notes.performance.NativeConstructionDiagnostics
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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

/**
 * #141 PR8: a page's native ink is built after the note lock is released. The build is held at
 * its start ([NativeConstructionDiagnosticSink.pageStarted]); a write to the same note must still
 * get the lock.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class NativeBuildLockTest {
    private lateinit var repository: NoteContentRepository
    private lateinit var fileStore: NoteContentFileStore
    private val branch = DEFAULT_NOTE_BRANCH_ID
    private var noteId = 0L
    private lateinit var pages: List<PageContentData>
    private val held = HeldBuild()

    @Before
    fun setUp() = runBlocking {
        val context: Context = RuntimeEnvironment.getApplication()
        repository = NoteContentRepository(context, StrokeManager())
        fileStore = NoteContentFileStore(context)
        noteId = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
        PageMetadataStore(fileStore).initializeNote(noteId, NotePageDefaults())
        repository.loadPageContents(noteId, branch)
        repository.addStandardPage(noteId, branch, null)
        repository.loadPage(noteId, branch, 0) // Migrate to page storage.
        pages = repository.loadPageContents(noteId, branch)
        NativeConstructionDiagnostics.observer = held
    }

    @After
    fun tearDown() {
        held.release()
        NativeConstructionDiagnostics.observer = null
        fileStore.deleteNoteFiles(noteId)
    }

    @Test
    fun aWriteDoesNotWaitForASessionPageBuild() = runBlocking {
        val session = repository.openDocumentSession(noteId, branch)
        try {
            assertWriteProceedsWhileBuilding {
                session.updateDemand(DocumentPageDemand("pane", setOf(pages[1].pageId), motion = DocumentViewportMotion.PowerSaver))
            }
        } finally {
            session.close()
        }
    }

    @Test
    fun aWriteDoesNotWaitForAWholeNoteBuild() = runBlocking {
        assertWriteProceedsWhileBuilding { repository.loadNote(noteId, branch) }
    }

    @Test
    fun aWriteDoesNotWaitForABranchContentBuild() = runBlocking {
        assertWriteProceedsWhileBuilding { repository.loadNoteBranchContent(noteId, branch) }
    }

    @Test
    fun aWriteDoesNotWaitForAPreviewInputBuild() = runBlocking {
        assertWriteProceedsWhileBuilding { repository.refreshPreview(noteId, branch) }
    }

    @Test
    fun aLoadCancelledDuringTheBuildStillStops() = runBlocking {
        held.hold()
        val load = CoroutineScope(Dispatchers.Default).async { repository.loadNote(noteId, branch) }
        held.awaitStarted()
        load.cancel()
        held.release()

        assertTrue(runCatching { load.await() }.exceptionOrNull() is CancellationException)
        assertEquals(true, held.lastCancelled)
    }

    private suspend fun assertWriteProceedsWhileBuilding(build: suspend () -> Any): Unit = withContext(Dispatchers.Default) {
        held.hold()
        val building = async { build() }
        try {
            held.awaitStarted()
            withTimeout(3_000) { repository.appendClear(noteId, branch) }
        } finally {
            held.release()
        }
        building.await()
        Unit
    }

    /** Holds the first page build that starts after [hold] until [release]. */
    private class HeldBuild : NativeConstructionDiagnosticSink {
        @Volatile private var gate: CountDownLatch? = null
        @Volatile private var started = CountDownLatch(1)
        @Volatile var lastCancelled: Boolean? = null

        fun hold() {
            started = CountDownLatch(1)
            gate = CountDownLatch(1)
        }

        fun awaitStarted() = check(started.await(5, TimeUnit.SECONDS)) { "no page build started" }

        fun release() {
            gate?.countDown()
            gate = null
        }

        override fun pageStarted(noteId: Long, branchId: String, pageId: Long): Long {
            val current = gate
            started.countDown()
            current?.await(10, TimeUnit.SECONDS)
            return pageId
        }

        override fun pageFinished(ticket: Long, rebuiltStrokes: Int, failed: Boolean, cancelled: Boolean) {
            lastCancelled = cancelled
        }

        override fun rendererCreated(kind: String): Long = 0L
        override fun rendererClosed(ticket: Long) = Unit
    }
}
