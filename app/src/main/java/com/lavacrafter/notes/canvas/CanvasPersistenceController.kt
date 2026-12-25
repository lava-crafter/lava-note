// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.lavacrafter.notes.data.BranchNoteMutation
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.NotePreviewGenerationResult
import com.lavacrafter.notes.data.OpType
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.canvas.input.AndroidxInkCompletionTracker
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal interface PersistenceCallbackDispatcher {
    /** Register only; never run [runnable] inline. */
    fun postDelayed(runnable: Runnable, delayMs: Long)

    fun removeCallbacks(runnable: Runnable)
}

private class MainThreadPersistenceCallbackDispatcher : PersistenceCallbackDispatcher {
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun postDelayed(runnable: Runnable, delayMs: Long) {
        mainHandler.postDelayed(runnable, delayMs)
    }

    override fun removeCallbacks(runnable: Runnable) {
        mainHandler.removeCallbacks(runnable)
    }
}

internal class CanvasPersistenceController(
    private val noteId: Long,
    private val persistenceScope: CoroutineScope,
    private val contentRepository: DocumentSource,
    private val onPreviewPathUpdated: (NotePreviewGenerationResult) -> Unit,
    private val currentBranchId: () -> String,
    private val currentActiveStrokeId: () -> Int?,
    private val snapshotCurrentStrokes: () -> List<Stroke>,
    private val completionTracker: AndroidxInkCompletionTracker = AndroidxInkCompletionTracker(),
    private val callbackDispatcher: PersistenceCallbackDispatcher = MainThreadPersistenceCallbackDispatcher(),
    private val clock: () -> Long = { SystemClock.uptimeMillis() },
    // Test seam: tests count failures here. The app only logs them.
    private val onPersistenceFailure: () -> Unit = {},
    /** A change other than strokes was not saved, or not made; nothing tries it again. */
    private val onChangeNotSaved: (Throwable) -> Unit = {},
) {
    val pendingOperationCount = AtomicInteger(0)
    val exitNavigationInProgress = AtomicBoolean(false)

    private val persistenceQueue = PersistenceQueue(persistenceScope)
    private val compactInFlight = AtomicBoolean(false)
    private val compactJobRef = AtomicReference<Job?>(null)
    private val requestedCompactJobRef = AtomicReference<Job?>(null)
    private val documentMutationMutex = Mutex()
    private val schedulingLock = Any()
    private val pendingAppendMutations = ArrayList<BranchNoteMutation>()
    private val flushPendingAppendsRunnable = Runnable { flushPendingAppendMutations() }
    private val autoCompactRunnable = Runnable { runAutoCompactIfEligible() }

    /** The branch, null for the active one, and what for. */
    private var requestedPreview: Pair<String?, String>? = null
    private var previewRefreshRunning = false
    private var appendFlushScheduled = false
    private var autoCompactScheduled = false
    private var realtimeInputActive = false
    private var retired = false
    private val retirementJobRef = AtomicReference<Job?>(null)
    private var lastInputActivityUptimeMs = NO_PENDING_ACTIVITY_UPTIME_MS

    fun persistChanges(label: String, block: suspend () -> Unit): Job = enqueue(label, onChangeNotSaved, block)

    /** As [persistChanges], for a change that can mark the preview stale without a stroke to compact. */
    fun persistChangesShownInPreview(branchId: String, label: String, block: suspend () -> Unit): Job =
        persistChanges(label) {
            block()
            refreshStalePreview(branchId, label)
        }

    /**
     * Redraws the preview if it is stale, outside the queue: saves do not wait for it. One redraw runs at a
     * time; however many changes ask meanwhile, one more follows. Strokes changed together with an image
     * are saved first, so that one redraw shows both.
     */
    fun refreshStalePreview(branchId: String, label: String) = requestStalePreview(branchId, label)

    /**
     * As [refreshStalePreview] when nobody writes here any more. The cover is that of the note's active branch,
     * which another tab of the note can have changed to since.
     */
    fun refreshStaleCover(label: String) = requestStalePreview(null, label)

    private fun requestStalePreview(branchId: String?, label: String) {
        synchronized(schedulingLock) {
            requestedPreview = branchId to label
            if (previewRefreshRunning) return
            previewRefreshRunning = true
        }
        persistenceScope.launch {
            while (true) {
                val (requestedBranchId, requestedLabel) = synchronized(schedulingLock) {
                    requestedPreview.also { request ->
                        requestedPreview = null
                        if (request == null) previewRefreshRunning = false
                    }
                } ?: break
                flushPendingAppendMutations()
                persistenceQueue.flush().join()
                if (requestedBranchId != null && currentBranchId() != requestedBranchId || !contentRepository.isPreviewStale(noteId)) continue
                if (requestedBranchId != null) refreshPreviewWork(requestedBranchId, requestedLabel) else refreshCover(requestedLabel)
            }
        }.invokeOnCompletion { failure ->
            if (failure != null) synchronized(schedulingLock) { previewRefreshRunning = false }
        }
    }

    /**
     * Draws the note's active branch, whichever branch is open here. Runs in the caller, as [refreshDerivedPreview].
     * When the branches cannot be read the preview stays as it is, and stale, for the next load.
     */
    suspend fun refreshCover(reason: String) {
        val activeBranchId = try {
            contentRepository.loadNoteBranches(noteId).firstOrNull { it.isActive }?.branchId
        } catch (failure: IOException) {
            android.util.Log.w("CanvasScreen", "cannot read the branches for the preview noteId=$noteId reason=$reason", failure)
            return
        }
        refreshPreviewWork(activeBranchId ?: currentBranchId(), reason)
    }

    private fun enqueue(label: String, onFailure: (Throwable) -> Unit = {}, block: suspend () -> Unit): Job {
        return persistenceQueue.enqueue {
            try {
                block()
            } catch (t: Throwable) {
                if (t is java.util.concurrent.CancellationException) {
                    throw t
                }
                onPersistenceFailure()
                android.util.Log.e("CanvasScreen", "$label failed", t)
                onFailure(t)
            }
        }
    }

    /** Finish journal/preview work, but never leave delayed native work on a disposed owner. */
    fun retire(): Job {
        val job = synchronized(schedulingLock) {
            retirementJobRef.get()?.let { return it }
            retired = true
            appendFlushScheduled = false
            autoCompactScheduled = false
            callbackDispatcher.removeCallbacks(flushPendingAppendsRunnable)
            callbackDispatcher.removeCallbacks(autoCompactRunnable)
            // Publish the one retirement job before another caller can enter. Start it
            // outside the monitor: even an Unconfined scope must not do journal I/O here.
            val finalCompact = requestedCompactJobRef.get()
            persistenceScope.launch(start = CoroutineStart.LAZY) {
                flush().join()
                finalCompact?.join()
                flush().join()
            }.also(retirementJobRef::set)
        }
        // Keep the durable journal; disposal is not a new compaction trigger.
        // Existing requested/native work must finish rather than being cancelled.
        job.start()
        // The library shows the note as it was left. Whoever waits for the saves does not wait for this,
        // and if it is cut short, the stale marker stays for the next load.
        persistenceScope.launch {
            job.join()
            refreshStaleCover("left noteId=$noteId")
        }
        // A scope that is already cancelled never runs the job. Its strokes still have to be handed over.
        job.invokeOnCompletion { cancelled -> if (cancelled != null) flushPendingAppendMutations() }
        return job
    }

    fun persistChangesAfterAndroidxInkCompletion(label: String, block: suspend () -> Unit): Job =
        persistAfterAndroidxInkCompletion(label, needsSavedStrokes = true, block)

    /** For a change that is right without the strokes not saved yet: it copies and moves none. */
    fun persistChangesDespiteUnsavedStrokes(label: String, block: suspend () -> Unit): Job =
        persistAfterAndroidxInkCompletion(label, needsSavedStrokes = false, block)

    private fun persistAfterAndroidxInkCompletion(label: String, needsSavedStrokes: Boolean, block: suspend () -> Unit): Job {
        return persistenceScope.launch {
            documentMutationMutex.withLock {
                completionTracker.awaitMutationSafe()
                flushPendingAppendMutations()
                persistenceQueue.flush().join()
                persistChanges(label) {
                    // A page copied or moved without strokes the user sees on it would be wrong for good.
                    if (needsSavedStrokes) contentRepository.retryUnsavedStrokes(noteId, currentBranchId())
                    block()
                }.join()
            }
        }
    }

    fun recordPendingOperation() {
        recordPendingOperations(1)
    }

    fun recordPendingOperations(count: Int) {
        if (count <= 0) {
            return
        }
        pendingOperationCount.addAndGet(count)
    }

    fun persistSelectionMutation(removedIds: List<Int> = emptyList(), addedStrokes: List<Stroke> = emptyList()) {
        if (removedIds.isEmpty() && addedStrokes.isEmpty()) {
            return
        }
        val branchId = currentBranchId()
        val mutations = buildList {
            if (removedIds.isNotEmpty()) {
                add(BranchNoteMutation(branchId = branchId, type = OpType.REMOVE_MANY, targetIds = removedIds))
            }
            addedStrokes.forEach { stroke ->
                add(BranchNoteMutation(branchId = branchId, type = OpType.ADD, stroke = stroke))
            }
        }
        enqueueAppendMutations(mutations)
    }

    fun persistStrokeAdded(branchId: String, stroke: Stroke) {
        enqueueAppendMutations(listOf(BranchNoteMutation(branchId = branchId, type = OpType.ADD, stroke = stroke)))
    }

    fun persistStrokesRemoved(branchId: String, removedIds: List<Int>) {
        if (removedIds.isEmpty()) {
            return
        }
        enqueueAppendMutations(listOf(BranchNoteMutation(branchId = branchId, type = OpType.REMOVE_MANY, targetIds = removedIds)))
    }

    fun setPendingOperationCount(value: Int) {
        pendingOperationCount.set(value)
        rescheduleAutoCompact()
    }

    fun onRealtimeInputStarted() {
        synchronized(schedulingLock) {
            realtimeInputActive = true
            lastInputActivityUptimeMs = clock()
        }
        rescheduleAutoCompact()
    }

    fun onRealtimeInputEnded() {
        synchronized(schedulingLock) {
            realtimeInputActive = false
            lastInputActivityUptimeMs = clock()
        }
        rescheduleAutoCompact()
    }

    fun flush(): Job {
        flushPendingAppendMutations()
        return persistenceQueue.flush()
    }

    fun hasUnflushedChanges(): Boolean = synchronized(schedulingLock) {
        pendingAppendMutations.isNotEmpty() || !persistenceQueue.isIdle() || contentRepository.hasUnsavedStrokes(noteId)
    }

    /** Throws, before the caller copies or changes [branchId], when strokes of it cannot be saved. */
    suspend fun flushForBranchMutation(branchId: String = currentBranchId()) = flushBranch {
        contentRepository.retryUnsavedStrokes(noteId, branchId)
        true
    }

    /** As [flushForBranchMutation], but strokes that cannot be saved hold nobody in a branch: they stay queued. */
    suspend fun flushForLeavingBranch() = flushBranch {
        try {
            contentRepository.retryUnsavedStrokes(noteId, currentBranchId())
            true
        } catch (failure: IOException) {
            android.util.Log.w("CanvasScreen", "leaving a branch with unsaved strokes noteId=$noteId", failure)
            false
        }
    }

    private suspend fun flushBranch(strokesSaved: suspend () -> Boolean) {
        documentMutationMutex.withLock {
            completionTracker.awaitMutationSafe()
            flushPendingAppendMutations()
            persistenceQueue.flush().join()
            if (!strokesSaved()) return
            compactInternal()?.join()
            persistenceQueue.flush().join()
        }
    }

    suspend fun refreshPreviewForCurrentBranch(reason: String) {
        refreshPreviewForBranch(currentBranchId(), reason)
    }

    suspend fun refreshPreviewForBranch(branchId: String, reason: String) {
        // This may be called from inside PersistenceQueue itself (page operations).
        // Track separate scope-owned work, never enqueue and join behind that caller.
        val job = persistenceScope.launch { refreshPreviewWork(branchId, reason) }
        job.join()
    }

    /**
     * Runs in the caller, so closing the note cancels it: a backfill must not outlive the note and
     * rebuild a page after close. Work cancelled before the write leaves the preview to be repaired on
     * the next load; work cancelled after it is still published.
     */
    suspend fun refreshDerivedPreview(branchId: String, reason: String) = refreshPreviewWork(branchId, reason)

    private suspend fun refreshPreviewWork(branchId: String, reason: String) {
        // Captured once the preview is on disk and published in finally on this caller's thread: a close
        // that cancels the caller after the write must still update the library, because the stale
        // marker is already cleared and the next load would not regenerate it.
        var committed: NotePreviewGenerationResult? = null
        try {
            val result = contentRepository.refreshPreview(noteId, branchId) { committed = it }
            if (result is NotePreviewGenerationResult.Failed) {
                onPersistenceFailure()
                android.util.Log.e(
                    "CanvasScreen",
                    "preview refresh failed noteId=$noteId branchId=$branchId reason=$reason",
                    result.cause,
                )
            }
        } catch (throwable: Throwable) {
            if (throwable is java.util.concurrent.CancellationException) {
                throw throwable
            }
            reportPreviewFailure(branchId, reason, throwable)
        } finally {
            committed?.let { result ->
                try {
                    onPreviewPathUpdated(result)
                } catch (throwable: Throwable) {
                    reportPreviewFailure(branchId, reason, throwable)
                }
            }
        }
    }

    private fun reportPreviewFailure(branchId: String, reason: String, throwable: Throwable) {
        onPersistenceFailure()
        android.util.Log.e(
            "CanvasScreen",
            "preview refresh failed noteId=$noteId branchId=$branchId reason=$reason",
            throwable,
        )
    }

    fun compactNow(): Job? {
        callbackDispatcher.removeCallbacks(autoCompactRunnable)
        synchronized(schedulingLock) {
            autoCompactScheduled = false
        }
        requestedCompactJobRef.get()?.takeIf { it.isActive }?.let { return it }
        val job = persistenceScope.launch {
            documentMutationMutex.withLock {
                completionTracker.awaitMutationSafe()
                flushPendingAppendMutations()
                persistenceQueue.flush().join()
                compactInternal()?.join()
            }
        }
        requestedCompactJobRef.set(job)
        job.invokeOnCompletion {
            requestedCompactJobRef.compareAndSet(job, null)
        }
        return job
    }

    private fun enqueueAppendMutations(mutations: List<BranchNoteMutation>) {
        if (mutations.isEmpty()) {
            return
        }
        synchronized(schedulingLock) {
            pendingAppendMutations.addAll(mutations)
            markInputActivityLocked()
            pendingOperationCount.addAndGet(mutations.size)
        }
        if (synchronized(schedulingLock) { retired }) flushPendingAppendMutations() else scheduleAppendFlush()
        rescheduleAutoCompact()
    }

    private fun scheduleAppendFlush() {
        synchronized(schedulingLock) {
            if (!retired && !appendFlushScheduled) {
                appendFlushScheduled = true
                // Handler registration/removal must be atomic with retirement. The
                // dispatcher only schedules callbacks; it does not execute them inline.
                callbackDispatcher.postDelayed(flushPendingAppendsRunnable, APPEND_BATCH_DELAY_MS)
            }
        }
    }

    private fun flushPendingAppendMutations() {
        callbackDispatcher.removeCallbacks(flushPendingAppendsRunnable)
        val drained = synchronized(schedulingLock) {
            appendFlushScheduled = false
            if (pendingAppendMutations.isEmpty()) {
                emptyList()
            } else {
                pendingAppendMutations.toList().also { pendingAppendMutations.clear() }
            }
        }
        if (drained.isEmpty()) {
            return
        }
        val handedOver = AtomicBoolean(false)
        enqueue("append mutations noteId=$noteId count=${drained.size}") {
            handedOver.set(true)
            contentRepository.saveStrokes(noteId, drained)
        }.invokeOnCompletion {
            // The scope was cancelled before this batch's turn.
            if (!handedOver.get()) contentRepository.saveStrokesLater(noteId, drained)
        }
    }

    private fun runAutoCompactIfEligible() {
        val resolution = synchronized(schedulingLock) {
            val decision = if (retired || pendingOperationCount.get() < AUTO_COMPACT_THRESHOLD) {
                autoCompactScheduled = false
                AutoCompactResolution.NoOp
            } else if (
                realtimeInputActive ||
                currentActiveStrokeId() != null ||
                completionTracker.hasBlockingAndroidxInkCompletion
            ) {
                autoCompactScheduled = true
                markInputActivityLocked()
                AutoCompactResolution.Reschedule(AUTO_COMPACT_IDLE_DELAY_MS)
            } else {
                val remainingDelayMs = autoCompactDelayLocked(clock())
                if (remainingDelayMs > 0L) {
                    autoCompactScheduled = true
                    AutoCompactResolution.Reschedule(remainingDelayMs)
                } else {
                    autoCompactScheduled = false
                    AutoCompactResolution.Run
                }
            }
            if (decision is AutoCompactResolution.Reschedule) {
                callbackDispatcher.postDelayed(autoCompactRunnable, decision.delayMs)
            }
            decision
        }
        when (resolution) {
            AutoCompactResolution.NoOp -> Unit
            is AutoCompactResolution.Reschedule -> Unit
            AutoCompactResolution.Run -> {
                flushPendingAppendMutations()
                compactInternal()
            }
        }
    }

    private fun rescheduleAutoCompact() {
        synchronized(schedulingLock) {
            callbackDispatcher.removeCallbacks(autoCompactRunnable)
            if (retired || pendingOperationCount.get() < AUTO_COMPACT_THRESHOLD) {
                autoCompactScheduled = false
            } else {
                autoCompactScheduled = true
                callbackDispatcher.postDelayed(autoCompactRunnable, autoCompactDelayLocked(clock()))
            }
        }
    }

    /**
     * Idle compaction alone can starve: a session closed within the idle delay of its last input
     * never compacts, and disposal is not a trigger, so the journal (and every later open's and the
     * eventual compaction's replay) grew without bound. Past the hard bound, compact at the first
     * moment no stroke is in progress.
     */
    private fun autoCompactDelayLocked(nowUptimeMs: Long): Long =
        if (pendingOperationCount.get() >= HARD_COMPACT_THRESHOLD) 0L else remainingAutoCompactDelayLocked(nowUptimeMs)

    private fun remainingAutoCompactDelayLocked(nowUptimeMs: Long): Long {
        val lastActivity = lastInputActivityUptimeMs
        if (lastActivity == NO_PENDING_ACTIVITY_UPTIME_MS) {
            return AUTO_COMPACT_IDLE_DELAY_MS
        }
        val elapsedMs = (nowUptimeMs - lastActivity).coerceAtLeast(0L)
        return (AUTO_COMPACT_IDLE_DELAY_MS - elapsedMs).coerceAtLeast(0L)
    }

    private fun markInputActivityLocked() {
        lastInputActivityUptimeMs = clock()
    }

    private fun compactInternal(): Job? {
        if (currentActiveStrokeId() != null || completionTracker.hasBlockingAndroidxInkCompletion) {
            android.util.Log.w(
                "CanvasScreen",
                "compactInternal: deferring compaction while AndroidX owns realtime stroke state",
            )
            return null
        }
        compactJobRef.get()?.takeIf { it.isActive }?.let { return it }
        if (!compactInFlight.compareAndSet(false, true)) {
            return compactJobRef.get()?.takeIf { it.isActive }
        }
        if (currentActiveStrokeId() == null && pendingOperationCount.get() == 0) {
            compactInFlight.set(false)
            return compactJobRef.get()?.takeIf { it.isActive }
        }

        val branchId = currentBranchId()
        val currentStrokes = snapshotCurrentStrokes()
        val job = enqueue("compact noteId=$noteId") {
            var compactSucceeded = false
            try {
                val previewResult = contentRepository.compact(noteId, branchId, currentStrokes)
                if (previewResult is NotePreviewGenerationResult.Failed) onPersistenceFailure()
                compactSucceeded = true
                onPreviewPathUpdated(previewResult)
            } finally {
                if (compactSucceeded) {
                    pendingOperationCount.set(0)
                    synchronized(schedulingLock) {
                        lastInputActivityUptimeMs = NO_PENDING_ACTIVITY_UPTIME_MS
                    }
                }
                compactInFlight.set(false)
                rescheduleAutoCompact()
            }
        }
        compactJobRef.set(job)
        return job
    }

    private sealed class AutoCompactResolution {
        object NoOp : AutoCompactResolution()

        data class Reschedule(val delayMs: Long) : AutoCompactResolution()

        object Run : AutoCompactResolution()
    }

    private companion object {
        const val APPEND_BATCH_DELAY_MS = 48L
        const val AUTO_COMPACT_IDLE_DELAY_MS = 1_000L
        const val AUTO_COMPACT_THRESHOLD = 200
        // Safety net only; idle compaction stays primary. A bound crossed by an edit burst tends to
        // compact near the session's end, so it sits far above normal per-session volume while
        // keeping one replay well below the 64K-operation journal that took 2.3s.
        const val HARD_COMPACT_THRESHOLD = 10_000
        const val NO_PENDING_ACTIVITY_UPTIME_MS = -1L
    }
}
