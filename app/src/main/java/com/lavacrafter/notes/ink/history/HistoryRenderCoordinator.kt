package com.lavacrafter.notes.ink.history

import android.content.ComponentCallbacks2
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Demand-driven BASE/HIGH scheduler with one raster worker and one atomic HIGH commit set. */
internal class HistoryRenderCoordinator(
    private val rasterizer: HistoryRasterizer,
    baseCacheBytes: Long,
    highCacheBytes: Long,
    scope: CoroutineScope? = null,
    private val onResourceReady: (HistoryResourceReady) -> Unit = {},
) : AutoCloseable {
    private data class AdmissionResult(
        val admission: HistoryCacheAdmission,
        val presentationChanged: Boolean = false,
    )

    private val ownedDispatcher: ExecutorCoroutineDispatcher? = if (scope == null) {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "history-raster-worker").apply { isDaemon = true }
        }.asCoroutineDispatcher()
    } else {
        null
    }
    private val scope = scope ?: CoroutineScope(SupervisorJob() + checkNotNull(ownedDispatcher))
    private val lock = Any()
    private val recycleGuard = HistoryBitmapRecycleGuard()
    private val baseCache = HistoryBitmapCache<HistoryBaseKey>(baseCacheBytes, recycleGuard, preferGuardVictims = false)
    private val highCache = HistoryBitmapCache<HistoryHighKey>(highCacheBytes, recycleGuard, preferGuardVictims = true)
    private val queue = HistoryRasterQueue()
    private val failures = LinkedHashMap<HistoryRasterKey, Long>()
    private var currentDemand: HistoryTileDemand? = null
    private var renderingKey: HistoryRasterKey? = null
    private var renderingGeneration: Long? = null
    private var workerJob: Job? = null
    private var renderGeneration = 0L
    private var committedHighKeys = emptySet<HistoryHighKey>()
    private var appendSafeBaseKeys = emptySet<HistoryBaseKey>()
    private var presentationGeneration = 0L
    private var staleCompletionCount = 0L
    private var admissionFailureCount = 0L
    private var closed = false

    fun publishDemand(requestedDemand: HistoryTileDemand): HistoryTileDemand {
        val demand = fitDemandToBudget(requestedDemand)
        synchronized(lock) {
            if (closed || demand.revision < (currentDemand?.revision ?: Long.MIN_VALUE)) return demand
            val previousDemand = currentDemand
            val previousIdentity = currentDemand?.contentIdentity
            currentDemand = demand
            if (previousIdentity != null && previousIdentity != demand.contentIdentity) {
                committedHighKeys = emptySet()
                presentationGeneration += 1L
                appendSafeBaseKeys = if (demand.mutationKind == HistoryMutationKind.APPEND) {
                    (appendSafeBaseKeys + previousDemand.orEmptyBaseKeys())
                        .filterTo(linkedSetOf()) { baseCache.contains(it) && it.isReusableFor(demand.contentIdentity) }
                } else {
                    emptySet()
                }
                baseCache.invalidate {
                    it.pageIdentity.content != demand.contentIdentity && it !in appendSafeBaseKeys
                }
                highCache.invalidate { it.pageIdentity.content != demand.contentIdentity }
            }
            queue.removeIf { it.key !in demand.requestsByKey }
            failures.keys.removeIf { it !in demand.requestsByKey || failures.getValue(it) < demand.revision }
            demand.requiredRequests.forEach { request ->
                if (queue.contains(request.key)) queue.offer(request, demand.revision)
            }
            tryCommitHighLocked()
            enqueueMissingLocked()
            pumpLocked()
        }
        return demand
    }

    fun getBase(key: HistoryBaseKey): HistoryBitmapSnapshot<HistoryBaseKey>? = baseCache.get(key)
    fun getHigh(key: HistoryHighKey): HistoryBitmapSnapshot<HistoryHighKey>? = highCache.get(key)
    fun getAppendSafeBase(pageIdentity: HistoryPageIdentity): HistoryBitmapSnapshot<HistoryBaseKey>? {
        val key = synchronized(lock) {
            appendSafeBaseKeys.firstOrNull { it.pageIdentity.sameStablePage(pageIdentity) }
        } ?: return null
        return baseCache.get(key)
    }
    fun acquireDrawPass(): HistoryBitmapDrawPass = recycleGuard.acquireDrawPass()

    fun committedHighKeys(): Set<HistoryHighKey> = synchronized(lock) { committedHighKeys.toSet() }

    fun hasPendingWork(): Boolean = synchronized(lock) { renderingKey != null || queue.size() > 0 }

    fun residentBitmapBytes(): Long = baseCache.residentBytes() + highCache.residentBytes()

    /** Stops detached/empty viewport work without discarding content-reusable snapshots. */
    fun clearDemand() {
        synchronized(lock) {
            if (closed) return
            currentDemand = null
            queue.clear()
            failures.clear()
            committedHighKeys = emptySet()
            appendSafeBaseKeys = emptySet()
            renderGeneration += 1L
        }
    }

    fun snapshot(): HistoryCoordinatorSnapshot = synchronized(lock) {
        val demand = currentDemand
        HistoryCoordinatorSnapshot(
            demandRevision = demand?.revision ?: 0L,
            queuedCount = queue.size(),
            renderingKey = renderingKey,
            missingVisibleBaseCount = demand?.visibleBaseKeys?.count { baseCache.get(it) == null } ?: 0,
            missingVisibleHighCount = demand?.visibleHighKeys?.count { highCache.get(it) == null } ?: 0,
            committedHighCount = committedHighKeys.size,
            presentationGeneration = presentationGeneration,
            baseCacheBytes = baseCache.residentBytes(),
            highCacheBytes = highCache.residentBytes(),
            committedHighBytes = highCache.residentBytes(committedHighKeys),
            highCacheBudgetBytes = highCache.budgetBytes,
            failedRequestCount = failures.size,
            staleCompletionCount = staleCompletionCount,
            admissionFailureCount = admissionFailureCount,
            appendSafeBaseCount = appendSafeBaseKeys.size,
            budgetBlockedVisibleHighCount = demand?.budgetBlockedVisibleHighCount ?: 0,
        )
    }

    @Suppress("DEPRECATION")
    fun trimMemory(level: Int) {
        synchronized(lock) {
            if (closed) return
            when (level) {
                ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
                ComponentCallbacks2.TRIM_MEMORY_MODERATE,
                ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
                ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
                -> {
                    queue.clear()
                    failures.clear()
                    currentDemand = null
                    committedHighKeys = emptySet()
                    appendSafeBaseKeys = emptySet()
                    renderGeneration += 1L
                    baseCache.clear()
                    highCache.clear()
                }

                ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
                ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
                -> {
                    val demand = currentDemand
                    highCache.trimToBytes(
                        highCache.budgetBytes / 2L,
                        protectedKeys = committedHighKeys + demand?.visibleHighKeys.orEmpty(),
                        guardKeys = demand?.guardHighKeys.orEmpty(),
                    )
                    baseCache.trimToBytes(
                        baseCache.budgetBytes / 2L,
                        protectedKeys = demand?.visibleBaseKeys.orEmpty() + appendSafeBaseKeys,
                    )
                }
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            if (closed) return
            queue.clear()
            failures.clear()
            currentDemand = null
            committedHighKeys = emptySet()
            appendSafeBaseKeys = emptySet()
            presentationGeneration += 1L
            renderGeneration += 1L
        }
        baseCache.clear()
        highCache.clear()
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            queue.clear()
            failures.clear()
            currentDemand = null
            committedHighKeys = emptySet()
            appendSafeBaseKeys = emptySet()
            renderGeneration += 1L
            workerJob?.cancel()
        }
        scope.cancel()
        ownedDispatcher?.close()
        baseCache.clear()
        highCache.clear()
    }

    private fun enqueueMissingLocked() {
        val demand = currentDemand ?: return
        demand.requiredRequests.forEach { request ->
            if (isCached(request.key) || queue.contains(request.key) || renderingKey == request.key ||
                failures[request.key] == demand.revision
            ) return@forEach
            queue.offer(request, demand.revision)
        }
    }

    private fun pumpLocked() {
        if (closed || renderingKey != null) return
        while (true) {
            val job = queue.poll() ?: return
            val demand = currentDemand ?: return
            if (job.key !in demand.requestsByKey || isCached(job.key) || failures[job.key] == demand.revision) continue
            val generation = renderGeneration
            renderingKey = job.key
            renderingGeneration = generation
            workerJob = scope.launch { render(job, generation) }
            return
        }
    }

    private fun render(job: HistoryRasterQueueJob, generation: Long) {
        val result = try {
            rasterizer.rasterize(job.request) {
                synchronized(lock) {
                    closed || generation != renderGeneration || renderingKey != job.key ||
                        job.key !in currentDemand?.requestsByKey.orEmpty()
                }
            }
        } catch (_: OutOfMemoryError) {
            HistoryRasterResult.Failure
        } catch (_: Exception) {
            HistoryRasterResult.Failure
        }
        complete(job, result, generation)
    }

    private fun complete(job: HistoryRasterQueueJob, result: HistoryRasterResult, generation: Long) {
        var ready: HistoryResourceReady? = null
        synchronized(lock) {
            if (renderingKey != job.key || renderingGeneration != generation) {
                staleCompletionCount += 1L
                recycleResult(result)
                return
            }
            renderingKey = null
            renderingGeneration = null
            workerJob = null
            val demand = currentDemand
            val currentRequest = demand?.requestsByKey?.get(job.key)
            val stillCurrent = !closed && generation == renderGeneration && currentRequest != null
            when (result) {
                is HistoryRasterResult.Success -> if (stillCurrent) {
                    val snapshot = HistoryBitmapSnapshot(
                        key = job.key,
                        bitmap = result.bitmap,
                        renderDocumentRect = job.request.renderDocumentRect,
                        coreDocumentRect = job.request.coreDocumentRect,
                        renderScale = job.request.renderScale,
                        renderedStrokeIds = result.renderedStrokeIds,
                    )
                    val admission = admitLocked(snapshot)
                    if (admission.admission == HistoryCacheAdmission.ADMITTED) {
                        if (job.key is HistoryBaseKey && job.key in demand.visibleBaseKeys) {
                            retireAppendSafeBaseForPageLocked(job.key.pageIdentity)
                        }
                        failures.remove(job.key)
                        val committed = tryCommitHighLocked()
                        val affectsPresentation = when (job.key) {
                            is HistoryBaseKey -> job.key in demand.visibleBaseKeys
                            is HistoryHighKey -> committed || admission.presentationChanged
                        }
                        if (affectsPresentation) {
                            ready = HistoryResourceReady(
                                key = job.key,
                                demandRevision = demand.revision,
                                completionStamp = currentRequest.completionStamp,
                                affectsCurrentPresentation = true,
                            )
                        }
                    } else {
                        admissionFailureCount += 1L
                        result.bitmap?.let(recycleGuard::retire)
                        failures[job.key] = demand.revision
                        if (admission.presentationChanged) {
                            ready = HistoryResourceReady(
                                key = job.key,
                                demandRevision = demand.revision,
                                completionStamp = currentRequest.completionStamp,
                                affectsCurrentPresentation = true,
                            )
                        }
                    }
                } else {
                    staleCompletionCount += 1L
                    recycleResult(result)
                }

                HistoryRasterResult.Failure -> if (stillCurrent) failures[job.key] = demand.revision
                HistoryRasterResult.StaleOrCanceled -> staleCompletionCount += 1L
            }
            if (!closed) {
                enqueueMissingLocked()
                pumpLocked()
            }
        }
        ready?.let(onResourceReady)
    }

    @Suppress("UNCHECKED_CAST")
    private fun admitLocked(snapshot: HistoryBitmapSnapshot<HistoryRasterKey>): AdmissionResult {
        val demand = currentDemand ?: return AdmissionResult(HistoryCacheAdmission.PROTECTED_NO_SPACE)
        return when (snapshot.key) {
            is HistoryBaseKey -> {
                val typedSnapshot = snapshot as HistoryBitmapSnapshot<HistoryBaseKey>
                var admission = baseCache.put(
                    typedSnapshot,
                    protectedKeys = demand.visibleBaseKeys + appendSafeBaseKeys,
                )
                var presentationChanged = false
                if (admission == HistoryCacheAdmission.PROTECTED_NO_SPACE &&
                    snapshot.key in demand.visibleBaseKeys && appendSafeBaseKeys.isNotEmpty()
                ) {
                    retireAppendSafeBaseForPageLocked(snapshot.key.pageIdentity)
                    presentationChanged = true
                    admission = baseCache.put(
                        typedSnapshot,
                        protectedKeys = demand.visibleBaseKeys + appendSafeBaseKeys,
                    )
                }
                AdmissionResult(admission, presentationChanged)
            }

            is HistoryHighKey -> {
                val typedSnapshot = snapshot as HistoryBitmapSnapshot<HistoryHighKey>
                var admission = highCache.put(
                    typedSnapshot,
                    protectedKeys = demand.visibleHighKeys + committedHighKeys,
                    guardKeys = demand.guardHighKeys,
                )
                var presentationChanged = false
                if (admission == HistoryCacheAdmission.PROTECTED_NO_SPACE &&
                    snapshot.key in demand.visibleHighKeys && committedHighKeys.isNotEmpty()
                ) {
                    // Retire clarity as one presentation before reclaiming committed HIGH storage.
                    committedHighKeys = emptySet()
                    presentationGeneration += 1L
                    presentationChanged = true
                    admission = highCache.put(
                        typedSnapshot,
                        protectedKeys = demand.visibleHighKeys,
                        guardKeys = demand.guardHighKeys,
                    )
                }
                AdmissionResult(admission, presentationChanged)
            }
        }
    }

    private fun tryCommitHighLocked(): Boolean {
        val demand = currentDemand ?: return false
        if (demand.visibleHighKeys.isEmpty() || !demand.visibleHighKeys.all(highCache::contains)) return false
        if (committedHighKeys == demand.visibleHighKeys) return false
        committedHighKeys = demand.visibleHighKeys.toSet()
        presentationGeneration += 1L
        return true
    }

    private fun isCached(key: HistoryRasterKey): Boolean = when (key) {
        is HistoryBaseKey -> baseCache.contains(key)
        is HistoryHighKey -> highCache.contains(key)
    }

    private fun recycleResult(result: HistoryRasterResult) {
        (result as? HistoryRasterResult.Success)?.bitmap?.let(recycleGuard::retire)
    }

    private fun fitDemandToBudget(demand: HistoryTileDemand): HistoryTileDemand {
        val visibleBytes = demand.visibleHigh.sumOf(HistoryRasterRequest::estimatedBytes)
        if (visibleBytes > highCache.budgetBytes) {
            return demand.copy(
                visibleHigh = emptyList(),
                guardHigh = emptyList(),
                budgetBlockedVisibleHighCount = demand.visibleHigh.size,
            )
        }
        var remaining = (highCache.budgetBytes - visibleBytes).coerceAtLeast(0L)
        val admittedGuard = demand.guardHigh.takeWhile { request ->
            if (request.estimatedBytes > remaining) {
                false
            } else {
                remaining -= request.estimatedBytes
                true
            }
        }
        return if (admittedGuard.size == demand.guardHigh.size) demand else demand.copy(guardHigh = admittedGuard)
    }

    private fun retireAppendSafeBaseForPageLocked(pageIdentity: HistoryPageIdentity) {
        val retired = appendSafeBaseKeys.filter { it.pageIdentity.sameStablePage(pageIdentity) }.toSet()
        if (retired.isEmpty()) return
        appendSafeBaseKeys = appendSafeBaseKeys - retired
        baseCache.invalidate { it in retired }
    }

    private fun HistoryTileDemand?.orEmptyBaseKeys(): Set<HistoryBaseKey> = this?.let { demand ->
        (demand.visibleBase + demand.nearPageBase).mapTo(linkedSetOf()) { it.key as HistoryBaseKey }
    }.orEmpty()

    private fun HistoryBaseKey.isReusableFor(content: HistoryContentIdentity): Boolean =
        pageIdentity.content.copy(contentRevision = content.contentRevision) == content

    private fun HistoryPageIdentity.sameStablePage(other: HistoryPageIdentity): Boolean =
        pageId == other.pageId && pageIndex == other.pageIndex && documentRect == other.documentRect &&
            content.copy(contentRevision = other.content.contentRevision) == other.content
}
