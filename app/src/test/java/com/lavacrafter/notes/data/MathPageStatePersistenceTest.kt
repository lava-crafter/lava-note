package com.lavacrafter.notes.data

import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.MathPageStateSnapshot
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.workspace.MathPageViewportSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
    private lateinit var page: MathWorkspacePageData
    private val noteId = 9871240L

    @Before
    fun setUp() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        NoteContentFileStore(context).deleteNoteFiles(noteId)
        repository = NoteContentRepository(context, StrokeManager())
        page = repository.ensureDefaultMathWorkspacePage(noteId)
    }

    @After
    fun tearDown() { NoteContentFileStore(RuntimeEnvironment.getApplication()).deleteNoteFiles(noteId) }

    private fun snapshot(value: Long) = MathPageStateSnapshot.capture(
        listOf(MathWidget(id = value)),
        MathPageViewportSnapshot(page.workspacePageId, 64f, value.toDouble(), 0.0, 800f, 600f),
    )

    @Test
    fun delayedOldRequestAndDuplicateCannotOverwriteLatestState() = runBlocking {
        val old = snapshot(1)
        val latest = snapshot(2)
        val viewports = mutableListOf<Double>()
        val saver: suspend (MathPageViewportSnapshot) -> Unit = { viewports += it.centerX }
        repository.saveMathPageState(noteId, page.workspaceId, page.workspacePageId, latest, saver)
        repository.saveMathPageState(noteId, page.workspaceId, page.workspacePageId, old, saver)
        repository.saveMathPageState(noteId, page.workspaceId, page.workspacePageId, snapshot(2), saver)
        assertEquals(listOf(2.0), viewports)
        assertEquals(listOf(2L), repository.loadMathWorkspaceWidgets(noteId, page.workspaceId, page.workspacePageId).map { it.id })
    }

    @Test
    fun startedSaveFinishesInOrderAndCancelledQueuedSaveNeverWrites() = runBlocking {
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val viewports = mutableListOf<Double>()
        val saver: suspend (MathPageViewportSnapshot) -> Unit = {
            viewports += it.centerX
            if (it.centerX == 1.0) {
                firstStarted.complete(Unit)
                releaseFirst.await()
            }
        }
        val firstState = snapshot(1)
        val first = async(Dispatchers.Default) {
            repository.saveMathPageState(noteId, page.workspaceId, page.workspacePageId, firstState, saver)
        }
        firstStarted.await()
        val cancelledState = snapshot(2)
        val cancelled = async(start = CoroutineStart.UNDISPATCHED) {
            repository.saveMathPageState(noteId, page.workspaceId, page.workspacePageId, cancelledState, saver)
        }
        cancelled.cancelAndJoin()
        first.cancel()
        val latestState = snapshot(3)
        val latest = async(start = CoroutineStart.UNDISPATCHED) {
            repository.saveMathPageState(noteId, page.workspaceId, page.workspacePageId, latestState, saver)
        }
        releaseFirst.complete(Unit)
        first.join()
        latest.await()
        assertEquals(listOf(1.0, 3.0), viewports)
        assertEquals(listOf(3L), repository.loadMathWorkspaceWidgets(noteId, page.workspaceId, page.workspacePageId).map { it.id })
    }
}
