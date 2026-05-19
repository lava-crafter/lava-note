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
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import android.app.ActivityManager
import com.lavacrafter.notes.BuildConfig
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
        private const val CACHE_BUDGET_DIVISOR: Int = 4
        private const val MAX_CACHE_MB: Long = 256L
        private const val MIN_CACHE_MB: Long = 32L
        private const val FAILURE_COOLDOWN_MS: Long = 2_000L
        private const val DOCUMENT_HOLD_LIMIT: Int = 4
        private const val PAGE_BUCKET_PX: Int = 256
        private const val MAX_ACTIVE_RENDERS: Int = 2
        private const val MAX_IN_FLIGHT_VIEWPORT_REQUESTS_PER_PAGE: Int = 4
        private const val MAX_IN_FLIGHT_VIEWPORT_REQUESTS_TOTAL: Int = 12
        private const val VERBOSE_LOGS: Boolean = false
        private const val ENABLE_RENDER_LOGS: Boolean = true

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
    private val failureCooldowns: ConcurrentHashMap<PdfBitmapCacheKey, Long> = ConcurrentHashMap()
    private val snapshotRevisionCounter: AtomicLong = AtomicLong(0L)
    private val renderSemaphore = Semaphore(MAX_ACTIVE_RENDERS)
    private val lowQualityKeysByIdentity: ConcurrentHashMap<PdfPageIdentity, LinkedHashSet<PdfBitmapCacheKey>> = ConcurrentHashMap()
    private val mediumQualityKeysByIdentity: ConcurrentHashMap<PdfPageIdentity, LinkedHashSet<PdfBitmapCacheKey>> = ConcurrentHashMap()
    private val highQualityKeysByIdentity: ConcurrentHashMap<PdfPageIdentity, LinkedHashSet<PdfBitmapCacheKey>> = ConcurrentHashMap()

    private val lowQualityCache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot>
    private val mediumQualityCache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot>
    private val highQualityCache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot>

    init {
        val activityManager = applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memoryClassMb: Int = activityManager?.let { manager ->
            max(manager.memoryClass, manager.largeMemoryClass.takeIf { it > 0 } ?: manager.memoryClass)
        } ?: 128
        val isLowRamDevice = activityManager?.isLowRamDevice == true
        val budgetDivisor = if (isLowRamDevice) CACHE_BUDGET_DIVISOR * 2 else CACHE_BUDGET_DIVISOR
        val maxCacheBytes = if (isLowRamDevice) MAX_CACHE_MB * 1024L * 1024L / 2L else MAX_CACHE_MB * 1024L * 1024L
        val minCacheBytes = if (isLowRamDevice) MIN_CACHE_MB * 1024L * 1024L / 2L else MIN_CACHE_MB * 1024L * 1024L
        val cacheBudgetBytes: Long = max(
            minCacheBytes,
            min(
                maxCacheBytes,
                (memoryClassMb.toLong() * 1024L * 1024L) / budgetDivisor,
            ),
        )
        val minLowBudget = if (isLowRamDevice) 4L * 1024L * 1024L else 6L * 1024L * 1024L
        val minMediumBudget = if (isLowRamDevice) 4L * 1024L * 1024L else 8L * 1024L * 1024L
        val minHighBudget = if (isLowRamDevice) 6L * 1024L * 1024L else 8L * 1024L * 1024L
        val lowBudget: Int = max(minLowBudget, cacheBudgetBytes / 5L).toInt()
        val mediumBudget: Int = max(minMediumBudget, cacheBudgetBytes / 3L).toInt()
        val highBudget: Int = max(minHighBudget, cacheBudgetBytes - lowBudget.toLong() - mediumBudget.toLong()).toInt()
        lowQualityCache = buildCache(lowBudget, PdfRenderQuality.LOW)
        mediumQualityCache = buildCache(mediumBudget, PdfRenderQuality.MEDIUM)
        highQualityCache = buildCache(highBudget, PdfRenderQuality.HIGH)
    }

    private var onSnapshotCached: ((PdfBitmapCacheKey) -> Unit)? = null

    val snapshotRevision: Long
        get() = snapshotRevisionCounter.get()

    fun setOnSnapshotCachedListener(listener: ((PdfBitmapCacheKey) -> Unit)?) {
        onSnapshotCached = listener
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
            key.isWholePage && key.scaleBucket <= request.scaleBucket && key.scaleBucket >= minScale
        }

        // Return the one with the largest scale <= request.scaleBucket,
        // but only if it is sufficiently close to avoid obvious upscaling blur.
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
            isWholePage -> 0.8f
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

        if (noteId == null) {
            failureCooldowns.clear()
            inFlightRequests.values.forEach { deferred -> deferred.cancel() }
            inFlightRequests.clear()
            requestVersions.clear()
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
            }
            shouldRemove
        }
        requestVersions.keys.removeIf { key -> key.identity.noteId == noteId }
        failureCooldowns.keys.removeIf { key -> key.identity.noteId == noteId }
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
        }
    }

    fun hasCachedSnapshot(identity: PdfPageIdentity, quality: PdfRenderQuality): Boolean {
        return snapshotsForIdentity(cacheFor(quality), indexFor(quality), identity).isNotEmpty()
    }

    fun cancelLowerQualityWork(identity: PdfPageIdentity) {
        inFlightRequests.entries.forEach { entry ->
            val key = entry.key
            if (key.identity != identity || key.quality == PdfRenderQuality.HIGH) {
                return@forEach
            }
            entry.value.cancel()
            inFlightRequests.remove(key, entry.value)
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

        if (inFlightRequests[cacheKey] != null) {
            return
        }

        if (BuildConfig.DEBUG && VERBOSE_LOGS) {
            Log.d(TAG, "Scheduling render: ${request.identity} quality=${request.quality} size=${request.widthPx}x${request.heightPx} inFlight=${inFlightRequests.size}")
        }
        cancelStaleWork(request)

        val versionedKey: PdfBitmapCacheKey = request.cacheKey()
        val version: Long = requestVersions.computeIfAbsent(versionedKey) { AtomicLong(0L) }.incrementAndGet()
        val deferred: Deferred<PdfBitmapSnapshot?> = scope.async {
            renderSnapshot(request, versionedKey, version)
        }
        val previous: Deferred<PdfBitmapSnapshot?>? = inFlightRequests.putIfAbsent(cacheKey, deferred)
        if (previous != null) {
            deferred.cancel()
            return
        }
        deferred.invokeOnCompletion {
            inFlightRequests.remove(cacheKey, deferred)
        }
    }

    private fun cancelStaleWork(request: PdfRenderRequest) {
        val currentKey = request.cacheKey()
        if (!request.isWholePage) {
            trimInFlightViewportWork(currentKey)
            return
        }

        inFlightRequests.entries.forEach { entry ->
            val key: PdfBitmapCacheKey = entry.key
            if (key.identity != request.identity) {
                return@forEach
            }
            if (key == currentKey) {
                return@forEach
            }

            if (request.isWholePage) {
                if (!key.isWholePage) {
                    return@forEach
                }
            } else if (key.isWholePage) {
                // Keep the whole-page fallback alive while viewport renders churn.
                return@forEach
            }

            if (BuildConfig.DEBUG && VERBOSE_LOGS) {
                Log.d(TAG, "Cancelling stale render: ${key.identity} quality=${key.quality} size=${key.widthPx}x${key.heightPx} wholePage=${key.isWholePage}")
            }
            entry.value.cancel()
        }
    }

    private fun trimInFlightViewportWork(currentKey: PdfBitmapCacheKey) {
        val samePageViewportEntries = inFlightRequests.entries
            .filter { (key, _) ->
                key.identity == currentKey.identity && !key.isWholePage && key != currentKey
            }
        val totalViewportEntries = inFlightRequests.entries
            .filter { (key, _) -> !key.isWholePage && key != currentKey }
        val candidates = LinkedHashMap<PdfBitmapCacheKey, Deferred<PdfBitmapSnapshot?>>()

        if (samePageViewportEntries.size >= MAX_IN_FLIGHT_VIEWPORT_REQUESTS_PER_PAGE) {
            samePageViewportEntries
                .sortedByDescending { (key, _) -> viewportDistanceScore(currentKey, key) }
                .take(samePageViewportEntries.size - MAX_IN_FLIGHT_VIEWPORT_REQUESTS_PER_PAGE + 1)
                .forEach { (key, deferred) -> candidates[key] = deferred }
        }

        if (totalViewportEntries.size >= MAX_IN_FLIGHT_VIEWPORT_REQUESTS_TOTAL) {
            totalViewportEntries
                .sortedByDescending { (key, _) ->
                    if (key.identity == currentKey.identity) viewportDistanceScore(currentKey, key) else Float.MAX_VALUE
                }
                .take(totalViewportEntries.size - MAX_IN_FLIGHT_VIEWPORT_REQUESTS_TOTAL + 1)
                .forEach { (key, deferred) -> candidates[key] = deferred }
        }

        candidates.forEach { (key, deferred) ->
            if (BuildConfig.DEBUG && VERBOSE_LOGS) {
                Log.d(TAG, "Cancelling queued viewport render: ${key.identity} quality=${key.quality} size=${key.widthPx}x${key.heightPx}")
            }
            deferred.cancel()
            inFlightRequests.remove(key, deferred)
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
            if (BuildConfig.DEBUG && VERBOSE_LOGS) {
                Log.d(TAG, "Starting actual render: ${request.identity} quality=${request.quality}")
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
        snapshotRevisionCounter.incrementAndGet()
        onSnapshotCached?.invoke(snapshot.cacheKey)
        if (BuildConfig.DEBUG && ENABLE_RENDER_LOGS) {
            val key = snapshot.cacheKey
            Log.d(
                TAG,
                "cached quality=${key.quality} page=${key.identity.pageIndex} noteId=${key.identity.noteId} size=${key.widthPx}x${key.heightPx} " +
                    "scale=${"%.2f".format(key.scaleBucket)} wholePage=${key.isWholePage}"
            )
        }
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

    private fun recordFailure(cacheKey: PdfBitmapCacheKey) {
        failureCooldowns[cacheKey] = SystemClock.elapsedRealtime()
    }

    private fun isCurrent(cacheKey: PdfBitmapCacheKey, version: Long): Boolean {
        return requestVersions[cacheKey]?.get() == version
    }

    private fun cacheFor(quality: PdfRenderQuality): LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot> {
        return if (quality == PdfRenderQuality.HIGH) {
            highQualityCache
        } else if (quality == PdfRenderQuality.MEDIUM) {
            mediumQualityCache
        } else {
            lowQualityCache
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
            }
        }
    }

    private fun candidateSnapshotsForIdentity(
        identity: PdfPageIdentity,
        quality: PdfRenderQuality,
    ): List<PdfBitmapSnapshot> {
        return if (quality == PdfRenderQuality.HIGH) {
            snapshotsForIdentity(highQualityCache, highQualityKeysByIdentity, identity)
        } else if (quality == PdfRenderQuality.MEDIUM) {
            buildList {
                addAll(snapshotsForIdentity(mediumQualityCache, mediumQualityKeysByIdentity, identity))
                addAll(snapshotsForIdentity(highQualityCache, highQualityKeysByIdentity, identity))
            }
        } else {
            buildList {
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
        return if (quality == PdfRenderQuality.HIGH) {
            highQualityKeysByIdentity
        } else if (quality == PdfRenderQuality.MEDIUM) {
            mediumQualityKeysByIdentity
        } else {
            lowQualityKeysByIdentity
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
