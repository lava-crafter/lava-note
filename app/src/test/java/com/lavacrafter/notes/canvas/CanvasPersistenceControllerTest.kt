// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import android.graphics.Color
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.data.BranchNoteMutation
import androidx.ink.authoring.InProgressStrokeId
import com.lavacrafter.notes.canvas.input.AndroidxInkCompletionTracker
import com.lavacrafter.notes.data.DocumentPageSnapshot
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.NoteLoadResult
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.ToolType
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasPersistenceControllerTest {
    @Test
    fun retirementCannotBeUndoneByAnAppendCallbackRegistrationAlreadyInProgress() {
        assertRetirementDisarmsConcurrentPost(expectedAppendCount = 1) { controller, _ ->
            controller.persistStrokeAdded("main", testStroke(1))
        }
    }

    @Test
    fun retirementCannotBeUndoneByAnAutoCompactRegistrationAlreadyInProgress() {
        assertRetirementDisarmsConcurrentPost { controller, _ -> controller.setPendingOperationCount(200) }
    }

    @Test
    fun retirementCannotBeUndoneByAnAutoCompactCallbackReschedulingItself() {
        assertRetirementDisarmsConcurrentPost(
            setup = { controller ->
                controller.onRealtimeInputStarted()
                controller.setPendingOperationCount(200)
            },
        ) { _, dispatcher -> dispatcher.advanceBy(1_000) }
    }

    @Test
    fun concurrentRetirementPublishesExactlyOneJobBeforeReleasingSchedulingLock() {
        val dispatcher = FakePersistenceCallbackDispatcher()
        val controller = controller(contentRepository = RecordingDocumentSource(), callbackDispatcher = dispatcher)
        val gate = CallbackGate()
        dispatcher.nextRemoveGate.set(gate)
        val first = FutureTask { controller.retire() }
        val firstThread = Thread(first).apply { start() }
        assertTrue(gate.entered.await(2, TimeUnit.SECONDS))
        val second = FutureTask { controller.retire() }
        val secondThread = Thread(second).apply { start() }
        try {
            awaitBlockedOrFinished(secondThread)
        } finally {
            gate.release.countDown()
        }
        val firstJob = first.get(2, TimeUnit.SECONDS)
        val secondJob = second.get(2, TimeUnit.SECONDS)
        runBlocking { firstJob.join(); secondJob.join() }
        firstThread.join(2_000)
        secondThread.join(2_000)
        assertTrue(firstJob === secondJob)
    }

    private fun assertRetirementDisarmsConcurrentPost(
        setup: (CanvasPersistenceController) -> Unit = {},
        expectedAppendCount: Int = 0,
        action: (CanvasPersistenceController, FakePersistenceCallbackDispatcher) -> Unit,
    ) {
        val dispatcher = FakePersistenceCallbackDispatcher()
        val repository = RecordingDocumentSource()
        val controller = controller(contentRepository = repository, callbackDispatcher = dispatcher)
        setup(controller)
        val gate = CallbackGate()
        dispatcher.nextPostGate.set(gate)
        val posting = FutureTask { action(controller, dispatcher) }
        val postingThread = Thread(posting).apply { start() }
        assertTrue(gate.entered.await(2, TimeUnit.SECONDS))
        val retiring = FutureTask { controller.retire() }
        val retiringThread = Thread(retiring).apply { start() }
        try {
            // New code blocks retirement behind registration; old code finishes its
            // removal first. Either interleaving is reached without sleep, then released.
            awaitBlockedOrFinished(retiringThread)
        } finally {
            gate.release.countDown()
        }
        posting.get(2, TimeUnit.SECONDS)
        runBlocking { retiring.get(2, TimeUnit.SECONDS).join(); controller.flush().join() }
        postingThread.join(2_000)
        retiringThread.join(2_000)
        assertEquals(0, dispatcher.pendingCallbackCount())
        assertTrue(repository.compactCalls.isEmpty())
        assertEquals(expectedAppendCount, repository.appendMutationCalls.sumOf { it.size })
    }

    private fun awaitBlockedOrFinished(thread: Thread) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (thread.isAlive && thread.state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
            Thread.yield()
        }
        assertTrue("thread must reach the gated monitor or finish", !thread.isAlive || thread.state == Thread.State.BLOCKED)
    }

    private class CallbackGate {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)

        fun awaitRelease() {
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS)) { "callback gate was not released" }
        }
    }

    @Test
    fun retirementFlushesJournalAndDisarmsDelayedCompactionWithoutStartingNewWork() = runBlocking {
        val dispatcher = FakePersistenceCallbackDispatcher()
        val repository = RecordingDocumentSource()
        val controller = controller(contentRepository = repository, callbackDispatcher = dispatcher)
        controller.persistStrokeAdded("main", testStroke(1))
        controller.persistStrokeAdded("main", testStroke(2))
        controller.setPendingOperationCount(200)
        val retirement = controller.retire()
        retirement.join()
        assertTrue(retirement === controller.retire())
        assertEquals(listOf("append:2"), repository.events)
        dispatcher.advanceBy(10_000)
        controller.flush().join()
        assertEquals(0, repository.compactCalls.size)
        // A late accepted completion is still durably appended, never dropped or timed.
        controller.persistStrokeAdded("main", testStroke(3))
        controller.flush().join()
        assertEquals(listOf("append:2", "append:1"), repository.events)
        dispatcher.advanceBy(10_000)
        assertEquals(0, repository.compactCalls.size)
    }

    @Test
    fun retirementCannotCompleteWhileAnExistingNativeCompactionIsBlocked() = runBlocking {
        val repository = RecordingDocumentSource().apply {
            compactStartedBarrier = CompletableDeferred()
            allowCompactToFinishBarrier = CompletableDeferred()
        }
        val controller = controller(contentRepository = repository, callbackDispatcher = FakePersistenceCallbackDispatcher())
        controller.persistStrokeAdded("main", testStroke(1))
        val compact = checkNotNull(controller.compactNow())
        repository.compactStartedBarrier!!.await()
        val retiring = controller.retire()
        assertFalse(retiring.isCompleted)
        repository.allowCompactToFinishBarrier!!.complete(Unit)
        retiring.join()
        assertTrue(compact.isCompleted)
        assertEquals(1, repository.compactCalls.size)
    }

    @Test
    fun previewRefreshInsidePersistenceOperationCannotJoinBehindItsOwnQueue() = runBlocking {
        val repository = RecordingDocumentSource()
        val controller = controller(contentRepository = repository, callbackDispatcher = FakePersistenceCallbackDispatcher())
        kotlinx.coroutines.withTimeout(2_000) {
            controller.persistChanges("page operation") {
                controller.refreshPreviewForCurrentBranch("page operation")
            }.join()
        }
        assertEquals(listOf("main"), repository.refreshPreviewCalls)
    }

    @Test
    fun appendMutationsAreBatchedIntoSingleRepositoryWrite() {
        val dispatcher = FakePersistenceCallbackDispatcher()
        val repository = RecordingDocumentSource()
        val controller = controller(
            contentRepository = repository,
            callbackDispatcher = dispatcher,
        )

        controller.persistStrokeAdded("main", testStroke(1))
        controller.persistStrokeAdded("main", testStroke(2))
        dispatcher.advanceBy(48L)
        runBlocking { controller.flush().join() }

        assertEquals(1, repository.appendMutationCalls.size)
        assertEquals(listOf(1, 2), repository.appendMutationCalls.single().mapNotNull { it.stroke?.id })
    }

    @Test
    fun autoCompactionWaitsUntilRealtimeInputEndsAndIdleDelayPasses() {
        val dispatcher = FakePersistenceCallbackDispatcher()
        val repository = RecordingDocumentSource()
        val controller = controller(
            contentRepository = repository,
            callbackDispatcher = dispatcher,
        )

        controller.onRealtimeInputStarted()
        controller.setPendingOperationCount(200)
        dispatcher.advanceBy(1_000L)
        runBlocking { controller.flush().join() }

        assertEquals(0, repository.compactCalls.size)

        controller.onRealtimeInputEnded()
        dispatcher.advanceBy(999L)
        runBlocking { controller.flush().join() }
        assertEquals(0, repository.compactCalls.size)

        dispatcher.advanceBy(1L)
        runBlocking { controller.flush().join() }

        assertEquals(1, repository.compactCalls.size)
        assertEquals(0, controller.pendingOperationCount.get())
    }

    @Test
    fun journalPastHardBoundCompactsWithoutIdleButNeverDuringAStroke() {
        val dispatcher = FakePersistenceCallbackDispatcher()
        val repository = RecordingDocumentSource()
        val controller = controller(contentRepository = repository, callbackDispatcher = dispatcher)

        controller.setPendingOperationCount(9_998)
        controller.persistStrokeAdded("main", testStroke(1))
        dispatcher.advanceBy(0L)
        runBlocking { controller.flush().join() }
        assertEquals("below the bound the idle rule still applies", 0, repository.compactCalls.size)

        controller.onRealtimeInputStarted()
        controller.persistStrokeAdded("main", testStroke(2))
        dispatcher.advanceBy(0L)
        runBlocking { controller.flush().join() }
        assertEquals(0, repository.compactCalls.size)

        controller.onRealtimeInputEnded()
        dispatcher.advanceBy(0L)
        runBlocking { controller.flush().join() }
        assertEquals(listOf("append:1", "append:1", "compact:0"), repository.events)
        assertEquals(0, controller.pendingOperationCount.get())
    }

    @Test
    fun inheritedJournalPastHardBoundCompactsEvenIfEverySessionClosesWithinIdleDelay() {
        val dispatcher = FakePersistenceCallbackDispatcher()
        val repository = RecordingDocumentSource()
        val starved = controller(contentRepository = repository, callbackDispatcher = dispatcher)
        starved.setPendingOperationCount(9_999)
        dispatcher.advanceBy(999L)
        runBlocking { starved.retire().join() }
        assertEquals(0, repository.compactCalls.size)

        val next = controller(contentRepository = repository, callbackDispatcher = dispatcher)
        next.setPendingOperationCount(10_000)
        dispatcher.advanceBy(0L)
        runBlocking { next.flush().join() }
        assertEquals(1, repository.compactCalls.size)
    }

    @Test
    fun compactNowFlushesBufferedMutationsBeforeSnapshotCompaction() {
        val dispatcher = FakePersistenceCallbackDispatcher()
        val repository = RecordingDocumentSource()
        val controller = controller(
            contentRepository = repository,
            callbackDispatcher = dispatcher,
        )

        controller.persistStrokeAdded("main", testStroke(7))
        runBlocking {
            controller.compactNow()?.join()
            controller.flush().join()
        }

        assertEquals(listOf("append:1", "compact:0"), repository.events)
        assertTrue(repository.appendMutationCalls.single().single().stroke?.id == 7)
    }

    @Test
    fun freshStrokeCompactionPublishesGeneratedPreviewAfterPersistingMutation() {
        val dispatcher = FakePersistenceCallbackDispatcher()
        val generated = NotePreviewGenerationResult.Generated("/notes/1/preview.png")
        val repository = RecordingDocumentSource().apply { compactResult = generated }
        val published = mutableListOf<NotePreviewGenerationResult>()
        val stroke = testStroke(8)
        val controller = controller(
            contentRepository = repository,
            callbackDispatcher = dispatcher,
            onPreviewPathUpdated = published::add,
            snapshotCurrentStrokes = { listOf(stroke) },
        )

        controller.persistStrokeAdded("main", stroke)
        runBlocking { controller.compactNow()?.join() }

        assertEquals(listOf("append:1", "compact:1"), repository.events)
        assertEquals(listOf(generated), published)
    }

    @Test
    fun compactNowSurvivesUiScopeCancellationAndPublishesGeneratedPreview() {
        val uiScope = CoroutineScope(Dispatchers.Unconfined + Job())
        val persistenceScope = CoroutineScope(Dispatchers.Unconfined + Job())
        val compactStarted = CompletableDeferred<Unit>()
        val allowCompactToFinish = CompletableDeferred<Unit>()
        val generated = NotePreviewGenerationResult.Generated("/notes/1/preview.png")
        val published = mutableListOf<NotePreviewGenerationResult>()
        val stroke = testStroke(9)
        val repository = RecordingDocumentSource().apply {
            compactResult = generated
            compactStartedBarrier = compactStarted
            allowCompactToFinishBarrier = allowCompactToFinish
        }
        val controller = CanvasPersistenceController(
            noteId = 1L,
            persistenceScope = persistenceScope,
            contentRepository = repository,
            onPreviewPathUpdated = published::add,
            currentBranchId = { "main" },
            currentActiveStrokeId = { null },
            snapshotCurrentStrokes = { listOf(stroke) },
            callbackDispatcher = FakePersistenceCallbackDispatcher(),
        )

        controller.persistStrokeAdded("main", stroke)
        lateinit var compactJob: Job
        val uiRequest = uiScope.launch {
            compactJob = controller.compactNow() ?: error("compactNow returned null")
            compactJob.join()
        }

        runBlocking {
            compactStarted.await()
            assertFalse(allowCompactToFinish.isCompleted)
            uiScope.cancel()
            allowCompactToFinish.complete(Unit)
            compactJob.join()
            uiRequest.join()
        }

        assertTrue(uiRequest.isCancelled)
        assertEquals(1, repository.appendMutationCalls.size)
        assertEquals(1, repository.compactCalls.size)
        assertEquals(listOf(stroke), repository.compactCalls.single().second)
        assertEquals(listOf(generated), published)

        persistenceScope.cancel()
    }

    @Test
    fun compactNowWaitsForAndroidxCompletionWithoutForcingFallbackGeometry() {
        val dispatcher = FakePersistenceCallbackDispatcher()
        val repository = RecordingDocumentSource()
        val completionTracker = AndroidxInkCompletionTracker()
        val inkId = InProgressStrokeId()
        var activeStrokeId: Int? = 42
        val controller = CanvasPersistenceController(
            noteId = 1L,
            persistenceScope = CoroutineScope(Dispatchers.Unconfined + Job()),
            contentRepository = repository,
            onPreviewPathUpdated = {},
            currentBranchId = { "main" },
            currentActiveStrokeId = { activeStrokeId },
            snapshotCurrentStrokes = { emptyList() },
            completionTracker = completionTracker,
            callbackDispatcher = dispatcher,
            clock = dispatcher::currentTimeMillis,
        )
        completionTracker.markActive(inkId, 42)
        controller.setPendingOperationCount(1)

        val job = controller.compactNow()

        assertNotNull(job)
        assertTrue(repository.compactCalls.isEmpty())

        activeStrokeId = null
        completionTracker.complete(inkId)
        runBlocking { job?.join() }

        assertEquals(1, repository.compactCalls.size)
    }

    @Test
    fun pageMutationWaitsForAndroidxCompletionBarrier() {
        val dispatcher = FakePersistenceCallbackDispatcher()
        val tracker = AndroidxInkCompletionTracker()
        val inkId = InProgressStrokeId()
        val controller = controller(
            contentRepository = RecordingDocumentSource(),
            callbackDispatcher = dispatcher,
            completionTracker = tracker,
        )
        var mutationRan = false
        tracker.markAwaitingFinishedStroke(inkId, 42)

        val job = controller.persistChangesAfterAndroidxInkCompletion("page mutation") {
            mutationRan = true
        }

        assertFalse(mutationRan)
        tracker.complete(inkId)
        runBlocking { job.join() }
        assertTrue(mutationRan)
    }

    @Test
    fun branchFlushWaitsForAndroidxCompletionBarrier() {
        val dispatcher = FakePersistenceCallbackDispatcher()
        val tracker = AndroidxInkCompletionTracker()
        val inkId = InProgressStrokeId()
        val controller = controller(
            contentRepository = RecordingDocumentSource(),
            callbackDispatcher = dispatcher,
            completionTracker = tracker,
        )
        var flushCompleted = false
        tracker.markAwaitingHistoryVisibility(inkId, 42)

        val job = CoroutineScope(Dispatchers.Unconfined + Job()).launch {
            controller.flushForBranchMutation()
            flushCompleted = true
        }

        assertFalse(flushCompleted)
        tracker.complete(inkId)
        runBlocking { job.join() }
        assertTrue(flushCompleted)
    }

    @Test
    fun explicitPreviewRefreshUsesCurrentBranchAndPublishesGeneratedResult() {
        val dispatcher = FakePersistenceCallbackDispatcher()
        val generated = NotePreviewGenerationResult.Generated("/notes/1/preview.png")
        val repository = RecordingDocumentSource().apply { previewResult = generated }
        val published = mutableListOf<NotePreviewGenerationResult>()
        val controller = controller(
            contentRepository = repository,
            callbackDispatcher = dispatcher,
            currentBranchId = { "feature" },
            onPreviewPathUpdated = published::add,
        )
        controller.setPendingOperationCount(7)

        runBlocking { controller.refreshPreviewForCurrentBranch("test") }

        assertEquals(listOf("feature"), repository.refreshPreviewCalls)
        assertEquals(listOf(generated), published)
        assertEquals(7, controller.pendingOperationCount.get())
    }

    @Test
    fun explicitPreviewRefreshPublishesEmptyButNotFailed() {
        val dispatcher = FakePersistenceCallbackDispatcher()
        val repository = RecordingDocumentSource()
        val published = mutableListOf<NotePreviewGenerationResult>()
        val controller = controller(
            contentRepository = repository,
            callbackDispatcher = dispatcher,
            onPreviewPathUpdated = published::add,
        )

        repository.previewResult = NotePreviewGenerationResult.Empty
        runBlocking { controller.refreshPreviewForCurrentBranch("empty") }
        repository.previewResult = NotePreviewGenerationResult.Failed(IllegalStateException("render failed"))
        runBlocking { controller.refreshPreviewForCurrentBranch("failed") }

        assertEquals(listOf(NotePreviewGenerationResult.Empty), published)
        assertEquals(listOf("main", "main"), repository.refreshPreviewCalls)
    }

    @Test
    fun swallowedAppendFailureIsReportedEvenWhenQueueAndRetirementComplete() = runBlocking {
        val repository = RecordingDocumentSource().apply { appendFailure = IllegalStateException("disk write failed") }
        var failures = 0
        val controller = controller(repository, FakePersistenceCallbackDispatcher(),
            onPersistenceFailure = { failures++ })
        controller.persistStrokesRemoved("main", listOf(7))
        controller.retire().join()
        assertEquals(1, failures)
        assertFalse(controller.hasUnflushedChanges())
        // The store keeps and retries the strokes; the job only logs, so tests count failures here.
    }

    @Test
    fun previewFailedAndThrownExceptionBothReportFailureWithoutPublishing() = runBlocking {
        val repository = RecordingDocumentSource()
        var failures = 0
        val published = mutableListOf<NotePreviewGenerationResult>()
        val controller = controller(repository, FakePersistenceCallbackDispatcher(),
            onPreviewPathUpdated = published::add, onPersistenceFailure = { failures++ })
        repository.previewResult = NotePreviewGenerationResult.Failed(IllegalStateException("render"))
        controller.refreshPreviewForCurrentBranch("failed result")
        repository.previewFailure = IllegalStateException("read")
        controller.refreshPreviewForCurrentBranch("thrown")
        assertEquals(2, failures)
        assertTrue(published.isEmpty())
    }

    @Test
    fun derivedPreviewStopsWithItsCallerWithoutReportingFailureOrPublishing() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val repository = object : DocumentSource by RecordingDocumentSource() {
            override suspend fun refreshPreview(
                noteId: Long,
                branchId: String,
                onCommitted: (NotePreviewGenerationResult) -> Unit,
            ): NotePreviewGenerationResult {
                started.complete(Unit)
                awaitCancellation()
            }
        }
        var failures = 0
        val published = mutableListOf<NotePreviewGenerationResult>()
        val controller = controller(repository, FakePersistenceCallbackDispatcher(),
            onPreviewPathUpdated = published::add, onPersistenceFailure = { failures++ })
        val caller = launch(Dispatchers.Unconfined) { controller.refreshDerivedPreview("main", "close") }
        started.await()

        caller.cancelAndJoin()

        assertTrue(caller.isCancelled)
        assertEquals(0, failures)
        assertTrue(published.isEmpty())
    }

    @Test
    fun derivedPreviewCancelledAfterTheWriteIsStillPublished() = runBlocking {
        val generated = NotePreviewGenerationResult.Generated("/preview.png")
        val committed = CompletableDeferred<Unit>()
        val repository = object : DocumentSource by RecordingDocumentSource() {
            override suspend fun refreshPreview(
                noteId: Long,
                branchId: String,
                onCommitted: (NotePreviewGenerationResult) -> Unit,
            ): NotePreviewGenerationResult {
                onCommitted(generated)
                committed.complete(Unit)
                awaitCancellation()
            }
        }
        var failures = 0
        val published = mutableListOf<NotePreviewGenerationResult>()
        val controller = controller(repository, FakePersistenceCallbackDispatcher(),
            onPreviewPathUpdated = published::add, onPersistenceFailure = { failures++ })
        val caller = launch(Dispatchers.Unconfined) { controller.refreshDerivedPreview("main", "close") }
        committed.await()

        caller.cancelAndJoin()

        assertTrue(caller.isCancelled)
        assertEquals(0, failures)
        assertEquals(listOf<NotePreviewGenerationResult>(generated), published)
    }

    /** Images save without a stroke to compact, so their save has to ask for the preview, and only when it is stale. */
    @Test
    fun aSavedChangeThatMakesThePreviewStaleRedrawsItBehindTheQueue() = runBlocking<Unit> {
        var stale = false
        var refreshes = 0
        val drawing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val repository = object : DocumentSource by RecordingDocumentSource() {
            override suspend fun isPreviewStale(noteId: Long): Boolean = stale
            override suspend fun refreshPreview(
                noteId: Long,
                branchId: String,
                onCommitted: (NotePreviewGenerationResult) -> Unit,
            ): NotePreviewGenerationResult {
                refreshes++
                drawing.complete(Unit)
                release.await()
                return NotePreviewGenerationResult.Empty.also(onCommitted)
            }
        }
        val controller = controller(repository, FakePersistenceCallbackDispatcher())

        controller.persistChangesShownInPreview("main", "image on page 2") {}.join()
        controller.persistChangesShownInPreview("other", "image in another branch") { stale = true }.join()
        controller.persistChangesShownInPreview("main", "image on page 1") {}.join()
        kotlinx.coroutines.withTimeout(5_000) { drawing.await() }
        // The preview is still being drawn, and the next save goes through.
        kotlinx.coroutines.withTimeout(5_000) { controller.persistChanges("next") {}.join() }

        assertEquals(1, refreshes)
        release.complete(Unit)
    }

    @Test
    fun changesDuringARedrawShareOneMoreRedraw() = runBlocking<Unit> {
        val refreshes = java.util.concurrent.atomic.AtomicInteger()
        val drawing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        val repository = object : DocumentSource by RecordingDocumentSource() {
            override suspend fun isPreviewStale(noteId: Long): Boolean = true
            override suspend fun refreshPreview(
                noteId: Long,
                branchId: String,
                onCommitted: (NotePreviewGenerationResult) -> Unit,
            ): NotePreviewGenerationResult {
                if (refreshes.incrementAndGet() == 1) drawing.complete(Unit) else second.complete(Unit)
                release.await()
                return NotePreviewGenerationResult.Empty.also(onCommitted)
            }
        }
        val controller = controller(repository, FakePersistenceCallbackDispatcher())

        controller.persistChangesShownInPreview("main", "drag 0") {}.join()
        kotlinx.coroutines.withTimeout(5_000) { drawing.await() }
        repeat(5) { controller.persistChangesShownInPreview("main", "drag ${it + 1}") {}.join() }
        assertEquals(1, refreshes.get())
        release.complete(Unit)
        kotlinx.coroutines.withTimeout(5_000) { second.await() }
        controller.flush().join()
        kotlinx.coroutines.delay(100)

        assertEquals(2, refreshes.get())
    }

    @Test
    fun leavingTheNoteRedrawsAStalePreviewWithoutHoldingUpTheRetirement() = runBlocking<Unit> {
        val events = java.util.concurrent.CopyOnWriteArrayList<String>()
        val drawing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val repository = object : DocumentSource by RecordingDocumentSource() {
            override suspend fun isPreviewStale(noteId: Long): Boolean = "strokes" in events
            override suspend fun saveStrokes(noteId: Long, mutations: List<BranchNoteMutation>) {
                events += "strokes"
            }
            override suspend fun refreshPreview(
                noteId: Long,
                branchId: String,
                onCommitted: (NotePreviewGenerationResult) -> Unit,
            ): NotePreviewGenerationResult {
                drawing.complete(Unit)
                release.await()
                return NotePreviewGenerationResult.Generated("/preview.png").also(onCommitted)
            }
        }
        val published = CompletableDeferred<NotePreviewGenerationResult>()
        val controller = controller(repository, FakePersistenceCallbackDispatcher(), onPreviewPathUpdated = { published.complete(it) })
        controller.persistStrokesRemoved("main", listOf(1))

        kotlinx.coroutines.withTimeout(5_000) {
            controller.retire().join()
            assertFalse("the redraw is not waited for", published.isCompleted)
            drawing.await()
            release.complete(Unit)
            assertEquals(NotePreviewGenerationResult.Generated("/preview.png"), published.await())
        }
    }

    /** Two tabs can show two branches of a note; the one that is left need not be the one on the cover. */
    @Test
    fun theCoverIsThatOfTheActiveBranchWhicheverIsLeft() = runBlocking<Unit> {
        val drawn = CompletableDeferred<String>()
        val repository = object : DocumentSource by RecordingDocumentSource() {
            override suspend fun isPreviewStale(noteId: Long): Boolean = true
            override suspend fun loadNoteBranches(noteId: Long) = listOf(
                com.lavacrafter.notes.data.NoteBranchMeta(branchId = "main", displayName = "Main", createdAt = 0, updatedAt = 0),
                com.lavacrafter.notes.data.NoteBranchMeta(branchId = "other", displayName = "Other", createdAt = 0, updatedAt = 0, isActive = true),
            )
            override suspend fun refreshPreview(
                noteId: Long,
                branchId: String,
                onCommitted: (NotePreviewGenerationResult) -> Unit,
            ): NotePreviewGenerationResult {
                drawn.complete(branchId)
                return NotePreviewGenerationResult.Empty.also(onCommitted)
            }
        }
        controller(repository, FakePersistenceCallbackDispatcher()).retire()
        assertEquals("other", kotlinx.coroutines.withTimeout(5_000) { drawn.await() })
    }

    @Test
    fun branchesThatCannotBeReadLeaveTheCoverStaleAndFailNothing() = runBlocking<Unit> {
        val asked = CompletableDeferred<Unit>()
        val failures = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val repository = object : DocumentSource by RecordingDocumentSource() {
            override suspend fun isPreviewStale(noteId: Long): Boolean = true
            override suspend fun loadNoteBranches(noteId: Long): List<com.lavacrafter.notes.data.NoteBranchMeta> {
                asked.complete(Unit)
                throw java.io.IOException("unreadable")
            }
            override suspend fun refreshPreview(
                noteId: Long,
                branchId: String,
                onCommitted: (NotePreviewGenerationResult) -> Unit,
            ): NotePreviewGenerationResult = error("drew $branchId")
        }
        val scope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + Dispatchers.Unconfined +
                kotlinx.coroutines.CoroutineExceptionHandler { _, failure -> failures += failure },
        )
        controller(repository, FakePersistenceCallbackDispatcher(), scope = scope).retire().join()
        kotlinx.coroutines.withTimeout(5_000) { asked.await() }
        scope.coroutineContext[kotlinx.coroutines.Job]!!.children.forEach { it.join() }
        assertEquals(emptyList<Throwable>(), failures)
    }

    /** Strokes wait for their batch; a preview read before it would show the image moved and its label not. */
    @Test
    fun strokesChangedWithAnImageAreSavedBeforeThePreviewIsRead() = runBlocking<Unit> {
        val events = java.util.concurrent.CopyOnWriteArrayList<String>()
        val drawn = CompletableDeferred<Unit>()
        val repository = object : DocumentSource by RecordingDocumentSource() {
            override suspend fun isPreviewStale(noteId: Long): Boolean = true
            override suspend fun saveStrokes(noteId: Long, mutations: List<BranchNoteMutation>) {
                events += "strokes"
            }
            override suspend fun refreshPreview(
                noteId: Long,
                branchId: String,
                onCommitted: (NotePreviewGenerationResult) -> Unit,
            ): NotePreviewGenerationResult {
                events += "preview"
                drawn.complete(Unit)
                return NotePreviewGenerationResult.Empty.also(onCommitted)
            }
        }
        val controller = controller(repository, FakePersistenceCallbackDispatcher())

        controller.persistStrokesRemoved("main", listOf(1))
        controller.persistChangesShownInPreview("main", "move") { events += "images" }.join()
        kotlinx.coroutines.withTimeout(5_000) { drawn.await() }

        assertEquals(listOf("images", "strokes", "preview"), events.toList())
    }

    @Test
    fun compactPreviewFailureRemainsObservableAfterSuccessfulJournalCompletion() = runBlocking {
        val repository = RecordingDocumentSource().apply {
            compactResult = NotePreviewGenerationResult.Failed(IllegalStateException("preview"))
        }
        var failures = 0
        val controller = controller(repository, FakePersistenceCallbackDispatcher(),
            onPersistenceFailure = { failures++ })
        controller.setPendingOperationCount(1)
        controller.compactNow()?.join()
        assertEquals(1, failures)
        assertEquals(0, controller.pendingOperationCount.get())
    }

    @Test
    fun compactExceptionAndPreviewPublicationExceptionAreObserved() = runBlocking {
        val repository = RecordingDocumentSource().apply {
            compactFailure = IllegalStateException("compact write")
        }
        var failures = 0
        val controller = controller(repository, FakePersistenceCallbackDispatcher(),
            onPreviewPathUpdated = { throw IllegalStateException("publication") }, onPersistenceFailure = { failures++ })
        controller.setPendingOperationCount(1)
        controller.compactNow()?.join()
        assertEquals(1, failures)
        assertEquals(1, controller.pendingOperationCount.get())
        controller.refreshPreviewForCurrentBranch("callback throws")
        assertEquals(2, failures)
    }

    @Test
    fun strokesOfACancelledScopeAreHandedOver() {
        val repository = RecordingDocumentSource()
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        val release = CompletableDeferred<Unit>()
        val controller = controller(repository, FakePersistenceCallbackDispatcher(), scope = scope)
        controller.persistChanges("earlier") { release.await() }
        controller.persistStrokesRemoved("main", listOf(1))
        controller.flush()
        controller.persistStrokesRemoved("main", listOf(2))

        scope.cancel()
        controller.retire()

        // Cancelling may still let the queued batch run; whichever way, neither is lost.
        val saved = repository.appendMutationCalls + repository.savedLater
        assertEquals(listOf(listOf(1), listOf(2)), saved.map { it.single().targetIds })
        assertTrue(repository.savedLater.isNotEmpty())
    }

    @Test
    fun pageAndBranchChangesWaitForUnsavedStrokes() = runBlocking {
        val repository = RecordingDocumentSource().apply { unsaved = true }
        val notSaved = mutableListOf<Throwable>()
        val controller = controller(repository, FakePersistenceCallbackDispatcher(), onChangeNotSaved = notSaved::add)
        controller.setPendingOperationCount(1)
        var ran = false
        assertTrue(controller.hasUnflushedChanges())

        controller.persistChangesAfterAndroidxInkCompletion("page") { ran = true }.join()
        assertFalse(ran)
        assertEquals(1, notSaved.size)
        assertTrue(runCatching { controller.flushForBranchMutation() }.exceptionOrNull() is java.io.IOException)
        // Leaving the branch, and changes that copy and move no strokes, go ahead.
        controller.flushForLeavingBranch()
        assertTrue(repository.compactCalls.isEmpty())
        var deleted = false
        controller.persistChangesDespiteUnsavedStrokes("delete page") { deleted = true }.join()
        assertTrue(deleted)
        assertEquals(1, notSaved.size)

        repository.unsaved = false
        controller.persistChangesAfterAndroidxInkCompletion("page") { ran = true }.join()
        assertTrue(ran)
        assertEquals(1, notSaved.size)
    }

    private fun controller(
        contentRepository: DocumentSource,
        callbackDispatcher: FakePersistenceCallbackDispatcher,
        completionTracker: AndroidxInkCompletionTracker = AndroidxInkCompletionTracker(),
        currentBranchId: () -> String = { "main" },
        onPreviewPathUpdated: (NotePreviewGenerationResult) -> Unit = {},
        snapshotCurrentStrokes: () -> List<Stroke> = { emptyList() },
        onPersistenceFailure: () -> Unit = {},
        onChangeNotSaved: (Throwable) -> Unit = {},
        scope: CoroutineScope = CoroutineScope(Dispatchers.Unconfined + Job()),
    ): CanvasPersistenceController {
        return CanvasPersistenceController(
            noteId = 1L,
            persistenceScope = scope,
            contentRepository = contentRepository,
            onPreviewPathUpdated = onPreviewPathUpdated,
            currentBranchId = currentBranchId,
            currentActiveStrokeId = { null },
            snapshotCurrentStrokes = snapshotCurrentStrokes,
            completionTracker = completionTracker,
            callbackDispatcher = callbackDispatcher,
            clock = callbackDispatcher::currentTimeMillis,
            onPersistenceFailure = onPersistenceFailure,
            onChangeNotSaved = onChangeNotSaved,
        )
    }

    private fun testStroke(id: Int): Stroke {
        return Stroke(
            id = id,
            brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f),
            inkStroke = allocateWithoutConstructor(InkStroke::class.java),
            points = listOf(StrokePoint(x = id.toFloat(), y = id.toFloat(), pressure = 1f, elapsedTimeMillis = 0L)),
            pageIndex = 0,
        )
    }

    private class RecordingDocumentSource : DocumentSource {
        val appendMutationCalls = mutableListOf<List<BranchNoteMutation>>()
        val compactCalls = mutableListOf<Pair<String, List<Stroke>>>()
        val refreshPreviewCalls = mutableListOf<String>()
        val events = mutableListOf<String>()
        val savedLater = mutableListOf<List<BranchNoteMutation>>()
        var unsaved = false
        var previewResult: NotePreviewGenerationResult = NotePreviewGenerationResult.Empty
        var compactResult: NotePreviewGenerationResult = NotePreviewGenerationResult.Empty
        var compactStartedBarrier: CompletableDeferred<Unit>? = null
        var allowCompactToFinishBarrier: CompletableDeferred<Unit>? = null
        var appendFailure: Exception? = null
        var previewFailure: Exception? = null
        var compactFailure: Exception? = null

        override suspend fun loadNote(noteId: Long): NoteLoadResult = throw UnsupportedOperationException()

        override suspend fun loadPage(noteId: Long, pageIndex: Int): DocumentPageSnapshot = throw UnsupportedOperationException()

        override suspend fun saveMathWidgets(
            noteId: Long,
            pageIndex: Int,
            widgets: List<MathWidget>,
        ): NotePreviewGenerationResult = NotePreviewGenerationResult.Empty

        override suspend fun appendAdd(noteId: Long, stroke: Stroke) = Unit

        override suspend fun appendMutations(noteId: Long, mutations: List<BranchNoteMutation>) {
            appendFailure?.let { throw it }
            appendMutationCalls += mutations
            events += "append:${mutations.size}"
        }

        override fun saveStrokesLater(noteId: Long, mutations: List<BranchNoteMutation>) {
            savedLater += mutations
        }

        override fun hasUnsavedStrokes(noteId: Long): Boolean = unsaved

        override suspend fun retryUnsavedStrokes(noteId: Long, branchId: String?) {
            if (unsaved) throw java.io.IOException("not saved")
        }

        override suspend fun appendRemoveMany(noteId: Long, targetIds: List<Int>) = Unit

        override suspend fun appendClear(noteId: Long) = Unit

        override suspend fun compact(noteId: Long, strokes: List<Stroke>): NotePreviewGenerationResult =
            NotePreviewGenerationResult.Empty

        override suspend fun compact(
            noteId: Long,
            branchId: String,
            strokes: List<Stroke>,
        ): NotePreviewGenerationResult {
            compactFailure?.let { throw it }
            compactCalls += branchId to strokes
            events += "compact:${strokes.size}"
            compactStartedBarrier?.complete(Unit)
            allowCompactToFinishBarrier?.await()
            return compactResult
        }

        override suspend fun refreshPreview(noteId: Long, branchId: String): NotePreviewGenerationResult {
            previewFailure?.let { throw it }
            refreshPreviewCalls += branchId
            return previewResult
        }

        override fun deleteNoteFiles(noteId: Long) = Unit
    }

    private class FakePersistenceCallbackDispatcher : PersistenceCallbackDispatcher {
        private data class ScheduledTask(
            val runnable: Runnable,
            val dueAtMs: Long,
        )

        private val scheduledTasks = mutableListOf<ScheduledTask>()
        val nextPostGate = AtomicReference<CallbackGate?>(null)
        val nextRemoveGate = AtomicReference<CallbackGate?>(null)
        private var nowMs: Long = 0L

        override fun postDelayed(runnable: Runnable, delayMs: Long) {
            nextPostGate.getAndSet(null)?.awaitRelease()
            synchronized(scheduledTasks) {
                scheduledTasks += ScheduledTask(runnable = runnable, dueAtMs = nowMs + delayMs)
            }
        }

        override fun removeCallbacks(runnable: Runnable) {
            nextRemoveGate.getAndSet(null)?.awaitRelease()
            synchronized(scheduledTasks) { scheduledTasks.removeAll { it.runnable == runnable } }
        }

        fun pendingCallbackCount(): Int = synchronized(scheduledTasks) { scheduledTasks.size }

        fun advanceBy(delayMs: Long) {
            val targetTimeMs = nowMs + delayMs
            while (true) {
                val nextTask = synchronized(scheduledTasks) {
                    scheduledTasks.minByOrNull { it.dueAtMs }?.takeIf { it.dueAtMs <= targetTimeMs }
                        ?.also { scheduledTasks.remove(it) }
                } ?: break
                nowMs = nextTask.dueAtMs
                nextTask.runnable.run()
            }
            nowMs = targetTimeMs
        }

        fun currentTimeMillis(): Long = nowMs
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafe = unsafeField.get(null) as sun.misc.Unsafe
        return unsafe.allocateInstance(clazz) as T
    }
}
