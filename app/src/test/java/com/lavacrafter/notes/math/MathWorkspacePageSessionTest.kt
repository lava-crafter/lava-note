package com.lavacrafter.notes.math

import com.lavacrafter.notes.data.NotePreviewGenerationResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import com.lavacrafter.notes.data.rebuildCancellablePageRows
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test
    fun retirementCancelsActiveAndQueuedPreviewsWithoutReleasingGenerator() = runBlocking {
        val session = MathWorkspacePageSession()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var queuedCalls = 0
        val first = async { runCatching { session.refreshPreviewLatest {
            started.complete(Unit); release.await(); NotePreviewGenerationResult.Empty
        } } }
        started.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) { runCatching {
            session.refreshPreviewLatest { queuedCalls++; NotePreviewGenerationResult.Empty }
        } }
        session.retirePreview()
        try {
            assertTrue(withTimeout(2_000) { first.await() }.exceptionOrNull() is CancellationException)
            assertTrue(withTimeout(2_000) { second.await() }.exceptionOrNull() is CancellationException)
            assertEquals(0, queuedCalls)
            assertTrue(currentCoroutineContext().isActive)
        } finally { release.complete(Unit) }
    }

    @Test
    fun retirementLeavesStartedAndQueuedContentWritesDurable() = runBlocking {
        val session = MathWorkspacePageSession()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val writes = mutableListOf<Long>()
        val first = async { session.persistLatest(listOf(MathWidget(id = 1))) {
            entered.complete(Unit); release.await(); writes += it.single().id
        } }
        entered.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            session.persistLatest(listOf(MathWidget(id = 2))) { writes += it.single().id }
        }
        session.retirePreview()
        release.complete(Unit)
        withTimeout(2_000) { first.await(); second.await() }
        assertEquals(listOf(1L, 2L), writes)
    }

    @Test
    fun retiredPreviewRejectsFutureRequestsButAcceptsDurableContent() = runBlocking {
        val session = MathWorkspacePageSession()
        session.retirePreview(); session.retirePreview()
        var previewCalls = 0
        val result = runCatching { session.refreshPreviewLatest {
            previewCalls++; NotePreviewGenerationResult.Empty
        } }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(0, previewCalls)
        var saved = false
        session.persistLatest(emptyList()) { saved = true }
        assertTrue(saved)
    }

    @Test
    fun cancelledGeneratorDoesNotStrandWaitersAndLiveOwnerCanRetry() = runBlocking {
        val session = MathWorkspacePageSession()
        val result = runCatching { session.refreshPreviewLatest { throw CancellationException("generator cancelled") } }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(NotePreviewGenerationResult.Empty, withTimeout(2_000) {
            session.refreshPreviewLatest { NotePreviewGenerationResult.Empty }
        })
    }

    @Test
    fun retiringPreviewStopsCooperativeSynchronousPageWorkAtNextBatchBoundary() = runBlocking {
        val session = MathWorkspacePageSession()
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val rows = AtomicInteger()
        val preview = async(Dispatchers.Default) { runCatching { session.refreshPreviewLatest {
            val context = currentCoroutineContext()
            rebuildCancellablePageRows((1..5000).toList(), mutableListOf<Int>(), { context.ensureActive() }) { row ->
                if (rows.incrementAndGet() == 17) {
                    entered.countDown()
                    check(resume.await(2, TimeUnit.SECONDS))
                }
                row
            }
            NotePreviewGenerationResult.Empty
        } } }
        try {
            assertTrue(withContext(Dispatchers.IO) { entered.await(2, TimeUnit.SECONDS) })
            session.retirePreview()
        } finally { resume.countDown() }
        assertTrue(withTimeout(2_000) { preview.await() }.exceptionOrNull() is CancellationException)
        assertTrue(rows.get() in 17..32)
    }
}
