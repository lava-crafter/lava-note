package com.lavacrafter.notes.ink.pdf
/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/


import android.content.Context
import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.ink.ScrollDirection
import com.lavacrafter.notes.ink.RenderMemoryCoordinator
import com.lavacrafter.notes.ink.pdf.internal.PdfiumBackend
import com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.LinkedHashMap
import java.util.LinkedHashSet
import java.util.PriorityQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private fun PdfSnapshotRejectionReason.toFailureReason(): PdfRenderFailureReason = when (this) {
    PdfSnapshotRejectionReason.CACHE_BUDGET -> PdfRenderFailureReason.CACHE_PROTECTED_BUDGET
    PdfSnapshotRejectionReason.HARD_CEILING -> PdfRenderFailureReason.CACHE_HARD_CEILING
    PdfSnapshotRejectionReason.BITMAP_TOO_LARGE -> PdfRenderFailureReason.CACHE_TOO_LARGE
    PdfSnapshotRejectionReason.SOURCE_INVALID -> PdfRenderFailureReason.INVALID_SOURCE_OR_PAGE
    PdfSnapshotRejectionReason.BACKEND_DISABLED,
    PdfSnapshotRejectionReason.SOURCE_MISSING,
    PdfSnapshotRejectionReason.SOURCE_REVISION_CHANGED,
    PdfSnapshotRejectionReason.STALE_GENERATION,
    PdfSnapshotRejectionReason.QUEUE_PRUNED -> PdfRenderFailureReason.STALE_OR_CANCELED
}

private fun PdfRenderFailureReason.toRejectionReason(): PdfSnapshotRejectionReason = when (this) {
    PdfRenderFailureReason.OUT_OF_MEMORY -> PdfSnapshotRejectionReason.HARD_CEILING
    PdfRenderFailureReason.RENDER_ERROR -> PdfSnapshotRejectionReason.HARD_CEILING
    PdfRenderFailureReason.INVALID_SOURCE_OR_PAGE -> PdfSnapshotRejectionReason.SOURCE_INVALID
    PdfRenderFailureReason.STALE_OR_CANCELED -> PdfSnapshotRejectionReason.STALE_GENERATION
    PdfRenderFailureReason.CACHE_TOO_LARGE -> PdfSnapshotRejectionReason.BITMAP_TOO_LARGE
    PdfRenderFailureReason.CACHE_PROTECTED_BUDGET -> PdfSnapshotRejectionReason.CACHE_BUDGET
    PdfRenderFailureReason.CACHE_SPECULATIVE_NO_SPACE -> PdfSnapshotRejectionReason.CACHE_BUDGET
    PdfRenderFailureReason.CACHE_HARD_CEILING -> PdfSnapshotRejectionReason.HARD_CEILING
    PdfRenderFailureReason.CACHE_NO_SPACE -> PdfSnapshotRejectionReason.CACHE_BUDGET
}

internal class PdfRenderCoordinator private constructor(
    private val applicationContext: Context,
) {
    companion object {
        private const val TAG: String = "PdfRenderCoordinator"
        private const val FAILURE_COOLDOWN_MS: Long = 2_000L
        private const val DOCUMENT_HOLD_LIMIT: Int = 4
        private const val MAX_ACTIVE_RENDERS: Int = 2
        private const val MAX_IN_FLIGHT_VIEWPORT_REQUESTS_PER_PAGE: Int = 4
        private const val MAX_IN_FLIGHT_VIEWPORT_REQUESTS_TOTAL: Int = 12
        private const val MAX_IN_FLIGHT_BITMAP_BUDGET_RATIO: Float = 0.35f
        private const val OOM_RECOVERY_SINGLE_RENDER_MS: Long = 10_000L

        @Volatile
        private var instance: PdfRenderCoordinator? = null

        fun shared(context: Context? = null): PdfRenderCoordinator? {
            if (!BuildConfig.ENABLE_PDF_BACKEND) {
                return null
            }
            val existing: PdfRenderCoordinator? = instance
            if (existing != null) {
                return existing
            }
            if (context == null) {
                return null
            }
            synchronized(this) {
                val current: PdfRenderCoordinator? = instance
                if (current != null) {
                    return current
                }
                val created = PdfRenderCoordinator(context.applicationContext)
                instance = created
                return created
            }
        }

        fun clearShared() {
            synchronized(this) {
                instance?.shutdown()
                instance = null
            }
        }
    }

    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val backend: PdfiumBackend = PdfiumBackend(applicationContext)
    private val overviewDiskCache = PdfOverviewDiskCache.shared(applicationContext)
    private val documentHandles: LinkedHashMap<PdfSourceRevision, PdfiumDocumentHandle> = LinkedHashMap(16, 0.75f, true)
    private val latestSourceRevisions: ConcurrentHashMap<String, PdfSourceRevision> = ConcurrentHashMap()
    private val requestVersions: ConcurrentHashMap<PdfBitmapCacheKey, AtomicLong> = ConcurrentHashMap()
    private val queuePressureLogCounts: ConcurrentHashMap<String, AtomicLong> = ConcurrentHashMap()
    private val inFlightRequests: ConcurrentHashMap<PdfBitmapCacheKey, Deferred<PdfRenderTaskResult>> = ConcurrentHashMap()
    private val inFlightJobsByKey: ConcurrentHashMap<PdfBitmapCacheKey, PdfRenderJob> = ConcurrentHashMap()
    private val failureCooldowns: ConcurrentHashMap<PdfBitmapCacheKey, Long> = ConcurrentHashMap()
    private val retryJobs: ConcurrentHashMap<PdfBitmapCacheKey, Job> = ConcurrentHashMap()
    private val retryStates: ConcurrentHashMap<PdfBitmapCacheKey, PdfPendingRetry> = ConcurrentHashMap()
    private val retryAttempts: ConcurrentHashMap<PdfBitmapCacheKey, Int> = ConcurrentHashMap()
    private data class PdfVisibleHighQualityRejection(
        val viewportId: Long,
        val generation: Long,
        val reason: PdfSnapshotRejectionReason,
    )
    private val visibleHighQualityRejections =
        ConcurrentHashMap<PdfBitmapCacheKey, PdfVisibleHighQualityRejection>()
    /** Temporary OOM/protected-budget state for the final visible HIGH tile grid. */
    private val highQualityTilePressureStates:
        ConcurrentHashMap<Long, PdfHighQualityTilePressureState> = ConcurrentHashMap()
    private val highQualityTileGridStabilizer = PdfHighQualityTileGridStabilizer()
    private val highQualityTilePressureLock = Any()
    private val viewportContexts: ConcurrentHashMap<Long, PdfViewportContext> = ConcurrentHashMap()
    private val protectedViewports: ConcurrentHashMap<Long, PdfProtectedHighQualityViewport> = ConcurrentHashMap()
    private val visibleFallbackLeases = PdfVisibleFallbackLeaseRegistry()
    private val snapshotGenerationByKey: ConcurrentHashMap<PdfBitmapCacheKey, Long> = ConcurrentHashMap()
    private val cachedSnapshotMetadata: ConcurrentHashMap<PdfBitmapCacheKey, PdfCachedSnapshotMetadata> = ConcurrentHashMap()
    private val sourceValidationResults: ConcurrentHashMap<PdfSourceValidationKey, PdfSourceValidationStatus> = ConcurrentHashMap()
    private val sourceValidationJobs: ConcurrentHashMap<PdfSourceValidationKey, Deferred<PdfSourceValidationStatus>> = ConcurrentHashMap()
    private val snapshotRevisionCounter: AtomicLong = AtomicLong(0L)
    private val snapshotRequestCounter: AtomicLong = AtomicLong(0L)
    private val snapshotCacheHitCounter: AtomicLong = AtomicLong(0L)
    private val bitmapRecycleGuard = PdfBitmapRecycleGuard()
    private val highAdmissionPerformanceTracker = PdfDrawPerformanceTracker()
    private val renderDiagnosticsLock = Any()
    private data class DebugRenderBatchAccumulator(
        var count: Int = 0,
        var durationMs: Long = 0L,
        var maxDurationMs: Long = 0L,
        var bytes: Long = 0L,
    )
    private val renderBatchDiagnostics = LinkedHashMap<String, DebugRenderBatchAccumulator>()
    private val renderSemaphore = Semaphore(MAX_ACTIVE_RENDERS)
    private val queueLock = Any()
    private val memoryAdmissionLock = Any()
    private data class CacheCounters(
        val entries: AtomicLong = AtomicLong(0L),
        val bytes: AtomicLong = AtomicLong(0L),
        val allocationBytes: AtomicLong = AtomicLong(0L),
    )
    private val cacheCounters = PdfRenderQuality.values().associateWith { CacheCounters() }
    @Volatile private var activeRenderCount: Int = 0
    @Volatile private var inFlightReservedBytes: Long = 0L
    @Volatile private var oomRecoveryUntilElapsedMs: Long = 0L
    private val queuedJobsByKey = LinkedHashMap<PdfBitmapCacheKey, PdfRenderJob>()
    private val queuedJobs = PriorityQueue<PdfRenderJob>(PdfRenderQueuePolicy.comparator)
    private val lowQualityKeysByIdentity: ConcurrentHashMap<PdfPageIdentity, LinkedHashSet<PdfBitmapCacheKey>> = ConcurrentHashMap()
    private val mediumQualityKeysByIdentity: ConcurrentHashMap<PdfPageIdentity, LinkedHashSet<PdfBitmapCacheKey>> = ConcurrentHashMap()
    private val nearHighQualityKeysByIdentity: ConcurrentHashMap<PdfPageIdentity, LinkedHashSet<PdfBitmapCacheKey>> = ConcurrentHashMap()
    private val highQualityKeysByIdentity: ConcurrentHashMap<PdfPageIdentity, LinkedHashSet<PdfBitmapCacheKey>> = ConcurrentHashMap()

    private val lowQualityCache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot>
    private val mediumQualityCache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot>
    private val nearHighQualityCache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot>
    private val highQualityCache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot>
    private val lowQualityBudgetBytes: Int
    private val mediumQualityBudgetBytes: Int
    private val nearHighQualityBudgetBytes: Int
    private val highQualityBudgetBytes: Int
    private val processHardCeilingBytes: Long
    private val renderDurationEmaMs = ConcurrentHashMap<PdfRenderQuality, Double>()
    private val retryCounter = AtomicLong(0L)
    private val oomCounter = AtomicLong(0L)
    private val protectedBudgetCounter = AtomicLong(0L)

    private sealed interface PdfRenderTaskResult {
        data class Cached(val snapshot: PdfBitmapSnapshot) : PdfRenderTaskResult
        data class Failed(val reason: PdfRenderFailureReason) : PdfRenderTaskResult
        data object StaleOrCanceled : PdfRenderTaskResult
    }

    private data class PdfPendingRetry(
        val request: PdfRenderRequest,
        val generation: Long,
    )

    private data class PdfScheduleResult(
        val status: PdfSnapshotRequestStatus,
        val rejectionReason: PdfSnapshotRejectionReason? = null,
    )

    init {
        val activityManager = applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val memoryClassMb: Int = activityManager?.memoryClass ?: 128
        val processBudget = RenderMemoryCoordinator.resolveBudget(memoryClassMb)
        processHardCeilingBytes = processBudget.totalBytes.toLong()
        val budgetConfig = PdfRenderQueuePolicy.resolveCacheBudgetConfig(memoryClassMb, processBudget.pdfCacheBytes)
        lowQualityBudgetBytes = budgetConfig.lowQualityBudgetBytes
        mediumQualityBudgetBytes = budgetConfig.mediumQualityBudgetBytes
        nearHighQualityBudgetBytes = budgetConfig.nearHighQualityBudgetBytes
        highQualityBudgetBytes = budgetConfig.highQualityBudgetBytes
        lowQualityCache = buildCache(lowQualityBudgetBytes, PdfRenderQuality.LOW)
        mediumQualityCache = buildCache(mediumQualityBudgetBytes, PdfRenderQuality.MEDIUM)
        // NEAR_HIGH has a soft working-set budget. Its physical ceiling is the same bounded
        // process PDF ceiling used by HIGH so already presented motion coverage is not churned.
        nearHighQualityCache = buildCache(processBudget.totalBytes, PdfRenderQuality.NEAR_HIGH)
        // HIGH has a soft budget but may temporarily grow up to the unified hard ceiling
        // while protected visible coverage is atomically replaced.
        highQualityCache = buildCache(processBudget.totalBytes, PdfRenderQuality.HIGH)
    }

    internal fun resolveCacheBudgetConfig(memoryClassMb: Int): PdfCacheBudgetConfig {
        val processBudget = RenderMemoryCoordinator.resolveBudget(memoryClassMb)
        return PdfRenderQueuePolicy.resolveCacheBudgetConfig(memoryClassMb, processBudget.pdfCacheBytes)
    }

    fun memorySummary(): String {
        val requests = snapshotRequestCounter.get()
        val hitRate = if (requests == 0L) 0f else snapshotCacheHitCounter.get().toFloat() / requests
        val usage = processMemoryUsage()
        return "cache=${cacheSummary()},hitRate=${String.format("%.2f", hitRate)},inFlightReserved=${usage.inFlightBytes}B,retired=${usage.retiredPdfBytes}B,history=${usage.historyBytes}B,total=${usage.totalBytes}B,hardCeiling=${processHardCeilingBytes}B,retries=${retryCounter.get()},oom=${oomCounter.get()},protectedBudget=${protectedBudgetCounter.get()}"
    }

    private fun processMemoryUsage(): PdfProcessMemoryUsage = PdfProcessMemoryUsage(
        pdfResidentBytes = cacheCounters.values.sumOf { it.allocationBytes.get().coerceAtLeast(0L) },
        inFlightBytes = inFlightReservedBytes.coerceAtLeast(0L),
        retiredPdfBytes = bitmapRecycleGuard.retiredByteCount(),
        historyBytes = RenderMemoryCoordinator.currentHistoryResidentBytes(),
    )

    fun shouldAdmitMotionRefinement(request: PdfRenderRequest, pagesPerSecond: Float): Boolean {
        if (request.quality != PdfRenderQuality.NEAR_HIGH) return true
        val estimatedRenderMs = renderDurationEmaMs[PdfRenderQuality.NEAR_HIGH]
            ?: (12.0 + request.widthPx.toLong() * request.heightPx.toLong() * 4.0 / (40.0 * 1024.0 * 1024.0) * 1_000.0)
        val queuedAhead = synchronized(queueLock) { queuedJobsByKey.size + activeRenderCount }
        val estimatedCompletionMs = estimatedRenderMs * (queuedAhead + 1)
        val availableMs = if (pagesPerSecond > 0.05f) (1_000f / pagesPerSecond).coerceIn(80f, 400f) else 300f
        return estimatedCompletionMs <= availableMs
    }

    fun shouldAdmitMediumMotionFallback(request: PdfRenderRequest, pagesPerSecond: Float): Boolean {
        if (request.quality != PdfRenderQuality.MEDIUM) return true
        val estimatedRenderMs = renderDurationEmaMs[PdfRenderQuality.MEDIUM]
            ?: estimateRenderDurationMs(request)
        val queuedAndActiveCount = synchronized(queueLock) { queuedJobsByKey.size + activeRenderCount }
        return PdfRenderQueuePolicy.shouldAdmitMediumMotionFallback(
            estimatedRenderMs = estimatedRenderMs,
            queuedAndActiveCount = queuedAndActiveCount,
            pagesPerSecond = pagesPerSecond,
        )
    }

    private fun estimateRenderDurationMs(request: PdfRenderRequest): Double {
        return 12.0 + request.widthPx.toLong() * request.heightPx.toLong() * 4.0 /
            (40.0 * 1024.0 * 1024.0) * 1_000.0
    }

    private val onSnapshotCachedListeners = LinkedHashSet<(PdfSnapshotCachedEvent) -> Unit>()
    private val onSourceValidationChangedListeners = LinkedHashSet<(PdfPageIdentity) -> Unit>()
    private val onRenderRetryListeners = LinkedHashSet<(PdfRenderRetryEvent) -> Unit>()

    val snapshotRevision: Long
        get() = snapshotRevisionCounter.get()

    fun acquireBitmapDrawPass(): PdfBitmapDrawPass = bitmapRecycleGuard.acquireDrawPass()

    fun setOnSnapshotCachedListener(listener: ((PdfSnapshotCachedEvent) -> Unit)?) {
        synchronized(onSnapshotCachedListeners) {
            onSnapshotCachedListeners.clear()
            if (listener != null) {
                onSnapshotCachedListeners += listener
            }
        }
    }

    fun addOnSnapshotCachedListener(listener: (PdfSnapshotCachedEvent) -> Unit) {
        synchronized(onSnapshotCachedListeners) {
            onSnapshotCachedListeners += listener
        }
    }

    fun removeOnSnapshotCachedListener(listener: (PdfSnapshotCachedEvent) -> Unit) {
        synchronized(onSnapshotCachedListeners) {
            onSnapshotCachedListeners -= listener
        }
    }

    fun addOnSourceValidationChangedListener(listener: (PdfPageIdentity) -> Unit) {
        synchronized(onSourceValidationChangedListeners) { onSourceValidationChangedListeners += listener }
    }

    fun removeOnSourceValidationChangedListener(listener: (PdfPageIdentity) -> Unit) {
        synchronized(onSourceValidationChangedListeners) { onSourceValidationChangedListeners -= listener }
    }

    fun addOnRenderRetryListener(listener: (PdfRenderRetryEvent) -> Unit) {
        synchronized(onRenderRetryListeners) { onRenderRetryListeners += listener }
    }

    fun removeOnRenderRetryListener(listener: (PdfRenderRetryEvent) -> Unit) {
        synchronized(onRenderRetryListeners) { onRenderRetryListeners -= listener }
    }

    fun highQualityCacheBudgetBytes(): Int = highQualityBudgetBytes

    fun activeViewportCount(noteId: Long): Int = protectedViewports.values.count { it.noteId == noteId }.coerceAtLeast(1)

    fun constrainHighQualityTileSize(viewportId: Long, requiredScale: Float, plannedTileSizePx: Int): Int =
        synchronized(highQualityTilePressureLock) {
            val nowUptimeMs = SystemClock.uptimeMillis()
            val pressureState = highQualityTilePressureStates[viewportId]
            val pressureScaleChanged =
                pressureState != null && pressureState.requiredScaleBits != requiredScale.toBits()
            val recoveryReady = pressureState != null &&
                PdfHighQualityTilePressurePolicy.shouldRecover(
                    state = pressureState,
                    requiredScale = requiredScale,
                    nowUptimeMs = nowUptimeMs,
                )
            val allowGrowth = pressureScaleChanged || recoveryReady
            if (allowGrowth) {
                highQualityTilePressureStates.remove(viewportId)
            }
            val pressureCeilingPx = if (pressureState != null && !allowGrowth) {
                pressureState.ceilingPx
            } else {
                plannedTileSizePx
            }
            highQualityTileGridStabilizer.resolve(
                viewportId = viewportId,
                requiredScale = requiredScale,
                plannedTileSizePx = plannedTileSizePx,
                pressureCeilingPx = pressureCeilingPx,
                allowGrowth = allowGrowth,
            )
        }

    private fun debugRenderLog(message: () -> String) {
        if (BuildConfig.DEBUG && Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(TAG, message())
        }
    }

    private fun debugQueuePressureSummary(noteId: Long, kind: String, reason: String) {
        if (!BuildConfig.DEBUG || !Log.isLoggable(TAG, Log.DEBUG)) return
        val key = "$noteId|$kind|$reason"
        val count = queuePressureLogCounts
            .computeIfAbsent(key) { AtomicLong() }
            .incrementAndGet()
        if (count % 128L != 0L) return
        Log.d(TAG, "queuePressureSummary noteId=$noteId kind=$kind reason=$reason count=$count")
    }

    private fun debugRenderBatchEvent(
        noteId: Long,
        quality: PdfRenderQuality,
        kind: String,
        durationMs: Long = 0L,
        bytes: Long = 0L,
    ) {
        if (!BuildConfig.DEBUG || !Log.isLoggable(TAG, Log.DEBUG)) return
        val logLine = synchronized(renderDiagnosticsLock) {
            val key = "$noteId|$quality|$kind"
            val accumulator = renderBatchDiagnostics.getOrPut(key) { DebugRenderBatchAccumulator() }
            accumulator.count += 1
            accumulator.durationMs += durationMs.coerceAtLeast(0L)
            accumulator.maxDurationMs = max(accumulator.maxDurationMs, durationMs)
            accumulator.bytes += bytes.coerceAtLeast(0L)
            if (accumulator.count < 32) {
                null
            } else {
                val averageMs = accumulator.durationMs.toDouble() / accumulator.count
                val result = "renderBatchSummary noteId=$noteId quality=$quality kind=$kind " +
                    "count=${accumulator.count} avgMs=$averageMs maxMs=${accumulator.maxDurationMs} bytes=${accumulator.bytes}"
                renderBatchDiagnostics.remove(key)
                result
            }
        }
        if (logLine != null) Log.d(TAG, logLine)
    }

    private fun debugPdfRasterEvent(
        request: PdfRenderRequest,
        outcome: String,
        durationMs: Long,
        bytes: Long,
        nativeCall: Boolean,
        canceledBeforeStart: Boolean = false,
    ) {
        if (!BuildConfig.DEBUG || !Log.isLoggable(TAG, Log.DEBUG)) return
        Log.d(
            TAG,
            "pdfRasterEvent noteId=${request.identity.noteId} page=${request.identity.pageIndex} " +
                "quality=${request.quality} outcome=$outcome durationMs=${durationMs.coerceAtLeast(0L)} " +
                "bytes=${bytes.coerceAtLeast(0L)} nativeCall=$nativeCall " +
                "canceledBeforeStart=$canceledBeforeStart",
        )
    }

    private fun debugPdfCacheEvent(
        noteId: Long,
        quality: PdfRenderQuality,
        event: String,
        bytes: Long = 0L,
        evicted: Boolean = false,
        protectedEvictionAttempt: Boolean = false,
    ) {
        if (!BuildConfig.DEBUG || !Log.isLoggable(TAG, Log.DEBUG)) return
        val counters = cacheCounters.getValue(quality)
        Log.d(
            TAG,
            "pdfCacheEvent noteId=$noteId quality=$quality event=$event bytes=${bytes.coerceAtLeast(0L)} " +
                "entries=${counters.entries.get().coerceAtLeast(0L)} cacheBytes=${counters.bytes.get().coerceAtLeast(0L)} " +
                "evicted=$evicted protectedEvictionAttempt=$protectedEvictionAttempt",
        )
    }

    private fun debugDecisionLog(message: () -> String) {
        if (BuildConfig.DEBUG && Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(TAG, message())
        }
    }

    fun updateViewportContext(
        noteId: Long,
        currentCanvasPageIndex: Int,
        scrollDirection: ScrollDirection,
        isFastScrolling: Boolean,
        isInteracting: Boolean,
        stableRenderScale: Float,
        generation: Long,
        viewportId: Long = noteId,
    ) {
        val context = PdfViewportContext(
            noteId = noteId,
            currentCanvasPageIndex = currentCanvasPageIndex,
            scrollDirection = scrollDirection,
            isFastScrolling = isFastScrolling,
            isInteracting = isInteracting,
            stableRenderScale = stableRenderScale,
            generation = generation,
            lastUpdatedUptimeMs = SystemClock.elapsedRealtime(),
            viewportId = viewportId,
        )
        synchronized(memoryAdmissionLock) {
            viewportContexts[viewportId] = context
        }
        cancelRetriesForViewport(viewportId, exceptGeneration = generation)
        protectedViewports.compute(viewportId) { _, existing ->
            PdfHighQualityProtectionPolicy.handoff(existing, noteId, generation)
        }
        synchronized(visibleFallbackLeases) {
            visibleFallbackLeases.handoff(viewportId, generation)
        }
        var queuedSummary = ""
        var inFlightSummary = ""
        synchronized(queueLock) {
            pruneQueuedJobsLocked(noteId)
            cancelIrrelevantViewportWorkLocked(noteId, viewportId)
            pumpQueueLocked()
            queuedSummary = queuedJobSummaryLocked(noteId)
            inFlightSummary = inFlightJobSummaryLocked(noteId)
        }
        debugRenderLog {
            "viewportUpdate noteId=$noteId currentCanvasPageIndex=$currentCanvasPageIndex generation=$generation stableRenderScale=$stableRenderScale isInteracting=$isInteracting isFastScrolling=$isFastScrolling queued=$queuedSummary inFlight=$inFlightSummary cache=${cacheSummary()}"
        }
    }

    fun protectVisibleHighQualityRequests(
        viewportId: Long,
        noteId: Long,
        generation: Long,
        frameId: Long,
        requests: Collection<PdfRenderRequest>,
        retainedPresentedKeys: Collection<PdfBitmapCacheKey> = emptySet(),
    ) {
        val requestKeys = requests.asSequence()
            .filter { it.quality == PdfRenderQuality.HIGH && !it.isWholePage }
            .map { it.normalizeViewportRequest().cacheKey() }
            .toCollection(LinkedHashSet())
        val allowedPresentedSources = requestKeys.mapTo(linkedSetOf()) { key ->
            key.identity to key.sourceRevision
        }
        val filteredRetainedPresentedKeys = retainedPresentedKeys.filter { key ->
            key.identity.noteId == noteId &&
                (key.quality == PdfRenderQuality.HIGH || key.quality == PdfRenderQuality.NEAR_HIGH) &&
                !key.isWholePage &&
                (key.identity to key.sourceRevision) in allowedPresentedSources
        }
        protectedViewports.compute(viewportId) { _, existing ->
            PdfHighQualityProtectionPolicy.protect(
                previous = existing,
                noteId = noteId,
                generation = generation,
                frameId = frameId,
                requestKeys = requestKeys,
                retainedPresentedKeys = filteredRetainedPresentedKeys,
            )
        }
        visibleHighQualityRejections.entries.removeIf { (key, rejection) ->
            rejection.viewportId == viewportId &&
                (key !in requestKeys || rejection.generation != generation)
        }
    }

    fun hasOutstandingVisibleHighQualityDemand(viewportId: Long): Boolean {
        val requestKeys = protectedViewports[viewportId]?.currentRequestKeys.orEmpty()
        if (requestKeys.isEmpty()) return false
        return requestKeys
            .groupBy { it.identity to it.sourceRevision }
            .any { (identityAndRevision, pageRequests) ->
                val (identity, sourceRevision) = identityAndRevision
                val coverageIndex = capturePageCoverageIndex(identity, sourceRevision)
                PdfVisibleHighDemandPolicy.hasOutstandingDemand(pageRequests) { requestKey ->
                    coverageIndex.resolveHighQuality(requestKey)
                }
            }
    }

    fun hasCompletePublishedVisibleHighQualityDemand(viewportId: Long): Boolean {
        val requestKeys = protectedViewports[viewportId]?.currentRequestKeys.orEmpty()
        return requestKeys.isNotEmpty() && !hasOutstandingVisibleHighQualityDemand(viewportId)
    }

    /**
     * Returns whether the current viewport still has foreground HIGH work actively queued or
     * rendering.  Coverage alone cannot answer this: a settled viewport may need many bounded
     * batches, and the next batch should only be requested after the current one has drained.
     */
    fun hasOutstandingVisibleHighQualityWork(viewportId: Long): Boolean {
        val currentGeneration = viewportContexts[viewportId]?.generation ?: return false
        fun isCurrentForegroundHigh(job: PdfRenderJob): Boolean {
            val request = job.request
            return job.generation == currentGeneration &&
                request.viewportId == viewportId &&
                request.quality == PdfRenderQuality.HIGH &&
                !request.isWholePage &&
                request.visible &&
                request.requestClass == PdfRenderRequestClass.VISIBLE_FOREGROUND
        }
        synchronized(queueLock) {
            return queuedJobs.any(::isCurrentForegroundHigh) ||
                inFlightJobsByKey.values.any(::isCurrentForegroundHigh)
        }
    }

    /** Includes delayed retry and permanent blocks, so a missing tile cannot drive a hot loop. */
    fun hasPendingVisibleHighQualityWork(viewportId: Long): Boolean {
        if (hasOutstandingVisibleHighQualityWork(viewportId)) return true
        val generation = viewportContexts[viewportId]?.generation ?: return false
        if (retryStates.values.any {
                it.request.viewportId == viewportId &&
                    it.generation == generation &&
                    it.request.quality == PdfRenderQuality.HIGH &&
                    it.request.requestClass == PdfRenderRequestClass.VISIBLE_FOREGROUND
            }
        ) return true
        return protectedViewports[viewportId]?.currentRequestKeys.orEmpty().any { key ->
            val rejection = visibleHighQualityRejections[key]
            rejection?.viewportId == viewportId && rejection.generation == generation
        }
    }

    /** Clears retry/cooldown state only after the published visible HIGH demand is complete. */
    fun clearVisibleHighQualityRetriesIfComplete(viewportId: Long): Boolean {
        val requestKeys = protectedViewports[viewportId]?.currentRequestKeys.orEmpty()
        if (requestKeys.isEmpty() || hasOutstandingVisibleHighQualityDemand(viewportId)) return false
        cancelRetriesForViewport(viewportId)
        visibleHighQualityRejections.entries.removeIf { it.value.viewportId == viewportId }
        return true
    }

    fun clearViewport(viewportId: Long) {
        protectedViewports.remove(viewportId)
        visibleHighQualityRejections.entries.removeIf { it.value.viewportId == viewportId }
        synchronized(memoryAdmissionLock) {
            viewportContexts.remove(viewportId)
        }
        synchronized(visibleFallbackLeases) {
            visibleFallbackLeases.clear(viewportId)
        }
        cancelViewportHighQualityWork(viewportId = viewportId)
        cancelNearHighWork(viewportId)
        cancelRetriesForViewport(viewportId)
        synchronized(highQualityTilePressureLock) {
            highQualityTilePressureStates.remove(viewportId)
            highQualityTileGridStabilizer.clear(viewportId)
        }
    }

    /**
     * The visible whole-page fallback remains drawable while HIGH tiles catch up.
     * It may still be released by explicit memory trimming, but ordinary cache
     * admission must not turn a low-to-HIGH transition into a loading flash.
     */
    fun protectVisibleFallbackSnapshot(
        viewportId: Long,
        generation: Long,
        snapshot: PdfBitmapSnapshot,
    ) {
        if (!snapshot.cacheKey.isWholePage || snapshot.bitmap.isRecycled) return
        synchronized(visibleFallbackLeases) {
            visibleFallbackLeases.protect(viewportId, generation, snapshot.cacheKey)
        }
    }

    fun cancelNearHighWork(viewportId: Long, includeVisible: Boolean = true) {
        synchronized(queueLock) {
            queuedJobsByKey.entries.toList().forEach { (key, job) ->
                if (job.request.viewportId == viewportId &&
                    job.request.quality == PdfRenderQuality.NEAR_HIGH &&
                    (includeVisible || !job.request.visible)
                ) {
                    queuedJobsByKey.remove(key)?.let(queuedJobs::remove)
                }
            }
        }
        inFlightRequests.entries.forEach { (key, deferred) ->
            val job = inFlightJobsByKey[key] ?: return@forEach
            if (job.request.viewportId == viewportId &&
                job.request.quality == PdfRenderQuality.NEAR_HIGH &&
                (includeVisible || !job.request.visible)
            ) {
                deferred.cancel()
                inFlightRequests.remove(key, deferred)
                inFlightJobsByKey.remove(key)
            }
        }
    }

    fun peekSnapshot(request: PdfRenderRequest): PdfBitmapSnapshot? {
        val normalizedRequest: PdfRenderRequest = request.normalizeViewportRequest()
        val exactKey: PdfBitmapCacheKey = normalizedRequest.cacheKey()
        cacheFor(normalizedRequest.quality).let { cache ->
            synchronized(cache) {
                cache.get(exactKey)?.let { snapshot ->
                    return snapshot
                }
            }
        }

        if (normalizedRequest.quality == PdfRenderQuality.HIGH) {
            findHighQualityViewportFallback(normalizedRequest, exactKey)?.let { return it }

            // During pinch zoom the requested scale often advances before an exact
            // render finishes. Reuse any overlapping PDF snapshot instead of
            // flashing back to the paper background for that frame.
            findAnyHighQualityFallback(normalizedRequest)?.let { return it }
        }

        // Lower-quality requests may reuse nearby snapshots.
        findViewportFallback(normalizedRequest, exactKey)?.let { return it }
        return findWholePageFallback(normalizedRequest)
    }

    fun areSnapshotsAvailable(keys: Set<PdfBitmapCacheKey>): Boolean {
        if (keys.isEmpty()) return false
        return keys.all { key ->
            val cache = cacheFor(key.quality)
            synchronized(cache) {
                val snapshot = cache.get(key)
                snapshot != null && !snapshot.bitmap.isRecycled
            }
        }
    }

    fun snapshotsForKeys(keys: Set<PdfBitmapCacheKey>): List<PdfBitmapSnapshot> {
        return keys.mapNotNull { key ->
            val cache = cacheFor(key.quality)
            synchronized(cache) {
                cache.get(key)?.takeUnless { it.bitmap.isRecycled }
            }
        }
    }

    fun peekHighQualitySnapshot(request: PdfRenderRequest): PdfBitmapSnapshot? {
        val normalizedRequest: PdfRenderRequest = request.normalizeViewportRequest()
        val exactKey: PdfBitmapCacheKey = normalizedRequest.cacheKey()
        synchronized(highQualityCache) {
            highQualityCache.get(exactKey)?.let { snapshot ->
                return snapshot
            }
        }
        return resolveHighQualityCoverage(normalizedRequest)
            .takeIf { it.isComplete }
            ?.coveredRegions
            ?.firstOrNull()
            ?.snapshot
    }

    /** Captures one immutable HIGH/NEAR_HIGH cache view for a complete page draw pass. */
    fun capturePageCoverageIndex(
        identity: PdfPageIdentity,
        sourceRevision: PdfSourceRevision,
        targetRegion: PdfPageTileRect? = null,
    ): PdfPageCoverageIndex {
        val highSnapshots = snapshotsForIdentityAndRevision(
            cache = highQualityCache,
            index = highQualityKeysByIdentity,
            identity = identity,
            sourceRevision = sourceRevision,
        )
        val nearHighSnapshots = snapshotsForIdentityAndRevision(
            cache = nearHighQualityCache,
            index = nearHighQualityKeysByIdentity,
            identity = identity,
            sourceRevision = sourceRevision,
        )
        return PdfPageCoverageIndex.create(
            identity = identity,
            sourceRevision = sourceRevision,
            highSnapshots = highSnapshots,
            nearHighSnapshots = nearHighSnapshots,
            targetRegion = targetRegion,
        )
    }

    /**
     * Compatibility entry point for non-draw callers. PageBackgroundRenderer must capture one
     * PdfPageCoverageIndex and reuse it for every visible tile in the current draw pass.
     */
    fun resolveHighQualityCoverage(request: PdfRenderRequest): PdfResolvedHighQualityCoverage {
        val normalizedRequest = request.normalizeViewportRequest()
        val highSnapshots = snapshotsForIdentityAndRevision(
            cache = highQualityCache,
            index = highQualityKeysByIdentity,
            identity = normalizedRequest.identity,
            sourceRevision = normalizedRequest.sourceRevision,
        )
        return PdfPageCoverageIndex.create(
            identity = normalizedRequest.identity,
            sourceRevision = normalizedRequest.sourceRevision,
            highSnapshots = highSnapshots,
            nearHighSnapshots = emptyList(),
        ).resolveHighQuality(normalizedRequest)
    }

    fun resolveNearHighQualityCoverage(request: PdfRenderRequest): PdfResolvedHighQualityCoverage {
        val normalizedRequest = request.normalizeViewportRequest()
        return capturePageCoverageIndex(
            identity = normalizedRequest.identity,
            sourceRevision = normalizedRequest.sourceRevision,
        ).resolveNearHighQuality(normalizedRequest)
    }

    fun resolveHighQualityCoverageFromKeys(
        targetRegion: PdfPageTileRect,
        keys: Set<PdfBitmapCacheKey>,
    ): PdfResolvedHighQualityCoverage {
        val snapshotsByKey = keys.mapNotNull { key ->
            val cache = cacheFor(key.quality)
            synchronized(cache) { cache.get(key)?.takeUnless { it.bitmap.isRecycled } }
        }.associateBy { it.cacheKey }
        val coverage = PdfPageTileCoverageResolver.resolveAnyScale(
            targetRegion = targetRegion,
            candidates = snapshotsByKey.keys,
        )
        return PdfResolvedHighQualityCoverage(
            coveredRegions = coverage.coveredRegions.mapNotNull { region ->
                snapshotsByKey[region.cacheKey]?.let { PdfResolvedSnapshotCoverage(it, region.region) }
            },
            uncoveredRegions = coverage.uncoveredRegions,
        )
    }

    /** Display-only HIGH/NEAR_HIGH coverage; never use this as final HIGH demand. */
    fun resolvePresentedQualityCoverageFromKeys(
        targetRegion: PdfPageTileRect,
        keys: Set<PdfBitmapCacheKey>,
    ): PdfResolvedHighQualityCoverage {
        val snapshotsByKey = keys.mapNotNull { key ->
            val cache = cacheFor(key.quality)
            synchronized(cache) { cache.get(key)?.takeUnless { it.bitmap.isRecycled } }
        }.associateBy { it.cacheKey }
        val coverage = PdfPageTileCoverageResolver.resolvePresentedQuality(targetRegion, snapshotsByKey.keys)
        return PdfResolvedHighQualityCoverage(
            coveredRegions = coverage.coveredRegions.mapNotNull { region ->
                snapshotsByKey[region.cacheKey]?.let { PdfResolvedSnapshotCoverage(it, region.region) }
            },
            uncoveredRegions = coverage.uncoveredRegions,
        )
    }

    private fun findViewportFallback(
        request: PdfRenderRequest,
        requestKey: PdfBitmapCacheKey,
    ): PdfBitmapSnapshot? {
        if (request.isWholePage) {
            return null
        }
        val minScale = request.scaleBucket * minFallbackScaleRatio(request.quality, isWholePage = false)
        val candidates = candidateSnapshotsForIdentity(request.identity, request.quality).filter { snapshot ->
            val key = snapshot.cacheKey
            key.sourceRevision == request.sourceRevision && !key.isWholePage &&
                key.scaleBucket >= minScale && overlapDocumentArea(requestKey, key) > 0f
        }

        return candidates.maxByOrNull { snapshot ->
            val key = snapshot.cacheKey
            val overlapScore = overlapDocumentArea(requestKey, key).roundToInt().toLong()
            val qualityBonus = if (key.quality == request.quality) 1_000_000_000L else 0L
            val scalePenalty = (abs(key.scaleBucket - request.scaleBucket) * 10_000f).roundToInt().toLong()
            val offsetPenalty = (abs(key.offsetX - requestKey.offsetX) + abs(key.offsetY - requestKey.offsetY)).toLong()
            qualityBonus + overlapScore - scalePenalty - offsetPenalty
        }
    }

    private fun findHighQualityViewportFallback(
        request: PdfRenderRequest,
        requestKey: PdfBitmapCacheKey,
    ): PdfBitmapSnapshot? {
        if (request.isWholePage) {
            return null
        }
        val candidates = snapshotsForIdentity(highQualityCache, highQualityKeysByIdentity, request.identity).filter { snapshot ->
            val key = snapshot.cacheKey
            key.sourceRevision == request.sourceRevision && !key.isWholePage &&
                key.scaleBucket >= request.scaleBucket && overlapDocumentArea(requestKey, key) > 0f
        }
        return candidates.maxByOrNull { snapshot ->
            val key = snapshot.cacheKey
            val scalePenalty = abs(key.scaleBucket - request.scaleBucket) * 10_000f
            overlapDocumentArea(requestKey, key) - scalePenalty
        }
    }

    private fun findWholePageFallback(request: PdfRenderRequest): PdfBitmapSnapshot? {
        val identity = request.identity
        val minScaleRatio = minFallbackScaleRatio(request.quality, request.isWholePage)
        val minScale = request.scaleBucket * minScaleRatio
        val candidates = candidateSnapshotsForIdentity(identity, request.quality).filter { snapshot ->
            val key = snapshot.cacheKey
            key.sourceRevision == request.sourceRevision && key.isWholePage && key.scaleBucket >= minScale
        }

        // Phase 4 prefers any usable cached whole-page PDF coverage over blank paper.
        return candidates
            .maxByOrNull { it.cacheKey.scaleBucket }
    }

    private fun findAnyHighQualityFallback(request: PdfRenderRequest): PdfBitmapSnapshot? {
        val highQualitySnapshots = snapshotsForIdentity(highQualityCache, highQualityKeysByIdentity, request.identity)
            .filter { it.cacheKey.sourceRevision == request.sourceRevision }
        val wholePageCandidates = highQualitySnapshots.filter { it.cacheKey.isWholePage }
        val viewportCandidates = highQualitySnapshots.filter { snapshot ->
            !snapshot.cacheKey.isWholePage && !request.isWholePage && overlapDocumentArea(request.cacheKey(), snapshot.cacheKey) > 0f
        }

        if (wholePageCandidates.isNotEmpty()) {
            return wholePageCandidates.maxByOrNull { it.cacheKey.scaleBucket }
        }
        return viewportCandidates.maxByOrNull { snapshot ->
            val key = snapshot.cacheKey
            overlapDocumentArea(request.cacheKey(), key) - abs(key.scaleBucket - request.scaleBucket) * 10_000f
        }
    }

    private fun minFallbackScaleRatio(
        quality: PdfRenderQuality,
        isWholePage: Boolean,
    ): Float {
        return when {
            quality == PdfRenderQuality.HIGH && !isWholePage -> 0.95f
            quality == PdfRenderQuality.HIGH -> 0.9f
            quality == PdfRenderQuality.LOW && isWholePage -> 0.4f
            isWholePage -> 0.7f
            else -> 0.9f
        }
    }

    private fun overlapDocumentArea(first: PdfBitmapCacheKey, second: PdfBitmapCacheKey): Float {
        val firstScale = first.scaleBucket.coerceAtLeast(0.001f)
        val secondScale = second.scaleBucket.coerceAtLeast(0.001f)
        val firstLeft = -first.offsetX / firstScale
        val firstTop = -first.offsetY / firstScale
        val firstRight = (first.widthPx - first.offsetX) / firstScale
        val firstBottom = (first.heightPx - first.offsetY) / firstScale
        val secondLeft = -second.offsetX / secondScale
        val secondTop = -second.offsetY / secondScale
        val secondRight = (second.widthPx - second.offsetX) / secondScale
        val secondBottom = (second.heightPx - second.offsetY) / secondScale
        val left = max(firstLeft, secondLeft)
        val top = max(firstTop, secondTop)
        val right = min(firstRight, secondRight)
        val bottom = min(firstBottom, secondBottom)
        if (right <= left || bottom <= top) {
            return 0f
        }
        return (right - left) * (bottom - top)
    }

    fun requestSnapshot(request: PdfRenderRequest): PdfSnapshotRequestResult {
        snapshotRequestCounter.incrementAndGet()
        if (!BuildConfig.ENABLE_PDF_BACKEND) {
            return rejectedResult(request, PdfSnapshotRejectionReason.BACKEND_DISABLED)
        }
        if (!request.sourceFile.exists()) {
            return rejectedResult(request, PdfSnapshotRejectionReason.SOURCE_MISSING)
        }

        val normalizedRequest: PdfRenderRequest = request.normalizeViewportRequest()
        val exactKey: PdfBitmapCacheKey = normalizedRequest.cacheKey()
        val cache = cacheFor(normalizedRequest.quality)
        val exactSnapshot: PdfBitmapSnapshot? = synchronized(cache) {
            cache.get(exactKey)
        }
        
        if (exactSnapshot != null) {
            visibleHighQualityRejections.remove(exactKey)
            snapshotCacheHitCounter.incrementAndGet()
            debugPdfCacheEvent(normalizedRequest.identity.noteId, normalizedRequest.quality, "hit")
            return PdfSnapshotRequestResult(PdfSnapshotRequestStatus.CACHE_HIT, exactSnapshot)
        }
        reusableLowWholePageSnapshot(normalizedRequest)?.let { snapshot ->
            visibleHighQualityRejections.remove(exactKey)
            snapshotCacheHitCounter.incrementAndGet()
            debugPdfCacheEvent(normalizedRequest.identity.noteId, normalizedRequest.quality, "hit")
            return PdfSnapshotRequestResult(PdfSnapshotRequestStatus.CACHE_HIT, snapshot)
        }
        debugPdfCacheEvent(normalizedRequest.identity.noteId, normalizedRequest.quality, "miss")
        val scheduled = schedule(normalizedRequest, cacheMissKnown = true)
        if (scheduled.status == PdfSnapshotRequestStatus.CACHE_HIT) {
            visibleHighQualityRejections.remove(exactKey)
            snapshotCacheHitCounter.incrementAndGet()
            debugPdfCacheEvent(normalizedRequest.identity.noteId, normalizedRequest.quality, "hit")
        }
        val failureAt = failureCooldowns[exactKey]
        val result = PdfSnapshotRequestResult(
            status = scheduled.status,
            retryAtUptimeMs = if (scheduled.status == PdfSnapshotRequestStatus.COOLDOWN && failureAt != null) {
                val remainingMs = (FAILURE_COOLDOWN_MS - (SystemClock.elapsedRealtime() - failureAt)).coerceAtLeast(1L)
                SystemClock.uptimeMillis() + remainingMs
            } else {
                null
            },
            rejectionReason = scheduled.rejectionReason,
        )
        if (result.status == PdfSnapshotRequestStatus.REJECTED) {
            handleRequestRejection(normalizedRequest, result)
        }
        return result
    }

    suspend fun awaitSnapshot(request: PdfRenderRequest): PdfBitmapSnapshot? {
        val normalizedRequest = request.normalizeViewportRequest()
        val cacheKey = normalizedRequest.cacheKey()
        
        val existing = peekSnapshot(normalizedRequest)
        if (existing != null) return existing
        
        schedule(normalizedRequest)
        
        // Poll for the snapshot to appear in cache
        val timeoutMs = 2000L
        val startTime = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - startTime < timeoutMs) {
            val snapshot = peekSnapshot(normalizedRequest)
            if (snapshot != null) return snapshot
            kotlinx.coroutines.delay(50)
        }
        return null
    }


    fun prefetch(request: PdfRenderRequest) {
        if (!BuildConfig.ENABLE_PDF_BACKEND) {
            return
        }
        if (!request.sourceFile.exists()) {
            return
        }
        schedule(request.normalizeViewportRequest())
    }

    fun prefetchIfAccepted(request: PdfRenderRequest): Boolean {
        if (!BuildConfig.ENABLE_PDF_BACKEND || !request.sourceFile.exists()) return false
        return schedule(request.normalizeViewportRequest()).status == PdfSnapshotRequestStatus.ENQUEUED
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun validateSource(
        identity: PdfPageIdentity,
        sourceFile: File,
        expectedWidth: Float,
        expectedHeight: Float,
    ): PdfSourceValidationStatus {
        if (!BuildConfig.ENABLE_PDF_BACKEND || !sourceFile.exists()) return PdfSourceValidationStatus.INVALID
        val sourceRevision = PdfSourceRevision.from(sourceFile)
        observeSourceRevision(sourceRevision)
        val key = PdfSourceValidationKey(
            identity = identity,
            sourceRevision = sourceRevision,
            expectedWidthBits = expectedWidth.toBits(),
            expectedHeightBits = expectedHeight.toBits(),
        )
        sourceValidationResults[key]?.let { return it }
        synchronized(sourceValidationJobs) {
            sourceValidationResults[key]?.let { return it }
            if (sourceValidationJobs[key] == null) {
                val job = scope.async {
                    val handle = obtainDocument(sourceFile, sourceRevision)
                    val dimensions = handle?.let { backend.getPageDimensions(it, identity.pageIndex) }
                    if (dimensions != null &&
                        abs(dimensions.width.toFloat() - expectedWidth) <= 0.5f &&
                        abs(dimensions.height.toFloat() - expectedHeight) <= 0.5f
                    ) {
                        PdfSourceValidationStatus.VALID
                    } else {
                        PdfSourceValidationStatus.INVALID
                    }
                }
                sourceValidationJobs[key] = job
                job.invokeOnCompletion {
                    val result = runCatching { job.getCompleted() }.getOrDefault(PdfSourceValidationStatus.INVALID)
                    if (!sourceValidationJobs.remove(key, job)) return@invokeOnCompletion
                    sourceValidationResults[key] = result
                    val listeners = synchronized(onSourceValidationChangedListeners) {
                        onSourceValidationChangedListeners.toList()
                    }
                    listeners.forEach { listener -> listener(identity) }
                }
            }
        }
        return PdfSourceValidationStatus.PENDING
    }

    fun clear(noteId: Long? = null) {
        snapshotRevisionCounter.incrementAndGet()
        clearCache(lowQualityCache, noteId)
        clearCache(mediumQualityCache, noteId)
        clearCache(nearHighQualityCache, noteId)
        clearCache(highQualityCache, noteId)
        synchronized(queueLock) {
            if (noteId == null) {
                queuedJobs.clear()
                queuedJobsByKey.clear()
            } else {
                val keysToRemove = queuedJobsByKey.keys.filter { it.identity.noteId == noteId }
                keysToRemove.forEach { key -> queuedJobsByKey.remove(key)?.let { queuedJobs.remove(it) } }
            }
        }

        if (noteId == null) {
            failureCooldowns.clear()
            retryJobs.values.forEach { it.cancel() }
            retryJobs.clear()
            retryStates.clear()
            retryAttempts.clear()
            visibleHighQualityRejections.clear()
            synchronized(highQualityTilePressureLock) {
                highQualityTilePressureStates.clear()
                highQualityTileGridStabilizer.clear()
            }
            inFlightRequests.values.forEach { deferred -> deferred.cancel() }
            inFlightRequests.clear()
            inFlightJobsByKey.clear()
            requestVersions.clear()
            synchronized(memoryAdmissionLock) { viewportContexts.clear() }
            protectedViewports.clear()
            synchronized(visibleFallbackLeases) { visibleFallbackLeases.clear() }
            snapshotGenerationByKey.clear()
            sourceValidationJobs.values.forEach { it.cancel() }
            sourceValidationJobs.clear()
            sourceValidationResults.clear()
            latestSourceRevisions.clear()
            queuePressureLogCounts.clear()
            highAdmissionPerformanceTracker.clear()
            synchronized(renderDiagnosticsLock) { renderBatchDiagnostics.clear() }
            synchronized(documentHandles) {
                documentHandles.values.forEach { handle -> handle.close() }
                documentHandles.clear()
            }
            return
        }

        inFlightRequests.entries.removeIf { (key, deferred) ->
            val shouldRemove: Boolean = key.identity.noteId == noteId
            if (shouldRemove) {
                deferred.cancel()
                inFlightJobsByKey.remove(key)
            }
            shouldRemove
        }
        requestVersions.keys.removeIf { key -> key.identity.noteId == noteId }
        failureCooldowns.keys.removeIf { key -> key.identity.noteId == noteId }
        retryStates.entries.toList().forEach { (key, state) ->
            if (state.request.identity.noteId == noteId) {
                retryStates.remove(key)
                retryJobs.remove(key)?.cancel()
                retryAttempts.remove(key)
            }
        }
        visibleHighQualityRejections.keys.removeIf { it.identity.noteId == noteId }
        val removedViewportIds = synchronized(memoryAdmissionLock) {
            viewportContexts.entries.filter { it.value.noteId == noteId }.map { it.key }.also {
            viewportContexts.entries.removeIf { it.value.noteId == noteId }
            }
        }
        val protectedViewportIds = protectedViewports.entries
            .filter { it.value.noteId == noteId }
            .map { it.key }
        protectedViewports.entries.removeIf { it.value.noteId == noteId }
        synchronized(highQualityTilePressureLock) {
            (removedViewportIds + protectedViewportIds).distinct().forEach {
                highQualityTilePressureStates.remove(it)
                highQualityTileGridStabilizer.clear(it)
            }
        }
        synchronized(visibleFallbackLeases) { visibleFallbackLeases.clearNote(noteId) }
        snapshotGenerationByKey.keys.removeIf { it.identity.noteId == noteId }
        sourceValidationJobs.entries.removeIf { (key, job) ->
            if (key.identity.noteId == noteId) job.cancel()
            key.identity.noteId == noteId
        }
        sourceValidationResults.keys.removeIf { it.identity.noteId == noteId }
        synchronized(documentHandles) {
            val iterator = documentHandles.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (belongsToNote(entry.key, noteId)) {
                    entry.value.close()
                    iterator.remove()
                }
            }
        }
    }

    fun cancelNonLowQualityWork(noteId: Long? = null) {
        synchronized(queueLock) {
            val queuedKeys = queuedJobsByKey.keys.toList()
            queuedKeys.forEach { key ->
                if (key.quality == PdfRenderQuality.LOW) {
                    return@forEach
                }
                if (noteId != null && key.identity.noteId != noteId) {
                    return@forEach
                }
                queuedJobsByKey.remove(key)?.let { queuedJobs.remove(it) }
            }
        }
        inFlightRequests.entries.forEach { entry ->
            val key = entry.key
            if (key.quality == PdfRenderQuality.LOW) {
                return@forEach
            }
            if (noteId != null && key.identity.noteId != noteId) {
                return@forEach
            }
            entry.value.cancel()
            inFlightRequests.remove(key, entry.value)
            inFlightJobsByKey.remove(key)
        }
    }

    fun cancelViewportHighQualityWork(
        noteId: Long? = null,
        viewportId: Long? = null,
        includeForeground: Boolean = true,
    ) {
        var queuedSummary = ""
        var inFlightSummary = ""
        synchronized(queueLock) {
            val queuedEntries = queuedJobsByKey.entries.toList()
            queuedEntries.forEach { (key, job) ->
                if (!PdfRenderQueuePolicy.matchesViewportCancellation(job, noteId, viewportId, includeForeground)) return@forEach
                queuedJobsByKey.remove(key)?.let { queuedJobs.remove(it) }
            }
            queuedSummary = queuedJobSummaryLocked(noteId)
            inFlightSummary = inFlightJobSummaryLocked(noteId)
        }
        inFlightRequests.entries.forEach { entry ->
            val key = entry.key
            val job = inFlightJobsByKey[key] ?: return@forEach
            if (!PdfRenderQueuePolicy.matchesViewportCancellation(job, noteId, viewportId, includeForeground)) return@forEach
            entry.value.cancel()
            inFlightRequests.remove(key, entry.value)
            inFlightJobsByKey.remove(key)
        }
        synchronized(queueLock) {
            queuedSummary = queuedJobSummaryLocked(noteId)
            inFlightSummary = inFlightJobSummaryLocked(noteId)
        }
        debugRenderLog {
            "cancelViewportHighQualityWork complete noteId=$noteId queued=$queuedSummary inFlight=$inFlightSummary cache=${cacheSummary()}"
        }
    }

    @Suppress("DEPRECATION")
    fun trimMemory(level: Int) {
        when (level) {
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
            ComponentCallbacks2.TRIM_MEMORY_MODERATE -> {
                synchronized(queueLock) {
                    queuedJobs.clear()
                    queuedJobsByKey.clear()
                }
                inFlightRequests.values.forEach { it.cancel() }
                clear()
            }

            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                synchronized(queueLock) {
                    queuedJobs.clear()
                    queuedJobsByKey.clear()
                }
                clearQualityCache(highQualityCache, PdfRenderQuality.HIGH, noteId = null)
                clearQualityCache(nearHighQualityCache, PdfRenderQuality.NEAR_HIGH, noteId = null)
                clearQualityCache(mediumQualityCache, PdfRenderQuality.MEDIUM, noteId = null)
                trimLowQualityCacheTo((lowQualityBudgetBytes / 2).coerceAtLeast(4 * 1024 * 1024))
            }

            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                trimCacheByDistance(PdfRenderQuality.HIGH, highQualityCache, highQualityBudgetBytes / 2)
                trimCacheByDistance(PdfRenderQuality.NEAR_HIGH, nearHighQualityCache, nearHighQualityBudgetBytes / 2)
                trimCacheByDistance(PdfRenderQuality.MEDIUM, mediumQualityCache, (mediumQualityBudgetBytes * 0.7f).roundToInt())
            }
        }
    }

    fun shutdown() {
        scope.cancel()
        clear()
    }

    private fun schedule(
        request: PdfRenderRequest,
        cacheMissKnown: Boolean = false,
    ): PdfScheduleResult {
        if (PdfSourceRevision.from(request.sourceFile) != request.sourceRevision) {
            return PdfScheduleResult(
                PdfSnapshotRequestStatus.REJECTED,
                PdfSnapshotRejectionReason.SOURCE_REVISION_CHANGED,
            )
        }
        observeSourceRevision(request.sourceRevision)
        val cacheKey: PdfBitmapCacheKey = request.cacheKey()
        val cache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot> = cacheFor(request.quality)
        if (!PdfRenderQueuePolicy.canAdmitSnapshot(request.widthPx, request.heightPx, cache.maxSize())) {
            return PdfScheduleResult(
                PdfSnapshotRequestStatus.REJECTED,
                PdfSnapshotRejectionReason.BITMAP_TOO_LARGE,
            )
        }
        if (!cacheMissKnown) {
            synchronized(cache) {
                if (cache.get(cacheKey) != null) {
                    return PdfScheduleResult(PdfSnapshotRequestStatus.CACHE_HIT)
                }
            }
        }
        if (hasReusableLowWholePageSnapshot(request)) {
            return PdfScheduleResult(PdfSnapshotRequestStatus.CACHE_HIT)
        }
        if (request.quality == PdfRenderQuality.HIGH && !request.isWholePage &&
            resolveHighQualityCoverage(request).isComplete
        ) {
            return PdfScheduleResult(PdfSnapshotRequestStatus.CACHE_HIT)
        }

        val failureAt: Long? = failureCooldowns[cacheKey]
        if (failureAt != null && SystemClock.elapsedRealtime() - failureAt < FAILURE_COOLDOWN_MS) {
            return PdfScheduleResult(PdfSnapshotRequestStatus.COOLDOWN)
        }

        synchronized(queueLock) {
            val viewportContext = viewportContextForRequest(request)
            val job = PdfRenderJob(
                request = request,
                priority = computePriority(request, viewportContext),
                generation = viewportContext?.generation ?: 0L,
                distanceToViewport = pageDistanceToViewport(request, viewportContext),
                directionBias = directionBias(request, viewportContext),
                enqueuedAtUptimeMs = SystemClock.elapsedRealtime(),
            )
            val inFlight = inFlightRequests[cacheKey]
            if (inFlight != null) {
                val inFlightJob = inFlightJobsByKey[cacheKey]
                if (inFlightJob == null || !PdfRenderQueuePolicy.shouldSupersedeInFlightJob(inFlightJob, job)) {
                    return PdfScheduleResult(PdfSnapshotRequestStatus.IN_FLIGHT)
                }
                // Invalidate before cancellation so the backend's non-suspending callback
                // can stop Pdfium even if cancellation is observed between queue operations.
                requestVersions.computeIfAbsent(cacheKey) { AtomicLong(0L) }.incrementAndGet()
                inFlight.cancel()
                inFlightRequests.remove(cacheKey, inFlight)
                inFlightJobsByKey.remove(cacheKey, inFlightJob)
            }
            val existing = queuedJobsByKey[cacheKey]
            if (existing != null && !PdfRenderQueuePolicy.shouldReplaceQueuedJob(existing, job)) {
                return PdfScheduleResult(PdfSnapshotRequestStatus.IN_FLIGHT)
            }
            if (existing != null) {
                queuedJobs.remove(existing)
            }
            queuedJobsByKey[cacheKey] = job
            queuedJobs.add(job)
            pruneQueuedJobsLocked(request.identity.noteId)
            pumpQueueLocked()
            return if (queuedJobsByKey.containsKey(cacheKey) || inFlightRequests.containsKey(cacheKey)) {
                PdfScheduleResult(PdfSnapshotRequestStatus.ENQUEUED)
            } else {
                PdfScheduleResult(
                    PdfSnapshotRequestStatus.REJECTED,
                    PdfSnapshotRejectionReason.QUEUE_PRUNED,
                )
            }
        }
    }

    private fun pumpQueueLocked() {
        while (activeRenderCount < resolvedMaxActiveRendersLocked()) {
            val activeSpeculativeCount = inFlightJobsByKey.values.count {
                it.request.requestClass.isSpeculative
            }
            val nextJob = pollNextRunnableJobLocked(activeSpeculativeCount) ?: return
            launchRenderLocked(nextJob)
        }
    }

    /** queueLock must be held. */
    private fun resolvedMaxActiveRendersLocked(): Int {
        if (SystemClock.elapsedRealtime() < oomRecoveryUntilElapsedMs) return 1
        val processLimit = PdfRenderMemoryPolicy.maxActiveRenders(processMemoryUsage(), processHardCeilingBytes)
        val highCacheBytes = synchronized(highQualityCache) { highQualityCache.size().toLong() }
        return PdfRenderQueuePolicy.maxActiveRendersForHighBudget(
            processLimit = processLimit,
            highCacheBytes = highCacheBytes,
            highBudgetBytes = highQualityBudgetBytes,
        )
    }

    private fun pollNextRunnableJobLocked(activeSpeculativeCount: Int): PdfRenderJob? {
        val temporarilyBlocked = ArrayList<PdfRenderJob>()
        while (queuedJobs.isNotEmpty()) {
            val job = queuedJobs.poll() ?: run {
                queuedJobs.addAll(temporarilyBlocked)
                return null
            }
            val key = job.request.cacheKey()
            val trackedJob = queuedJobsByKey[key]
            if (trackedJob !== job) {
                continue
            }
            if (!PdfRenderQueuePolicy.canLaunch(job.request.requestClass, activeSpeculativeCount)) {
                temporarilyBlocked += job
                continue
            }
            val inFlightBudget = ((lowQualityBudgetBytes + mediumQualityBudgetBytes + nearHighQualityBudgetBytes + highQualityBudgetBytes) *
                MAX_IN_FLIGHT_BITMAP_BUDGET_RATIO).toLong()
            if (activeRenderCount > 0 && inFlightReservedBytes + job.estimatedBytes > inFlightBudget) {
                temporarilyBlocked += job
                continue
            }
            if (!PdfRenderMemoryPolicy.canReserve(processMemoryUsage(), job.estimatedBytes, processHardCeilingBytes)) {
                if (isVisibleWork(job.request)) {
                    reclaimForVisibleWorkLocked(job.request.cacheKey(), job.estimatedBytes)
                }
                if (!PdfRenderMemoryPolicy.canReserve(processMemoryUsage(), job.estimatedBytes, processHardCeilingBytes)) {
                    temporarilyBlocked += job
                    continue
                }
            }
            queuedJobsByKey.remove(key)
            if (inFlightRequests[key] != null) {
                continue
            }
            if (shouldDropJobLocked(job)) {
                continue
            }
            val cache = cacheFor(job.request.quality)
            val cached = synchronized(cache) { cache.get(key) }
            if (cached != null) {
                continue
            }
            if (job.request.requestClass.isSpeculative) {
                val canFitWithoutEviction = synchronized(cache) {
                    val existingBytes = cache.get(key)?.bitmap?.byteCount?.toLong() ?: 0L
                    PdfRenderQueuePolicy.canInsertWithoutEviction(
                        currentBytes = cache.size().toLong(),
                        existingBytes = existingBytes,
                        incomingBytes = PdfRenderQueuePolicy.estimatedBitmapBytes(
                            job.request.widthPx,
                            job.request.heightPx,
                        ),
                        maxBytes = PdfRenderQueuePolicy.speculativeLimitBytes(
                            job.request.quality,
                            softBudgetBytesFor(job.request.quality),
                            cache.maxSize(),
                        ),
                    )
                }
                if (!canFitWithoutEviction) {
                    continue
                }
            }
            queuedJobs.addAll(temporarilyBlocked)
            return job
        }
        queuedJobs.addAll(temporarilyBlocked)
        return null
    }

    private fun isVisibleWork(request: PdfRenderRequest): Boolean =
        request.visible && !request.requestClass.isSpeculative

    /** queueLock must be held. */
    private fun reclaimForVisibleWorkLocked(incomingKey: PdfBitmapCacheKey, incomingBytes: Long) {
        queuedJobsByKey.values.toList()
            .filter { it.request.requestClass.isSpeculative }
            .forEach(::removeQueuedJobLocked)
        inFlightJobsByKey.entries.toList()
            .filter { (_, job) -> job.request.requestClass.isSpeculative }
            .forEach { (key, _) -> inFlightRequests[key]?.cancel() }

        evictCachedKeysMatching { key, metadata ->
            metadata?.speculative == true && key !in protectedHighQualityKeys()
        }
        if (PdfRenderMemoryPolicy.canReserve(processMemoryUsage(), incomingBytes, processHardCeilingBytes)) return

        listOf(
            PdfRenderQuality.LOW to lowQualityCache,
            PdfRenderQuality.MEDIUM to mediumQualityCache,
            PdfRenderQuality.NEAR_HIGH to nearHighQualityCache,
        ).forEach { (_, cache) ->
            evictCachedKeys(cache) { key ->
                !isCurrentlyVisibleCacheKey(key) && cachedSnapshotMetadata[key]?.speculative != true
            }
            if (PdfRenderMemoryPolicy.canReserve(processMemoryUsage(), incomingBytes, processHardCeilingBytes)) return
        }

        val protectedKeys = protectedHighQualityKeys()
        val replaceableRetained = PdfRetainedHighQualityReplacementPolicy.replacementVictims(
            incomingKey = incomingKey,
            cachedHighKeys = synchronized(highQualityCache) { highQualityCache.snapshot().keys },
            protectedViewports = protectedViewports.values,
        )
        evictCachedKeys(highQualityCache) { key ->
            key != incomingKey && (key !in protectedKeys || key in replaceableRetained)
        }
    }

    private fun evictCachedKeysMatching(predicate: (PdfBitmapCacheKey, PdfCachedSnapshotMetadata?) -> Boolean) {
        listOf(lowQualityCache, mediumQualityCache, nearHighQualityCache, highQualityCache).forEach { cache ->
            evictCachedKeys(cache) { key -> predicate(key, cachedSnapshotMetadata[key]) }
        }
    }

    private fun evictCachedKeys(
        cache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot>,
        predicate: (PdfBitmapCacheKey) -> Boolean,
    ) {
        synchronized(cache) {
            cache.snapshot().keys
                .filter(predicate)
                .sortedWith(
                    compareBy<PdfBitmapCacheKey> { key ->
                        PdfRenderMemoryPolicy.retentionRank(
                            cachedSnapshotMetadata[key],
                            visibleLease = key in protectedHighQualityKeys(),
                        )
                    }.thenByDescending { key -> evictionScore(key, key.quality) },
                )
                .forEach { key -> cache.remove(key) }
        }
    }

    private fun isCurrentlyVisibleCacheKey(key: PdfBitmapCacheKey): Boolean {
        if (key in protectedHighQualityKeys()) return true
        if (isVisibleFallbackLease(key)) return true
        if (key.quality == PdfRenderQuality.NEAR_HIGH && !key.isWholePage) {
            return isCurrentNearHighSpatialDemand(key) || isExactCurrentGenerationNearHighBootstrap(key)
        }
        val metadata = cachedSnapshotMetadata[key] ?: return false
        val context = viewportContexts[metadata.viewportId] ?: return false
        return metadata.visible && PdfGenerationRelevancePolicy.accepts(
            noteId = key.identity.noteId,
            canvasPageIndex = metadata.canvasPageIndex,
            viewportId = metadata.viewportId,
            quality = key.quality,
            requestClass = metadata.requestClass,
            jobGeneration = metadata.generation,
            currentViewport = context,
        )
    }

    private fun currentHighRequestKeys(): Set<PdfBitmapCacheKey> = protectedViewports.values
        .flatMapTo(LinkedHashSet()) { it.currentRequestKeys }

    private fun isCurrentNearHighSpatialDemand(key: PdfBitmapCacheKey): Boolean =
        PdfNearHighAdmissionPolicy.isCurrentSpatialDemand(key, currentHighRequestKeys())

    /** A just-rendered visible tile may arrive before the first draw publishes HIGH demand. */
    private fun isExactCurrentGenerationNearHighBootstrap(key: PdfBitmapCacheKey): Boolean {
        val metadata = cachedSnapshotMetadata[key] ?: return false
        return isExactCurrentGenerationNearHighBootstrap(metadata)
    }

    private fun isExactCurrentGenerationNearHighBootstrap(metadata: PdfCachedSnapshotMetadata): Boolean {
        val context = viewportContexts[metadata.viewportId] ?: return false
        // Once draw has published HIGH regions for this viewport, all NEAR_HIGH retention must
        // be spatial. This short bootstrap only bridges completion before that first draw.
        return PdfNearHighAdmissionPolicy.isExactCurrentGenerationBootstrap(
            metadataVisible = metadata.visible,
            cachedGeneration = metadata.generation,
            currentGeneration = context.generation,
            hasPublishedCurrentHighDemand = protectedViewports[metadata.viewportId]
                ?.currentRequestKeys
                ?.isNotEmpty() == true,
        )
    }

    private fun shouldDropJobLocked(job: PdfRenderJob): Boolean {
        return dropReasonForJobLocked(job) != null
    }

    private fun dropReasonForJobLocked(job: PdfRenderJob): String? {
        val context = if (job.request.viewportId == 0L) null else viewportContexts[job.request.viewportId]
        return PdfRenderQueuePolicy.dropReason(job, context)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun launchRenderLocked(job: PdfRenderJob) {
        val cacheKey = job.request.cacheKey()
        val versionedKey: PdfBitmapCacheKey = cacheKey
        val version: Long = requestVersions.computeIfAbsent(versionedKey) { AtomicLong(0L) }.incrementAndGet()
        activeRenderCount += 1
        inFlightReservedBytes += job.estimatedBytes
        val deferred: Deferred<PdfRenderTaskResult> = scope.async {
            renderSnapshot(job.request, versionedKey, version, job.generation)
        }
        val previous: Deferred<PdfRenderTaskResult>? = inFlightRequests.putIfAbsent(cacheKey, deferred)
        if (previous != null) {
            activeRenderCount = (activeRenderCount - 1).coerceAtLeast(0)
            inFlightReservedBytes = (inFlightReservedBytes - job.estimatedBytes).coerceAtLeast(0L)
            deferred.cancel()
            return
        }
        inFlightJobsByKey[cacheKey] = job
        deferred.invokeOnCompletion { cause ->
            val result = if (cause == null) deferred.getCompleted() else PdfRenderTaskResult.StaleOrCanceled
            synchronized(queueLock) {
                inFlightRequests.remove(cacheKey, deferred)
                inFlightJobsByKey.remove(cacheKey, job)
                activeRenderCount = (activeRenderCount - 1).coerceAtLeast(0)
                inFlightReservedBytes = (inFlightReservedBytes - job.estimatedBytes).coerceAtLeast(0L)
            }
            handleRenderTaskResult(job, result)
            synchronized(queueLock) {
                pumpQueueLocked()
            }
            debugRenderBatchEvent(
                noteId = job.request.identity.noteId,
                quality = job.request.quality,
                kind = "complete",
            )
        }
    }

    private fun pruneQueuedJobsLocked(noteId: Long) {
        val hasViewportContext = viewportContexts.values.any { it.noteId == noteId }
        val queuedForNote = queuedJobsByKey.values.filter { it.request.identity.noteId == noteId }

        queuedForNote
            .filter { !it.request.isWholePage }
            .groupBy { it.request.identity }
            .values
            .forEach { jobsForPage ->
                if (jobsForPage.size > MAX_IN_FLIGHT_VIEWPORT_REQUESTS_PER_PAGE) {
                    PdfRenderQueuePolicy.jobsToDrop(jobsForPage, MAX_IN_FLIGHT_VIEWPORT_REQUESTS_PER_PAGE)
                        .forEach { removeQueuedJobLocked(it, reason = "page_limit") }
                }
            }

        val removableViewportJobs = queuedForNote.filter { !it.request.isWholePage }

        if (removableViewportJobs.size > MAX_IN_FLIGHT_VIEWPORT_REQUESTS_TOTAL) {
            PdfRenderQueuePolicy.jobsToDrop(removableViewportJobs, MAX_IN_FLIGHT_VIEWPORT_REQUESTS_TOTAL)
                .forEach { removeQueuedJobLocked(it, reason = "viewport_limit") }
        }

        if (hasViewportContext) {
            queuedForNote.filter { shouldDropJobLocked(it) }.forEach { job ->
                removeQueuedJobLocked(job, reason = dropReasonForJobLocked(job) ?: "irrelevant")
            }
        }
    }

    private fun cancelIrrelevantViewportWorkLocked(noteId: Long, viewportId: Long) {
        val context = viewportContexts[viewportId] ?: return
        inFlightRequests.entries.forEach { (key, deferred) ->
            if (key.identity.noteId != noteId) {
                return@forEach
            }
            val job = inFlightJobsByKey[key] ?: return@forEach
            if (job.request.viewportId != viewportId) return@forEach
            if (!PdfGenerationRelevancePolicy.accepts(job.request, job.generation, context)) {
                deferred.cancel()
                inFlightRequests.remove(key, deferred)
                inFlightJobsByKey.remove(key)
            }
        }
    }

    private fun removeQueuedJobLocked(job: PdfRenderJob, reason: String? = null) {
        val key = job.request.cacheKey()
        val tracked = queuedJobsByKey[key]
        if (tracked === job) {
            queuedJobsByKey.remove(key)
        }
        queuedJobs.remove(job)
        if (reason != null) {
            if (reason == "page_limit" || reason == "viewport_limit") {
                debugQueuePressureSummary(
                    noteId = job.request.identity.noteId,
                    kind = "pruned",
                    reason = reason,
                )
            } else {
                debugRenderLog {
                    "queuePruned noteId=${job.request.identity.noteId} page=${job.request.identity.pageIndex} " +
                        "viewportId=${job.request.viewportId} generation=${job.generation} quality=${job.request.quality} " +
                        "requestClass=${job.request.requestClass} reason=$reason"
                }
            }
        }
    }

    private fun viewportDistanceScore(first: PdfBitmapCacheKey, second: PdfBitmapCacheKey): Float {
        val overlapPenalty = if (overlapDocumentArea(first, second) > 0f) -1_000_000f else 0f
        val firstScale = first.scaleBucket.coerceAtLeast(0.001f)
        val secondScale = second.scaleBucket.coerceAtLeast(0.001f)
        val firstCenterX = ((-first.offsetX / firstScale) + ((first.widthPx - first.offsetX) / firstScale)) * 0.5f
        val firstCenterY = ((-first.offsetY / firstScale) + ((first.heightPx - first.offsetY) / firstScale)) * 0.5f
        val secondCenterX = ((-second.offsetX / secondScale) + ((second.widthPx - second.offsetX) / secondScale)) * 0.5f
        val secondCenterY = ((-second.offsetY / secondScale) + ((second.heightPx - second.offsetY) / secondScale)) * 0.5f
        return overlapPenalty + abs(firstCenterX - secondCenterX) + abs(firstCenterY - secondCenterY)
    }

    private fun computePriority(
        request: PdfRenderRequest,
        viewportContext: PdfViewportContext?,
    ): Int {
        val distance = pageDistanceToViewport(request, viewportContext)
        val directionBias = directionBias(request, viewportContext)
        val zoomedOutFallbackMode = viewportContext?.let { context ->
            context.isInteracting || context.isFastScrolling || context.stableRenderScale < 1.0f
        } == true
        val basePriority = when {
            request.requestClass == PdfRenderRequestClass.VISIBLE_FOREGROUND -> 120
            zoomedOutFallbackMode && request.requestClass == PdfRenderRequestClass.VISIBLE_FALLBACK &&
                request.quality == PdfRenderQuality.LOW -> 115
            request.requestClass == PdfRenderRequestClass.VISIBLE_FALLBACK -> 105
            // Whole-page LOW is the nearby safety net. Keep it ahead of a MEDIUM
            // upgrade for the same neighborhood, but below all visible work.
            request.requestClass == PdfRenderRequestClass.NEARBY_PREFETCH && request.quality == PdfRenderQuality.LOW -> 70
            request.requestClass == PdfRenderRequestClass.NEARBY_PREFETCH && request.quality == PdfRenderQuality.MEDIUM -> 60
            request.requestClass == PdfRenderRequestClass.NEARBY_PREFETCH -> 50
            request.quality == PdfRenderQuality.HIGH && !request.isWholePage -> 90
            request.quality == PdfRenderQuality.NEAR_HIGH && !request.isWholePage ->
                if (request.requestClass == PdfRenderRequestClass.MOTION_REFINEMENT) 108 else 82
            request.quality == PdfRenderQuality.MEDIUM -> if (directionBias > 0) 80 else 60
            request.quality == PdfRenderQuality.LOW -> if (distance <= 4f) 40 else 10
            else -> 20
        }
        return basePriority - distance.roundToInt().coerceAtLeast(0)
    }

    private fun viewportContextForRequest(request: PdfRenderRequest): PdfViewportContext? {
        if (request.viewportId != 0L) {
            viewportContexts[request.viewportId]?.let { return it }
        }
        return viewportContexts.values
            .asSequence()
            .filter { it.noteId == request.identity.noteId }
            .minWithOrNull(
                compareBy<PdfViewportContext> { abs(request.canvasPageIndex - it.currentCanvasPageIndex) }
                    .thenByDescending { it.lastUpdatedUptimeMs }
            )
    }

    private fun latestViewportContext(noteId: Long): PdfViewportContext? {
        return viewportContexts.values
            .asSequence()
            .filter { it.noteId == noteId }
            .maxByOrNull { it.lastUpdatedUptimeMs }
    }

    private fun queuedJobSummaryLocked(noteId: Long? = null): String {
        val jobs = queuedJobsByKey.values.filter { noteId == null || it.request.identity.noteId == noteId }
        return buildJobSummary(jobs)
    }

    private fun inFlightJobSummaryLocked(noteId: Long? = null): String {
        val jobs = inFlightJobsByKey.values.filter { noteId == null || it.request.identity.noteId == noteId }
        return buildJobSummary(jobs)
    }

    private fun buildJobSummary(jobs: Collection<PdfRenderJob>): String {
        val low = jobs.count { it.request.quality == PdfRenderQuality.LOW }
        val medium = jobs.count { it.request.quality == PdfRenderQuality.MEDIUM }
        val nearHigh = jobs.count { it.request.quality == PdfRenderQuality.NEAR_HIGH }
        val high = jobs.count { it.request.quality == PdfRenderQuality.HIGH }
        return "L=$low,M=$medium,NH=$nearHigh,H=$high,total=${jobs.size}"
    }

    private fun cacheSummary(): String {
        return "LOW=${cacheBucketSummary(PdfRenderQuality.LOW)}/${bytesToMb(lowQualityBudgetBytes)}MB,MEDIUM=${cacheBucketSummary(PdfRenderQuality.MEDIUM)}/${bytesToMb(mediumQualityBudgetBytes)}MB,NEAR=${cacheBucketSummary(PdfRenderQuality.NEAR_HIGH)}/soft=${bytesToMb(nearHighQualityBudgetBytes)}MB,physical=${bytesToMb(nearHighQualityCache.maxSize())}MB,HIGH=${cacheBucketSummary(PdfRenderQuality.HIGH)}/${bytesToMb(highQualityBudgetBytes)}MB"
    }

    private fun cacheBucketSummary(quality: PdfRenderQuality): String {
        val counters = cacheCounters.getValue(quality)
        return "${counters.entries.get()}e/${bytesToMb(counters.bytes.get().coerceAtLeast(0L).toInt())}MB"
    }

    private fun bytesToMb(bytes: Int): String {
        return String.format("%.1f", bytes / (1024f * 1024f))
    }

    private fun pageDistanceToViewport(
        request: PdfRenderRequest,
        viewportContext: PdfViewportContext?,
    ): Float {
        return canvasPageDistance(
            requestCanvasPageIndex = request.canvasPageIndex,
            currentCanvasPageIndex = viewportContext?.currentCanvasPageIndex,
        )
    }

    private fun directionBias(
        request: PdfRenderRequest,
        viewportContext: PdfViewportContext?,
    ): Int {
        val context = viewportContext ?: return 0
        val delta = request.canvasPageIndex - context.currentCanvasPageIndex
        return when (context.scrollDirection) {
            ScrollDirection.Down -> when {
                delta > 0 -> 1
                delta < 0 -> -1
                else -> 0
            }

            ScrollDirection.Up -> when {
                delta < 0 -> 1
                delta > 0 -> -1
                else -> 0
            }

            ScrollDirection.None -> 0
        }
    }

    private suspend fun renderSnapshot(
        request: PdfRenderRequest,
        versionedKey: PdfBitmapCacheKey,
        version: Long,
        generation: Long,
    ): PdfRenderTaskResult {
        if (!isCurrent(versionedKey, version)) {
            return PdfRenderTaskResult.StaleOrCanceled
        }

        overviewDiskCache.read(request)?.let { diskSnapshot ->
            if (!isCurrent(versionedKey, version) || !isGenerationRelevant(request, generation)) {
                diskSnapshot.bitmap.recycleIfNeeded()
                return PdfRenderTaskResult.StaleOrCanceled
            }
            return when (val admission = putSnapshot(diskSnapshot, generation, request)) {
                PdfCacheAdmissionResult.ADMITTED -> PdfRenderTaskResult.Cached(diskSnapshot)
                else -> PdfRenderTaskResult.Failed(admission.toFailureReason())
            }
        }

        val handle: PdfiumDocumentHandle? = obtainDocument(request.sourceFile, request.sourceRevision)
        if (handle == null) {
            return PdfRenderTaskResult.Failed(PdfRenderFailureReason.RENDER_ERROR)
        }

        try {
            if (!isCurrent(versionedKey, version) || !isGenerationRelevant(request, generation)) {
                return PdfRenderTaskResult.StaleOrCanceled
            }
            if (handle.pageCount > 0 && request.identity.pageIndex !in 0 until handle.pageCount) {
                Log.w(TAG, "Skipping out-of-range pageIndex=${request.identity.pageIndex} pageCount=${handle.pageCount}")
                return PdfRenderTaskResult.Failed(PdfRenderFailureReason.INVALID_SOURCE_OR_PAGE)
            }
            when (val renderResult = renderSnapshotForQuality(handle, request, versionedKey, version)) {
                is PdfRenderTaskResult.Cached -> {
                    val snapshot = renderResult.snapshot
                    if (!currentCoroutineContext().isActive || !isGenerationRelevant(request, generation)) {
                        snapshot.bitmap.recycleIfNeeded()
                        return PdfRenderTaskResult.StaleOrCanceled
                    }
                    return when (val admission = putSnapshot(snapshot, generation, request)) {
                        PdfCacheAdmissionResult.ADMITTED -> {
                            overviewDiskCache.write(snapshot)
                            PdfRenderTaskResult.Cached(snapshot)
                        }
                        else -> PdfRenderTaskResult.Failed(admission.toFailureReason())
                    }
                }
                is PdfRenderTaskResult.Failed -> return renderResult
                PdfRenderTaskResult.StaleOrCanceled -> return renderResult
            }
        } finally {
            trimDocumentCache()
        }
    }

    private suspend fun renderSnapshotForQuality(
        handle: PdfiumDocumentHandle,
        request: PdfRenderRequest,
        versionedKey: PdfBitmapCacheKey,
        version: Long,
    ): PdfRenderTaskResult {
        return renderSemaphore.withPermit {
            withContext(Dispatchers.IO) {
            if (!isCurrent(versionedKey, version)) {
                debugPdfRasterEvent(
                    request = request,
                    outcome = "canceled",
                    durationMs = 0L,
                    bytes = 0L,
                    nativeCall = false,
                    canceledBeforeStart = true,
                )
                return@withContext PdfRenderTaskResult.StaleOrCanceled
            }
            if (!currentCoroutineContext().isActive) {
                debugPdfRasterEvent(
                    request = request,
                    outcome = "canceled",
                    durationMs = 0L,
                    bytes = 0L,
                    nativeCall = false,
                    canceledBeforeStart = true,
                )
                return@withContext PdfRenderTaskResult.StaleOrCanceled
            }
            val renderStartMs = SystemClock.elapsedRealtime()
            val renderJob = currentCoroutineContext()[Job]
            val nativeResult = backend.renderPage(
                handle = handle,
                pageIndex = request.identity.pageIndex,
                widthPx = request.widthPx,
                heightPx = request.heightPx,
                renderScale = request.actualScaleBucket,
                offsetX = request.offsetX,
                offsetY = request.offsetY,
                isCanceled = { renderJob?.isActive != true || !isCurrent(versionedKey, version) },
            )
            val backendResult = PdfBackendRenderResultPolicy.discardIfStale(
                result = nativeResult,
                isCurrent = isCurrent(versionedKey, version) && currentCoroutineContext().isActive,
            )
            val renderDurationMs = SystemClock.elapsedRealtime() - renderStartMs
            renderDurationEmaMs.compute(request.quality) { _, previous ->
                if (previous == null) renderDurationMs.toDouble() else previous * 0.8 + renderDurationMs * 0.2
            }
            val renderedBytes = (backendResult as? PdfBackendRenderResult.Success)?.bitmap?.byteCount ?: 0
            val rasterOutcome = when (backendResult) {
                is PdfBackendRenderResult.Success -> "completed"
                PdfBackendRenderResult.StaleOrCanceled -> "canceled"
                PdfBackendRenderResult.InvalidSourceOrPage,
                PdfBackendRenderResult.OutOfMemory,
                is PdfBackendRenderResult.RenderError,
                -> "failed"
            }
            debugPdfRasterEvent(
                request = request,
                outcome = rasterOutcome,
                durationMs = renderDurationMs,
                bytes = renderedBytes.toLong(),
                nativeCall = true,
            )
            debugRenderBatchEvent(
                noteId = request.identity.noteId,
                quality = request.quality,
                kind = "raster",
                durationMs = renderDurationMs,
                bytes = renderedBytes.toLong(),
            )
            when (backendResult) {
                is PdfBackendRenderResult.Success -> {
                    val bitmap = backendResult.bitmap
                if (!isCurrent(versionedKey, version)) {
                    bitmap.recycleIfNeeded()
                        return@withContext PdfRenderTaskResult.StaleOrCanceled
                }
                if (!currentCoroutineContext().isActive) {
                    bitmap.recycleIfNeeded()
                        return@withContext PdfRenderTaskResult.StaleOrCanceled
                }
                    return@withContext PdfRenderTaskResult.Cached(
                        PdfBitmapSnapshot(
                            cacheKey = request.cacheKey(),
                            bitmap = bitmap,
                            renderWidthPx = bitmap.width,
                            renderHeightPx = bitmap.height,
                            createdAtUptimeMs = SystemClock.elapsedRealtime(),
                        ),
                    )
                }
                PdfBackendRenderResult.OutOfMemory ->
                    return@withContext PdfRenderTaskResult.Failed(PdfRenderFailureReason.OUT_OF_MEMORY)
                is PdfBackendRenderResult.RenderError ->
                    return@withContext PdfRenderTaskResult.Failed(PdfRenderFailureReason.RENDER_ERROR)
                PdfBackendRenderResult.InvalidSourceOrPage ->
                    return@withContext PdfRenderTaskResult.Failed(PdfRenderFailureReason.INVALID_SOURCE_OR_PAGE)
                PdfBackendRenderResult.StaleOrCanceled ->
                    return@withContext PdfRenderTaskResult.StaleOrCanceled
            }
            }
        }
    }

    private fun putSnapshot(
        snapshot: PdfBitmapSnapshot,
        generation: Long,
        request: PdfRenderRequest,
    ): PdfCacheAdmissionResult {
        val result = synchronized(memoryAdmissionLock) {
            putSnapshotUnderMemoryAdmission(snapshot, generation, request)
        }
        if (result == PdfCacheAdmissionResult.ADMITTED) {
            debugRenderBatchEvent(
                noteId = snapshot.cacheKey.identity.noteId,
                quality = snapshot.cacheKey.quality,
                kind = "cachePut",
                bytes = snapshot.bitmap.byteCount.toLong(),
            )
            val event = PdfSnapshotCachedEvent(
                cacheKey = snapshot.cacheKey,
                viewportId = request.viewportId,
                generation = generation,
                requestClass = request.requestClass,
                visible = request.visible,
                canvasPageIndex = request.canvasPageIndex,
            )
            val listeners = synchronized(onSnapshotCachedListeners) { onSnapshotCachedListeners.toList() }
            listeners.forEach { listener -> listener(event) }
        }
        return result
    }

    /** memoryAdmissionLock must be held before any cache monitor. */
    private fun putSnapshotUnderMemoryAdmission(
        snapshot: PdfBitmapSnapshot,
        generation: Long,
        request: PdfRenderRequest,
    ): PdfCacheAdmissionResult {
        if (!isGenerationRelevant(request, generation)) {
            snapshot.bitmap.recycleIfNeeded()
            return PdfCacheAdmissionResult.STALE_OR_CANCELED
        }
        val cache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot> = cacheFor(snapshot.cacheKey.quality)
        val metadata = PdfCachedSnapshotMetadata(
            requestClass = request.requestClass,
            visible = request.visible,
            nearVisible = request.nearVisible,
            viewportId = request.viewportId,
            generation = generation,
            canvasPageIndex = request.canvasPageIndex,
        )
        val incomingBytes = snapshot.bitmap.allocationByteCount.toLong()
        val existingAllocationBytes = synchronized(cache) {
            cache.get(snapshot.cacheKey)?.bitmap?.allocationByteCount?.toLong() ?: 0L
        }
        val usageBeforeIncoming = processMemoryUsage().let { usage ->
            usage.copy(
                pdfResidentBytes = (usage.pdfResidentBytes - existingAllocationBytes).coerceAtLeast(0L),
                inFlightBytes = (usage.inFlightBytes - request.reservedBitmapBytes()).coerceAtLeast(0L),
            )
        }
        synchronized(cache) {
            if (!PdfRenderQueuePolicy.canAdmitSnapshot(snapshot.bitmap.byteCount, cache.maxSize())) {
                snapshot.bitmap.recycleIfNeeded()
                return PdfCacheAdmissionResult.TOO_LARGE
            }
            if (request.requestClass.isSpeculative) {
                val existingBytes = cache.get(snapshot.cacheKey)?.bitmap?.byteCount?.toLong() ?: 0L
                if (!PdfRenderQueuePolicy.canInsertWithoutEviction(
                        currentBytes = cache.size().toLong(),
                        existingBytes = existingBytes,
                        incomingBytes = snapshot.bitmap.byteCount.toLong(),
                        maxBytes = PdfRenderQueuePolicy.speculativeLimitBytes(
                            snapshot.cacheKey.quality,
                            softBudgetBytesFor(snapshot.cacheKey.quality),
                            cache.maxSize(),
                        ),
                    )
                ) {
                    snapshot.bitmap.recycleIfNeeded()
                    return PdfCacheAdmissionResult.SPECULATIVE_NO_SPACE
                }
            } else {
                when (snapshot.cacheKey.quality) {
                    PdfRenderQuality.HIGH -> Unit
                    PdfRenderQuality.NEAR_HIGH -> {
                        val nearHighAdmission = makeRoomForNearHighSnapshotLocked(
                            cache, snapshot, metadata, usageBeforeIncoming,
                        )
                        if (nearHighAdmission != NearHighAdmission.ADMITTED) {
                            snapshot.bitmap.recycleIfNeeded()
                            return PdfCacheAdmissionResult.PROTECTED_BUDGET
                        }
                    }
                    PdfRenderQuality.LOW, PdfRenderQuality.MEDIUM -> if (!makeRoomForRegularSnapshotLocked(cache, snapshot)) {
                        snapshot.bitmap.recycleIfNeeded()
                        return PdfCacheAdmissionResult.NO_SPACE
                    }
                }
            }
            if (!PdfRenderMemoryPolicy.canReserve(usageBeforeIncoming, incomingBytes, processHardCeilingBytes)) {
                snapshot.bitmap.recycleIfNeeded()
                return PdfCacheAdmissionResult.HARD_CEILING
            }
            val highQualityAdmission = if (
                snapshot.cacheKey.quality == PdfRenderQuality.HIGH &&
                !request.requestClass.isSpeculative
            ) {
                val admissionStartNanos = if (BuildConfig.DEBUG && Log.isLoggable(TAG, Log.DEBUG)) {
                    SystemClock.elapsedRealtimeNanos()
                } else {
                    0L
                }
                val admission = makeRoomForHighQualitySnapshotLocked(cache, snapshot, metadata, usageBeforeIncoming)
                if (admissionStartNanos != 0L) {
                    val durationMs = (SystemClock.elapsedRealtimeNanos() - admissionStartNanos).coerceAtLeast(0L) / 1_000_000f
                    highAdmissionPerformanceTracker.record(durationMs)?.let { summary ->
                        Log.d(
                            TAG,
                            "highAdmissionSummary samples=${summary.sampleCount} p50Ms=${summary.p50Ms} " +
                                "p95Ms=${summary.p95Ms} maxMs=${summary.maxMs} over16Ms=${summary.over16MsCount} " +
                                "over32Ms=${summary.over32MsCount} decision=$admission cacheEntries=${cache.snapshot().size}",
                        )
                    }
                }
                admission
            } else {
                HighQualityAdmission.ADMITTED
            }
            if (highQualityAdmission != HighQualityAdmission.ADMITTED) {
                snapshot.bitmap.recycleIfNeeded()
                return when (highQualityAdmission) {
                    HighQualityAdmission.TOO_LARGE -> PdfCacheAdmissionResult.TOO_LARGE
                    HighQualityAdmission.PROTECTED_BUDGET -> PdfCacheAdmissionResult.PROTECTED_BUDGET
                    HighQualityAdmission.ADMITTED -> error("unreachable")
                }
            }
            cachedSnapshotMetadata[snapshot.cacheKey] = metadata
            cache.put(snapshot.cacheKey, snapshot)
            val counters = cacheCounters.getValue(snapshot.cacheKey.quality)
            counters.entries.incrementAndGet()
            counters.bytes.addAndGet(snapshot.bitmap.byteCount.toLong())
            counters.allocationBytes.addAndGet(snapshot.bitmap.allocationByteCount.toLong())
        }
        snapshotGenerationByKey[snapshot.cacheKey] = generation
        indexCacheKey(snapshot.cacheKey)
        trimCacheByDistance(snapshot.cacheKey.quality, cache, cache.maxSize())
        snapshotRevisionCounter.incrementAndGet()
        recordVisibleHighQualityAdmission(request)
        debugPdfCacheEvent(
            noteId = snapshot.cacheKey.identity.noteId,
            quality = snapshot.cacheKey.quality,
            event = "put",
            bytes = snapshot.bitmap.byteCount.toLong(),
        )
        return PdfCacheAdmissionResult.ADMITTED
    }

    private enum class HighQualityAdmission { ADMITTED, TOO_LARGE, PROTECTED_BUDGET }
    private enum class NearHighAdmission { ADMITTED, PROTECTED_BUDGET }

    private data class HighQualityEvictionCandidate(
        val key: PdfBitmapCacheKey,
        val originalIndex: Int,
        val hasNoViewportContext: Boolean,
        val isIrrelevantToViewport: Boolean,
        val evictionScore: Long,
    )

    /**
     * NEAR_HIGH's configured budget is a soft target. Never evict a tile that was actually
     * presented in a retained viewport merely to keep this target; reclaim stale/disjoint work
     * first and let the unified process ceiling bound the remaining visible working set.
     */
    private fun makeRoomForNearHighSnapshotLocked(
        cache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot>,
        snapshot: PdfBitmapSnapshot,
        metadata: PdfCachedSnapshotMetadata,
        usageBeforeIncoming: PdfProcessMemoryUsage,
    ): NearHighAdmission {
        val existingBytes = cache.get(snapshot.cacheKey)?.bitmap?.byteCount ?: 0
        fun requiredBytes(): Long = cache.size().toLong() - existingBytes + snapshot.bitmap.byteCount
        if (requiredBytes() <= nearHighQualityBudgetBytes) return NearHighAdmission.ADMITTED

        val protectedKeys = protectedHighQualityKeys()
        val currentHighKeys = currentHighRequestKeys()
        val victims = PdfNearHighAdmissionPolicy.ordinaryVictims(
            cachedKeys = cache.snapshot().keys.filter { it != snapshot.cacheKey },
            protectedKeys = protectedKeys,
            isCurrentSpatialDemand = { key ->
                PdfNearHighAdmissionPolicy.isCurrentSpatialDemand(key, currentHighKeys)
            },
            isExactCurrentGenerationBootstrap = ::isExactCurrentGenerationNearHighBootstrap,
        )
            .asSequence()
            .sortedWith(compareByDescending<PdfBitmapCacheKey> { evictionScore(it, PdfRenderQuality.NEAR_HIGH) })
            .toList()
        for (victim in victims) {
            if (requiredBytes() <= nearHighQualityBudgetBytes) break
            cache.remove(victim)
        }
        if (requiredBytes() <= nearHighQualityBudgetBytes) return NearHighAdmission.ADMITTED

        val incomingIsCurrentDemand = PdfNearHighAdmissionPolicy.isCurrentSpatialDemand(
            snapshot.cacheKey,
            currentHighKeys,
        )
        val incomingIsBootstrap = isExactCurrentGenerationNearHighBootstrap(metadata)
        val hasCoverageToPreserve = currentHighKeys.isNotEmpty() ||
            protectedKeys.any { it.quality == PdfRenderQuality.NEAR_HIGH }
        return if (metadata.visible && PdfNearHighAdmissionPolicy.permitsVisibleOverSoftGrowth(
                incomingIsCurrentSpatialDemand = incomingIsCurrentDemand,
                incomingIsExactCurrentGenerationBootstrap = incomingIsBootstrap,
                hasCurrentOrPresentedCoverage = hasCoverageToPreserve,
            ) &&
            PdfRenderMemoryPolicy.canAdmitVisibleNearHighOverSoftBudget(
                currentNearHighBytes = (cache.size() - existingBytes).toLong(),
                incomingBytes = snapshot.bitmap.allocationByteCount.toLong(),
                nearHighSoftBudgetBytes = nearHighQualityBudgetBytes.toLong(),
                hasPresentedVisibleCoverage = hasCoverageToPreserve,
                usageBeforeIncoming = usageBeforeIncoming,
                hardCeilingBytes = processHardCeilingBytes,
            )
        ) NearHighAdmission.ADMITTED else NearHighAdmission.PROTECTED_BUDGET
    }

    private fun makeRoomForHighQualitySnapshotLocked(
        cache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot>,
        snapshot: PdfBitmapSnapshot,
        metadata: PdfCachedSnapshotMetadata,
        usageBeforeIncoming: PdfProcessMemoryUsage,
    ): HighQualityAdmission {
        val existingBytes = cache.get(snapshot.cacheKey)?.bitmap?.byteCount ?: 0
        val requiredBytes = cache.size().toLong() - existingBytes + snapshot.bitmap.byteCount
        if (requiredBytes <= highQualityBudgetBytes) return HighQualityAdmission.ADMITTED
        if (snapshot.bitmap.byteCount > cache.maxSize()) return HighQualityAdmission.TOO_LARGE

        // Take one immutable view for the whole admission.  Apart from avoiding a second
        // LruCache snapshot, this lets us compute all comparator inputs once below.  The old
        // comparator rebuilt protectedHighQualityKeys() and looked up viewport metadata for every
        // comparison, which made a full HIGH cache admission substantially more expensive than
        // the actual tile raster.
        val cachedKeys = cache.snapshot().keys.toList()
        val protectedKeys = protectedHighQualityKeys()
        val replaceableRetainedKeys = PdfRetainedHighQualityReplacementPolicy.replacementVictims(
            incomingKey = snapshot.cacheKey,
            cachedHighKeys = cachedKeys,
            protectedViewports = protectedViewports.values,
        )
        val victimComparator = compareByDescending<HighQualityEvictionCandidate> { it.hasNoViewportContext }
            .thenByDescending { it.isIrrelevantToViewport }
            .thenByDescending { it.evictionScore }
            .thenBy { it.originalIndex }
        val victims = PriorityQueue(victimComparator)
        cachedKeys
            .asSequence()
            .filter { key ->
                key != snapshot.cacheKey && (key !in protectedKeys || key in replaceableRetainedKeys)
            }
            .mapIndexed { originalIndex, key ->
                val latestContext = latestViewportContext(key.identity.noteId)
                val cachedMetadata = cachedSnapshotMetadata[key]
                val metadataContext = cachedMetadata?.let { viewportContexts[it.viewportId] }
                val isIrrelevant = metadataContext != null &&
                    !PdfGenerationRelevancePolicy.accepts(
                        noteId = key.identity.noteId,
                        canvasPageIndex = cachedMetadata.canvasPageIndex,
                        viewportId = cachedMetadata.viewportId,
                        quality = key.quality,
                        requestClass = cachedMetadata.requestClass,
                        jobGeneration = cachedMetadata.generation,
                        currentViewport = metadataContext,
                    )
                HighQualityEvictionCandidate(
                    key = key,
                    originalIndex = originalIndex,
                    hasNoViewportContext = latestContext == null,
                    isIrrelevantToViewport = isIrrelevant,
                    evictionScore = evictionScore(
                        key = key,
                        quality = PdfRenderQuality.HIGH,
                        protectedKeys = protectedKeys,
                        viewportContext = latestContext,
                    ),
                )
            }
            .forEach(victims::add)
        while (victims.isNotEmpty()) {
            val victim = victims.poll() ?: break
            if (cache.size().toLong() - existingBytes + snapshot.bitmap.byteCount <= highQualityBudgetBytes) break
            cache.remove(victim.key)
        }
        val remainingRequiredBytes = cache.size().toLong() - existingBytes + snapshot.bitmap.byteCount
        return if (remainingRequiredBytes <= highQualityBudgetBytes) {
            HighQualityAdmission.ADMITTED
        } else if (metadata.visible && PdfRenderMemoryPolicy.canAdmitVisibleHighOverSoftBudget(
                currentHighBytes = (cache.size() - existingBytes).toLong(),
                incomingBytes = snapshot.bitmap.allocationByteCount.toLong(),
                highSoftBudgetBytes = highQualityBudgetBytes.toLong(),
                usageBeforeIncoming = usageBeforeIncoming,
                hardCeilingBytes = processHardCeilingBytes,
            )
        ) {
            HighQualityAdmission.ADMITTED
        } else {
            HighQualityAdmission.PROTECTED_BUDGET
        }
    }

    private fun makeRoomForRegularSnapshotLocked(
        cache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot>,
        snapshot: PdfBitmapSnapshot,
    ): Boolean {
        val existingBytes = cache.get(snapshot.cacheKey)?.bitmap?.byteCount ?: 0
        val victims = cache.snapshot().keys
            .filter { it != snapshot.cacheKey && !isVisibleFallbackLease(it) }
            .sortedWith(
                compareBy<PdfBitmapCacheKey> { key ->
                    PdfRenderMemoryPolicy.retentionRank(cachedSnapshotMetadata[key], visibleLease = false)
                }.thenByDescending { key -> evictionScore(key, key.quality) },
            )
        victims.forEach { victim ->
            if (cache.size().toLong() - existingBytes + snapshot.bitmap.byteCount <= cache.maxSize()) return true
            cache.remove(victim)
        }
        return cache.size().toLong() - existingBytes + snapshot.bitmap.byteCount <= cache.maxSize()
    }

    private fun isVisibleFallbackLease(key: PdfBitmapCacheKey): Boolean = synchronized(visibleFallbackLeases) {
        visibleFallbackLeases.contains(key)
    }

    private fun protectedHighQualityKeys(): Set<PdfBitmapCacheKey> {
        return protectedViewports.values.flatMapTo(LinkedHashSet()) { it.keys }
    }

    private fun clearCache(
        cache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot>,
        noteId: Long?,
    ) {
        synchronized(cache) {
            if (noteId == null) {
                cache.evictAll()
                return
            }
            val keys: List<PdfBitmapCacheKey> = cache.snapshot().keys.filter { key ->
                key.identity.noteId == noteId
            }
            keys.forEach { key ->
                cache.remove(key)
            }
        }
    }

    private fun clearQualityCache(
        cache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot>,
        quality: PdfRenderQuality,
        noteId: Long?,
    ) {
        clearCache(cache, noteId)
        if (noteId == null) {
            val index = indexFor(quality)
            synchronized(index) {
                index.clear()
            }
        }
    }

    private fun trimLowQualityCacheTo(targetBytes: Int) {
        trimCacheByDistance(PdfRenderQuality.LOW, lowQualityCache, targetBytes)
    }

    private fun trimCacheByDistance(
        quality: PdfRenderQuality,
        cache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot>,
        targetBytes: Int,
    ) {
        synchronized(cache) {
            if (cache.size() <= targetBytes) {
                return
            }
            val worstKeys = cache.snapshot().keys
                .sortedByDescending { evictionScore(it, quality) }
            for (key in worstKeys) {
                if (cache.size() <= targetBytes) {
                    break
                }
                cache.remove(key)
            }
        }
    }

    private fun evictionScore(
        key: PdfBitmapCacheKey,
        quality: PdfRenderQuality,
        protectedKeys: Set<PdfBitmapCacheKey> = protectedHighQualityKeys(),
        viewportContext: PdfViewportContext? = latestViewportContext(key.identity.noteId),
    ): Long {
        val context = viewportContext
        if (context == null) {
            return Long.MAX_VALUE / 4
        }
        val pageDistance = abs(key.identity.pageIndex - context.currentCanvasPageIndex).toLong()
        val qualityPenalty = when (quality) {
            PdfRenderQuality.HIGH -> 3L
            PdfRenderQuality.NEAR_HIGH -> 2L
            PdfRenderQuality.MEDIUM -> 2L
            PdfRenderQuality.LOW -> 1L
        }
        val directionPenalty = when (context.scrollDirection) {
            ScrollDirection.Down -> if (key.identity.pageIndex < context.currentCanvasPageIndex) 2L else 0L
            ScrollDirection.Up -> if (key.identity.pageIndex > context.currentCanvasPageIndex) 2L else 0L
            ScrollDirection.None -> 0L
        }
        val viewportPenalty = if (!key.isWholePage) 1L else 0L
        val protectedBonus = if (key in protectedKeys) -1_000_000L else 0L
        return pageDistance * 10L + qualityPenalty * 5L + directionPenalty * 3L + viewportPenalty + protectedBonus
    }

    private fun recordFailure(cacheKey: PdfBitmapCacheKey) {
        failureCooldowns[cacheKey] = SystemClock.elapsedRealtime()
    }

    private fun handleRenderTaskResult(job: PdfRenderJob, result: PdfRenderTaskResult) {
        val key = job.request.cacheKey()
        when (result) {
            is PdfRenderTaskResult.Cached -> {
                visibleHighQualityRejections.remove(key)
                failureCooldowns.remove(key)
                retryAttempts.remove(key)
                retryJobs.remove(key)?.cancel()
                retryStates.remove(key)
                cancelSatisfiedRetries(job.request.identity)
            }
            PdfRenderTaskResult.StaleOrCanceled -> Unit
            is PdfRenderTaskResult.Failed -> scheduleRetryForFailure(job.request, job.generation, result.reason)
        }
    }

    private fun rejectedResult(
        request: PdfRenderRequest,
        reason: PdfSnapshotRejectionReason,
    ): PdfSnapshotRequestResult {
        val result = PdfSnapshotRequestResult(
            status = PdfSnapshotRequestStatus.REJECTED,
            rejectionReason = reason,
        )
        handleRequestRejection(request.normalizeViewportRequest(), result)
        return result
    }

    private fun handleRequestRejection(
        request: PdfRenderRequest,
        result: PdfSnapshotRequestResult,
    ) {
        val reason = result.rejectionReason ?: return
        val generation = viewportContexts[request.viewportId]?.generation ?: return
        if (!isCurrentVisibleDemand(request, generation) ||
            request.quality != PdfRenderQuality.HIGH ||
            request.requestClass != PdfRenderRequestClass.VISIBLE_FOREGROUND
        ) {
            return
        }
        val key = request.cacheKey()
        if (retryJobs.containsKey(key)) return
        when (val directive = PdfRenderRetryPolicy.directive(reason, retryAttempts[key] ?: 0)) {
            PdfRenderRetryDirective.DoNotRetry,
            PdfRenderRetryDirective.RetryWithSmallerTilesNow,
            PdfRenderRetryDirective.RecomputeWorkingSetNow -> {
                visibleHighQualityRejections[key] = PdfVisibleHighQualityRejection(
                    viewportId = request.viewportId,
                    generation = generation,
                    reason = reason,
                )
                if (reason == PdfSnapshotRejectionReason.QUEUE_PRUNED) {
                    debugQueuePressureSummary(
                        noteId = request.identity.noteId,
                        kind = "rejected",
                        reason = reason.name,
                    )
                } else {
                    debugRenderLog {
                        "requestRejected viewportId=${request.viewportId} generation=$generation " +
                            "page=${request.identity.pageIndex} quality=${request.quality} reason=$reason retry=false"
                    }
                }
            }

            is PdfRenderRetryDirective.RetryAfter -> {
                retryAttempts.merge(key, 1, Int::plus)
                scheduleDelayedRetry(
                    request = request,
                    generation = generation,
                    delayMs = directive.delayMs,
                    reason = reason.toFailureReason(),
                )
                debugRenderLog {
                    "requestRejected viewportId=${request.viewportId} generation=$generation " +
                        "page=${request.identity.pageIndex} quality=${request.quality} reason=$reason retry=true delayMs=${directive.delayMs}"
                }
            }
        }
    }

    private fun scheduleRetryForFailure(
        request: PdfRenderRequest,
        generation: Long,
        reason: PdfRenderFailureReason,
    ) {
        if (!isCurrentVisibleDemand(request, generation)) return
        debugRenderLog {
            "renderFailure viewportId=${request.viewportId} generation=$generation page=${request.identity.pageIndex} " +
                "quality=${request.quality} requestClass=${request.requestClass} reason=$reason"
        }
        // NEAR_HIGH is an optional motion refinement. A protected-budget rejection must not
        // split it and lower the viewport-wide HIGH tile ceiling used by the final renderer.
        // Cool it down instead of repeatedly rasterizing bitmaps that cannot be admitted.
        if (reason == PdfRenderFailureReason.CACHE_PROTECTED_BUDGET && request.quality != PdfRenderQuality.HIGH) {
            val key = request.cacheKey()
            recordFailure(key)
            retryAttempts.remove(key)
            return
        }
        val key = request.cacheKey()
        val attempt = retryAttempts.merge(key, 1, Int::plus)?.minus(1) ?: 0
        if (PdfRenderRetryPolicy.isExhausted(attempt) && reason != PdfRenderFailureReason.OUT_OF_MEMORY) {
            markVisibleHighQualityBlocked(request, generation, reason.toRejectionReason())
            retryAttempts.remove(key)
            failureCooldowns.remove(key)
            return
        }
        when (val directive = PdfRenderRetryPolicy.directive(reason, attempt)) {
            PdfRenderRetryDirective.DoNotRetry -> {
                markVisibleHighQualityBlocked(request, generation, reason.toRejectionReason())
                failureCooldowns.remove(key)
                retryAttempts.remove(key)
            }
            PdfRenderRetryDirective.RetryWithSmallerTilesNow -> {
                oomCounter.incrementAndGet()
                prepareForOomRecovery()
                failureCooldowns.remove(key)
                if (!scheduleSmallerVisibleRetries(request, generation)) {
                    if (PdfRenderRetryPolicy.splitForRetry(request).isEmpty()) {
                        markVisibleHighQualityBlocked(request, generation, PdfSnapshotRejectionReason.HARD_CEILING)
                    } else {
                        scheduleDelayedRetry(request, generation, PdfRenderRetryPolicy.backoffDelayMs(attempt), reason)
                    }
                } else {
                    notifyRetry(request, generation, 0L, reason)
                }
            }
            PdfRenderRetryDirective.RecomputeWorkingSetNow -> {
                protectedBudgetCounter.incrementAndGet()
                debugPdfCacheEvent(
                    noteId = request.identity.noteId,
                    quality = request.quality,
                    event = "protectedEvictionAttempt",
                    protectedEvictionAttempt = true,
                )
                failureCooldowns.remove(key)
                if (!scheduleSmallerVisibleRetries(request, generation)) {
                    scheduleDelayedRetry(request, generation, PdfRenderRetryPolicy.backoffDelayMs(attempt), reason)
                } else {
                    notifyRetry(request, generation, 0L, reason)
                }
            }
            is PdfRenderRetryDirective.RetryAfter -> {
                recordFailure(key)
                scheduleDelayedRetry(request, generation, directive.delayMs, reason)
            }
        }
    }

    private fun scheduleDelayedRetry(
        request: PdfRenderRequest,
        generation: Long,
        delayMs: Long,
        reason: PdfRenderFailureReason,
    ) {
        val key = request.cacheKey()
        val retryJob = scope.launch(start = CoroutineStart.LAZY) {
            delay(delayMs)
            retryJobs.remove(key)
            retryStates.remove(key)
            if (!isCurrentVisibleDemand(request, generation) || isRequestSatisfied(request)) return@launch
            failureCooldowns.remove(key)
            retryCounter.incrementAndGet()
            val scheduled = schedule(request)
            if (scheduled.status == PdfSnapshotRequestStatus.REJECTED) {
                handleRequestRejection(
                    request,
                    PdfSnapshotRequestResult(
                        status = scheduled.status,
                        rejectionReason = scheduled.rejectionReason,
                    ),
                )
            }
        }
        if (retryJobs.putIfAbsent(key, retryJob) == null) {
            retryStates[key] = PdfPendingRetry(request, generation)
            notifyRetry(request, generation, delayMs, reason)
            retryJob.start()
        } else {
            retryJob.cancel()
        }
    }

    private fun scheduleSmallerVisibleRetries(request: PdfRenderRequest, generation: Long): Boolean {
        if (
            request.quality != PdfRenderQuality.HIGH ||
            !request.visible ||
            request.requestClass != PdfRenderRequestClass.VISIBLE_FOREGROUND
        ) {
            return false
        }
        if (!isCurrentVisibleDemand(request, generation) || isRequestSatisfied(request)) return false
        val children = PdfRenderRetryPolicy.splitForRetry(request)
        if (children.isEmpty()) return false
        val childCeilingPx = PdfRenderRetryPolicy.tileSizeCeilingFor(children)
        synchronized(highQualityTilePressureLock) {
            highQualityTilePressureStates.compute(request.viewportId) { _, previous ->
                PdfHighQualityTilePressurePolicy.recordPressure(
                    previous = previous,
                    requiredScale = request.requiredScaleBucket,
                    childCeilingPx = childCeilingPx,
                    nowUptimeMs = SystemClock.uptimeMillis(),
                )
            }
        }
        retryCounter.incrementAndGet()
        var accepted = false
        children.forEach { child ->
            val status = schedule(child).status
            accepted = accepted || status == PdfSnapshotRequestStatus.ENQUEUED || status == PdfSnapshotRequestStatus.IN_FLIGHT
        }
        return accepted
    }

    private fun recordVisibleHighQualityAdmission(request: PdfRenderRequest) {
        if (
            request.quality != PdfRenderQuality.HIGH ||
            !request.visible ||
            request.requestClass != PdfRenderRequestClass.VISIBLE_FOREGROUND
        ) {
            return
        }
        synchronized(highQualityTilePressureLock) {
            highQualityTilePressureStates.computeIfPresent(request.viewportId) { _, previous ->
                PdfHighQualityTilePressurePolicy.recordVisibleAdmission(
                    previous = previous,
                    requiredScale = request.requiredScaleBucket,
                )
            }
        }
    }

    private fun markVisibleHighQualityBlocked(
        request: PdfRenderRequest,
        generation: Long,
        reason: PdfSnapshotRejectionReason,
    ) {
        if (request.quality == PdfRenderQuality.HIGH &&
            request.visible &&
            request.requestClass == PdfRenderRequestClass.VISIBLE_FOREGROUND
        ) {
            visibleHighQualityRejections[request.cacheKey()] = PdfVisibleHighQualityRejection(
                viewportId = request.viewportId,
                generation = generation,
                reason = reason,
            )
        }
    }

    private fun prepareForOomRecovery() {
        oomRecoveryUntilElapsedMs = max(oomRecoveryUntilElapsedMs, SystemClock.elapsedRealtime() + OOM_RECOVERY_SINGLE_RENDER_MS)
        synchronized(queueLock) {
            queuedJobsByKey.values.toList()
                .filter { it.request.requestClass.isSpeculative }
                .forEach(::removeQueuedJobLocked)
            inFlightJobsByKey.entries.toList()
                .filter { (_, job) -> job.request.requestClass.isSpeculative }
                .forEach { (key, _) -> inFlightRequests[key]?.cancel() }
        }
        evictCachedKeysMatching { key, metadata ->
            metadata?.speculative == true || (!isCurrentlyVisibleCacheKey(key) && key !in protectedHighQualityKeys())
        }
    }

    private fun notifyRetry(
        request: PdfRenderRequest,
        generation: Long,
        delayMs: Long,
        reason: PdfRenderFailureReason,
    ) {
        val event = PdfRenderRetryEvent(request.identity, request.viewportId, generation, delayMs, reason)
        val listeners = synchronized(onRenderRetryListeners) { onRenderRetryListeners.toList() }
        listeners.forEach { it(event) }
    }

    private fun cancelRetriesForViewport(viewportId: Long, exceptGeneration: Long? = null) {
        retryStates.entries.toList().forEach { (key, state) ->
            if (state.request.viewportId == viewportId && (exceptGeneration == null || state.generation != exceptGeneration)) {
                retryStates.remove(key)
                retryJobs.remove(key)?.cancel()
                retryAttempts.remove(key)
                failureCooldowns.remove(key)
            }
        }
    }

    private fun cancelSatisfiedRetries(identity: PdfPageIdentity) {
        retryStates.entries.toList().forEach { (key, state) ->
            if (state.request.identity == identity && isRequestSatisfied(state.request)) {
                retryStates.remove(key)
                retryJobs.remove(key)?.cancel()
                retryAttempts.remove(key)
                failureCooldowns.remove(key)
            }
        }
    }

    private fun isCurrentVisibleDemand(request: PdfRenderRequest, generation: Long): Boolean {
        return PdfRenderRetryDemandPolicy.isCurrentVisibleDemand(
            request,
            generation,
            viewportContexts[request.viewportId],
        )
    }

    private fun isGenerationRelevant(request: PdfRenderRequest, generation: Long): Boolean {
        return PdfGenerationRelevancePolicy.accepts(
            request = request,
            jobGeneration = generation,
            currentViewport = viewportContexts[request.viewportId],
        )
    }

    private fun isRequestSatisfied(request: PdfRenderRequest): Boolean {
        val cache = cacheFor(request.quality)
        synchronized(cache) {
            if (cache.get(request.cacheKey()) != null) return true
        }
        return request.quality == PdfRenderQuality.HIGH && !request.isWholePage &&
            resolveHighQualityCoverage(request).isComplete
    }

    private fun PdfCacheAdmissionResult.toFailureReason(): PdfRenderFailureReason = when (this) {
        PdfCacheAdmissionResult.ADMITTED -> error("An admitted snapshot is not a failure")
        PdfCacheAdmissionResult.TOO_LARGE -> PdfRenderFailureReason.CACHE_TOO_LARGE
        PdfCacheAdmissionResult.PROTECTED_BUDGET -> PdfRenderFailureReason.CACHE_PROTECTED_BUDGET
        PdfCacheAdmissionResult.SPECULATIVE_NO_SPACE -> PdfRenderFailureReason.CACHE_SPECULATIVE_NO_SPACE
        PdfCacheAdmissionResult.HARD_CEILING -> PdfRenderFailureReason.CACHE_HARD_CEILING
        PdfCacheAdmissionResult.NO_SPACE -> PdfRenderFailureReason.CACHE_NO_SPACE
        PdfCacheAdmissionResult.STALE_OR_CANCELED -> PdfRenderFailureReason.STALE_OR_CANCELED
    }

    private fun isCurrent(cacheKey: PdfBitmapCacheKey, version: Long): Boolean {
        return requestVersions[cacheKey]?.get() == version
    }

    private fun softBudgetBytesFor(quality: PdfRenderQuality): Int = when (quality) {
        PdfRenderQuality.LOW -> lowQualityBudgetBytes
        PdfRenderQuality.MEDIUM -> mediumQualityBudgetBytes
        PdfRenderQuality.NEAR_HIGH -> nearHighQualityBudgetBytes
        PdfRenderQuality.HIGH -> highQualityBudgetBytes
    }

    private fun cacheFor(quality: PdfRenderQuality): LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot> {
        return when (quality) {
            PdfRenderQuality.LOW -> lowQualityCache
            PdfRenderQuality.MEDIUM -> mediumQualityCache
            PdfRenderQuality.NEAR_HIGH -> nearHighQualityCache
            PdfRenderQuality.HIGH -> highQualityCache
        }
    }

    private fun buildCache(
        maxSizeBytes: Int,
        quality: PdfRenderQuality,
    ): LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot> {
        return object : LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot>(maxSizeBytes) {
            override fun sizeOf(key: PdfBitmapCacheKey, value: PdfBitmapSnapshot): Int {
                return value.bitmap.byteCount
            }

            override fun entryRemoved(
                evicted: Boolean,
                key: PdfBitmapCacheKey,
                oldValue: PdfBitmapSnapshot,
                newValue: PdfBitmapSnapshot?,
            ) {
                val counters = cacheCounters.getValue(quality)
                counters.entries.decrementAndGet()
                counters.bytes.addAndGet(-oldValue.bitmap.byteCount.toLong())
                counters.allocationBytes.addAndGet(-oldValue.bitmap.allocationByteCount.toLong())
                removeIndexedCacheKey(quality, key)
                snapshotGenerationByKey.remove(key)
                if (newValue == null) {
                    cachedSnapshotMetadata.remove(key)
                }
                if (oldValue !== newValue) {
                    bitmapRecycleGuard.retire(oldValue.bitmap)
                }
                debugPdfCacheEvent(
                    noteId = key.identity.noteId,
                    quality = quality,
                    event = "eviction",
                    bytes = oldValue.bitmap.byteCount.toLong(),
                    evicted = evicted,
                )
            }
        }
    }

    private fun candidateSnapshotsForIdentity(
        identity: PdfPageIdentity,
        quality: PdfRenderQuality,
    ): List<PdfBitmapSnapshot> {
        return when (quality) {
            PdfRenderQuality.HIGH -> snapshotsForIdentity(highQualityCache, highQualityKeysByIdentity, identity)
            PdfRenderQuality.NEAR_HIGH -> buildList {
                addAll(snapshotsForIdentity(nearHighQualityCache, nearHighQualityKeysByIdentity, identity))
                addAll(snapshotsForIdentity(highQualityCache, highQualityKeysByIdentity, identity))
            }
            PdfRenderQuality.MEDIUM -> buildList {
                addAll(snapshotsForIdentity(mediumQualityCache, mediumQualityKeysByIdentity, identity))
                addAll(snapshotsForIdentity(nearHighQualityCache, nearHighQualityKeysByIdentity, identity))
                addAll(snapshotsForIdentity(highQualityCache, highQualityKeysByIdentity, identity))
                addAll(snapshotsForIdentity(lowQualityCache, lowQualityKeysByIdentity, identity))
            }
            PdfRenderQuality.LOW -> buildList {
                addAll(snapshotsForIdentity(lowQualityCache, lowQualityKeysByIdentity, identity))
                addAll(snapshotsForIdentity(mediumQualityCache, mediumQualityKeysByIdentity, identity))
                addAll(snapshotsForIdentity(nearHighQualityCache, nearHighQualityKeysByIdentity, identity))
                addAll(snapshotsForIdentity(highQualityCache, highQualityKeysByIdentity, identity))
            }
        }
    }

    private fun snapshotsForIdentity(
        cache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot>,
        index: ConcurrentHashMap<PdfPageIdentity, LinkedHashSet<PdfBitmapCacheKey>>,
        identity: PdfPageIdentity,
    ): List<PdfBitmapSnapshot> {
        val keys = synchronized(index) {
            index[identity]?.toList().orEmpty()
        }
        if (keys.isEmpty()) {
            return emptyList()
        }
        return synchronized(cache) {
            keys.mapNotNull { key -> cache.get(key) }
        }
    }

    private fun snapshotsForIdentityAndRevision(
        cache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot>,
        index: ConcurrentHashMap<PdfPageIdentity, LinkedHashSet<PdfBitmapCacheKey>>,
        identity: PdfPageIdentity,
        sourceRevision: PdfSourceRevision,
    ): List<PdfBitmapSnapshot> {
        val keys = synchronized(index) {
            index[identity]?.toList().orEmpty()
        }
        if (keys.isEmpty()) return emptyList()
        return synchronized(cache) {
            keys.mapNotNull { key ->
                if (key.sourceRevision != sourceRevision) {
                    null
                } else {
                    cache.get(key)?.takeUnless { it.bitmap.isRecycled }
                }
            }
        }
    }

    private fun reusableLowWholePageSnapshot(request: PdfRenderRequest): PdfBitmapSnapshot? {
        if (request.quality != PdfRenderQuality.LOW || !request.isWholePage) return null
        return snapshotsForIdentity(lowQualityCache, lowQualityKeysByIdentity, request.identity)
            .asSequence()
            .filter { snapshot ->
                PdfLowOverviewCachePolicy.hasReusableFallback(request, listOf(snapshot.cacheKey))
            }
            .maxByOrNull { it.cacheKey.scaleBucket }
    }

    private fun hasReusableLowWholePageSnapshot(request: PdfRenderRequest): Boolean {
        if (request.quality != PdfRenderQuality.LOW || !request.isWholePage) return false
        val keys = synchronized(lowQualityKeysByIdentity) {
            lowQualityKeysByIdentity[request.identity]?.toList().orEmpty()
        }
        return PdfLowOverviewCachePolicy.hasReusableFallback(request, keys)
    }

    private fun indexCacheKey(cacheKey: PdfBitmapCacheKey) {
        val index = indexFor(cacheKey.quality)
        synchronized(index) {
            val keys = index.getOrPut(cacheKey.identity) { LinkedHashSet() }
            keys.remove(cacheKey)
            keys.add(cacheKey)
        }
    }

    private fun removeIndexedCacheKey(
        quality: PdfRenderQuality,
        cacheKey: PdfBitmapCacheKey,
    ) {
        val index = indexFor(quality)
        synchronized(index) {
            val keys = index[cacheKey.identity] ?: return
            keys.remove(cacheKey)
            if (keys.isEmpty()) {
                index.remove(cacheKey.identity)
            }
        }
    }

    private fun indexFor(quality: PdfRenderQuality): ConcurrentHashMap<PdfPageIdentity, LinkedHashSet<PdfBitmapCacheKey>> {
        return when (quality) {
            PdfRenderQuality.LOW -> lowQualityKeysByIdentity
            PdfRenderQuality.MEDIUM -> mediumQualityKeysByIdentity
            PdfRenderQuality.NEAR_HIGH -> nearHighQualityKeysByIdentity
            PdfRenderQuality.HIGH -> highQualityKeysByIdentity
        }
    }

    private fun Bitmap.recycleIfNeeded() {
        if (!isRecycled) {
            recycle()
        }
    }

    private fun PdfRenderRequest.normalizeViewportRequest(): PdfRenderRequest =
        normalizePdfViewportRequest()

    private fun observeSourceRevision(sourceRevision: PdfSourceRevision) {
        val previous = latestSourceRevisions.put(sourceRevision.canonicalPath, sourceRevision) ?: return
        if (previous == sourceRevision) return

        listOf(lowQualityCache, mediumQualityCache, nearHighQualityCache, highQualityCache).forEach { cache ->
            synchronized(cache) {
                cache.snapshot().keys
                    .filter { key -> key.sourceRevision == previous }
                    .forEach(cache::remove)
            }
        }
        synchronized(queueLock) {
            queuedJobsByKey.keys
                .filter { key -> key.sourceRevision == previous }
                .forEach { key -> queuedJobsByKey.remove(key)?.let(queuedJobs::remove) }
        }
        inFlightRequests.entries.removeIf { (key, deferred) ->
            val obsolete = key.sourceRevision == previous
            if (obsolete) {
                deferred.cancel()
                inFlightJobsByKey.remove(key)
            }
            obsolete
        }
        requestVersions.keys.removeIf { key -> key.sourceRevision == previous }
        failureCooldowns.keys.removeIf { key -> key.sourceRevision == previous }
        snapshotGenerationByKey.keys.removeIf { key -> key.sourceRevision == previous }
        sourceValidationJobs.entries.removeIf { (key, job) ->
            val obsolete = key.sourceRevision == previous
            if (obsolete) job.cancel()
            obsolete
        }
        sourceValidationResults.keys.removeIf { key -> key.sourceRevision == previous }
        synchronized(documentHandles) {
            documentHandles.remove(previous)?.close()
        }
        snapshotRevisionCounter.incrementAndGet()
    }

    private fun obtainDocument(file: File, sourceRevision: PdfSourceRevision): PdfiumDocumentHandle? {
        synchronized(documentHandles) {
            val existing: PdfiumDocumentHandle? = documentHandles[sourceRevision]
            if (existing != null) {
                return existing
            }
            val opened: PdfiumDocumentHandle? = backend.openDocument(file)
            if (opened == null) {
                return null
            }
            documentHandles[sourceRevision] = opened
            trimDocumentsLocked()
            return opened
        }
    }

    private fun trimDocumentCache() {
        synchronized(documentHandles) {
            trimDocumentsLocked()
        }
    }

    private fun trimDocumentsLocked() {
        while (documentHandles.size > DOCUMENT_HOLD_LIMIT) {
            val eldestEntry = documentHandles.entries.iterator().next()
            eldestEntry.value.close()
            documentHandles.remove(eldestEntry.key)
        }
    }

    private fun belongsToNote(sourceRevision: PdfSourceRevision, noteId: Long): Boolean {
        val canonicalPath = sourceRevision.canonicalPath
        val token: String = File.separator + noteId.toString() + File.separator
        if (canonicalPath.contains(token)) {
            return true
        }
        return canonicalPath.endsWith(File.separator + noteId.toString()) || canonicalPath.contains("/$noteId/")
    }
}

internal fun canvasPageDistance(
    requestCanvasPageIndex: Int,
    currentCanvasPageIndex: Int?,
): Float {
    val currentPage = currentCanvasPageIndex ?: requestCanvasPageIndex
    return abs(requestCanvasPageIndex - currentPage).toFloat()
}
