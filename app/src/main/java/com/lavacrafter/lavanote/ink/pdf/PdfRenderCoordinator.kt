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
import com.lavacrafter.notes.ink.pdf.internal.PdfiumBackend
import com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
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
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal class PdfRenderCoordinator private constructor(
    private val applicationContext: Context,
) {
    companion object {
        private const val TAG: String = "PdfRenderCoordinator"
        private const val DEFAULT_CACHE_BUDGET_DIVISOR: Int = 4
        private const val HIGH_MEMORY_CACHE_BUDGET_DIVISOR: Int = 3
        private const val DEFAULT_MAX_CACHE_MB: Long = 256L
        private const val HIGH_MEMORY_MAX_CACHE_MB: Long = 384L
        private const val HIGH_MEMORY_THRESHOLD_MB: Int = 256
        private const val MIN_CACHE_MB: Long = 32L
        private const val FAILURE_COOLDOWN_MS: Long = 2_000L
        private const val DOCUMENT_HOLD_LIMIT: Int = 4
        private const val PAGE_BUCKET_PX: Int = 256
        private const val MAX_ACTIVE_RENDERS: Int = 2
        private const val MAX_IN_FLIGHT_VIEWPORT_REQUESTS_PER_PAGE: Int = 4
        private const val MAX_IN_FLIGHT_VIEWPORT_REQUESTS_TOTAL: Int = 12
        private const val ENABLE_DEBUG_RENDER_LOGS: Boolean = false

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
    private val documentHandles: LinkedHashMap<String, PdfiumDocumentHandle> = LinkedHashMap(16, 0.75f, true)
    private val requestVersions: ConcurrentHashMap<PdfBitmapCacheKey, AtomicLong> = ConcurrentHashMap()
    private val inFlightRequests: ConcurrentHashMap<PdfBitmapCacheKey, Deferred<PdfBitmapSnapshot?>> = ConcurrentHashMap()
    private val inFlightJobsByKey: ConcurrentHashMap<PdfBitmapCacheKey, PdfRenderJob> = ConcurrentHashMap()
    private val failureCooldowns: ConcurrentHashMap<PdfBitmapCacheKey, Long> = ConcurrentHashMap()
    private val viewportContexts: ConcurrentHashMap<Long, PdfViewportContext> = ConcurrentHashMap()
    private val snapshotRevisionCounter: AtomicLong = AtomicLong(0L)
    private val renderSemaphore = Semaphore(MAX_ACTIVE_RENDERS)
    private val queueLock = Any()
    private var activeRenderCount: Int = 0
    private val queuedJobsByKey = LinkedHashMap<PdfBitmapCacheKey, PdfRenderJob>()
    private val queuedJobs = PriorityQueue<PdfRenderJob>(compareByDescending<PdfRenderJob> { it.priority }
        .thenByDescending { it.generation }
        .thenBy { it.distanceToViewport }
        .thenByDescending { it.directionBias }
        .thenBy { it.enqueuedAtUptimeMs })
    private val lowQualityKeysByIdentity: ConcurrentHashMap<PdfPageIdentity, LinkedHashSet<PdfBitmapCacheKey>> = ConcurrentHashMap()
    private val mediumQualityKeysByIdentity: ConcurrentHashMap<PdfPageIdentity, LinkedHashSet<PdfBitmapCacheKey>> = ConcurrentHashMap()
    private val highQualityKeysByIdentity: ConcurrentHashMap<PdfPageIdentity, LinkedHashSet<PdfBitmapCacheKey>> = ConcurrentHashMap()

    private val lowQualityCache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot>
    private val mediumQualityCache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot>
    private val highQualityCache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot>
    private val lowQualityBudgetBytes: Int
    private val mediumQualityBudgetBytes: Int
    private val highQualityBudgetBytes: Int

    private data class PdfViewportContext(
        val noteId: Long,
        val currentCanvasPageIndex: Int,
        val scrollDirection: ScrollDirection,
        val isFastScrolling: Boolean,
        val isInteracting: Boolean,
        val stableRenderScale: Float,
        val generation: Long,
        val lastUpdatedUptimeMs: Long,
    )

    internal data class PdfCacheBudgetConfig(
        val totalBudgetBytes: Int,
        val lowQualityBudgetBytes: Int,
        val mediumQualityBudgetBytes: Int,
        val highQualityBudgetBytes: Int,
        val isHighMemoryDevice: Boolean,
    )

    init {
        val activityManager = applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val memoryClassMb: Int = activityManager?.memoryClass ?: 128
        val budgetConfig = resolveCacheBudgetConfig(memoryClassMb)
        lowQualityBudgetBytes = budgetConfig.lowQualityBudgetBytes
        mediumQualityBudgetBytes = budgetConfig.mediumQualityBudgetBytes
        highQualityBudgetBytes = budgetConfig.highQualityBudgetBytes
        lowQualityCache = buildCache(lowQualityBudgetBytes, PdfRenderQuality.LOW)
        mediumQualityCache = buildCache(mediumQualityBudgetBytes, PdfRenderQuality.MEDIUM)
        highQualityCache = buildCache(highQualityBudgetBytes, PdfRenderQuality.HIGH)
    }

    internal fun resolveCacheBudgetConfig(memoryClassMb: Int): PdfCacheBudgetConfig {
        val normalizedMemoryClassMb = memoryClassMb.coerceAtLeast(MIN_CACHE_MB.toInt())
        val highMemoryDevice = normalizedMemoryClassMb >= HIGH_MEMORY_THRESHOLD_MB
        val divisor = if (highMemoryDevice) HIGH_MEMORY_CACHE_BUDGET_DIVISOR else DEFAULT_CACHE_BUDGET_DIVISOR
        val maxCacheMb = if (highMemoryDevice) HIGH_MEMORY_MAX_CACHE_MB else DEFAULT_MAX_CACHE_MB
        val totalBudgetBytes = max(
            MIN_CACHE_MB * 1024L * 1024L,
            min(
                maxCacheMb * 1024L * 1024L,
                (normalizedMemoryClassMb.toLong() * 1024L * 1024L) / divisor,
            ),
        ).toInt()
        val lowBudgetBytes = max(8 * 1024 * 1024, (totalBudgetBytes * 0.20f).roundToInt())
        val mediumBudgetBytes = max(8 * 1024 * 1024, (totalBudgetBytes * 0.35f).roundToInt())
        val highBudgetBytes = max(8 * 1024 * 1024, totalBudgetBytes - lowBudgetBytes - mediumBudgetBytes)
        return PdfCacheBudgetConfig(
            totalBudgetBytes = totalBudgetBytes,
            lowQualityBudgetBytes = lowBudgetBytes,
            mediumQualityBudgetBytes = mediumBudgetBytes,
            highQualityBudgetBytes = highBudgetBytes,
            isHighMemoryDevice = highMemoryDevice,
        )
    }

    private val onSnapshotCachedListeners = LinkedHashSet<(PdfBitmapCacheKey) -> Unit>()

    val snapshotRevision: Long
        get() = snapshotRevisionCounter.get()

    fun setOnSnapshotCachedListener(listener: ((PdfBitmapCacheKey) -> Unit)?) {
        synchronized(onSnapshotCachedListeners) {
            onSnapshotCachedListeners.clear()
            if (listener != null) {
                onSnapshotCachedListeners += listener
            }
        }
    }

    fun addOnSnapshotCachedListener(listener: (PdfBitmapCacheKey) -> Unit) {
        synchronized(onSnapshotCachedListeners) {
            onSnapshotCachedListeners += listener
        }
    }

    fun removeOnSnapshotCachedListener(listener: (PdfBitmapCacheKey) -> Unit) {
        synchronized(onSnapshotCachedListeners) {
            onSnapshotCachedListeners -= listener
        }
    }

    private fun debugRenderLog(message: () -> String) {
        if (BuildConfig.DEBUG && ENABLE_DEBUG_RENDER_LOGS) {
            Log.d(TAG, message())
        }
    }

    private fun debugDecisionLog(message: () -> String) {
        if (BuildConfig.DEBUG) {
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
        )
        viewportContexts[noteId] = context
        synchronized(queueLock) {
            pruneQueuedJobsLocked(noteId)
            cancelStaleHighWorkLocked(noteId, generation)
            pumpQueueLocked()
            debugRenderLog {
                "viewportUpdate noteId=$noteId currentCanvasPageIndex=$currentCanvasPageIndex generation=$generation stableRenderScale=$stableRenderScale isInteracting=$isInteracting isFastScrolling=$isFastScrolling queued=${queuedJobSummaryLocked(noteId)} inFlight=${inFlightJobSummaryLocked(noteId)} cache=${cacheSummary()}"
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

    fun peekHighQualitySnapshot(request: PdfRenderRequest): PdfBitmapSnapshot? {
        val normalizedRequest: PdfRenderRequest = request.normalizeViewportRequest()
        val exactKey: PdfBitmapCacheKey = normalizedRequest.cacheKey()
        synchronized(highQualityCache) {
            highQualityCache.get(exactKey)?.let { snapshot ->
                return snapshot
            }
        }
        findHighQualityViewportFallback(normalizedRequest, exactKey)?.let { return it }
        return findAnyHighQualityFallback(normalizedRequest)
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
            !key.isWholePage && key.scaleBucket >= minScale && overlapDocumentArea(requestKey, key) > 0f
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
            !key.isWholePage && key.scaleBucket >= request.scaleBucket && overlapDocumentArea(requestKey, key) > 0f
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
            key.isWholePage && key.scaleBucket >= minScale
        }

        // Phase 4 prefers any usable cached whole-page PDF coverage over blank paper.
        return candidates
            .maxByOrNull { it.cacheKey.scaleBucket }
    }

    private fun findAnyHighQualityFallback(request: PdfRenderRequest): PdfBitmapSnapshot? {
        val highQualitySnapshots = snapshotsForIdentity(highQualityCache, highQualityKeysByIdentity, request.identity)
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

    fun requestSnapshot(request: PdfRenderRequest): PdfBitmapSnapshot? {
        if (!BuildConfig.ENABLE_PDF_BACKEND) {
            return null
        }
        if (!request.sourceFile.exists()) {
            return null
        }

        val normalizedRequest: PdfRenderRequest = request.normalizeViewportRequest()
        val exactKey: PdfBitmapCacheKey = normalizedRequest.cacheKey()
        val cache = cacheFor(normalizedRequest.quality)
        val exactSnapshot: PdfBitmapSnapshot? = synchronized(cache) {
            cache.get(exactKey)
        }
        
        if (exactSnapshot == null) {
            schedule(normalizedRequest)
        }
        return exactSnapshot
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

    fun clear(noteId: Long? = null) {
        snapshotRevisionCounter.incrementAndGet()
        clearCache(lowQualityCache, noteId)
        clearCache(mediumQualityCache, noteId)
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
            inFlightRequests.values.forEach { deferred -> deferred.cancel() }
            inFlightRequests.clear()
            inFlightJobsByKey.clear()
            requestVersions.clear()
            viewportContexts.clear()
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
        viewportContexts.remove(noteId)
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

    fun cancelViewportHighQualityWork(noteId: Long? = null) {
        synchronized(queueLock) {
            val queuedKeys = queuedJobsByKey.keys.toList()
            queuedKeys.forEach { key ->
                if (key.quality != PdfRenderQuality.HIGH || key.isWholePage) {
                    return@forEach
                }
                if (noteId != null && key.identity.noteId != noteId) {
                    return@forEach
                }
                queuedJobsByKey.remove(key)?.let { queuedJobs.remove(it) }
            }
            debugRenderLog {
                "cancelViewportHighQualityWork queued noteId=$noteId queued=${queuedJobSummaryLocked(noteId)} inFlight=${inFlightJobSummaryLocked(noteId)}"
            }
        }
        inFlightRequests.entries.forEach { entry ->
            val key = entry.key
            if (key.quality != PdfRenderQuality.HIGH || key.isWholePage) {
                return@forEach
            }
            if (noteId != null && key.identity.noteId != noteId) {
                return@forEach
            }
            entry.value.cancel()
            inFlightRequests.remove(key, entry.value)
            inFlightJobsByKey.remove(key)
        }
        synchronized(queueLock) {
            debugRenderLog {
                "cancelViewportHighQualityWork complete noteId=$noteId queued=${queuedJobSummaryLocked(noteId)} inFlight=${inFlightJobSummaryLocked(noteId)} cache=${cacheSummary()}"
            }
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
                clearQualityCache(mediumQualityCache, PdfRenderQuality.MEDIUM, noteId = null)
                trimLowQualityCacheTo((lowQualityBudgetBytes / 2).coerceAtLeast(4 * 1024 * 1024))
            }

            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                trimCacheByDistance(PdfRenderQuality.HIGH, highQualityCache, highQualityBudgetBytes / 2)
                trimCacheByDistance(PdfRenderQuality.MEDIUM, mediumQualityCache, (mediumQualityBudgetBytes * 0.7f).roundToInt())
            }
        }
    }

    fun shutdown() {
        scope.cancel()
        clear()
    }

    private fun schedule(request: PdfRenderRequest) {
        val cacheKey: PdfBitmapCacheKey = request.cacheKey()
        val cache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot> = cacheFor(request.quality)
        synchronized(cache) {
            if (cache.get(cacheKey) != null) {
                return
            }
        }

        val failureAt: Long? = failureCooldowns[cacheKey]
        if (failureAt != null && SystemClock.elapsedRealtime() - failureAt < FAILURE_COOLDOWN_MS) {
            return
        }

        synchronized(queueLock) {
            if (inFlightRequests[cacheKey] != null) {
                return
            }
            val viewportContext = viewportContexts[request.identity.noteId]
            val job = PdfRenderJob(
                request = request,
                priority = computePriority(request, viewportContext),
                generation = if (request.quality == PdfRenderQuality.HIGH && !request.isWholePage) viewportContext?.generation ?: 0L else 0L,
                distanceToViewport = pageDistanceToViewport(request, viewportContext),
                directionBias = directionBias(request, viewportContext),
                enqueuedAtUptimeMs = SystemClock.elapsedRealtime(),
            )
            val existing = queuedJobsByKey[cacheKey]
            if (existing != null && existing.priority >= job.priority && existing.generation >= job.generation) {
                return
            }
            if (existing != null) {
                queuedJobs.remove(existing)
            }
            queuedJobsByKey[cacheKey] = job
            queuedJobs.add(job)
            pruneQueuedJobsLocked(request.identity.noteId)
            pumpQueueLocked()
            debugRenderLog {
                "enqueue noteId=${request.identity.noteId} page=${request.identity.pageIndex} quality=${request.quality} wholePage=${request.isWholePage} priority=${job.priority} generation=${job.generation} distance=${job.distanceToViewport} directionBias=${job.directionBias} queued=${queuedJobSummaryLocked(request.identity.noteId)} inFlight=${inFlightJobSummaryLocked(request.identity.noteId)} cache=${cacheSummary()}"
            }
        }
    }

    private fun pumpQueueLocked() {
        while (activeRenderCount < MAX_ACTIVE_RENDERS) {
            val nextJob = pollNextRunnableJobLocked() ?: return
            launchRenderLocked(nextJob)
        }
    }

    private fun pollNextRunnableJobLocked(): PdfRenderJob? {
        while (queuedJobs.isNotEmpty()) {
            val job = queuedJobs.poll() ?: return null
            val key = job.request.cacheKey()
            val trackedJob = queuedJobsByKey[key]
            if (trackedJob !== job) {
                continue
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
            return job
        }
        return null
    }

    private fun shouldDropJobLocked(job: PdfRenderJob): Boolean {
        val reason = dropReasonForJobLocked(job) ?: return false
        debugDecisionLog {
            "dropJob noteId=${job.request.identity.noteId} page=${job.request.identity.pageIndex} quality=${job.request.quality} wholePage=${job.request.isWholePage} reason=$reason generation=${job.generation} distance=${job.distanceToViewport} queued=${queuedJobSummaryLocked(job.request.identity.noteId)} inFlight=${inFlightJobSummaryLocked(job.request.identity.noteId)}"
        }
        return true
    }

    private fun dropReasonForJobLocked(job: PdfRenderJob): String? {
        val context = viewportContexts[job.request.identity.noteId] ?: return null
        if (job.request.quality == PdfRenderQuality.HIGH && !job.request.isWholePage) {
            return when {
                job.generation < context.generation -> "stale_generation"
                context.isFastScrolling -> "fast_scrolling"
                context.isInteracting -> "interacting"
                else -> null
            }
        }
        if (job.request.quality == PdfRenderQuality.MEDIUM) {
            val maxDistance = if (context.isFastScrolling) 8f else 4f
            if (job.distanceToViewport > maxDistance) {
                return "medium_too_far(distance=${job.distanceToViewport},max=$maxDistance)"
            }
            return null
        }
        if (job.request.quality == PdfRenderQuality.LOW) {
            if (job.distanceToViewport > 8f) {
                return "low_too_far(distance=${job.distanceToViewport},max=8.0)"
            }
            return null
        }
        return null
    }

    private fun launchRenderLocked(job: PdfRenderJob) {
        val cacheKey = job.request.cacheKey()
        val versionedKey: PdfBitmapCacheKey = cacheKey
        val version: Long = requestVersions.computeIfAbsent(versionedKey) { AtomicLong(0L) }.incrementAndGet()
        activeRenderCount += 1
        val deferred: Deferred<PdfBitmapSnapshot?> = scope.async {
            renderSnapshot(job.request, versionedKey, version)
        }
        val previous: Deferred<PdfBitmapSnapshot?>? = inFlightRequests.putIfAbsent(cacheKey, deferred)
        if (previous != null) {
            activeRenderCount = (activeRenderCount - 1).coerceAtLeast(0)
            deferred.cancel()
            return
        }
        inFlightJobsByKey[cacheKey] = job
        deferred.invokeOnCompletion {
            synchronized(queueLock) {
                inFlightRequests.remove(cacheKey, deferred)
                inFlightJobsByKey.remove(cacheKey)
                activeRenderCount = (activeRenderCount - 1).coerceAtLeast(0)
                pumpQueueLocked()
                debugRenderLog {
                    "renderComplete noteId=${job.request.identity.noteId} page=${job.request.identity.pageIndex} quality=${job.request.quality} queued=${queuedJobSummaryLocked(job.request.identity.noteId)} inFlight=${inFlightJobSummaryLocked(job.request.identity.noteId)} cache=${cacheSummary()}"
                }
            }
        }
    }

    private fun pruneQueuedJobsLocked(noteId: Long) {
        val viewportContext = viewportContexts[noteId]
        val queuedForNote = queuedJobsByKey.values.filter { it.request.identity.noteId == noteId }

        queuedForNote
            .filter { !it.request.isWholePage }
            .groupBy { it.request.identity }
            .values
            .forEach { jobsForPage ->
                if (jobsForPage.size > MAX_IN_FLIGHT_VIEWPORT_REQUESTS_PER_PAGE) {
                    jobsForPage
                        .sortedByDescending { it.distanceToViewport }
                        .drop(MAX_IN_FLIGHT_VIEWPORT_REQUESTS_PER_PAGE)
                        .forEach { removeQueuedJobLocked(it) }
                }
            }

        val removableViewportJobs = queuedForNote
            .filter { !it.request.isWholePage }
            .sortedByDescending { it.distanceToViewport }

        if (removableViewportJobs.size > MAX_IN_FLIGHT_VIEWPORT_REQUESTS_TOTAL) {
            removableViewportJobs
                .drop(MAX_IN_FLIGHT_VIEWPORT_REQUESTS_TOTAL)
                .forEach { removeQueuedJobLocked(it) }
        }

        if (viewportContext != null) {
            queuedForNote.filter { shouldDropJobLocked(it) }.forEach { removeQueuedJobLocked(it) }
        }
    }

    private fun cancelStaleHighWorkLocked(noteId: Long, generation: Long) {
        inFlightRequests.entries.forEach { (key, deferred) ->
            if (key.identity.noteId != noteId || key.quality != PdfRenderQuality.HIGH || key.isWholePage) {
                return@forEach
            }
            val context = viewportContexts[noteId] ?: return@forEach
            val jobGeneration = inFlightJobsByKey[key]?.generation ?: generation
            if (jobGeneration < generation || context.isFastScrolling || context.isInteracting) {
                val reason = when {
                    jobGeneration < generation -> "stale_generation"
                    context.isFastScrolling -> "fast_scrolling"
                    else -> "interacting"
                }
                debugDecisionLog {
                    "cancelInFlightHigh noteId=$noteId page=${key.identity.pageIndex} reason=$reason jobGeneration=$jobGeneration currentGeneration=$generation"
                }
                deferred.cancel()
                inFlightRequests.remove(key, deferred)
                inFlightJobsByKey.remove(key)
            }
        }
    }

    private fun removeQueuedJobLocked(job: PdfRenderJob) {
        val key = job.request.cacheKey()
        val tracked = queuedJobsByKey[key]
        if (tracked === job) {
            queuedJobsByKey.remove(key)
        }
        queuedJobs.remove(job)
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
            zoomedOutFallbackMode && request.quality == PdfRenderQuality.MEDIUM -> 110
            zoomedOutFallbackMode && request.quality == PdfRenderQuality.LOW -> if (distance <= 4f) 70 else 20
            zoomedOutFallbackMode && request.quality == PdfRenderQuality.HIGH && !request.isWholePage -> 30
            request.quality == PdfRenderQuality.HIGH && !request.isWholePage -> 100
            request.quality == PdfRenderQuality.MEDIUM -> if (directionBias > 0) 80 else 60
            request.quality == PdfRenderQuality.LOW -> if (distance <= 4f) 40 else 10
            else -> 20
        }
        return basePriority - distance.roundToInt().coerceAtLeast(0)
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
        val high = jobs.count { it.request.quality == PdfRenderQuality.HIGH }
        return "L=$low,M=$medium,H=$high,total=${jobs.size}"
    }

    private fun cacheSummary(): String {
        return "LOW=${cacheBucketSummary(lowQualityCache)}/${bytesToMb(lowQualityBudgetBytes)}MB,MEDIUM=${cacheBucketSummary(mediumQualityCache)}/${bytesToMb(mediumQualityBudgetBytes)}MB,HIGH=${cacheBucketSummary(highQualityCache)}/${bytesToMb(highQualityBudgetBytes)}MB"
    }

    private fun cacheBucketSummary(cache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot>): String {
        synchronized(cache) {
            return "${cache.snapshot().size}e/${bytesToMb(cache.size())}MB"
        }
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
    ): PdfBitmapSnapshot? {
        if (!isCurrent(versionedKey, version)) {
            return null
        }

        val handle: PdfiumDocumentHandle? = obtainDocument(request.sourceFile)
        if (handle == null) {
            recordFailure(request.cacheKey())
            return null
        }

        try {
            if (!isCurrent(versionedKey, version)) {
                return null
            }
            if (handle.pageCount > 0 && request.identity.pageIndex !in 0 until handle.pageCount) {
                Log.w(TAG, "Skipping out-of-range pageIndex=${request.identity.pageIndex} pageCount=${handle.pageCount}")
                recordFailure(request.cacheKey())
                return null
            }
            val snapshot: PdfBitmapSnapshot? = renderSnapshotForQuality(handle, request, versionedKey, version)
            if (snapshot != null) {
                if (!currentCoroutineContext().isActive) {
                    snapshot.bitmap.recycleIfNeeded()
                    return null
                }
                putSnapshot(snapshot)
                return snapshot
            }
            recordFailure(request.cacheKey())
            return null
        } finally {
            trimDocumentCache()
        }
    }

    private suspend fun renderSnapshotForQuality(
        handle: PdfiumDocumentHandle,
        request: PdfRenderRequest,
        versionedKey: PdfBitmapCacheKey,
        version: Long,
    ): PdfBitmapSnapshot? {
        return renderSemaphore.withPermit {
            withContext(Dispatchers.IO) {
            if (!isCurrent(versionedKey, version)) {
                return@withContext null
            }
            if (!currentCoroutineContext().isActive) {
                return@withContext null
            }
            val renderStartMs = SystemClock.elapsedRealtime()
            val bitmap: Bitmap? = backend.renderPage(
                handle = handle,
                pageIndex = request.identity.pageIndex,
                widthPx = request.widthPx,
                heightPx = request.heightPx,
                highQuality = request.quality == PdfRenderQuality.HIGH,
                renderScale = request.scaleBucket,
                offsetX = request.offsetX,
                offsetY = request.offsetY,
                pageLocalLeft = request.pageLocalLeft,
                pageLocalTop = request.pageLocalTop,
                nativeWidthPoints = request.nativeWidthPoints,
                nativeHeightPoints = request.nativeHeightPoints,
            )
            val renderDurationMs = SystemClock.elapsedRealtime() - renderStartMs
            debugRenderLog {
                val renderedBytes = bitmap?.byteCount ?: 0
                val renderedWidth = bitmap?.width ?: 0
                val renderedHeight = bitmap?.height ?: 0
                "renderResult noteId=${request.identity.noteId} page=${request.identity.pageIndex} quality=${request.quality} wholePage=${request.isWholePage} durationMs=$renderDurationMs bitmap=${renderedWidth}x${renderedHeight} bytes=$renderedBytes requested=${request.widthPx}x${request.heightPx} scaleBucket=${request.scaleBucket}"
            }
            if (bitmap != null) {
                if (!isCurrent(versionedKey, version)) {
                    bitmap.recycleIfNeeded()
                    return@withContext null
                }
                if (!currentCoroutineContext().isActive) {
                    bitmap.recycleIfNeeded()
                    return@withContext null
                }
                return@withContext PdfBitmapSnapshot(
                    cacheKey = request.cacheKey(),
                    bitmap = bitmap,
                    renderWidthPx = bitmap.width,
                    renderHeightPx = bitmap.height,
                    createdAtUptimeMs = SystemClock.elapsedRealtime(),
                )
            }

            if (request.quality == PdfRenderQuality.HIGH) {
                return@withContext null
            }
            return@withContext null
            }
        }
    }

    private fun putSnapshot(snapshot: PdfBitmapSnapshot) {
        val cache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot> = cacheFor(snapshot.cacheKey.quality)
        synchronized(cache) {
            cache.put(snapshot.cacheKey, snapshot)
        }
        indexCacheKey(snapshot.cacheKey)
        trimCacheByDistance(snapshot.cacheKey.quality, cache, cache.maxSize())
        snapshotRevisionCounter.incrementAndGet()
        debugRenderLog {
            "cachePut noteId=${snapshot.cacheKey.identity.noteId} page=${snapshot.cacheKey.identity.pageIndex} quality=${snapshot.cacheKey.quality} bitmap=${snapshot.renderWidthPx}x${snapshot.renderHeightPx} bytes=${snapshot.bitmap.byteCount} cache=${cacheSummary()}"
        }
        val listeners = synchronized(onSnapshotCachedListeners) { onSnapshotCachedListeners.toList() }
        listeners.forEach { listener -> listener(snapshot.cacheKey) }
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

    private fun evictionScore(key: PdfBitmapCacheKey, quality: PdfRenderQuality): Long {
        val context = viewportContexts[key.identity.noteId]
        if (context == null) {
            return Long.MAX_VALUE / 4
        }
        val pageDistance = abs(key.identity.pageIndex - context.currentCanvasPageIndex).toLong()
        val qualityPenalty = when (quality) {
            PdfRenderQuality.HIGH -> 3L
            PdfRenderQuality.MEDIUM -> 2L
            PdfRenderQuality.LOW -> 1L
        }
        val directionPenalty = when (context.scrollDirection) {
            ScrollDirection.Down -> if (key.identity.pageIndex < context.currentCanvasPageIndex) 2L else 0L
            ScrollDirection.Up -> if (key.identity.pageIndex > context.currentCanvasPageIndex) 2L else 0L
            ScrollDirection.None -> 0L
        }
        val viewportPenalty = if (!key.isWholePage) 1L else 0L
        return pageDistance * 10L + qualityPenalty * 5L + directionPenalty * 3L + viewportPenalty
    }

    private fun recordFailure(cacheKey: PdfBitmapCacheKey) {
        failureCooldowns[cacheKey] = SystemClock.elapsedRealtime()
    }

    private fun isCurrent(cacheKey: PdfBitmapCacheKey, version: Long): Boolean {
        return requestVersions[cacheKey]?.get() == version
    }

    private fun cacheFor(quality: PdfRenderQuality): LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot> {
        return when (quality) {
            PdfRenderQuality.LOW -> lowQualityCache
            PdfRenderQuality.MEDIUM -> mediumQualityCache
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
                removeIndexedCacheKey(quality, key)
                if (oldValue !== newValue) {
                    oldValue.bitmap.recycleIfNeeded()
                }
            }
        }
    }

    private fun candidateSnapshotsForIdentity(
        identity: PdfPageIdentity,
        quality: PdfRenderQuality,
    ): List<PdfBitmapSnapshot> {
        return when (quality) {
            PdfRenderQuality.HIGH -> snapshotsForIdentity(highQualityCache, highQualityKeysByIdentity, identity)
            PdfRenderQuality.MEDIUM -> buildList {
                addAll(snapshotsForIdentity(mediumQualityCache, mediumQualityKeysByIdentity, identity))
                addAll(snapshotsForIdentity(highQualityCache, highQualityKeysByIdentity, identity))
                addAll(snapshotsForIdentity(lowQualityCache, lowQualityKeysByIdentity, identity))
            }
            PdfRenderQuality.LOW -> buildList {
                addAll(snapshotsForIdentity(lowQualityCache, lowQualityKeysByIdentity, identity))
                addAll(snapshotsForIdentity(mediumQualityCache, mediumQualityKeysByIdentity, identity))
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
            PdfRenderQuality.HIGH -> highQualityKeysByIdentity
        }
    }

    private fun Bitmap.recycleIfNeeded() {
        if (!isRecycled) {
            recycle()
        }
    }

    private fun PdfRenderRequest.normalizeViewportRequest(): PdfRenderRequest {
        if (isWholePage) {
            return this
        }

        val leftPx = (-offsetX).coerceAtLeast(0f)
        val topPx = (-offsetY).coerceAtLeast(0f)
        val rightPx = leftPx + widthPx.coerceAtLeast(1)
        val bottomPx = topPx + heightPx.coerceAtLeast(1)
        val bucketLeft = floor(leftPx / PAGE_BUCKET_PX) * PAGE_BUCKET_PX
        val bucketTop = floor(topPx / PAGE_BUCKET_PX) * PAGE_BUCKET_PX
        val bucketRight = ceil(rightPx / PAGE_BUCKET_PX) * PAGE_BUCKET_PX
        val bucketBottom = ceil(bottomPx / PAGE_BUCKET_PX) * PAGE_BUCKET_PX
        val normalizedWidth = (bucketRight - bucketLeft).roundToInt().coerceAtLeast(PAGE_BUCKET_PX)
        val normalizedHeight = (bucketBottom - bucketTop).roundToInt().coerceAtLeast(PAGE_BUCKET_PX)
        val scale = scaleBucket.coerceAtLeast(0.001f)

        return copy(
            offsetX = -bucketLeft,
            offsetY = -bucketTop,
            widthPx = normalizedWidth,
            heightPx = normalizedHeight,
            pageLocalLeft = bucketLeft / scale,
            pageLocalTop = bucketTop / scale,
        )
    }

    private fun obtainDocument(file: File): PdfiumDocumentHandle? {
        val canonicalPath: String = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        synchronized(documentHandles) {
            val existing: PdfiumDocumentHandle? = documentHandles[canonicalPath]
            if (existing != null) {
                return existing
            }
            val opened: PdfiumDocumentHandle? = backend.openDocument(file)
            if (opened == null) {
                return null
            }
            documentHandles[canonicalPath] = opened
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

    private fun belongsToNote(canonicalPath: String, noteId: Long): Boolean {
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
