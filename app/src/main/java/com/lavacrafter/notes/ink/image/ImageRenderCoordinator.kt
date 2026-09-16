package com.lavacrafter.notes.ink.image

import android.content.ComponentCallbacks2
import android.content.Context
import com.lavacrafter.notes.ink.RenderMemoryCoordinator
import java.util.PriorityQueue
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private data class ImageRasterQueueJob(
    val request: ImageRasterRequest,
    val demandRevision: Long,
    val sequence: Long,
) {
    val key: ImageRasterKey get() = request.key
}

/** A private deduplicating queue: one source/bucket key can be queued once. */
private class ImageRasterQueue {
    private val sequence = AtomicLong(0L)
    private val byKey = LinkedHashMap<ImageRasterKey, ImageRasterQueueJob>()
    private val jobs = PriorityQueue<ImageRasterQueueJob>(
        compareBy<ImageRasterQueueJob> { it.request.priority.order }
            .thenByDescending { it.demandRevision }
            .thenBy { it.sequence },
    )

    fun offer(request: ImageRasterRequest, demandRevision: Long): Boolean {
        val existing = byKey[request.key]
        if (existing != null &&
            existing.request.priority.order <= request.priority.order &&
            existing.demandRevision >= demandRevision &&
            existing.request == request
        ) return false
        if (existing != null) jobs.remove(existing)
        val job = ImageRasterQueueJob(request, demandRevision, sequence.incrementAndGet())
        byKey[request.key] = job
        jobs += job
        return true
    }

    fun poll(): ImageRasterQueueJob? {
        while (jobs.isNotEmpty()) {
            val job = jobs.poll() ?: return null
            if (byKey.remove(job.key, job)) return job
        }
        return null
    }

    fun contains(key: ImageRasterKey): Boolean = key in byKey
    fun removeIf(predicate: (ImageRasterQueueJob) -> Boolean) {
        byKey.values.filter(predicate).forEach { job ->
            byKey.remove(job.key)
            jobs.remove(job)
        }
    }
    fun clear() {
        byKey.clear()
        jobs.clear()
    }
    fun size(): Int = byKey.size
}

/**
 * Demand-driven sampled image scheduler. It owns no View, Canvas, viewport, or scene identity.
 */
internal class ImageRenderCoordinator(
    private val decoder: ImageBitmapDecoder,
    cacheBytes: Long,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val onResourceReady: (ImageResourceReady) -> Unit = {},
) : AutoCloseable {
    companion object {
        fun create(
            context: Context,
            onResourceReady: (ImageResourceReady) -> Unit = {},
        ): ImageRenderCoordinator = ImageRenderCoordinator(
            decoder = AndroidImageBitmapDecoder(),
            cacheBytes = RenderMemoryCoordinator.resolveBudget(context).imageCacheBytes.toLong(),
            onResourceReady = onResourceReady,
        )
    }

    private val lock = Any()
    private val cache = ImageBitmapCache(cacheBytes)
    private val queue = ImageRasterQueue()
    private val failures = LinkedHashMap<ImageRasterKey, Long>()
    private val rejectedPrefetchKeys = LinkedHashSet<ImageRasterKey>()
    private var currentDemand = ImageDemand.empty(0L)
    private var currentRequests = emptyMap<ImageRasterKey, ImageRasterRequest>()
    private var renderingKey: ImageRasterKey? = null
    private var renderingGeneration: Long? = null
    private var workerJob: Job? = null
    private var generation = 0L
    private var closed = false

    fun publishDemand(demand: ImageDemand) {
        synchronized(lock) {
            if (closed || demand.revision < currentDemand.revision) return
            currentDemand = demand
            currentRequests = mergeRequests(demand.requiredRequests)
            rejectedPrefetchKeys.removeIf { key ->
                val request = currentRequests[key]
                request == null || request.priority == ImageRasterPriority.VISIBLE
            }
            queue.removeIf { it.key !in currentRequests }
            failures.keys.removeIf { key ->
                key !in currentRequests || failures.getValue(key) < demand.revision
            }
            currentRequests.values.forEach { request ->
                if (queue.contains(request.key)) queue.offer(request, demand.revision)
            }
            enqueueMissingLocked()
            pumpLocked()
        }
    }

    fun acquireBestCachedBitmap(sourceKey: ImageSourceKey, targetBucket: ImageRasterBucket): ImageBitmapLease? =
        cache.acquireBest(sourceKey, targetBucket)

    fun snapshot(): ImageCoordinatorSnapshot = synchronized(lock) {
        ImageCoordinatorSnapshot(
            demandRevision = currentDemand.revision,
            queuedCount = queue.size(),
            renderingKey = renderingKey,
            cacheEntryCount = cache.entryCount(),
            cacheBytes = cache.residentBytes(),
            cacheHits = cache.hitCount(),
            cacheMisses = cache.missCount(),
        )
    }

    @Suppress("DEPRECATION")
    fun trimMemory(level: Int) {
        when (level) {
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
            ComponentCallbacks2.TRIM_MEMORY_MODERATE,
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
            -> {
                synchronized(lock) {
                    if (closed) return
                    currentDemand = ImageDemand.empty(currentDemand.revision)
                    currentRequests = emptyMap()
                    failures.clear()
                    rejectedPrefetchKeys.clear()
                    queue.clear()
                    generation += 1L
                }
                cache.clear()
            }

            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            -> {
                synchronized(lock) {
                    if (closed) return
                    val protectedSources = visibleSourceKeysLocked()
                    currentDemand = ImageDemand.empty(currentDemand.revision)
                    currentRequests = emptyMap()
                    failures.clear()
                    rejectedPrefetchKeys.clear()
                    queue.clear()
                    generation += 1L
                    cache.trimToBytes(
                        targetBytes = cache.budgetBytes / 2L,
                        protectedSourceKeys = protectedSources,
                        evictProtectedWhenRequired = false,
                    )
                }
            }
        }
    }

    /** Stops queued work for a detached viewport without discarding reusable resident bitmaps. */
    fun clearDemand() {
        synchronized(lock) {
            if (closed) return
            currentDemand = ImageDemand.empty(currentDemand.revision)
            currentRequests = emptyMap()
            failures.clear()
            rejectedPrefetchKeys.clear()
            queue.clear()
            // Invalidate an in-flight decode so an inactive/detached viewport cannot admit its
            // stale bitmap after demand has been withdrawn.
            generation += 1L
        }
    }

    fun clear() {
        synchronized(lock) {
            if (closed) return
            currentDemand = ImageDemand.empty(currentDemand.revision)
            currentRequests = emptyMap()
            failures.clear()
            rejectedPrefetchKeys.clear()
            queue.clear()
            generation += 1L
        }
        cache.clear()
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            currentRequests = emptyMap()
            failures.clear()
            rejectedPrefetchKeys.clear()
            queue.clear()
            workerJob?.cancel()
        }
        scope.cancel()
        cache.clear()
    }

    private fun enqueueMissingLocked() {
        currentRequests.values.forEach { request ->
            if (cache.hasAdequateRaster(
                    request.key.sourceKey,
                    request.key.bucket,
                    request.estimatedMaximumBytes,
                ) ||
                queue.contains(request.key) ||
                renderingKey == request.key ||
                request.key in rejectedPrefetchKeys ||
                failures[request.key] == currentDemand.revision
            ) return@forEach
            queue.offer(request, currentDemand.revision)
        }
    }

    private fun pumpLocked() {
        if (closed || renderingKey != null) return
        while (true) {
            val job = queue.poll() ?: return
            val current = currentRequests[job.key] ?: continue
            if (cache.hasAdequateRaster(
                    job.key.sourceKey,
                    job.key.bucket,
                    current.estimatedMaximumBytes,
                ) ||
                failures[job.key] == currentDemand.revision
            ) continue
            val renderGeneration = generation
            renderingKey = job.key
            renderingGeneration = renderGeneration
            workerJob = scope.launch { render(job, renderGeneration) }
            return
        }
    }

    private fun render(job: ImageRasterQueueJob, renderGeneration: Long) {
        val result = try {
            decoder.decode(job.request)
        } catch (_: OutOfMemoryError) {
            ImageDecodeResult.Failure
        } catch (_: Exception) {
            ImageDecodeResult.Failure
        }
        complete(job, result, renderGeneration)
    }

    private fun complete(job: ImageRasterQueueJob, result: ImageDecodeResult, renderGeneration: Long) {
        var ready: ImageResourceReady? = null
        synchronized(lock) {
            if (renderingKey != job.key || renderingGeneration != renderGeneration) {
                recycleDecodedResult(result)
                return
            }
            renderingKey = null
            renderingGeneration = null
            workerJob = null
            if (!closed && generation == renderGeneration) {
                when (result) {
                    is ImageDecodeResult.Success -> {
                        val protectedSources = visibleSourceKeysLocked() - job.key.sourceKey
                        val admitted = cache.put(
                            ImageBitmapSnapshot(
                                key = job.key,
                                bitmap = result.bitmap,
                                sourceWidthPx = result.sourceWidthPx,
                                sourceHeightPx = result.sourceHeightPx,
                                isFullSource = result.isFullSource,
                            ),
                            protectedSourceKeys = protectedSources,
                            maximumReusableBytes = job.request.estimatedMaximumBytes,
                        )
                        if (admitted) {
                            failures.remove(job.key)
                            val consumers = currentRequests.values.asSequence()
                                .filter { it.key.sourceKey == job.key.sourceKey }
                                .flatMap { it.consumerImageIds.asSequence() }
                                .toSet()
                            if (consumers.isNotEmpty()) {
                                ready = ImageResourceReady(job.key.sourceKey, consumers, currentDemand.revision)
                            }
                        } else if (job.key in currentRequests) {
                            if (currentRequests[job.key]?.priority == ImageRasterPriority.NEARBY_PREFETCH) {
                                rejectedPrefetchKeys += job.key
                            }
                            failures[job.key] = currentDemand.revision
                        }
                    }

                    ImageDecodeResult.Failure -> if (job.key in currentRequests) {
                        failures[job.key] = currentDemand.revision
                    }
                }
            } else {
                recycleDecodedResult(result)
            }
            if (!closed) {
                enqueueMissingLocked()
                pumpLocked()
            }
        }
        ready?.let { event ->
            val stillCurrent = synchronized(lock) {
                !closed && currentDemand.revision == event.demandRevision &&
                    currentRequests.values.asSequence()
                        .filter { it.key.sourceKey == event.sourceKey }
                        .flatMap { it.consumerImageIds.asSequence() }
                        .toSet() == event.consumerImageIds
            }
            if (stillCurrent) onResourceReady(event)
        }
    }

    private fun mergeRequests(requests: List<ImageRasterRequest>): Map<ImageRasterKey, ImageRasterRequest> =
        requests.groupBy { it.key }.mapValues { (_, duplicates) ->
            val first = duplicates.first()
            first.copy(
                consumerImageIds = duplicates.flatMapTo(LinkedHashSet()) { it.consumerImageIds },
                priority = duplicates.minBy { it.priority.order }.priority,
            )
        }

    private fun visibleSourceKeysLocked(): Set<ImageSourceKey> = currentRequests.values.asSequence()
        .filter { it.priority == ImageRasterPriority.VISIBLE }
        .map { it.key.sourceKey }
        .toSet()

    private fun recycleDecodedResult(result: ImageDecodeResult) {
        if (result is ImageDecodeResult.Success && !result.bitmap.isRecycled) result.bitmap.recycle()
    }
}
