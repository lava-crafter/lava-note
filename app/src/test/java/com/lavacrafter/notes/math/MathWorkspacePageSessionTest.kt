package com.lavacrafter.notes.math

import com.lavacrafter.notes.data.NotePreviewGenerationResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class MathWorkspacePageSessionTest {
    @Test
    fun persistLatestSerializesStartedWriteAndReplacesQueuedSnapshot() = runBlocking {
        val session = MathWorkspacePageSession()
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val writes = mutableListOf<List<Long>>()
        val saver: suspend (List<MathWidget>) -> Unit = { snapshot ->
            synchronized(writes) { writes += snapshot.map(MathWidget::id) }
            if (snapshot.single().id == 1L) {
                firstStarted.complete(Unit)
                releaseFirst.await()
            }
        }

        val first = async(Dispatchers.Default) { session.persistLatest(listOf(MathWidget(id = 1L)), saver) }
        firstStarted.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            session.persistLatest(listOf(MathWidget(id = 2L)), saver)
        }
        val third = async(start = CoroutineStart.UNDISPATCHED) {
            session.persistLatest(listOf(MathWidget(id = 3L)), saver)
        }
        releaseFirst.complete(Unit)

        first.await()
        second.await()
        third.await()
        assertEquals(listOf(listOf(1L), listOf(3L)), writes)
    }

    @Test
    fun previewRequestsPublishOnlyLatestQueuedGeneration() = runBlocking {
        val session = MathWorkspacePageSession()
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val calls = mutableListOf<Int>()

        val first = async(Dispatchers.Default) {
            session.refreshPreviewLatest {
                calls += 1
                firstStarted.complete(Unit)
                releaseFirst.await()
                NotePreviewGenerationResult.Empty
            }
        }
        firstStarted.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            session.refreshPreviewLatest {
                calls += 2
                NotePreviewGenerationResult.Empty
            }
        }
        val third = async(start = CoroutineStart.UNDISPATCHED) {
            session.refreshPreviewLatest {
                calls += 3
                NotePreviewGenerationResult.Empty
            }
        }
        releaseFirst.complete(Unit)

        first.await()
        second.await()
        third.await()
        assertEquals(listOf(1, 3), calls)
    }
}
