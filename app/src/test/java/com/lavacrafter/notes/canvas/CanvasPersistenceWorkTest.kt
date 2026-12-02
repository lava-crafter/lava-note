// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasPersistenceWorkTest {
    @Test
    fun registersBeforeImmediateWorkRunsAndDropsCountOnlyOnCompletion() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val work = WorkCounter()
        try {
            val job = scope.launchCanvasPersistenceWork(work::observe) {
                assertEquals(1, work.pending.get())
            }
            assertTrue(job.isCompleted)
            assertEquals(1, work.observed.get())
            assertEquals(0, work.pending.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun countsQueuedWorkBeforeItCreatesAnyJournalJob() {
        val dispatcher = QueuedDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val work = WorkCounter()
        var ran = false
        try {
            val job = scope.launchCanvasPersistenceWork(work::observe) { ran = true }
            assertFalse(ran)
            assertEquals(1, work.pending.get())
            dispatcher.runAll()
            assertTrue(ran)
            assertTrue(job.isCompleted)
            assertEquals(0, work.pending.get())
        } finally {
            scope.cancel()
            dispatcher.runAll()
        }
    }

    @Test
    fun viewportSuspensionAndJournalSuspensionRemainOneContinuousCloseBarrier() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val work = WorkCounter()
        val viewport = CompletableDeferred<Unit>()
        val journal = CompletableDeferred<Unit>()
        var journalStarted = false
        try {
            val job = scope.launchCanvasPersistenceWork(work::observe) {
                viewport.await()
                journalStarted = true
                journal.await()
            }
            assertFalse(journalStarted)
            assertEquals(1, work.pending.get())
            viewport.complete(Unit)
            assertTrue(journalStarted)
            assertFalse(job.isCompleted)
            assertEquals(1, work.pending.get())
            journal.complete(Unit)
            job.join()
            assertEquals(0, work.pending.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun uiDisposalDoesNotCancelAcceptedPersistenceOrPreviewWork() = runBlocking {
        val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val work = WorkCounter()
        val allowPreview = CompletableDeferred<Unit>()
        var previewPublished = false
        try {
            val job = persistenceScope.launchCanvasPersistenceWork(work::observe) {
                allowPreview.await()
                previewPublished = true
            }
            uiScope.cancel()
            assertFalse(job.isCompleted)
            assertEquals(1, work.pending.get())
            allowPreview.complete(Unit)
            job.join()
            assertTrue(previewPublished)
            assertEquals(0, work.pending.get())
        } finally {
            uiScope.cancel()
            persistenceScope.cancel()
        }
    }

    @Test
    fun documentDemandRemovalIsStillCountedAfterJournalCompletes() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val work = WorkCounter()
        val removeDemand = CompletableDeferred<Unit>()
        var journalComplete = false
        try {
            val job = scope.launchCanvasPersistenceWork(work::observe) {
                journalComplete = true
                removeDemand.await()
            }
            assertTrue(journalComplete)
            assertFalse(job.isCompleted)
            assertEquals(1, work.pending.get())
            removeDemand.complete(Unit)
            job.join()
            assertEquals(0, work.pending.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun independentPreviewRemainsCountedAfterItsLaunchingOperationCompletes() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val work = WorkCounter()
        val preview = CompletableDeferred<Unit>()
        lateinit var previewJob: Job
        try {
            val parent = scope.launchCanvasPersistenceWork(work::observe) {
                previewJob = scope.launchCanvasPersistenceWork(work::observe) { preview.await() }
                assertEquals(2, work.pending.get())
            }
            assertTrue(parent.isCompleted)
            assertFalse(previewJob.isCompleted)
            assertEquals(1, work.pending.get())
            preview.complete(Unit)
            previewJob.join()
            assertEquals(0, work.pending.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun parentCancellationAndAlreadyCancelledScopeDoNotLeavePhantomJobs() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val work = WorkCounter()
        val job = scope.launchCanvasPersistenceWork(work::observe) { CompletableDeferred<Unit>().await() }
        assertEquals(1, work.pending.get())
        scope.cancel()
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(0, work.pending.get())
        var ran = false
        val rejected = scope.launchCanvasPersistenceWork(work::observe) { ran = true }
        rejected.join()
        assertTrue(rejected.isCancelled)
        assertFalse(ran)
        assertEquals(2, work.observed.get())
        assertEquals(0, work.pending.get())
    }

    @Test
    fun failureCompletesObservationWithoutHidingTheException() {
        val failure = IllegalStateException("persistence failed")
        var reported: Throwable? = null
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined +
            CoroutineExceptionHandler { _, error -> reported = error })
        val work = WorkCounter()
        try {
            val job = scope.launchCanvasPersistenceWork(work::observe) { throw failure }
            assertTrue(job.isCancelled)
            assertTrue(reported === failure)
            assertEquals(0, work.pending.get())
        } finally {
            scope.cancel()
        }
    }

    private class WorkCounter {
        val pending = AtomicInteger()
        val observed = AtomicInteger()
        fun observe(job: Job) {
            observed.incrementAndGet()
            pending.incrementAndGet()
            job.invokeOnCompletion { pending.decrementAndGet() }
        }
    }

    private class QueuedDispatcher : CoroutineDispatcher() {
        private val tasks = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { tasks.addLast(block) }
        fun runAll() {
            while (tasks.isNotEmpty()) tasks.removeFirst().run()
        }
    }
}
