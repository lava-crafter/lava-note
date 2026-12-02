// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.image

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import com.lavacrafter.notes.ink.RenderMemoryAllocator
import com.lavacrafter.notes.ink.RenderMemoryCoordinator
import java.util.IdentityHashMap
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
@OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
internal class ImageRenderCoordinator(
    private val decoder: ImageBitmapDecoder,
    cacheBytes: Long,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val onResourceReady: (ImageResourceReady) -> Unit = {},
    private val memoryAllocator: RenderMemoryAllocator? = null,
    private val memoryOwnerId: String = "image-test-${OWNER_SEQUENCE.incrementAndGet()}",
) : AutoCloseable {
    companion object {
        private val OWNER_SEQUENCE = AtomicLong(0L)

        fun create(
            context: Context,
            onResourceReady: (ImageResourceReady) -> Unit = {},
        ): ImageRenderCoordinator = ImageRenderCoordinator(
            decoder = AndroidImageBitmapDecoder(),
            cacheBytes = RenderMemoryCoordinator.resolveBudget(context).totalBytes.toLong(),
            onResourceReady = onResourceReady,
            memoryAllocator = RenderMemoryCoordinator.allocator(context),
            memoryOwnerId = "image-${OWNER_SEQUENCE.incrementAndGet()}",
        )
    }

    private val lock = Any()
    private data class ResidentLease(
        val key: ImageRasterKey,
        val bitmap: Bitmap,
        val lease: RenderMemoryAllocator.Lease,
    )
    private val transientLeases = LinkedHashMap<ImageRasterKey, RenderMemoryAllocator.Lease>()
    private val residentLeases = IdentityHashMap<Bitmap, ResidentLease>()
    private val allocatorBlockedKeys = LinkedHashSet<ImageRasterKey>()
    private val cache = ImageBitmapCache(cacheBytes) { snapshot ->
        // Image draw leases can defer actual recycling. Do not enter the coordinator lock from the
        // cache lock; release the matching allocator lease asynchronously.
        // Physical cleanup must also run when the coordinator scope has already been cancelled.
        scope.launch(start = kotlinx.coroutines.CoroutineStart.ATOMIC) { releaseResidentLease(snapshot) }
    }
    private val memoryConsumer = memoryAllocator?.registerConsumer(
        ownerId = memoryOwnerId,
        callbacks = RenderMemoryAllocator.ConsumerCallbacks(
            onReclaim = ::onAllocatorReclaim,
            onBudgetAvailable = ::onAllocatorBudgetAvailable,
            currentResidentBytes = ::currentCacheResidentBytesForAllocator,
        ),
    )
    private val queue = ImageRasterQueue()
    private val failures = LinkedHashMap<ImageRasterKey, Long>()
    private val rejectedPrefetchKeys = LinkedHashSet<ImageRasterKey>()
    private var currentDemand = ImageDemand.empty(0L)
    private var demandAttached = false
    private var currentRequests = emptyMap<ImageRasterKey, ImageRasterRequest>()
    private var renderingKey: ImageRasterKey? = null
    private var renderingGeneration: Long? = null
    private var workerJob: Job? = null
    private var generation = 0L
    private var allocatorPlanGeneration = 0L
    private var closed = false

    fun publishDemand(demand: ImageDemand) {
        synchronized(lock) {
            if (closed || demand.revision < currentDemand.revision) return
            val admissionPlan = publishWorkingSet(demand)
            val previousDemandRevision = currentDemand.revision
            currentDemand = demand
            demandAttached = true
            allocatorPlanGeneration = admissionPlan?.generation ?: allocatorPlanGeneration
            if (previousDemandRevision != demand.revision) allocatorBlockedKeys.clear()
            allocatorBlockedKeys.removeIf { it !in demand.requiredRequests.mapTo(linkedSetOf()) { request -> request.key } }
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
            retagResidentLeasesLocked()
            enqueueMissingLocked()
            pumpLocked()
        }
    }

    fun acquireBestCachedBitmap(sourceKey: ImageSourceKey, targetBucket: ImageRasterBucket): ImageBitmapLease? =
        cache.acquireBest(sourceKey, targetBucket)

    fun snapshot(): ImageCoordinatorSnapshot {
        val allocatorSnapshot = memoryAllocator?.snapshot(includeShadowAccounting = false)
        return synchronized(lock) {
        ImageCoordinatorSnapshot(
            demandRevision = currentDemand.revision,
            queuedCount = queue.size(),
            renderingKey = renderingKey,
            cacheEntryCount = cache.entryCount(),
            cacheBytes = cache.residentBytes(),
            cacheHits = cache.hitCount(),
            cacheMisses = cache.missCount(),
            allocatorPlanGeneration = allocatorPlanGeneration,
            allocatorGrantedBytes = allocatorSnapshot?.grantedBytes ?: 0L,
            allocatorCapBytes = allocatorSnapshot?.capBytes ?: 0L,
            budgetBlockedVisibleCount = allocatorBlockedKeys.count { key ->
                currentRequests[key]?.priority == ImageRasterPriority.VISIBLE
            },
        )
        }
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
                    invalidateDemandLocked()
                    currentRequests = emptyMap()
                    failures.clear()
                    rejectedPrefetchKeys.clear()
                    queue.clear()
                    allocatorBlockedKeys.clear()
                    generation += 1L
                    memoryConsumer?.clearWorkingSet()
                }
                cache.clear()
            }

            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            -> {
                synchronized(lock) {
                    if (closed) return
                    // Phase 6 §110.5: LOW keeps the images of the current demand (visible and nearby);
                    // CRITICAL only the visible ones. A pane without demand releases all of them.
                    // As in the History and PDF layers the visible demand survives: the pane is still
                    // on screen, and nothing republishes it until the viewport or content changes.
                    if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
                        currentRequests = currentRequests.filterValues { it.priority == ImageRasterPriority.VISIBLE }
                    }
                    val protectedSources = visibleSourceKeysLocked()
                    cache.evictSourcesExcept(currentRequests.keys.mapTo(hashSetOf()) { it.sourceKey })
                    cache.trimToBytes(
                        targetBytes = cache.budgetBytes / 2L,
                        protectedSourceKeys = protectedSources,
                        evictProtectedWhenRequired = false,
                    )
                    // A prefetch released here must not decode back when the next decode completes.
                    currentRequests = currentRequests.filter { (key, request) ->
                        request.priority == ImageRasterPriority.VISIBLE ||
                            cache.hasAdequateRaster(key.sourceKey, key.bucket, request.estimatedMaximumBytes)
                    }
                    rejectedPrefetchKeys.clear()
                    queue.removeIf { it.key !in currentRequests }
                    allocatorBlockedKeys.removeIf { it !in currentRequests }
                    retagResidentLeasesLocked()
                }
            }
        }
    }

    /** Stops queued work for a detached viewport without discarding reusable resident bitmaps. */
    fun clearDemand() {
        synchronized(lock) {
            if (closed) return
            invalidateDemandLocked()
            currentRequests = emptyMap()
            failures.clear()
            rejectedPrefetchKeys.clear()
            queue.clear()
            allocatorBlockedKeys.clear()
            generation += 1L
            retagResidentLeasesLocked()
            memoryConsumer?.clearWorkingSet()
        }
    }

    fun clear() {
        synchronized(lock) {
            if (closed) return
            invalidateDemandLocked()
            currentRequests = emptyMap()
            failures.clear()
            rejectedPrefetchKeys.clear()
            queue.clear()
            allocatorBlockedKeys.clear()
            generation += 1L
            memoryConsumer?.clearWorkingSet()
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
            allocatorBlockedKeys.clear()
            workerJob?.cancel()
            memoryConsumer?.clearWorkingSet()
        }
        scope.cancel()
        cache.clear()
        memoryConsumer?.unregisterConsumer()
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
                request.key in allocatorBlockedKeys ||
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
            if (job.key in allocatorBlockedKeys) {
                queue.offer(job.request, currentDemand.revision)
                return
            }
            val lease = when (val reservation = reserveForDecodeLocked(job.request)) {
                null -> null
                is RenderMemoryAllocator.Reservation.Granted -> reservation.lease
                is RenderMemoryAllocator.Reservation.Denied -> {
                    if (job.request.priority == ImageRasterPriority.NEARBY_PREFETCH) {
                        rejectedPrefetchKeys += job.key
                    } else {
                        allocatorBlockedKeys += job.key
                    }
                    return
                }
            }
            val renderGeneration = generation
            renderingKey = job.key
            renderingGeneration = renderGeneration
            if (lease != null) transientLeases[job.key] = lease
            // Closing the shared allocator no longer releases still-live decode reservations.
            workerJob = scope.launch(start = kotlinx.coroutines.CoroutineStart.ATOMIC) { render(job, renderGeneration) }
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
                releaseTransientLeaseLocked(job.key)
                return
            }
            renderingKey = null
            renderingGeneration = null
            workerJob = null
            if (!closed && generation == renderGeneration && job.key in currentRequests) {
                when (result) {
                    is ImageDecodeResult.Success -> {
                        val snapshot = ImageBitmapSnapshot(
                            key = job.key,
                            bitmap = result.bitmap,
                            sourceWidthPx = result.sourceWidthPx,
                            sourceHeightPx = result.sourceHeightPx,
                            isFullSource = result.isFullSource,
                        )
                        val leaseReady = prepareResidentLeaseLocked(job.key, snapshot.allocationBytes)
                        val protectedSources = visibleSourceKeysLocked() - job.key.sourceKey
                        val admitted = leaseReady && cache.put(
                            snapshot,
                            protectedSourceKeys = protectedSources,
                            maximumReusableBytes = job.request.estimatedMaximumBytes,
                        )
                        if (admitted) {
                            val retained = cache.isResident(job.key, result.bitmap)
                            val lease = transientLeases.remove(job.key)
                            if (retained && lease != null) {
                                val bytes = lease.snapshot()?.bytes ?: 0L
                                memoryConsumer?.retag(
                                    lease,
                                    memoryRequest(
                                        job.request,
                                        if (job.request.priority == ImageRasterPriority.VISIBLE) {
                                            RenderMemoryAllocator.Priority.VISIBLE_FALLBACK_BASE
                                        } else {
                                            RenderMemoryAllocator.Priority.SPECULATIVE
                                        },
                                        RenderMemoryAllocator.ResourceKind.HIGH,
                                        RenderMemoryAllocator.Residency.RESIDENT,
                                        currentDemand.revision,
                                    ).copy(bytes = bytes),
                                )
                                residentLeases[result.bitmap] = ResidentLease(job.key, result.bitmap, lease)
                            } else if (lease != null) {
                                memoryConsumer?.release(lease)
                            }
                            allocatorBlockedKeys.remove(job.key)
                            failures.remove(job.key)
                            val consumers = currentRequests.values.asSequence()
                                .filter { it.key.sourceKey == job.key.sourceKey }
                                .flatMap { it.consumerImageIds.asSequence() }
                                .toSet()
                            if (consumers.isNotEmpty()) {
                                ready = ImageResourceReady(job.key.sourceKey, consumers, currentDemand.revision)
                            }
                        } else {
                            if (!result.bitmap.isRecycled) result.bitmap.recycle()
                            releaseTransientLeaseLocked(job.key)
                            if (currentRequests[job.key]?.priority == ImageRasterPriority.NEARBY_PREFETCH) {
                                rejectedPrefetchKeys += job.key
                            }
                            failures[job.key] = currentDemand.revision
                        }
                    }

                    ImageDecodeResult.Failure -> {
                        releaseTransientLeaseLocked(job.key)
                        failures[job.key] = currentDemand.revision
                    }
                }
            } else {
                recycleDecodedResult(result)
                releaseTransientLeaseLocked(job.key)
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

    private fun invalidateDemandLocked() {
        val invalidatedRevision = if (demandAttached && currentDemand.revision < Long.MAX_VALUE) {
            currentDemand.revision + 1L
        } else {
            currentDemand.revision
        }
        currentDemand = ImageDemand.empty(invalidatedRevision)
        demandAttached = false
    }

    private fun recycleDecodedResult(result: ImageDecodeResult) {
        if (result is ImageDecodeResult.Success && !result.bitmap.isRecycled) result.bitmap.recycle()
    }

    private fun publishWorkingSet(demand: ImageDemand): RenderMemoryAllocator.AdmissionPlan? {
        val consumer = memoryConsumer ?: return null
        return consumer.publishWorkingSet(
            demand.requiredRequests.asSequence()
                .filter { it.priority == ImageRasterPriority.VISIBLE }
                .map { request ->
                    memoryRequest(
                        request,
                        RenderMemoryAllocator.Priority.VISIBLE_FALLBACK_BASE,
                        RenderMemoryAllocator.ResourceKind.WORKING_SET,
                        RenderMemoryAllocator.Residency.RESIDENT,
                        demand.revision,
                    )
                }
                .toList(),
        )
    }

    private fun reserveForDecodeLocked(request: ImageRasterRequest): RenderMemoryAllocator.Reservation? =
        memoryConsumer?.reserve(
            memoryRequest(
                request,
                if (request.priority == ImageRasterPriority.VISIBLE) {
                    RenderMemoryAllocator.Priority.VISIBLE_FALLBACK_BASE
                } else {
                    RenderMemoryAllocator.Priority.SPECULATIVE
                },
                RenderMemoryAllocator.ResourceKind.SCRATCH,
                RenderMemoryAllocator.Residency.TRANSIENT,
                currentDemand.revision,
            ),
        )

    private fun prepareResidentLeaseLocked(key: ImageRasterKey, actualBytes: Long): Boolean {
        val consumer = memoryConsumer ?: return true
        val lease = transientLeases[key] ?: return false
        if (!consumer.resize(lease, actualBytes.coerceAtLeast(0L))) return false
        return consumer.transfer(lease, RenderMemoryAllocator.Residency.RESIDENT)
    }

    private fun releaseTransientLeaseLocked(key: ImageRasterKey) {
        transientLeases.remove(key)?.let { memoryConsumer?.release(it) }
    }

    private fun releaseResidentLease(snapshot: ImageBitmapSnapshot) {
        val resident = synchronized(lock) {
            residentLeases.remove(snapshot.bitmap)
        } ?: return
        memoryConsumer?.release(resident.lease)
    }

    private fun retagResidentLeasesLocked() {
        val consumer = memoryConsumer ?: return
        residentLeases.values.forEach { resident ->
            val key = resident.key
            val request = currentRequests[key]
            val priority = when (request?.priority) {
                ImageRasterPriority.VISIBLE -> RenderMemoryAllocator.Priority.VISIBLE_FALLBACK_BASE
                ImageRasterPriority.NEARBY_PREFETCH -> RenderMemoryAllocator.Priority.SPECULATIVE
                null -> RenderMemoryAllocator.Priority.OLD_BUCKET
            }
            val bytes = resident.lease.snapshot()?.bytes ?: return@forEach
            consumer.retag(
                resident.lease,
                RenderMemoryAllocator.Request(
                    ownerId = memoryOwnerId,
                    paneId = memoryOwnerId,
                    documentId = key.sourceKey.noteId.toString(),
                    resourceKind = RenderMemoryAllocator.ResourceKind.HIGH,
                    priority = priority,
                    bucket = key.bucket.maxDimensionPx.toString(),
                    demandRevision = currentDemand.revision,
                    bytes = bytes,
                    residency = RenderMemoryAllocator.Residency.RESIDENT,
                    tag = key.toString(),
                ),
            )
        }
    }

    private fun onAllocatorReclaim(request: RenderMemoryAllocator.ReclaimRequest) {
        scope.launch {
            val keys = synchronized(lock) {
                residentLeases.values.filter { it.lease.id in request.leaseIds }.map { it.bitmap }
            }
            if (keys.isNotEmpty()) {
                cache.evictBitmaps(keys)
                synchronized(lock) {
                    if (closed) return@synchronized
                    enqueueMissingLocked()
                    pumpLocked()
                }
            }
        }
    }

    private fun onAllocatorBudgetAvailable(@Suppress("UNUSED_PARAMETER") generation: Long) {
        scope.launch {
            synchronized(lock) {
                if (closed) return@synchronized
                allocatorBlockedKeys.clear()
                enqueueMissingLocked()
                pumpLocked()
            }
        }
    }

    private fun memoryRequest(
        request: ImageRasterRequest,
        priority: RenderMemoryAllocator.Priority,
        resourceKind: RenderMemoryAllocator.ResourceKind,
        residency: RenderMemoryAllocator.Residency,
        demandRevision: Long,
    ): RenderMemoryAllocator.Request = RenderMemoryAllocator.Request(
        ownerId = memoryOwnerId,
        paneId = memoryOwnerId,
        documentId = request.noteId.toString(),
        resourceKind = resourceKind,
        priority = priority,
        bucket = request.key.bucket.maxDimensionPx.toString(),
        demandRevision = demandRevision,
        bytes = request.estimatedMaximumBytes,
        residency = residency,
        tag = request.key.toString(),
        reclaimable = residency == RenderMemoryAllocator.Residency.RESIDENT,
    )

    private fun currentCacheResidentBytesForAllocator(): Long = cache.residentBytes()
}
