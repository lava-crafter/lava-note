// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import androidx.room.Room
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWorkspaceEditorSession
import java.lang.ref.WeakReference
import java.io.IOException
import com.lavacrafter.notes.workspace.*
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MathPageStatePersistenceTest {
    private lateinit var repository: NoteContentRepository
    private lateinit var navigation: WorkspaceRepository
    private lateinit var store: MathPageStateStore
    private lateinit var database: AppDatabase
    private lateinit var page: MathWorkspacePageData
    private val noteId = 9871240L

    @Before
    fun setUp() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        NoteContentFileStore(context).deleteNoteFiles(noteId)
        repository = NoteContentRepository(context, StrokeManager())
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        navigation = WorkspaceRepository(database.workspaceDao())
        store = MathPageStateStore(repository, navigation)
        page = repository.ensureDefaultMathWorkspacePage(noteId)
    }

    @After
    fun tearDown() {
        database.close()
        NoteContentFileStore(RuntimeEnvironment.getApplication()).deleteNoteFiles(noteId)
    }

    private fun snapshot(value: Long, source: MathWorkspacePageData = page) = store.pageSession(
        noteId, source.workspaceId, source.workspacePageId).capture(listOf(MathWidget(id = value)),
        MathPageViewportSnapshot(source.workspacePageId, 64f, value.toDouble(), 0.0, 800f, 600f),
    )

    @Test
    fun delayedRequestIsRejectedAndExternalRestoreIsNotHiddenByACache() = runBlocking {
        val old = snapshot(1)
        val latest = snapshot(2)
        assertTrue(store.saveMathPageState(latest))
        assertFalse(store.saveMathPageState(old))
        assertFalse(store.saveMathPageState(latest))
        assertEquals(listOf(2L), repository.loadMathWorkspaceWidgets(noteId, page.workspaceId, page.workspacePageId).map { it.id })
        repository.saveMathWorkspaceContent(noteId, page.workspaceId, page.workspacePageId, listOf(MathWidget(id = 9)))
        navigation.saveMathNavigation(noteId, MathNavigationSnapshot(viewports = mapOf(page.workspacePageId to latest.viewport!!.copy(centerX = 9.0))))
        assertTrue(store.saveMathPageState(snapshot(2)))
        assertEquals(listOf(2L), repository.loadMathWorkspaceWidgets(noteId, page.workspaceId, page.workspacePageId).map { it.id })
        assertEquals(2.0, store.loadNavigation(noteId).viewports.getValue(page.workspacePageId).centerX, 0.0)
    }

    @Test
    fun sourceChangesReportWidgetWritesButNotViewportOnlyWrites() = runBlocking {
        val events = mutableListOf<Long>()
        val collecting = launch(Dispatchers.Unconfined) { store.sourceChanges.collect { events += it } }
        val session = store.pageSession(noteId, page.workspaceId, page.workspacePageId)
        fun viewport(x: Double) = MathPageViewportSnapshot(page.workspacePageId, 64f, x, 0.0, 800f, 600f)
        assertTrue(store.saveMathPageState(session.capture(listOf(MathWidget(id = 1)), viewport(0.0))))
        assertEquals(listOf(noteId), events)
        // Panning saves the page again with the same widgets: nothing for other panes to redraw.
        assertTrue(store.saveMathPageState(session.capture(listOf(MathWidget(id = 1)), viewport(5.0))))
        assertEquals(listOf(noteId), events)
        assertTrue(store.saveMathPageState(session.capture(listOf(MathWidget(id = 1, label = "A")), viewport(5.0))))
        assertEquals(listOf(noteId, noteId), events)
        // A rejected (stale) save wrote nothing.
        val stale = session.capture(listOf(MathWidget(id = 2)), null)
        assertTrue(store.saveMathPageState(session.capture(listOf(MathWidget(id = 1, label = "A")), null)))
        assertFalse(store.saveMathPageState(stale))
        assertEquals(listOf(noteId, noteId), events)
        collecting.cancel()
    }

    @Test
    fun revisionsAreIndependentPerPageAndViewportCannotChangeSelection() = runBlocking {
        val other = repository.createMathWorkspacePage(noteId, page.workspaceId)
        val first = snapshot(1)
        val otherFirst = snapshot(3, other)
        val second = snapshot(2)
        assertEquals(1L, first.revision)
        assertEquals(1L, otherFirst.revision)
        assertEquals(2L, second.revision)
        store.selectPage(noteId, other.workspacePageId)
        assertTrue(store.saveMathPageState(otherFirst))
        assertTrue(store.saveMathPageState(second))
        val saved = store.loadNavigation(noteId)
        assertEquals(other.workspacePageId, saved.lastPageId)
        assertEquals(2.0, saved.viewports.getValue(page.workspacePageId).centerX, 0.0)
        assertEquals(3.0, saved.viewports.getValue(other.workspacePageId).centerX, 0.0)
    }

    @Test
    fun aSnapshotCannotBeSavedByAnotherStore() = runBlocking {
        val request = snapshot(1)
        val other = MathPageStateStore(repository, navigation)
        try {
            other.saveMathPageState(request)
            fail("Expected a foreign snapshot to be rejected")
        } catch (_: IllegalArgumentException) { }
        assertTrue(repository.loadMathWorkspaceWidgets(noteId, page.workspaceId, page.workspacePageId).isEmpty())
        assertTrue(store.loadNavigation(noteId).viewports.isEmpty())
    }

    @Test
    fun anUnfinishedSnapshotKeepsOrderingWhenTheEditorIsReopened() = runBlocking {
        val pending = snapshot(1)
        val reopened = MathWorkspaceEditorSession().pageSaveSession(store, noteId, page.workspaceId, page.workspacePageId)
        assertSame(pending.session, reopened)
        val latest = reopened.capture(listOf(MathWidget(id = 2)), pending.viewport!!.copy(centerX = 2.0))
        assertEquals(2L, latest.revision)
        assertFalse(store.saveMathPageState(pending))
        assertTrue(store.saveMathPageState(latest))
    }

    private fun abandonedSession() = WeakReference(
        MathWorkspaceEditorSession().pageSaveSession(store, noteId, page.workspaceId, page.workspacePageId))

    @Test
    fun closedEditorWithoutPendingSnapshotsCanBeCollectedWhileStoreLives() {
        val reference = abandonedSession()
        val deadline = System.nanoTime() + 5_000_000_000L
        while (reference.get() != null && System.nanoTime() < deadline) {
            System.gc()
            Thread.sleep(10)
        }
        assertNull(reference.get())
        assertEquals(1L, snapshot(1).revision)
    }

    @Test
    fun navigationFailureLeavesContentCommittedAndTheSameRequestCanRetry() = runBlocking {
        var failNext = true
        val delegate = database.workspaceDao()
        val failingDao = object : WorkspaceDao by delegate {
            override suspend fun upsertNoteLastSession(entity: NoteLastSessionEntity) {
                if (failNext) {
                    failNext = false
                    throw IOException("Navigation write failed")
                }
                delegate.upsertNoteLastSession(entity)
            }
        }
        store = MathPageStateStore(repository, WorkspaceRepository(failingDao))
        val request = snapshot(1)
        try {
            store.saveMathPageState(request)
            fail("Expected navigation failure")
        } catch (_: IOException) { }
        assertEquals(listOf(1L), repository.loadMathWorkspaceWidgets(noteId, page.workspaceId, page.workspacePageId).map { it.id })
        assertTrue(store.loadNavigation(noteId).viewports.isEmpty())
        assertTrue(store.saveMathPageState(request))
        assertEquals(1.0, store.loadNavigation(noteId).viewports.getValue(page.workspacePageId).centerX, 0.0)
        assertFalse(store.saveMathPageState(request))
    }

    @Test
    fun startedSaveFinishesInOrderAndCancelledQueuedSaveNeverWrites() = runBlocking {
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val viewports = mutableListOf<Double>()
        val delegate = database.workspaceDao()
        val blockingDao = object : WorkspaceDao by delegate {
            override suspend fun upsertNoteLastSession(entity: NoteLastSessionEntity) {
                val viewport = WorkspaceSnapshotCodec.decodeTabViewState(entity.stateBlob)!!.mathNavigation.viewports[page.workspacePageId]
                if (viewport != null) {
                    viewports += viewport.centerX
                    if (viewport.centerX == 1.0) {
                        firstStarted.complete(Unit)
                        releaseFirst.await()
                    }
                }
                delegate.upsertNoteLastSession(entity)
            }
        }
        store = MathPageStateStore(repository, WorkspaceRepository(blockingDao))
        val firstState = snapshot(1)
        val first = async(Dispatchers.Default) { store.saveMathPageState(firstState) }
        firstStarted.await()
        val cancelledState = snapshot(2)
        val cancelled = async(start = CoroutineStart.UNDISPATCHED) { store.saveMathPageState(cancelledState) }
        cancelled.cancelAndJoin()
        first.cancel()
        val latestState = snapshot(3)
        val latest = async(start = CoroutineStart.UNDISPATCHED) { store.saveMathPageState(latestState) }
        releaseFirst.complete(Unit)
        first.join()
        assertTrue(latest.await())
        assertEquals(listOf(1.0, 3.0), viewports)
        assertEquals(listOf(3L), repository.loadMathWorkspaceWidgets(noteId, page.workspaceId, page.workspacePageId).map { it.id })
        assertEquals(3.0, store.loadNavigation(noteId).viewports.getValue(page.workspacePageId).centerX, 0.0)
    }
}
