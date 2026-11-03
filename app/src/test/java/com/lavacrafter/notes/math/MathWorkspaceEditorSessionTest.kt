package com.lavacrafter.notes.math

import com.lavacrafter.notes.data.NotePreviewGenerationResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class MathWorkspaceEditorSessionTest {
    @Test
    fun previewRequestsPublishOnlyLatestQueuedGeneration() = runBlocking {
        val session = MathWorkspaceEditorSession()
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
