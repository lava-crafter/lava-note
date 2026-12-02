// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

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

    @Test
    fun retirementCancelsActiveAndQueuedPreviewsWithoutReleasingGenerator() = runBlocking {
        val session = MathWorkspaceEditorSession()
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
    fun retiredPreviewRejectsFutureRequests() = runBlocking {
        val session = MathWorkspaceEditorSession()
        session.retirePreview(); session.retirePreview()
        var previewCalls = 0
        val result = runCatching { session.refreshPreviewLatest {
            previewCalls++; NotePreviewGenerationResult.Empty
        } }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(0, previewCalls)
    }

    @Test
    fun cancelledGeneratorDoesNotStrandWaitersAndLiveOwnerCanRetry() = runBlocking {
        val session = MathWorkspaceEditorSession()
        val result = runCatching { session.refreshPreviewLatest { throw CancellationException("generator cancelled") } }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(NotePreviewGenerationResult.Empty, withTimeout(2_000) {
            session.refreshPreviewLatest { NotePreviewGenerationResult.Empty }
        })
    }

    @Test
    fun retiringPreviewStopsCooperativeSynchronousPageWorkAtNextBatchBoundary() = runBlocking {
        val session = MathWorkspaceEditorSession()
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
