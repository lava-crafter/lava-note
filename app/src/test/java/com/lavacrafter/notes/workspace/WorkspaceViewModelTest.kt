package com.lavacrafter.notes.workspace

import android.os.Looper
import androidx.room.Room
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.NoteLastSessionEntity
import com.lavacrafter.notes.data.WorkspaceDao
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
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
    private lateinit var viewModel: WorkspaceViewModel

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        blockingDao = BlockingWorkspaceDao(database.workspaceDao())
        viewModel = WorkspaceViewModel(
            noteDao = database.noteDao(),
            appPreferences = AppPreferences(context),
            workspaceRepository = WorkspaceRepository(blockingDao),
        )
    }

    @After
    fun tearDown() {
        database.close()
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

    private suspend fun awaitMain(condition: () -> Boolean) {
        withTimeout(5_000L) {
            while (!condition()) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(1L)
            }
        }
    }

    private suspend fun awaitMain(signal: CompletableDeferred<Unit>) {
        awaitMain(signal::isCompleted)
    }

    private class BlockingWorkspaceDao(
        private val delegate: WorkspaceDao,
    ) : WorkspaceDao by delegate {
        val writeStarted = CompletableDeferred<Unit>()
        val releaseWrite = CompletableDeferred<Unit>()

        override suspend fun upsertNoteLastSession(entity: NoteLastSessionEntity) {
            writeStarted.complete(Unit)
            releaseWrite.await()
            delegate.upsertNoteLastSession(entity)
        }
    }
}
