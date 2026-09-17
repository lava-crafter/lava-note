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
    private val transitionHeadroomBytes: Long = highCacheBytes,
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
    private var fallbackHighKeys = emptySet<HistoryHighKey>()
    private var mutationDirtyTargetKeys = emptySet<HistoryHighKey>()
    private var mutationTransitionKind = HistoryMutationKind.NONE
    private var continuityBaseKeys = emptySet<HistoryBaseKey>()
    private var presentationGeneration = 0L
    private var staleCompletionCount = 0L
    private var admissionFailureCount = 0L
    private var completedHighDemandRevision = Long.MIN_VALUE
    private var completedHighCount = 0
    private var closed = false

    fun publishDemand(requestedDemand: HistoryTileDemand): HistoryTileDemand {
        val demand = fitDemandToBudget(requestedDemand)
        synchronized(lock) {
            if (closed || demand.revision < (currentDemand?.revision ?: Long.MIN_VALUE)) return demand
            val previousDemand = currentDemand
            val previousIdentity = currentDemand?.contentIdentity
            val previousTransitionKind = mutationTransitionKind
            val previouslyPresentedHigh = (committedHighKeys + fallbackHighKeys)
                .filterTo(linkedSetOf(), highCache::contains)
            currentDemand = demand
            if (completedHighDemandRevision != demand.revision) {
                completedHighDemandRevision = demand.revision
                completedHighCount = 0
            }
            if (previousIdentity != null && previousIdentity != demand.contentIdentity) {
                if (demand.mutationKind.isBoundedTransition) {
                    committedHighKeys = emptySet()
                    fallbackHighKeys = previouslyPresentedHigh
                    mutationDirtyTargetKeys = emptySet()
                    mutationTransitionKind = demand.mutationKind
                } else {
                    committedHighKeys = emptySet()
                    fallbackHighKeys = emptySet()
                    mutationDirtyTargetKeys = emptySet()
                    mutationTransitionKind = HistoryMutationKind.NONE
                }
                presentationGeneration += 1L
                continuityBaseKeys = if (demand.mutationKind.isBoundedTransition) {
                    val sourceBaseKeys = if (previousTransitionKind.isBoundedTransition) {
                        continuityBaseKeys
                    } else {
                        previousDemand.orEmptyBaseKeys()
                    }
                    sourceBaseKeys
                        .filterTo(linkedSetOf()) { baseCache.contains(it) && it.isReusableFor(demand.contentIdentity) }
                } else {
                    emptySet()
                }
                baseCache.invalidate {
                    it.pageIdentity.content != demand.contentIdentity && it !in continuityBaseKeys
                }
                highCache.invalidate {
                    it.pageIdentity.content != demand.contentIdentity && it !in fallbackHighKeys
                }
            }
            if (mutationTransitionKind.isBoundedTransition && demand.mutationKind == mutationTransitionKind) {
                configureMutationPresentationLocked(demand)
            } else if (!mutationTransitionKind.isBoundedTransition) {
                updateSameContentPresentationLocked(demand)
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
    fun getContinuityBase(pageIdentity: HistoryPageIdentity): HistoryBitmapSnapshot<HistoryBaseKey>? {
        val key = synchronized(lock) {
            continuityBaseKeys.firstOrNull { it.pageIdentity.sameStablePage(pageIdentity) }
        } ?: return null
        return baseCache.get(key)
    }
    fun acquireDrawPass(): HistoryBitmapDrawPass = recycleGuard.acquireDrawPass()

    fun committedHighKeys(): Set<HistoryHighKey> = synchronized(lock) { committedHighKeys.toSet() }

    fun highPresentation(): HistoryHighPresentation = synchronized(lock) {
        HistoryHighPresentation(
            currentKeys = committedHighKeys.toSet(),
            fallbackKeys = fallbackHighKeys.toSet(),
            mutationKind = mutationTransitionKind,
        )
    }

    fun mutationTransitionKind(): HistoryMutationKind = synchronized(lock) { mutationTransitionKind }

    fun hasPendingWork(): Boolean = synchronized(lock) { renderingKey != null || queue.size() > 0 }

    fun residentBitmapBytes(): Long = baseCache.residentBytes() + highCache.residentBytes()

    fun highCacheBudgetBytes(): Long = highCache.budgetBytes

    fun transitionHeadroomBytes(): Long = transitionHeadroomBytes

    /** Stops detached/empty viewport work without discarding content-reusable snapshots. */
    fun clearDemand() {
        synchronized(lock) {
            if (closed) return
            currentDemand = null
            queue.clear()
            failures.clear()
            committedHighKeys = emptySet()
            fallbackHighKeys = emptySet()
            mutationDirtyTargetKeys = emptySet()
            mutationTransitionKind = HistoryMutationKind.NONE
            continuityBaseKeys = emptySet()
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
            continuityBaseCount = continuityBaseKeys.size,
            budgetBlockedVisibleHighCount = demand?.budgetBlockedVisibleHighCount ?: 0,
            completedHighCount = completedHighCount,
            fallbackHighCount = fallbackHighKeys.size,
            mutationDirtyPendingCount = mutationDirtyTargetKeys.count { !highCache.contains(it) },
            mutationTransitionKind = mutationTransitionKind,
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
                    fallbackHighKeys = emptySet()
                    mutationDirtyTargetKeys = emptySet()
                    mutationTransitionKind = HistoryMutationKind.NONE
                    continuityBaseKeys = emptySet()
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
                        protectedKeys = committedHighKeys + fallbackHighKeys + demand?.visibleHighKeys.orEmpty(),
                        guardKeys = demand?.guardHighKeys.orEmpty(),
                    )
                    baseCache.trimToBytes(
                        baseCache.budgetBytes / 2L,
                        protectedKeys = demand?.visibleBaseKeys.orEmpty() + continuityBaseKeys,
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
            fallbackHighKeys = emptySet()
            mutationDirtyTargetKeys = emptySet()
            mutationTransitionKind = HistoryMutationKind.NONE
            continuityBaseKeys = emptySet()
            presentationGeneration += 1L
            renderGeneration += 1L
            baseCache.clear()
            highCache.clear()
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            queue.clear()
            failures.clear()
            currentDemand = null
            committedHighKeys = emptySet()
            fallbackHighKeys = emptySet()
            mutationDirtyTargetKeys = emptySet()
            mutationTransitionKind = HistoryMutationKind.NONE
            continuityBaseKeys = emptySet()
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
                    shouldCancelRasterLocked(job, generation)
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
            val contentStillCurrent = !closed && generation == renderGeneration && demand != null &&
                job.key.pageIdentity.content == demand.contentIdentity
            when (result) {
                is HistoryRasterResult.Success -> if (contentStillCurrent) {
                    val snapshot = HistoryBitmapSnapshot(
                        key = job.key,
                        bitmap = result.bitmap,
                        renderDocumentRect = job.request.renderDocumentRect,
                        coreDocumentRect = job.request.coreDocumentRect,
                        coreBitmapRect = job.request.coreBitmapRect,
                        renderScale = job.request.renderScale,
                        renderedStrokeIds = result.renderedStrokeIds,
                    )
                    val admission = admitLocked(snapshot)
                    if (admission.admission == HistoryCacheAdmission.ADMITTED) {
                        if (job.key is HistoryHighKey) completedHighCount += 1
                        if (job.key is HistoryBaseKey && job.key in demand.visibleBaseKeys &&
                            !mutationTransitionKind.isBoundedTransition
                        ) {
                            retireContinuityBaseForPageLocked(job.key.pageIdentity)
                        }
                        failures.remove(job.key)
                        val committed = tryCommitHighLocked()
                        val affectsPresentation = when (job.key) {
                            is HistoryBaseKey -> currentRequest != null && job.key in demand.visibleBaseKeys
                            is HistoryHighKey -> currentRequest != null && (committed || admission.presentationChanged)
                        }
                        if (affectsPresentation && currentRequest != null) {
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
                        if (currentRequest != null) failures[job.key] = demand.revision
                        if (admission.presentationChanged && currentRequest != null) {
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

                HistoryRasterResult.Failure -> if (contentStillCurrent && currentRequest != null) {
                    failures[job.key] = demand.revision
                }
                HistoryRasterResult.StaleOrCanceled -> staleCompletionCount += 1L
            }
            if (!closed) {
                enqueueMissingLocked()
                pumpLocked()
            }
        }
        ready?.let(onResourceReady)
    }

    private fun shouldCancelRasterLocked(job: HistoryRasterQueueJob, generation: Long): Boolean {
        if (closed || generation != renderGeneration || renderingKey != job.key) return true
        val demand = currentDemand ?: return true
        if (job.key.pageIdentity.content != demand.contentIdentity) return true
        if (job.key in demand.requestsByKey) return false
        // A single no-longer-visible raster may finish for reuse during composition-only motion,
        // but it must never delay missing coverage for the currently visible viewport.
        return demand.visibleKeys.any { !isCached(it) }
    }

    @Suppress("UNCHECKED_CAST")
    private fun admitLocked(snapshot: HistoryBitmapSnapshot<HistoryRasterKey>): AdmissionResult {
        val demand = currentDemand ?: return AdmissionResult(HistoryCacheAdmission.PROTECTED_NO_SPACE)
        return when (snapshot.key) {
            is HistoryBaseKey -> {
                val typedSnapshot = snapshot as HistoryBitmapSnapshot<HistoryBaseKey>
                var admission = baseCache.put(
                    typedSnapshot,
                    protectedKeys = demand.visibleBaseKeys + continuityBaseKeys,
                )
                var presentationChanged = false
                if (admission == HistoryCacheAdmission.PROTECTED_NO_SPACE &&
                    snapshot.key in demand.visibleBaseKeys && continuityBaseKeys.isNotEmpty() &&
                    (mutationTransitionKind == HistoryMutationKind.NONE ||
                        mutationTransitionKind == HistoryMutationKind.REMOVE)
                ) {
                    retireContinuityBaseForPageLocked(snapshot.key.pageIdentity)
                    presentationChanged = true
                    admission = baseCache.put(
                        typedSnapshot,
                        protectedKeys = demand.visibleBaseKeys + continuityBaseKeys,
                    )
                }
                AdmissionResult(admission, presentationChanged)
            }

            is HistoryHighKey -> {
                val typedSnapshot = snapshot as HistoryBitmapSnapshot<HistoryHighKey>
                val mutationTarget = mutationTransitionKind.isBoundedTransition &&
                    snapshot.key in mutationDirtyTargetKeys
                if (mutationTarget) {
                    highCache.trimToBytes(
                        targetBytes = highCache.budgetBytes,
                        protectedKeys = committedHighKeys + fallbackHighKeys + demand.visibleHighKeys,
                        guardKeys = demand.guardHighKeys,
                    )
                }
                var admission = highCache.put(
                    typedSnapshot,
                    protectedKeys = demand.visibleHighKeys + committedHighKeys + fallbackHighKeys,
                    guardKeys = demand.guardHighKeys,
                    maxResidentBytes = if (mutationTarget) {
                        (highCache.budgetBytes + transitionHeadroomBytes).coerceAtLeast(highCache.budgetBytes)
                    } else {
                        highCache.budgetBytes
                    },
                )
                var presentationChanged = false
                if (admission == HistoryCacheAdmission.PROTECTED_NO_SPACE &&
                    snapshot.key in demand.visibleHighKeys && fallbackHighKeys.isNotEmpty() &&
                    !mutationTransitionKind.isBoundedTransition
                ) {
                    val incomingCore = snapshot.coreDocumentRect
                    val victims = fallbackHighKeys.sortedByDescending { fallback ->
                        if (fallback.coreDocumentRectOrNull()?.intersects(incomingCore) == true) 1 else 0
                    }
                    for (victim in victims) {
                        fallbackHighKeys = fallbackHighKeys - victim
                        highCache.invalidate { it == victim }
                        presentationGeneration += 1L
                        presentationChanged = true
                        admission = highCache.put(
                            typedSnapshot,
                            protectedKeys = demand.visibleHighKeys + committedHighKeys + fallbackHighKeys,
                            guardKeys = demand.guardHighKeys,
                        )
                        if (admission != HistoryCacheAdmission.PROTECTED_NO_SPACE) break
                    }
                }
                AdmissionResult(admission, presentationChanged)
            }
        }
    }

    private fun tryCommitHighLocked(): Boolean {
        val demand = currentDemand ?: return false
        if (demand.visibleHighKeys.isEmpty()) return tryFinishRemovalWithoutHighLocked(demand)
        val previousCurrent = committedHighKeys
        val previousFallback = fallbackHighKeys
        if (mutationTransitionKind.isBoundedTransition) {
            committedHighKeys = demand.visibleHighKeys
                .filterTo(linkedSetOf()) { it !in mutationDirtyTargetKeys && highCache.contains(it) }
            val currentBaseReady = demand.visibleBaseKeys.all(baseCache::contains)
            val dirtyCoverageReady = mutationDirtyTargetKeys.all(highCache::contains) &&
                (mutationDirtyTargetKeys.isNotEmpty() || currentBaseReady)
            val canFinishTransition = dirtyCoverageReady &&
                demand.visibleHighKeys.all(highCache::contains) &&
                (mutationTransitionKind != HistoryMutationKind.REMOVE || currentBaseReady)
            if (canFinishTransition) {
                committedHighKeys = demand.visibleHighKeys.filterTo(linkedSetOf(), highCache::contains)
                fallbackHighKeys = emptySet()
                mutationDirtyTargetKeys = emptySet()
                mutationTransitionKind = HistoryMutationKind.NONE
                retireAllContinuityBasesLocked()
                highCache.invalidate { it.pageIdentity.content != demand.contentIdentity }
                highCache.trimToBytes(
                    highCache.budgetBytes,
                    protectedKeys = committedHighKeys + demand.visibleHighKeys,
                    guardKeys = demand.guardHighKeys,
                )
            }
        } else {
            committedHighKeys = demand.visibleHighKeys.filterTo(linkedSetOf(), highCache::contains)
            if (committedHighKeys.containsAll(demand.visibleHighKeys)) fallbackHighKeys = emptySet()
        }
        val changed = previousCurrent != committedHighKeys || previousFallback != fallbackHighKeys
        if (changed) presentationGeneration += 1L
        return changed
    }

    private fun tryFinishRemovalWithoutHighLocked(demand: HistoryTileDemand): Boolean {
        if (mutationTransitionKind != HistoryMutationKind.REMOVE) return false
        val currentBaseReady = demand.visibleBaseKeys.all(baseCache::contains)
        val hasNoVisiblePage = demand.visibleBaseKeys.isEmpty()
        val highCannotBePresented = demand.budgetBlockedVisibleHighCount > 0
        if (!currentBaseReady || (!hasNoVisiblePage && !highCannotBePresented)) return false
        committedHighKeys = emptySet()
        fallbackHighKeys = emptySet()
        mutationDirtyTargetKeys = emptySet()
        mutationTransitionKind = HistoryMutationKind.NONE
        retireAllContinuityBasesLocked()
        highCache.invalidate { it.pageIdentity.content != demand.contentIdentity }
        presentationGeneration += 1L
        return true
    }

    private fun configureMutationPresentationLocked(demand: HistoryTileDemand) {
        val previousCurrent = committedHighKeys
        val previousFallback = fallbackHighKeys
        // Source HIGH remains useful on both sides of a bounded mutation. Removal rendering clips
        // its conservative dirty rectangles, preserving identical pixels everywhere else.
        val sourceKeys = (committedHighKeys + fallbackHighKeys).filterTo(linkedSetOf(), highCache::contains)
        if (demand.visibleHighKeys.isEmpty()) {
            committedHighKeys = emptySet()
            fallbackHighKeys = sourceKeys
            mutationDirtyTargetKeys = emptySet()
            if (previousCurrent != committedHighKeys || previousFallback != fallbackHighKeys) {
                presentationGeneration += 1L
            }
            return
        }
        val dirtyTargets = demand.mutationDirtyVisibleHighKeys
        val current = linkedSetOf<HistoryHighKey>()
        val retainedFallback = sourceKeys.toMutableSet()
        demand.visibleHighKeys.forEach { target ->
            if (highCache.contains(target)) {
                retainedFallback -= target
                if (target !in dirtyTargets) current += target
                return@forEach
            }
            val source = sourceKeys.firstOrNull { it.isSameLogicalTile(target) } ?: return@forEach
            if (target in dirtyTargets) return@forEach
            if (highCache.rekey(source, target) { snapshot -> snapshot.copy(key = target) }) {
                retainedFallback -= source
                current += target
            }
        }
        committedHighKeys = current
        fallbackHighKeys = retainedFallback.filterTo(linkedSetOf(), highCache::contains)
        mutationDirtyTargetKeys = dirtyTargets
        val committed = tryCommitHighLocked()
        if (!committed && (previousCurrent != committedHighKeys || previousFallback != fallbackHighKeys)) {
            presentationGeneration += 1L
        }
    }

    private fun updateSameContentPresentationLocked(demand: HistoryTileDemand) {
        if (demand.visibleHighKeys.isEmpty()) return
        val previousCurrent = committedHighKeys
        val previousFallback = fallbackHighKeys
        val previouslyPresented = (committedHighKeys + fallbackHighKeys)
            .filterTo(linkedSetOf(), highCache::contains)
        committedHighKeys = demand.visibleHighKeys.filterTo(linkedSetOf(), highCache::contains)
        fallbackHighKeys = if (committedHighKeys.containsAll(demand.visibleHighKeys)) {
            emptySet()
        } else {
            previouslyPresented.filterTo(linkedSetOf()) { key ->
                key.scaleBucket != demand.targetHighBucket &&
                    key.pageIdentity.content == demand.contentIdentity && highCache.contains(key)
            }
        }
        if (previousCurrent != committedHighKeys || previousFallback != fallbackHighKeys) {
            presentationGeneration += 1L
        }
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

    private fun retireContinuityBaseForPageLocked(pageIdentity: HistoryPageIdentity) {
        val retired = continuityBaseKeys.filter { it.pageIdentity.sameStablePage(pageIdentity) }.toSet()
        if (retired.isEmpty()) return
        continuityBaseKeys = continuityBaseKeys - retired
        baseCache.invalidate { it in retired }
    }

    private fun retireAllContinuityBasesLocked() {
        val retired = continuityBaseKeys
        if (retired.isEmpty()) return
        continuityBaseKeys = emptySet()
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

    private fun HistoryHighKey.isSameLogicalTile(other: HistoryHighKey): Boolean =
        scaleBucket == other.scaleBucket && tileX == other.tileX && tileY == other.tileY &&
            pageIdentity.sameStablePage(other.pageIdentity)

    private fun HistoryHighKey.coreDocumentRectOrNull(): HistoryRect? = HistoryTilePlanner.coreRectFor(this)

    private val HistoryMutationKind.isBoundedTransition: Boolean
        get() = this == HistoryMutationKind.APPEND || this == HistoryMutationKind.REMOVE
}
