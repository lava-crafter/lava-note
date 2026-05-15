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
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.ink.pdf.internal.PdfiumBackend
import com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import java.io.File
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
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
        private const val PAGE_BUCKET_PX: Int = 64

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

    private val lowQualityCache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot>
    private val highQualityCache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot>

    init {
        val activityManager = applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val memoryClassMb: Int = activityManager?.memoryClass ?: 128
        val cacheBudgetBytes: Long = max(
            MIN_CACHE_MB * 1024L * 1024L,
            min(
                MAX_CACHE_MB * 1024L * 1024L,
                (memoryClassMb.toLong() * 1024L * 1024L) / CACHE_BUDGET_DIVISOR,
            ),
        )
        val lowBudget: Int = max(8L * 1024L * 1024L, cacheBudgetBytes / 3L).toInt()
        val highBudget: Int = max(8L * 1024L * 1024L, cacheBudgetBytes - lowBudget.toLong()).toInt()
        lowQualityCache = buildCache(lowBudget)
        highQualityCache = buildCache(highBudget)
    }

    private var onSnapshotCached: ((PdfBitmapCacheKey) -> Unit)? = null

    val snapshotRevision: Long
        get() = snapshotRevisionCounter.get()

    fun setOnSnapshotCachedListener(listener: ((PdfBitmapCacheKey) -> Unit)?) {
        onSnapshotCached = listener
    }

    fun peekSnapshot(request: PdfRenderRequest): PdfBitmapSnapshot? {
        val normalizedRequest: PdfRenderRequest = if (request.quality == PdfRenderQuality.HIGH) {
            request
        } else {
            request.normalize()
        }
        val exactKey: PdfBitmapCacheKey = normalizedRequest.cacheKey()
        cacheFor(normalizedRequest.quality).let { cache ->
            synchronized(cache) {
                cache.get(exactKey)?.let { snapshot ->
                    return snapshot
                }
            }
        }

        if (normalizedRequest.quality == PdfRenderQuality.HIGH) {
            return findHighQualityViewportFallback(normalizedRequest, exactKey)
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
        val candidates = mutableListOf<PdfBitmapSnapshot>()

        listOf(lowQualityCache, highQualityCache).forEach { cache ->
            synchronized(cache) {
                cache.snapshot().forEach { (key, snapshot) ->
                    if (key.identity != request.identity || key.isWholePage) {
                        return@forEach
                    }
                    if (request.quality == PdfRenderQuality.HIGH && key.quality != PdfRenderQuality.HIGH) {
                        return@forEach
                    }
                    if (key.scaleBucket < minScale) {
                        return@forEach
                    }
                    if (overlapArea(requestKey, key) <= 0L) {
                        return@forEach
                    }
                    candidates.add(snapshot)
                }
            }
        }

        return candidates.maxByOrNull { snapshot ->
            val key = snapshot.cacheKey
            val overlapScore = overlapArea(requestKey, key)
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
        val candidates = mutableListOf<PdfBitmapSnapshot>()
        synchronized(highQualityCache) {
            highQualityCache.snapshot().forEach { (key, snapshot) ->
                if (key.identity != request.identity || key.isWholePage) {
                    return@forEach
                }
                if (key.quality != PdfRenderQuality.HIGH || key.scaleBucket < request.scaleBucket) {
                    return@forEach
                }
                if (overlapDocumentArea(requestKey, key) <= 0f) {
                    return@forEach
                }
                candidates.add(snapshot)
            }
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
        val candidates = mutableListOf<PdfBitmapSnapshot>()

        listOf(lowQualityCache, highQualityCache).forEach { cache ->
            synchronized(cache) {
                cache.snapshot().forEach { (key, snapshot) ->
                    if (key.identity != identity || !key.isWholePage) {
                        return@forEach
                    }
                    if (request.quality == PdfRenderQuality.HIGH && key.quality != PdfRenderQuality.HIGH) {
                        return@forEach
                    }
                    if (key.scaleBucket > request.scaleBucket) {
                        return@forEach
                    }
                    if (key.scaleBucket < minScale) {
                        return@forEach
                    }
                    candidates.add(snapshot)
                }
            }
        }

        // Return the one with the largest scale <= request.scaleBucket,
        // but only if it is sufficiently close to avoid obvious upscaling blur.
        return candidates
            .maxByOrNull { it.cacheKey.scaleBucket }
    }

    private fun findAnyHighQualityFallback(request: PdfRenderRequest): PdfBitmapSnapshot? {
        val wholePageCandidates = mutableListOf<PdfBitmapSnapshot>()
        val viewportCandidates = mutableListOf<PdfBitmapSnapshot>()

        synchronized(highQualityCache) {
            highQualityCache.snapshot().forEach { (key, snapshot) ->
                if (key.identity != request.identity) {
                    return@forEach
                }
                if (key.isWholePage) {
                    wholePageCandidates.add(snapshot)
                } else if (!request.isWholePage && overlapArea(request.cacheKey(), key) > 0L) {
                    viewportCandidates.add(snapshot)
                }
            }
        }

        if (wholePageCandidates.isNotEmpty()) {
            return wholePageCandidates.maxByOrNull { it.cacheKey.scaleBucket }
        }
        return viewportCandidates.maxByOrNull { it.cacheKey.scaleBucket }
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

    private fun overlapArea(first: PdfBitmapCacheKey, second: PdfBitmapCacheKey): Long {
        val left = max(first.offsetX, second.offsetX)
        val top = max(first.offsetY, second.offsetY)
        val right = min(first.offsetX + first.widthPx, second.offsetX + second.widthPx)
        val bottom = min(first.offsetY + first.heightPx, second.offsetY + second.heightPx)
        if (right <= left || bottom <= top) {
            return 0L
        }
        return (right - left).toLong() * (bottom - top).toLong()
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

        val normalizedRequest: PdfRenderRequest = if (request.quality == PdfRenderQuality.HIGH) {
            request
        } else {
            request.normalize()
        }
        val exactKey: PdfBitmapCacheKey = normalizedRequest.cacheKey()
        val exactSnapshot: PdfBitmapSnapshot? = synchronized(cacheFor(normalizedRequest.quality)) {
            cacheFor(normalizedRequest.quality).get(exactKey)
        }
        
        if (exactSnapshot == null) {
            schedule(normalizedRequest)
        }
        return exactSnapshot
    }

    suspend fun awaitSnapshot(request: PdfRenderRequest): PdfBitmapSnapshot? {
        val normalizedRequest = request.normalize()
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
        schedule(if (request.quality == PdfRenderQuality.HIGH) request else request.normalize())
    }

    fun clear(noteId: Long? = null) {
        snapshotRevisionCounter.incrementAndGet()
        clearCache(lowQualityCache, noteId)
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

        Log.d(TAG, "Scheduling render: ${request.identity} quality=${request.quality} size=${request.widthPx}x${request.heightPx} inFlight=${inFlightRequests.size}")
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
        if (request.quality == PdfRenderQuality.HIGH && !request.isWholePage) {
            return
        }
        val currentKey = request.cacheKey()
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

            if (BuildConfig.DEBUG) {
                Log.d(TAG, "Cancelling stale render: ${key.identity} quality=${key.quality} size=${key.widthPx}x${key.heightPx} wholePage=${key.isWholePage}")
            }
            entry.value.cancel()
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
            Log.d(TAG, "Starting actual render: ${request.identity} quality=${request.quality}")
            val snapshot: PdfBitmapSnapshot? = renderSnapshotForQuality(handle, request, versionedKey, version)
            if (snapshot != null) {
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
        val widthPx: Int = max(1, request.widthPx)
        val heightPx: Int = max(1, request.heightPx)
        return withContext(Dispatchers.IO) {
            if (!isCurrent(versionedKey, version)) {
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

    private fun putSnapshot(snapshot: PdfBitmapSnapshot) {
        val cache: LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot> = cacheFor(snapshot.cacheKey.quality)
        synchronized(cache) {
            cache.put(snapshot.cacheKey, snapshot)
        }
        snapshotRevisionCounter.incrementAndGet()
        onSnapshotCached?.invoke(snapshot.cacheKey)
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
        } else {
            lowQualityCache
        }
    }

    private fun buildCache(maxSizeBytes: Int): LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot> {
        return object : LruCache<PdfBitmapCacheKey, PdfBitmapSnapshot>(maxSizeBytes) {
            override fun sizeOf(key: PdfBitmapCacheKey, value: PdfBitmapSnapshot): Int {
                return value.bitmap.byteCount
            }
        }
    }

    private fun PdfRenderRequest.normalize(): PdfRenderRequest {
        val qOffsetX = (offsetX / PAGE_BUCKET_PX) * PAGE_BUCKET_PX
        val qOffsetY = (offsetY / PAGE_BUCKET_PX) * PAGE_BUCKET_PX
        val normalizedWidth = quantize((widthPx + (offsetX - qOffsetX)).roundToInt())
        val normalizedHeight = quantize((heightPx + (offsetY - qOffsetY)).roundToInt())

        return copy(
            offsetX = qOffsetX,
            offsetY = qOffsetY,
            widthPx = normalizedWidth,
            heightPx = normalizedHeight,
        )
    }

    private fun quantize(sizePx: Int): Int {
        val positiveSize: Int = max(1, sizePx)
        val bucketCount: Int = (positiveSize + PAGE_BUCKET_PX - 1) / PAGE_BUCKET_PX
        return max(PAGE_BUCKET_PX, bucketCount * PAGE_BUCKET_PX)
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
