// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace

import android.os.Looper
import androidx.room.Room
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.NoteLastSessionEntity
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.WorkspaceDao
import com.lavacrafter.notes.data.WorkspaceEntity
import com.lavacrafter.notes.math.MathEmbedInsertPayload
import com.lavacrafter.notes.math.MathEmbedReturnTarget
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WorkspaceViewModelTest {
    private lateinit var database: AppDatabase
    private lateinit var blockingDao: BlockingWorkspaceDao
    private lateinit var repository: WorkspaceRepository
    private lateinit var viewModel: WorkspaceViewModel
    private var currentTimeMillis = 0L

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        blockingDao = BlockingWorkspaceDao(database.workspaceDao())
        repository = WorkspaceRepository(blockingDao) { currentTimeMillis }
        runBlocking { insertNotes(1L, 2L, 3L, 4L, 5L, 6L) }
        viewModel = createViewModel(context)
    }

    private fun createViewModel(
        context: android.content.Context = RuntimeEnvironment.getApplication(),
        preferences: AppPreferences = AppPreferences(context),
    ) =
        WorkspaceViewModel(
            noteDao = database.noteDao(),
            appPreferences = preferences,
            workspaceRepository = repository,
            mathPageStateStore = com.lavacrafter.notes.data.MathPageStateStore(
                com.lavacrafter.notes.data.NoteContentRepository(context, com.lavacrafter.notes.manager.StrokeManager()), repository),
            renameNote = { noteId, title ->
                if (title == "fails") throw java.io.IOException("disk full")
                database.noteDao().updateNote(requireNotNull(database.noteDao().getNoteById(noteId)).copy(title = title))
            },
        )

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun returningFromMathWithoutSelectionRefreshesCanvasAsDoesConfirmingAnEmbed() = runBlocking {
        assertEquals(OpenNoteResult.Opened, viewModel.openNote(1L))
        val target = MathEmbedReturnTarget(
            noteId = 1L,
            viewportCenterDocumentX = 250f,
            viewportCenterDocumentY = 300f,
        )
        fun currentView() = viewModel.state.value.tabs.values.single().persistedViewState

        viewModel.openMath(ROOT_PANE_ID, 1L, target)
        viewModel.showCanvas(ROOT_PANE_ID, 1L)
        assertEquals(PaneDestination.Canvas, currentView().destination)
        assertEquals(1L, currentView().mathRefreshToken)

        viewModel.openMath(ROOT_PANE_ID, 1L, target)
        val embed = MathEmbedInsertPayload(target, 0f, 0f, 10f, 10f)
        viewModel.confirmMathEmbed(ROOT_PANE_ID, 1L, embed)
        assertEquals(PaneDestination.Canvas, currentView().destination)
        assertEquals(embed, currentView().pendingMathEmbedInsert)
        assertEquals(2L, currentView().mathRefreshToken)
    }

    @Test
    fun savingAMathPageInOnePaneRefreshesTheCanvasOfTheSameNoteInAnother() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val files = com.lavacrafter.notes.data.NoteContentFileStore(context)
        try {
            assertEquals(OpenNoteResult.Opened, viewModel.openNote(1L))
            val bottom = requireNotNull(viewModel.splitPaneWithNote(ROOT_PANE_ID, SplitDirection.Bottom, 1L))
            val target = MathEmbedReturnTarget(noteId = 1L, viewportCenterDocumentX = 0f, viewportCenterDocumentY = 0f)
            viewModel.openMath(bottom, 1L, target)
            fun view(pane: PaneId) = viewModel.state.value.let { state ->
                state.tabs.getValue(requireNotNull(state.panes.getValue(pane).activeTabId)).persistedViewState
            }
            val canvasBefore = view(ROOT_PANE_ID).mathRefreshToken
            val mathBefore = view(bottom).mathRefreshToken

            val page = com.lavacrafter.notes.data.NoteContentRepository(context, com.lavacrafter.notes.manager.StrokeManager())
                .ensureDefaultMathWorkspacePage(1L)!!
            val session = viewModel.mathPageStateStore.pageSession(1L, page.workspaceId, page.workspacePageId)
            assertTrue(viewModel.mathPageStateStore.saveMathPageState(session.capture(listOf(com.lavacrafter.notes.math.MathWidget(id = 1)), null)))

            awaitMain { view(ROOT_PANE_ID).mathRefreshToken == canvasBefore + 1 }
            // The pane editing the math page refreshes when it returns to its canvas (showCanvas).
            assertEquals(mathBefore, view(bottom).mathRefreshToken)
            assertEquals(PaneDestination.Canvas, view(ROOT_PANE_ID).destination)
        } finally {
            files.deleteNoteFiles(1L)
        }
    }

    /** Each note opened from Home is a workspace of its own; the bar has the tabs of all. */
    @Test
    fun theTabBarStaysCollapsedInAnotherWorkspaceAndAfterARestart() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val preferencesScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val preferences = AppPreferences(
                context,
                PreferenceDataStoreFactory.create(scope = preferencesScope) { File(context.cacheDir, "tab-bar-test.preferences_pb").apply { delete() } },
            )
            val model = createViewModel(context, preferences)
            assertEquals(OpenNoteResult.Opened, model.openStandaloneNote(1L))
            val first = model.managerState.value.workspaces.values.single().let { workspace ->
                WorkspaceTabRef(workspace.workspaceId, ROOT_PANE_ID, workspace.tabs.keys.single(), 1L)
            }
            assertEquals(OpenNoteResult.Opened, model.openStandaloneNote(2L))
            model.setTabBarCollapsed(true)
            model.activate(first)
            assertEquals(first.workspaceId, model.state.value.workspaceId)
            assertTrue(model.tabBarCollapsed.value)
            assertEquals(OpenNoteResult.Opened, model.openStandaloneNote(3L))
            assertTrue(model.tabBarCollapsed.value)

            awaitMain { preferences.tabBarCollapsed.first() }
            // Another setting that changes says nothing about the bar.
            val seen = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
            val watching = preferencesScope.launch { preferences.tabBarCollapsed.collect { seen += it } }
            awaitMain { seen.isNotEmpty() }
            // Not from here: writes of the model before it need the main thread to go on.
            preferencesScope.launch { preferences.setFolderPaneShown(false) }
            awaitMain { !preferences.folderPaneShown.first() }
            settleMain()
            assertEquals(listOf(true), seen)
            watching.cancel()
            val restarted = createViewModel(context, preferences)
            assertEquals(OpenNoteResult.Opened, restarted.openStandaloneNote(4L))
            awaitMain { restarted.tabBarCollapsed.value }
        } finally {
            preferencesScope.cancel()
        }
    }

    @Test
    fun lateMathPageSelectionDoesNotPullAPaneBackFromCanvas() = runBlocking {
        assertEquals(OpenNoteResult.Opened, viewModel.openNote(1L))
        val target = MathEmbedReturnTarget(noteId = 1L, viewportCenterDocumentX = 250f, viewportCenterDocumentY = 300f)
        fun currentView() = viewModel.state.value.tabs.values.single().persistedViewState

        viewModel.openMath(ROOT_PANE_ID, 1L, target)
        viewModel.showCanvas(ROOT_PANE_ID, 1L)
        // The Math screen finishes loading its pages after the pane already left it.
        viewModel.selectMathPage(ROOT_PANE_ID, 1L, 1L, 2L, target)
        assertEquals(PaneDestination.Canvas, currentView().destination)

        viewModel.openMath(ROOT_PANE_ID, 1L, target)
        viewModel.selectMathPage(ROOT_PANE_ID, 1L, 1L, 2L, target)
        assertEquals(PaneDestination.MathPage(1L, 2L, target), currentView().destination)
    }

    @Test
    fun closingTabRebasesViewportFlushOntoTabOpenedWhileSessionWriteIsSuspended() = runBlocking {
        assertEquals(OpenNoteResult.Opened, viewModel.openNote(1L))
        val firstTab = viewModel.state.value.tabs.values.single()
        val firstRef = WorkspaceTabRef(
            workspaceId = viewModel.state.value.workspaceId,
            paneId = ROOT_PANE_ID,
            tabId = firstTab.tabId,
            noteId = firstTab.noteId,
        )

        blockingDao.blockNextNoteSessionWrite()
        viewModel.closeAfterViewportFlush(firstRef)
        awaitMain(blockingDao.writeStarted)

        assertEquals(OpenNoteResult.Opened, viewModel.openNote(2L))
        blockingDao.releaseWrite.complete(Unit)

        awaitMain {
            viewModel.state.value.tabs.values.none { it.noteId == 1L }
        }
        assertEquals(listOf(2L), viewModel.state.value.tabs.values.map { it.noteId })
        assertTrue(viewModel.state.value.tabs.values.any { it.noteId == 2L })
    }

    @Test
    fun persistedCatalogStartsClosedAndActivatesIntoRuntimeManager() = runBlocking {
        insertNotes(1L, 2L)
        val persisted = workspaceWithNotes(1L, 2L)
        repository.save(persisted)

        viewModel = createViewModel()
        awaitMain { viewModel.catalogWorkspaces.value.any { it.workspaceId == persisted.workspaceId } }

        assertTrue(viewModel.managerState.value.workspaces.isEmpty())
        assertEquals(0, viewModel.managerState.value.globalTabCount)
        assertTrue(viewModel.activateWorkspace(persisted.workspaceId))
        assertEquals(persisted.workspaceId, viewModel.managerState.value.activeWorkspaceId)
        assertEquals(
            // The tabs take the notes' names; the saved workspace had others.
            persisted.tabs.mapValues { (_, tab) -> tab.copy(title = "Note ${tab.noteId}") },
            viewModel.managerState.value.workspaces[persisted.workspaceId]?.tabs,
        )
        assertEquals(2, viewModel.managerState.value.globalTabCount)
    }

    @Test
    fun startupCleanupRemovesOnlyCleanSingleTabWorkspaceBeforeCatalogProjection() = runBlocking {
        insertNotes(1L, 2L, 3L, 4L, 5L)
        val eligible = workspaceWithNotes(1L).copy(workspaceId = WorkspaceId("eligible-single-clean"))
        val multiTab = workspaceWithNotes(2L, 3L).copy(workspaceId = WorkspaceId("multi-tab"))
        val pinnedSingle = workspaceWithNotes(4L).run {
            copy(
                workspaceId = WorkspaceId("pinned-single"),
                metadata = metadata.copy(isPinned = true),
            )
        }
        val dirtySingle = workspaceWithNotes(5L).copy(workspaceId = WorkspaceId("dirty-single"))

        listOf(
            workspaceEntity(eligible, updatedAtUtcMillis = 4L),
            workspaceEntity(multiTab, updatedAtUtcMillis = 3L),
            workspaceEntity(pinnedSingle, isPinned = true, updatedAtUtcMillis = 2L),
            workspaceEntity(dirtySingle, foregroundDirty = true, updatedAtUtcMillis = 1L),
        ).forEach { database.workspaceDao().upsertWorkspace(it) }

        viewModel = createViewModel()
        val retainedIds = setOf(multiTab.workspaceId, pinnedSingle.workspaceId, dirtySingle.workspaceId)
        awaitMain {
            database.workspaceDao().getWorkspacesSnapshot().map { WorkspaceId(it.workspaceId) }.toSet() == retainedIds
        }
        awaitMain {
            viewModel.catalogWorkspaces.value.map { it.workspaceId }.toSet() == retainedIds &&
                viewModel.interruptedWorkspaces.value.singleOrNull()?.workspaceId == dirtySingle.workspaceId
        }

        assertFalse(database.workspaceDao().getWorkspacesSnapshot().any { it.workspaceId == eligible.workspaceId.value })
        assertEquals(
            listOf(multiTab.workspaceId, dirtySingle.workspaceId),
            repository.observeRecent().first().map { WorkspaceId(it.workspaceId) },
        )
    }

    @Test
    fun catalogOnlyWorkspaceCanBePinnedAndUnpinnedWithoutOpening() = runBlocking {
        insertNotes(1L, 2L)
        val persisted = workspaceWithNotes(1L, 2L)
        repository.save(persisted)
        viewModel = createViewModel()
        awaitMain { viewModel.catalogWorkspaces.value.singleOrNull()?.workspaceId == persisted.workspaceId }

        viewModel.setWorkspacePinned(persisted.workspaceId, true)
        awaitMain { viewModel.catalogWorkspaces.value.singleOrNull()?.metadata?.isPinned == true }

        assertTrue(viewModel.managerState.value.workspaces.isEmpty())
        viewModel.setWorkspacePinned(persisted.workspaceId, false)
        awaitMain { viewModel.catalogWorkspaces.value.singleOrNull()?.metadata?.isPinned == false }
        assertTrue(viewModel.managerState.value.workspaces.isEmpty())
    }

    @Test
    fun catalogOnlyPinnedWorkspaceCanBeRenamedWithoutOpening() = runBlocking {
        insertNotes(1L, 2L)
        val workspace = workspaceWithNotes(1L, 2L)
        val persisted = workspace.copy(metadata = workspace.metadata.copy(isPinned = true))
        repository.save(persisted)
        viewModel = createViewModel()
        awaitMain { viewModel.catalogWorkspaces.value.singleOrNull()?.workspaceId == persisted.workspaceId }

        viewModel.renameWorkspace(persisted.workspaceId, "Renamed")
        awaitMain { viewModel.catalogWorkspaces.value.singleOrNull()?.metadata?.name == "Renamed" }

        assertTrue(viewModel.catalogWorkspaces.value.single().metadata.isPinned)
        assertTrue(viewModel.managerState.value.workspaces.isEmpty())
        assertEquals("Renamed", decodeOnlyWorkspace().metadata.name)
    }

    @Test
    fun standaloneNoteDoesNotCreateWorkspaceAfterDebounce() = runBlocking {
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(1L))

        settleMain()

        assertTrue(database.workspaceDao().getWorkspacesSnapshot().isEmpty())
    }

    @Test
    fun standaloneForegroundAndBackgroundDoNotCreateWorkspace() = runBlocking {
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(1L))

        viewModel.onForeground()
        viewModel.flushForBackground()
        settleMain()

        assertTrue(database.workspaceDao().getWorkspacesSnapshot().isEmpty())
    }

    @Test
    fun standaloneViewportPersistsNoteSessionWithoutWorkspace() = runBlocking {
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(1L))
        val tab = viewModel.state.value.tabs.values.single()
        val viewport = CanvasViewportSnapshot(scale = 1.5f, originX = 20.0, originY = 30.0)

        viewModel.persistCanvasViewport(viewModel.state.value.workspaceId, tab.tabId, tab.noteId, viewport)

        val noteSession = database.workspaceDao().getNoteLastSessionsSnapshot().single()
        assertEquals(tab.noteId, noteSession.noteId)
        assertEquals(
            viewport,
            WorkspaceSnapshotCodec.decodeTabViewState(noteSession.stateBlob)?.canvasViewport,
        )
        assertTrue(database.workspaceDao().getWorkspacesSnapshot().isEmpty())
    }

    @Test
    fun inactiveTransientWorkspaceViewportUpdatesItsRuntimeAndNoteSessionOnly() = runBlocking {
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(1L))
        val firstWorkspace = viewModel.state.value
        val firstTab = firstWorkspace.tabs.values.single()
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(2L))
        val activeWorkspace = viewModel.state.value
        val viewport = CanvasViewportSnapshot(scale = 1.5f, originX = 20.0, originY = 30.0)

        val persistence = async(Dispatchers.Main) {
            viewModel.persistCanvasViewport(firstWorkspace.workspaceId, firstTab.tabId, firstTab.noteId, viewport)
        }
        awaitMain { persistence.isCompleted }
        persistence.await()

        assertEquals(
            viewport,
            viewModel.managerState.value.workspaces[firstWorkspace.workspaceId]
                ?.tabs?.get(firstTab.tabId)?.persistedViewState?.canvasViewport,
        )
        assertEquals(activeWorkspace, viewModel.state.value)
        assertEquals(activeWorkspace, viewModel.managerState.value.workspaces[activeWorkspace.workspaceId])
        val noteSession = database.workspaceDao().getNoteLastSessionsSnapshot().single()
        assertEquals(firstTab.noteId, noteSession.noteId)
        assertEquals(
            viewport,
            WorkspaceSnapshotCodec.decodeTabViewState(noteSession.stateBlob)?.canvasViewport,
        )
        assertTrue(database.workspaceDao().getWorkspacesSnapshot().isEmpty())
    }

    @Test
    fun inactiveEligibleWorkspaceViewportPersistsTheSourceWorkspace() = runBlocking {
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(1L))
        assertEquals(OpenNoteResult.Opened, viewModel.openNote(2L))
        val firstWorkspace = viewModel.state.value
        val firstTab = firstWorkspace.tabs.values.single { it.noteId == 1L }
        awaitMain { database.workspaceDao().getWorkspacesSnapshot().any { it.workspaceId == firstWorkspace.workspaceId.value } }
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(3L))
        val activeWorkspace = viewModel.state.value
        val viewport = CanvasViewportSnapshot(scale = 2f, originX = 40.0, originY = 50.0)
        settleMain()

        val persistence = async(Dispatchers.Main) {
            viewModel.persistCanvasViewport(firstWorkspace.workspaceId, firstTab.tabId, firstTab.noteId, viewport)
        }
        awaitMain { persistence.isCompleted }
        persistence.await()

        val saved = requireNotNull(
            database.workspaceDao().getWorkspacesSnapshot()
                .single { it.workspaceId == firstWorkspace.workspaceId.value }
                .let { WorkspaceSnapshotCodec.decode(it.snapshotBlob) },
        )
        assertEquals(viewport, saved.tabs.getValue(firstTab.tabId).persistedViewState.canvasViewport)
        assertEquals(activeWorkspace, viewModel.state.value)
        assertEquals(activeWorkspace, viewModel.managerState.value.workspaces[activeWorkspace.workspaceId])
    }

    @Test
    fun inactiveWorkspaceRestoreUpdatesTheSourceWorkspaceOnly() = runBlocking {
        val viewport = CanvasViewportSnapshot(scale = 1.25f, originX = 12.0, originY = 24.0)
        repository.saveNoteLastSession(1L, PaneDocumentViewState(canvasViewport = viewport))
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(1L))
        val firstWorkspace = viewModel.state.value
        val firstTab = firstWorkspace.tabs.values.single()
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(2L))
        val activeWorkspace = viewModel.state.value

        viewModel.restoreNoteCanvasViewportIfNeeded(
            workspaceId = firstWorkspace.workspaceId,
            tabId = firstTab.tabId,
            noteId = firstTab.noteId,
            retainedRuntimeHasViewport = { false },
        )

        awaitMain {
            viewModel.managerState.value.workspaces[firstWorkspace.workspaceId]
                ?.tabs?.get(firstTab.tabId)?.persistedViewState?.canvasViewport == viewport
        }
        assertEquals(activeWorkspace, viewModel.state.value)
        assertEquals(activeWorkspace, viewModel.managerState.value.workspaces[activeWorkspace.workspaceId])
        assertTrue(database.workspaceDao().getWorkspacesSnapshot().isEmpty())
    }

    @Test
    fun closingAllWorkspacesFreesTheirTabsAndKeepsOneOpenedAfterwards() = runBlocking {
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(1L))
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(2L))

        viewModel.closeAllWorkspacesAfterViewportFlush()
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(3L))
        awaitMain { viewModel.managerState.value.workspaces.size == 1 }

        assertEquals(listOf(3L), viewModel.state.value.tabs.values.map { it.noteId })
        assertEquals(1, viewModel.managerState.value.globalTabCount)
    }

    @Test
    fun lateViewportCallbackDoesNotResurrectClosedWorkspace() = runBlocking {
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(1L))
        val workspace = viewModel.state.value
        val tab = workspace.tabs.values.single()
        viewModel.closeWorkspaceAfterViewportFlush()
        awaitMain { workspace.workspaceId !in viewModel.managerState.value.workspaces }
        val viewport = CanvasViewportSnapshot(scale = 1.5f, originX = 20.0, originY = 30.0)

        viewModel.persistCanvasViewport(
            workspace.workspaceId,
            tab.tabId,
            tab.noteId,
            viewport,
        )

        assertFalse(workspace.workspaceId in viewModel.managerState.value.workspaces)
        assertTrue(database.workspaceDao().getWorkspacesSnapshot().isEmpty())
        assertEquals(
            viewport,
            database.workspaceDao().getNoteLastSessionsSnapshot().single()
                .let { WorkspaceSnapshotCodec.decodeTabViewState(it.stateBlob)?.canvasViewport },
        )
    }

    @Test
    fun delayedOlderViewportSessionCannotOverwriteNewerNoteSession() = runBlocking {
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(1L))
        val firstWorkspace = viewModel.state.value
        val firstTab = firstWorkspace.tabs.values.single()
        val firstGeneration = viewModel.acquireCanvasViewportSession(
            workspaceId = firstWorkspace.workspaceId,
            paneId = ROOT_PANE_ID,
            tabId = firstTab.tabId,
            noteId = firstTab.noteId,
        )
        val firstViewport = CanvasViewportSnapshot(1.25f, 10.0, 20.0)
        viewModel.persistCanvasViewport(
            workspaceId = firstWorkspace.workspaceId,
            tabId = firstTab.tabId,
            noteId = firstTab.noteId,
            viewport = firstViewport,
            generation = firstGeneration,
        )
        viewModel.closeWorkspaceAfterViewportFlush()
        awaitMain { firstWorkspace.workspaceId !in viewModel.managerState.value.workspaces }

        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(1L))
        val secondWorkspace = viewModel.state.value
        val secondTab = secondWorkspace.tabs.values.single()
        val secondGeneration = viewModel.acquireCanvasViewportSession(
            workspaceId = secondWorkspace.workspaceId,
            paneId = ROOT_PANE_ID,
            tabId = secondTab.tabId,
            noteId = secondTab.noteId,
        )
        val secondViewport = CanvasViewportSnapshot(2f, 30.0, 40.0)
        viewModel.persistCanvasViewport(
            workspaceId = secondWorkspace.workspaceId,
            tabId = secondTab.tabId,
            noteId = secondTab.noteId,
            viewport = secondViewport,
            generation = secondGeneration,
        )

        viewModel.persistCanvasViewport(
            workspaceId = firstWorkspace.workspaceId,
            tabId = firstTab.tabId,
            noteId = firstTab.noteId,
            viewport = CanvasViewportSnapshot(3f, 50.0, 60.0),
            generation = firstGeneration,
        )

        assertTrue(secondGeneration > firstGeneration)
        assertEquals(
            secondViewport,
            database.workspaceDao().getNoteLastSessionsSnapshot().single()
                .let { WorkspaceSnapshotCodec.decodeTabViewState(it.stateBlob)?.canvasViewport },
        )
    }

    @Test
    fun successorViewportWriteIsNotSkippedWhenItsViewportWasRestoredIntoCache() = runBlocking {
        val firstViewport = CanvasViewportSnapshot(1.25f, 10.0, 20.0)
        val secondViewport = CanvasViewportSnapshot(2f, 30.0, 40.0)
        repository.saveNoteLastSession(1L, PaneDocumentViewState(canvasViewport = secondViewport))

        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(1L))
        val firstWorkspace = viewModel.state.value
        val firstTab = firstWorkspace.tabs.values.single()
        val firstGeneration = viewModel.acquireCanvasViewportSession(
            workspaceId = firstWorkspace.workspaceId,
            paneId = ROOT_PANE_ID,
            tabId = firstTab.tabId,
            noteId = firstTab.noteId,
        )
        viewModel.updateCanvasViewport(firstTab.tabId, firstViewport)

        blockingDao.blockNextNoteSessionWrite()
        viewModel.closeAfterViewportFlush(
            tab = WorkspaceTabRef(
                workspaceId = firstWorkspace.workspaceId,
                paneId = ROOT_PANE_ID,
                tabId = firstTab.tabId,
                noteId = firstTab.noteId,
            ),
            generation = firstGeneration,
        )
        awaitMain(blockingDao.writeStarted)

        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(1L))
        val secondWorkspace = viewModel.state.value
        val secondTab = secondWorkspace.tabs.values.single()
        val secondGeneration = viewModel.acquireCanvasViewportSession(
            workspaceId = secondWorkspace.workspaceId,
            paneId = ROOT_PANE_ID,
            tabId = secondTab.tabId,
            noteId = secondTab.noteId,
        )
        blockingDao.blockNextNoteSessionRead()
        viewModel.restoreNoteCanvasViewportIfNeeded(
            workspaceId = secondWorkspace.workspaceId,
            tabId = secondTab.tabId,
            noteId = secondTab.noteId,
            retainedRuntimeHasViewport = { false },
            generation = secondGeneration,
        )

        awaitMain(blockingDao.readStarted)
        blockingDao.releaseRead.complete(Unit)
        blockingDao.releaseWrite.complete(Unit)
        awaitMain {
            firstWorkspace.workspaceId !in viewModel.managerState.value.workspaces &&
                viewModel.managerState.value.workspaces[secondWorkspace.workspaceId]
                ?.tabs?.get(secondTab.tabId)?.persistedViewState?.canvasViewport == secondViewport
        }
        settleMain()

        viewModel.persistCanvasViewport(
            workspaceId = secondWorkspace.workspaceId,
            tabId = secondTab.tabId,
            noteId = secondTab.noteId,
            viewport = secondViewport,
            generation = secondGeneration,
        )

        assertEquals(
            secondViewport,
            database.workspaceDao().getNoteLastSessionsSnapshot().single()
                .let { WorkspaceSnapshotCodec.decodeTabViewState(it.stateBlob)?.canvasViewport },
        )
    }

    @Test
    fun currentViewportSessionFinalWriteSurvivesWorkspaceRemoval() = runBlocking {
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(1L))
        val workspace = viewModel.state.value
        val tab = workspace.tabs.values.single()
        val generation = viewModel.acquireCanvasViewportSession(
            workspaceId = workspace.workspaceId,
            paneId = ROOT_PANE_ID,
            tabId = tab.tabId,
            noteId = tab.noteId,
        )
        viewModel.closeWorkspaceAfterViewportFlush()
        awaitMain { workspace.workspaceId !in viewModel.managerState.value.workspaces }

        val finalViewport = CanvasViewportSnapshot(1.75f, 70.0, 80.0)
        viewModel.persistCanvasViewport(
            workspaceId = workspace.workspaceId,
            tabId = tab.tabId,
            noteId = tab.noteId,
            viewport = finalViewport,
            generation = generation,
        )

        assertEquals(
            finalViewport,
            database.workspaceDao().getNoteLastSessionsSnapshot().single()
                .let { WorkspaceSnapshotCodec.decodeTabViewState(it.stateBlob)?.canvasViewport },
        )
        assertTrue(database.workspaceDao().getWorkspacesSnapshot().isEmpty())
    }

    @Test
    fun secondTabMakesWorkspaceEligibleForAutosave() = runBlocking {
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(1L))
        assertEquals(OpenNoteResult.Opened, viewModel.openNote(2L))

        awaitMain { database.workspaceDao().getWorkspacesSnapshot().size == 1 }

        val saved = decodeOnlyWorkspace()
        assertEquals(viewModel.state.value.workspaceId, saved.workspaceId)
        assertEquals(setOf(1L, 2L), saved.tabs.values.map { it.noteId }.toSet())
    }

    @Test
    fun pinningThenUnpinningSingleTabCreatesAndRemovesCatalogRow() = runBlocking {
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(1L))
        val workspaceId = viewModel.state.value.workspaceId

        viewModel.pinCurrent()
        awaitMain {
            viewModel.catalogWorkspaces.value.singleOrNull()?.metadata?.isPinned == true
        }

        assertTrue(viewModel.state.value.metadata.isPinned)
        val tabId = viewModel.state.value.tabs.values.single().tabId
        viewModel.updateCanvasViewport(tabId, CanvasViewportSnapshot(1f, 10.0, 20.0))
        viewModel.pinCurrent(false)
        awaitMain { viewModel.catalogWorkspaces.value.isEmpty() }
        settleMain()

        assertFalse(viewModel.state.value.metadata.isPinned)
        assertEquals(workspaceId, viewModel.state.value.workspaceId)
        assertEquals(1, viewModel.state.value.tabs.size)
        assertTrue(workspaceId in viewModel.managerState.value.workspaces)
        assertTrue(database.workspaceDao().getWorkspacesSnapshot().isEmpty())
    }

    @Test
    fun transientStandaloneRenameDoesNotCreateWorkspace() = runBlocking {
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(1L))
        val workspaceId = viewModel.state.value.workspaceId

        viewModel.renameWorkspace(workspaceId, "Renamed")
        settleMain()

        assertEquals("Renamed", viewModel.state.value.metadata.name)
        assertTrue(database.workspaceDao().getWorkspacesSnapshot().isEmpty())
    }

    @Test
    fun debounceKeepsOriginalWorkspaceSnapshotAfterCurrentWorkspaceChanges() = runBlocking {
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(1L))
        val firstWorkspaceId = viewModel.state.value.workspaceId
        assertEquals(OpenNoteResult.Opened, viewModel.openNote(2L))

        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(3L))
        val secondWorkspaceId = viewModel.state.value.workspaceId
        val secondTabId = viewModel.state.value.tabs.values.single().tabId
        viewModel.updateCanvasViewport(secondTabId, CanvasViewportSnapshot(1f, 30.0, 40.0))
        awaitMain { database.workspaceDao().getWorkspacesSnapshot().size == 1 }

        val saved = decodeOnlyWorkspace()
        assertEquals(firstWorkspaceId, saved.workspaceId)
        assertEquals(setOf(1L, 2L), saved.tabs.values.map { it.noteId }.toSet())
        assertFalse(database.workspaceDao().getWorkspacesSnapshot().any { it.workspaceId == secondWorkspaceId.value })
    }

    @Test
    fun closingMultiTabWorkspaceKeepsCleanRecentSnapshot() = runBlocking {
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(1L))
        assertEquals(OpenNoteResult.Opened, viewModel.openNote(2L))
        val workspaceId = viewModel.state.value.workspaceId

        viewModel.closeWorkspaceAfterViewportFlush()
        awaitMain {
            workspaceId !in viewModel.managerState.value.workspaces &&
                database.workspaceDao().getWorkspacesSnapshot().any { it.workspaceId == workspaceId.value }
        }

        val row = database.workspaceDao().getWorkspacesSnapshot().single { it.workspaceId == workspaceId.value }
        val saved = requireNotNull(WorkspaceSnapshotCodec.decode(row.snapshotBlob))
        assertEquals(2, saved.tabs.size)
        assertFalse(row.foregroundDirty)
    }

    @Test
    fun reopeningOldestRecentWorkspacePreventsItFromBeingPruned() = runBlocking {
        insertNotes(*(1L..22L).toList().toLongArray())
        val workspaces = (0 until 10).map { index ->
            workspaceWithNotes((index * 2 + 1).toLong(), (index * 2 + 2).toLong())
        }
        workspaces.forEachIndexed { index, workspace ->
            currentTimeMillis = index + 1L
            repository.save(workspace)
        }
        awaitMain { viewModel.catalogWorkspaces.value.size == 10 }

        val reopened = workspaces.first()
        currentTimeMillis = 11L
        assertTrue(viewModel.activateWorkspace(reopened.workspaceId))
        viewModel.closeWorkspaceAfterViewportFlush()
        awaitMain {
            reopened.workspaceId !in viewModel.managerState.value.workspaces &&
                database.workspaceDao().getWorkspace(reopened.workspaceId.value)?.updatedAtUtcMillis == currentTimeMillis
        }

        val eleventh = workspaceWithNotes(21L, 22L)
        currentTimeMillis = 12L
        repository.save(eleventh)

        val retainedIds = database.workspaceDao().getWorkspacesSnapshot().map { it.workspaceId }.toSet()
        assertEquals(10, retainedIds.size)
        assertTrue(reopened.workspaceId.value in retainedIds)
        assertTrue(eleventh.workspaceId.value in retainedIds)
        assertFalse(workspaces[1].workspaceId.value in retainedIds)
    }

    @Test
    fun closingTransientSingleTabWorkspaceLeavesNoCatalogRow() = runBlocking {
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(1L))
        val workspaceId = viewModel.state.value.workspaceId

        viewModel.closeWorkspaceAfterViewportFlush()
        awaitMain { workspaceId !in viewModel.managerState.value.workspaces }

        assertTrue(database.workspaceDao().getWorkspacesSnapshot().isEmpty())
    }

    @Test
    fun closingPersistedWorkspaceAfterShrinkingToOneTabDeletesCatalogRow() = runBlocking {
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(1L))
        assertEquals(OpenNoteResult.Opened, viewModel.openNote(2L))
        val workspaceId = viewModel.state.value.workspaceId
        awaitMain { database.workspaceDao().getWorkspacesSnapshot().any { it.workspaceId == workspaceId.value } }
        val secondTab = viewModel.state.value.tabs.values.single { it.noteId == 2L }

        viewModel.close(WorkspaceTabRef(workspaceId, ROOT_PANE_ID, secondTab.tabId, secondTab.noteId))
        assertEquals(1, viewModel.state.value.tabs.size)
        viewModel.closeWorkspaceAfterViewportFlush()
        awaitMain { workspaceId !in viewModel.managerState.value.workspaces }

        assertFalse(database.workspaceDao().getWorkspacesSnapshot().any { it.workspaceId == workspaceId.value })
    }

    @Test
    fun closingPinnedSingleTabWorkspaceKeepsCatalogRow() = runBlocking {
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(1L))
        val workspaceId = viewModel.state.value.workspaceId
        viewModel.pinCurrent()
        awaitMain { database.workspaceDao().getWorkspacesSnapshot().any { it.workspaceId == workspaceId.value } }

        viewModel.closeWorkspaceAfterViewportFlush()
        awaitMain { workspaceId !in viewModel.managerState.value.workspaces }

        assertTrue(database.workspaceDao().getWorkspacesSnapshot().single { it.workspaceId == workspaceId.value }.isPinned)
    }

    @Test
    fun openHistoryRecordsExplicitOpensAndTabPicksOnly() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val preferencesScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val preferences = AppPreferences(
                context,
                PreferenceDataStoreFactory.create(scope = preferencesScope) {
                    File(context.cacheDir, "open-history-test.preferences_pb").apply { delete() }
                },
            )
            val persisted = workspaceWithNotes(5L, 6L)
            repository.save(persisted)
            val model = WorkspaceViewModel(
                noteDao = database.noteDao(),
                appPreferences = preferences,
                workspaceRepository = repository,
                mathPageStateStore = com.lavacrafter.notes.data.MathPageStateStore(
                    com.lavacrafter.notes.data.NoteContentRepository(context, com.lavacrafter.notes.manager.StrokeManager()), repository),
            )
            suspend fun history() = preferences.recentOpenedNoteIds.first()

            assertEquals(OpenNoteResult.Opened, model.openStandaloneNote(1L))
            assertEquals(OpenNoteResult.Opened, model.openNote(2L))
            awaitMain { history() == listOf(2L, 1L) }

            // Switching to a saved workspace shows its focused tab but is not opening that note.
            awaitMain { model.catalogWorkspaces.value.any { it.workspaceId == persisted.workspaceId } }
            assertTrue(model.activateWorkspace(persisted.workspaceId))
            settleMain()
            assertEquals(listOf(2L, 1L), history())

            val tab5 = model.state.value.tabs.values.single { it.noteId == 5L }
            model.activate(WorkspaceTabRef(persisted.workspaceId, ROOT_PANE_ID, tab5.tabId, 5L))
            awaitMain { history() == listOf(5L, 2L, 1L) }

            val newPane = requireNotNull(model.splitPaneWithNote(ROOT_PANE_ID, SplitDirection.Right, 3L))
            awaitMain { history() == listOf(3L, 5L, 2L, 1L) }

            // Moving focus between panes is not opening a note.
            model.focusPane(ROOT_PANE_ID)
            model.focusPane(newPane)
            settleMain()
            assertEquals(listOf(3L, 5L, 2L, 1L), history())
        } finally {
            preferencesScope.cancel()
        }
    }

    @Test
    fun closingWorkspaceActivatesAnotherOpenWorkspace() = runBlocking {
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(1L))
        assertEquals(OpenNoteResult.Opened, viewModel.openNote(2L))
        val firstWorkspaceId = viewModel.state.value.workspaceId
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(3L))
        val secondWorkspaceId = viewModel.state.value.workspaceId

        viewModel.closeWorkspaceAfterViewportFlush()
        awaitMain { secondWorkspaceId !in viewModel.managerState.value.workspaces }

        assertEquals(firstWorkspaceId, viewModel.managerState.value.activeWorkspaceId)
        assertTrue(viewModel.state.value.tabs.isNotEmpty())
    }

    @Test
    fun deletingOpenWorkspaceRemovesRuntimeAndCatalogRow() = runBlocking {
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(1L))
        assertEquals(OpenNoteResult.Opened, viewModel.openNote(2L))
        val workspaceId = viewModel.state.value.workspaceId
        awaitMain { database.workspaceDao().getWorkspacesSnapshot().any { it.workspaceId == workspaceId.value } }

        viewModel.deleteWorkspace(workspaceId)
        awaitMain {
            workspaceId !in viewModel.managerState.value.workspaces &&
                database.workspaceDao().getWorkspacesSnapshot().none { it.workspaceId == workspaceId.value }
        }

        assertTrue(viewModel.state.value.tabs.isEmpty())
    }

    @Test
    fun deletingClosedCatalogWorkspaceRemovesCatalogRow() = runBlocking {
        insertNotes(1L, 2L)
        val persisted = workspaceWithNotes(1L, 2L)
        repository.save(persisted)
        awaitMain { viewModel.catalogWorkspaces.value.any { it.workspaceId == persisted.workspaceId } }

        viewModel.deleteWorkspace(persisted.workspaceId)
        awaitMain {
            database.workspaceDao().getWorkspacesSnapshot().none { it.workspaceId == persisted.workspaceId.value } &&
                viewModel.catalogWorkspaces.value.none { it.workspaceId == persisted.workspaceId }
        }

        assertTrue(viewModel.managerState.value.workspaces.isEmpty())
    }

    @Test fun aRenamedNoteShowsItsNewNameOnItsTabAndAFailedRenameIsReported() = runBlocking {
        viewModel.openNote(1L)
        viewModel.openNote(2L)
        fun titles() = viewModel.state.value.tabs.values.associate { it.noteId to it.title }
        assertEquals("Note 1", titles()[1L])

        viewModel.rename(1L, "Optics")
        awaitMain { titles()[1L] == "Optics" }
        assertEquals("Note 2", titles()[2L])

        val event = async(kotlinx.coroutines.Dispatchers.Unconfined) { viewModel.events.first() }
        viewModel.rename(1L, "fails")
        awaitMain { event.isCompleted }
        assertEquals(WorkspaceEvent.RenameFailed, event.await())
        assertEquals("Optics", titles()[1L])
    }

    @Test fun newOpenStandaloneAndSplitRejectTrashAndMissingNotesWithoutChangingWorkspace() = runBlocking {
        val note = requireNotNull(database.noteDao().getNoteById(1))
        database.noteDao().updateNote(note.copy(deletedAt = 100))
        val before = viewModel.managerState.value
        assertEquals(OpenNoteResult.Unavailable, viewModel.openStandaloneNote(1))
        assertEquals(OpenNoteResult.Unavailable, viewModel.openNote(1))
        assertEquals(OpenNoteResult.Unavailable, viewModel.openStandaloneNote(9999))
        assertEquals(before, viewModel.managerState.value)
        assertEquals(OpenNoteResult.Opened, viewModel.openStandaloneNote(2))
        val active = viewModel.state.value
        assertEquals(null, viewModel.splitPaneWithNote(ROOT_PANE_ID, SplitDirection.Right, 1))
        assertEquals(active, viewModel.state.value)
    }

    @Test fun restoredTrashTabsStayPresentAndRefreshAfterRestoreButPermanentRemovalClosesOnlyMissingTab() = runBlocking {
        val note = requireNotNull(database.noteDao().getNoteById(1))
        database.noteDao().updateNote(note.copy(deletedAt = 100))
        val persisted = workspaceWithNotes(1, 2)
        repository.save(persisted)
        awaitMain { viewModel.catalogWorkspaces.value.any { it.workspaceId == persisted.workspaceId } }
        viewModel.activateWorkspace(persisted.workspaceId)
        val tab = viewModel.state.value.tabs.values.first { it.noteId == 1L }
        assertEquals(WorkspaceTabAvailability.InTrash, tab.availability)
        assertEquals(OpenNoteResult.Unavailable, viewModel.openNote(1))
        assertTrue(tab.tabId in viewModel.state.value.tabs)
        database.noteDao().updateNote(note)
        awaitMain { viewModel.state.value.tabs[tab.tabId]?.availability == WorkspaceTabAvailability.Available }
        assertEquals(2, viewModel.state.value.tabs.size)
        database.noteDao().deleteNote(note)
        awaitMain { tab.tabId !in viewModel.state.value.tabs }
        assertEquals(listOf(2L), viewModel.state.value.tabs.values.map { it.noteId })
    }

    @Test fun newOpenRejectsAnActiveNoteUnderDeletedFolderUntilItIsExtracted() = runBlocking {
        val folderId = database.noteDao().insertFolder(com.lavacrafter.notes.data.FolderEntity(name = "Trash", deletedAt = 100))
        val note = requireNotNull(database.noteDao().getNoteById(1))
        database.noteDao().updateNote(note.copy(folderId = folderId))
        assertEquals(OpenNoteResult.Unavailable, viewModel.openNote(1))
        database.noteDao().updateNote(note.copy(folderId = null))
        assertEquals(OpenNoteResult.Opened, viewModel.openNote(1))
    }

    @Test fun suspendedSidebarOpenCannotOpenIntoAnotherWorkspaceAfterFocusSwitch() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val dao = object : com.lavacrafter.notes.data.NoteDao by database.noteDao() {
            // Opening looks the note up by its identity first; hold note 2 there.
            override suspend fun getNoteUuid(id: Long): String? {
                if (id == 2L) { entered.complete(Unit); release.await() }
                return database.noteDao().getNoteUuid(id)
            }
        }
        val context = RuntimeEnvironment.getApplication()
        val guarded = WorkspaceViewModel(dao, AppPreferences(context), repository,
            com.lavacrafter.notes.data.MathPageStateStore(
                com.lavacrafter.notes.data.NoteContentRepository(context, com.lavacrafter.notes.manager.StrokeManager()), repository))
        val store = androidx.lifecycle.ViewModelStore().also { it.put("guarded", guarded) }
        try {
            assertEquals(OpenNoteResult.Opened, guarded.openStandaloneNote(1))
            val pending = async { guarded.openNote(2) }
            entered.await()
            assertEquals(OpenNoteResult.Opened, guarded.openStandaloneNote(3))
            val switched = guarded.state.value
            release.complete(Unit)
            assertEquals(OpenNoteResult.Unavailable, pending.await())
            assertEquals(switched, guarded.state.value)
            assertEquals(listOf(3L), guarded.state.value.tabs.values.map { it.noteId })
        } finally { release.complete(Unit); store.clear() }
    }

    @Test fun onlyAnInterruptionLeavesOpenWorkspacesMarked() = runBlocking {
        suspend fun marked() = database.workspaceDao().getWorkspacesSnapshot().filter { it.foregroundDirty }.map { it.workspaceId }.toSet()
        viewModel.onForeground()
        viewModel.openNote(1L)
        viewModel.openNote(2L)
        val first = viewModel.state.value.workspaceId.value
        viewModel.openStandaloneNote(3L)
        viewModel.openNote(4L)
        val second = viewModel.state.value.workspaceId.value
        awaitMain { marked() == setOf(first, second) }

        viewModel.flushForBackground()
        awaitMain { marked().isEmpty() }
        settleMain()
        assertEquals(emptySet<String>(), marked())

        viewModel.onForeground()
        awaitMain { marked() == setOf(first, second) }

        // Away again before the save of a switch is done, which must not put the mark back.
        viewModel.activateWorkspace(WorkspaceId(first))
        viewModel.flushForBackground()
        awaitMain { marked().isEmpty() }
        settleMain()
        assertEquals(emptySet<String>(), marked())
    }

    @Test fun interruptedWorkspacesOpenAgainBesideWhatIsOpenAndAreAskedForOnce() = runBlocking {
        val last = workspaceWithNotes(1L, 2L)
        val earlier = workspaceWithNotes(3L, 4L)
        suspend fun interrupted(): WorkspaceViewModel {
            database.workspaceDao().upsertWorkspace(workspaceEntity(last, foregroundDirty = true, updatedAtUtcMillis = 30L))
            database.workspaceDao().upsertWorkspace(workspaceEntity(earlier, foregroundDirty = true, updatedAtUtcMillis = 20L))
            return createViewModel().also { model -> awaitMain { model.interruptedWorkspaces.value.size == 2 } }
        }

        val ignored = interrupted()
        ignored.resolveInterrupted(reopen = false)
        assertTrue("not asked again", ignored.interruptedWorkspaces.value.isEmpty())
        awaitMain { repository.dirtyWorkspaces().isEmpty() }
        assertTrue(ignored.managerState.value.workspaces.isEmpty())
        assertFalse(ignored.reopened.value)

        val reopened = interrupted()
        reopened.openStandaloneNote(5L)
        val own = reopened.state.value.workspaceId
        reopened.resolveInterrupted(reopen = true)
        awaitMain { reopened.reopened.value }
        assertEquals(setOf(own, last.workspaceId, earlier.workspaceId), reopened.managerState.value.workspaces.keys)
        assertEquals(last.workspaceId, reopened.state.value.workspaceId)
        assertEquals(2, reopened.state.value.tabs.size)
        assertEquals(5, reopened.managerState.value.globalTabCount)
        reopened.reopenedShown()
        assertFalse(reopened.reopened.value)

        // Only what fits under the limit of tabs.
        val full = interrupted()
        full.openStandaloneNote(5L)
        full.openStandaloneNote(6L)
        full.resolveInterrupted(reopen = true)
        awaitMain { full.reopened.value }
        assertTrue(earlier.workspaceId !in full.managerState.value.workspaces)
        assertEquals(4, full.managerState.value.globalTabCount)
        assertTrue(earlier.workspaceId !in repository.dirtyWorkspaces().map { it.workspaceId })
    }

    @Test fun aSecondWindowDoesNotTakeWhatTheFirstHasOnTheScreenForInterrupted() = runBlocking {
        suspend fun marked() = database.workspaceDao().getDirtyWorkspaces().map { WorkspaceId(it.workspaceId) }.toSet()
        val interrupted = workspaceWithNotes(3L, 4L)
        val reopenedByFirst = workspaceWithNotes(5L, 6L)
        viewModel.onForeground()
        viewModel.openNote(1L)
        viewModel.openNote(2L)
        val onScreen = viewModel.state.value.workspaceId
        awaitMain { marked() == setOf(onScreen) }
        listOf(interrupted, reopenedByFirst).forEach { database.workspaceDao().upsertWorkspace(workspaceEntity(it, foregroundDirty = true, updatedAtUtcMillis = 20L)) }

        val second = createViewModel()
        awaitMain { second.interruptedWorkspaces.value.isNotEmpty() }
        assertEquals(setOf(interrupted.workspaceId, reopenedByFirst.workspaceId), second.interruptedWorkspaces.value.map { it.workspaceId }.toSet())

        // Opened in the first window while the second still asks.
        repository.markForegroundDirty(listOf(reopenedByFirst.workspaceId), true)
        second.resolveInterrupted(reopen = true)
        awaitMain { second.reopened.value }
        assertEquals(setOf(interrupted.workspaceId), second.managerState.value.workspaces.keys)
        assertTrue(marked().containsAll(listOf(onScreen, reopenedByFirst.workspaceId)))
    }

    @Test fun interruptedWorkspacesOpenAsTheyAreNowAndDeletedOnesDoNot() = runBlocking {
        val renamed = workspaceWithNotes(1L, 2L)
        val deleted = workspaceWithNotes(3L, 4L)
        database.workspaceDao().upsertWorkspace(workspaceEntity(renamed, foregroundDirty = true, updatedAtUtcMillis = 20L))
        database.workspaceDao().upsertWorkspace(workspaceEntity(deleted, foregroundDirty = true, updatedAtUtcMillis = 30L))
        val model = createViewModel()
        awaitMain { model.interruptedWorkspaces.value.size == 2 && model.catalogWorkspaces.value.size == 2 }
        model.renameWorkspace(renamed.workspaceId, "Physics")
        model.deleteWorkspace(deleted.workspaceId)
        // At once: what is asked for may not be written yet.
        model.resolveInterrupted(reopen = true)
        awaitMain { model.reopened.value }
        assertEquals(setOf(renamed.workspaceId), model.managerState.value.workspaces.keys)
        assertEquals("Physics", model.state.value.metadata.name)
    }

    @Test fun closingTheAppFromTheWorkspaceLeavesNoMark() = runBlocking {
        suspend fun marked() = database.workspaceDao().getWorkspacesSnapshot().filter { it.foregroundDirty }.map { it.workspaceId }
        val store = androidx.lifecycle.ViewModelStore().also { it.put("workspace", viewModel) }
        viewModel.onForeground()
        viewModel.openNote(1L)
        viewModel.openNote(2L)
        awaitMain { marked().size == 1 }

        viewModel.flushForBackground()
        store.clear()
        awaitMain { marked().isEmpty() }
    }

    @Test fun closingTheAppRightAfterASwitchSavesTheWorkspaceThatWasLeft() = runBlocking {
        val store = androidx.lifecycle.ViewModelStore().also { it.put("workspace", viewModel) }
        viewModel.onForeground()
        viewModel.openNote(1L)
        viewModel.openNote(2L)
        val left = viewModel.state.value.workspaceId
        viewModel.openStandaloneNote(3L)
        val other = viewModel.state.value.workspaceId
        awaitMain { repository.workspaceExists(left) }
        viewModel.activateWorkspace(left)
        viewModel.openNote(4L)

        viewModel.activateWorkspace(other)
        viewModel.flushForBackground()
        store.clear()
        awaitMain { database.workspaceDao().getWorkspacesSnapshot().none { it.foregroundDirty } }
        assertEquals(setOf(1L, 2L, 4L), requireNotNull(repository.load(left)).tabs.values.map { it.noteId }.toSet())
    }

    @Test fun leavingTheAppSavesTheWorkspaceInViewBeforeTheOthersAndAsTheLastUsed() = runBlocking {
        val saves = java.util.concurrent.CopyOnWriteArrayList<String>()
        val recording = object : WorkspaceDao by database.workspaceDao() {
            override suspend fun upsertWorkspace(workspace: WorkspaceEntity) {
                database.workspaceDao().upsertWorkspace(workspace)
                saves += workspace.workspaceId
            }
        }
        var now = 1_000L
        repository = WorkspaceRepository(recording) { ++now }
        viewModel = createViewModel()
        viewModel.openNote(1L)
        viewModel.openNote(2L)
        val left = viewModel.state.value.workspaceId
        viewModel.openStandaloneNote(3L)
        viewModel.openNote(4L)
        val inView = viewModel.state.value.workspaceId
        awaitMain { setOf(left.value, inView.value) == saves.toSet() }
        settleMain()
        viewModel.activateWorkspace(left)
        viewModel.openNote(5L)
        viewModel.activateWorkspace(inView)
        saves.clear()

        viewModel.flushForBackground()
        awaitMain { left.value in saves && saves.last() == inView.value }
        settleMain()
        assertEquals(listOf(inView.value, left.value, inView.value), saves)
        assertEquals(3, requireNotNull(repository.load(left)).tabs.size)
    }

    @Test fun aWorkspaceThatIsClosedIsNotMarkedByANoteOpenedMeanwhile() = runBlocking {
        viewModel.onForeground()
        viewModel.openNote(1L)
        viewModel.openNote(2L)
        val closed = viewModel.state.value.workspaceId
        awaitMain { repository.workspaceExists(closed) }
        viewModel.closeAllWorkspacesAfterViewportFlush()
        viewModel.openStandaloneNote(3L)
        viewModel.onForeground()
        awaitMain { closed !in viewModel.managerState.value.workspaces }
        settleMain()
        assertFalse(database.workspaceDao().getWorkspacesSnapshot().single { it.workspaceId == closed.value }.foregroundDirty)
    }

    private fun workspaceWithNotes(vararg noteIds: Long): WorkspaceState {
        val controller = WorkspaceController(WorkspaceState())
        noteIds.forEach { noteId ->
            assertEquals(OpenNoteResult.Opened, controller.createNewTab(noteId))
        }
        return controller.state
    }

    private fun workspaceEntity(
        state: WorkspaceState,
        isPinned: Boolean = state.metadata.isPinned,
        foregroundDirty: Boolean = false,
        updatedAtUtcMillis: Long,
    ): WorkspaceEntity {
        val snapshotState = state.copy(metadata = state.metadata.copy(isPinned = isPinned))
        return WorkspaceEntity(
            workspaceId = state.workspaceId.value,
            name = snapshotState.metadata.name,
            isPinned = isPinned,
            createdAtUtcMillis = snapshotState.metadata.createdAtUtcMillis,
            updatedAtUtcMillis = updatedAtUtcMillis,
            lastActivatedAtUtcMillis = snapshotState.metadata.lastActivatedAtUtcMillis,
            orderKey = state.workspaceOrderKey,
            snapshotBlob = WorkspaceSnapshotCodec.encode(snapshotState),
            foregroundDirty = foregroundDirty,
        )
    }

    private suspend fun insertNotes(vararg noteIds: Long) {
        noteIds.forEach { noteId ->
            // setUp already inserts some of them; inserts no longer replace an existing row.
            if (database.noteDao().getNoteById(noteId) != null) return@forEach
            database.noteDao().insertNote(NoteEntity(id = noteId, title = "Note $noteId", folderId = null))
        }
    }

    private suspend fun decodeOnlyWorkspace(): WorkspaceState {
        val entity = database.workspaceDao().getWorkspacesSnapshot().single()
        return requireNotNull(WorkspaceSnapshotCodec.decode(entity.snapshotBlob))
    }

    private suspend fun settleMain() {
        repeat(4) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(100L)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private suspend fun awaitMain(condition: suspend () -> Boolean) {
        withTimeout(5_000L) {
            while (!condition()) {
                shadowOf(Looper.getMainLooper()).idleFor(50L, TimeUnit.MILLISECONDS)
                delay(1L)
            }
        }
    }

    private suspend fun awaitMain(signal: CompletableDeferred<Unit>) {
        awaitMain { signal.isCompleted }
    }

    private class BlockingWorkspaceDao(
        private val delegate: WorkspaceDao,
    ) : WorkspaceDao by delegate {
        val writeStarted = CompletableDeferred<Unit>()
        val releaseWrite = CompletableDeferred<Unit>()
        val readStarted = CompletableDeferred<Unit>()
        val releaseRead = CompletableDeferred<Unit>()
        private var shouldBlockNextNoteSessionWrite = false
        private var shouldBlockNextNoteSessionRead = false

        fun blockNextNoteSessionWrite() {
            shouldBlockNextNoteSessionWrite = true
        }

        fun blockNextNoteSessionRead() {
            shouldBlockNextNoteSessionRead = true
        }

        override suspend fun getNoteLastSession(noteId: Long): NoteLastSessionEntity? {
            val entity = delegate.getNoteLastSession(noteId)
            if (shouldBlockNextNoteSessionRead) {
                shouldBlockNextNoteSessionRead = false
                readStarted.complete(Unit)
                releaseRead.await()
            }
            return entity
        }

        override suspend fun upsertNoteLastSession(entity: NoteLastSessionEntity) {
            if (shouldBlockNextNoteSessionWrite) {
                shouldBlockNextNoteSessionWrite = false
                writeStarted.complete(Unit)
                releaseWrite.await()
            }
            delegate.upsertNoteLastSession(entity)
        }
    }
}
