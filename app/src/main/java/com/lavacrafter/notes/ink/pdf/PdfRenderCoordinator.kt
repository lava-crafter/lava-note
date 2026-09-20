package com.lavacrafter.notes.ink.pdf

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.ink.RenderMemoryCoordinator
import java.util.LinkedHashSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class PdfPressureReplan(
    val demandRevision: Long,
    val failedKey: PdfRasterKey,
    val suggestedScaleBucket: PdfScaleBucketId?,
    val reason: PdfPressureReplanReason,
)

internal enum class PdfPressureReplanReason {
    OUT_OF_MEMORY,
    CACHE_ENTRY_TOO_LARGE,
    PROTECTED_NO_SPACE,
}

private data class PdfTerminalPage(
    val identity: PdfPageIdentity,
    val sourceRevision: PdfSourceRevision,
)

/**
 * Event-driven BASE/HIGH scheduler. It deliberately has one queue, one native worker, and no UI
 * dependency; Phase 6 owns publishing viewport demand and translating ResourceReady events.
 */
internal class PdfRenderCoordinator(
    private val rasterizer: PdfRasterizer,
    baseCacheBytes: Long,
    highCacheBytes: Long,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val uptimeMillis: () -> Long = SystemClock::uptimeMillis,
    private val failureCooldownMs: Long = DEFAULT_FAILURE_COOLDOWN_MS,
    private val onPressureReplan: (PdfPressureReplan) -> Unit = {},
) : AutoCloseable {
    companion object {
        private const val TAG: String = "PdfRenderCoordinator"
        const val BASE_CACHE_RATIO: Float = 0.25f
        const val HIGH_CACHE_RATIO: Float = 0.75f
        const val DEFAULT_FAILURE_COOLDOWN_MS: Long = 2_000L

        fun create(
            context: Context,
            onPressureReplan: (PdfPressureReplan) -> Unit = {},
        ): PdfRenderCoordinator {
            val pdfBudget = RenderMemoryCoordinator.resolveBudget(context).pdfCacheBytes.toLong()
            val baseBudget = (pdfBudget * BASE_CACHE_RATIO).toLong().coerceAtLeast(1L)
            return PdfRenderCoordinator(
                rasterizer = PdfPdfiumRasterizer(context),
                baseCacheBytes = baseBudget,
                highCacheBytes = (pdfBudget - baseBudget).coerceAtLeast(1L),
                onPressureReplan = onPressureReplan,
            )
        }
    }

    init {
        require(baseCacheBytes > 0L && highCacheBytes > 0L) { "Cache budgets must be positive" }
        require(failureCooldownMs >= 0L) { "failureCooldownMs must be non-negative" }
    }

    private val lock = Any()
    private val recycleGuard = PdfBitmapRecycleGuard()
    private val baseCache = PdfBaseCache(baseCacheBytes, recycleGuard)
    private val highCache = PdfHighTileCache(highCacheBytes, recycleGuard)
    private val queue = PdfRasterQueue()
    private val failures = LinkedHashMap<PdfRasterKey, PdfRasterFailure>()
    private val terminalSources = LinkedHashSet<PdfSourceRevision>()
    private val terminalPages = LinkedHashSet<PdfTerminalPage>()
    private val latestRevisionByPath = LinkedHashMap<String, PdfSourceRevision>()
    private val pressureReplansByRevision = LinkedHashMap<Long, PdfPressureReplan>()
    private val readyListeners = LinkedHashSet<(PdfResourceReady) -> Unit>()
    private var currentDemand = PdfTileDemand.empty(0L)
    private var renderingKey: PdfRasterKey? = null
    private var renderingGeneration: Long? = null
    private var workerJob: Job? = null
    private var retryWakeupJob: Job? = null
    private var retryWakeupDeadlineMs: Long? = null
    private var retryWakeupToken: Long = 0L
    private var renderGeneration: Long = 0L
    private var pressureReplanCount = 0
    private var completedHighDemandRevision = Long.MIN_VALUE
    private var completedHighCount = 0
    private var completedVisibleHighCount = 0
    private var staleHighCompletionCount = 0L
    private var completedHighLifetimeCount = 0L
    private val workUnitPolicy = PdfRasterWorkUnitPolicy()
    private var admissionFailureCount = 0L
    private var lastAdmissionFailureReason: String? = null
    private var closed = false

    fun publishDemand(demand: PdfTileDemand) {
        val obsoleteRevisions = LinkedHashSet<PdfSourceRevision>()
        synchronized(lock) {
            if (closed) return
            demand.requiredKeys.forEach { key ->
                val path = key.sourceRevision.canonicalPath
                val previous = latestRevisionByPath.put(path, key.sourceRevision)
                if (previous != null && previous != key.sourceRevision) obsoleteRevisions += previous
            }
            currentDemand = demand
            if (completedHighDemandRevision != demand.revision) {
                completedHighDemandRevision = demand.revision
                completedHighCount = 0
                completedVisibleHighCount = 0
            }
            if (demand.revision !in pressureReplansByRevision) pressureReplansByRevision.clear()
            failures.keys.removeIf { it !in demand.requiredKeys }
            queue.removeIf { it.key !in demand.requiredKeys || it.key.sourceRevision in obsoleteRevisions }
            obsoleteRevisions.forEach { obsolete ->
                failures.keys.removeIf { it.sourceRevision == obsolete }
                terminalSources.remove(obsolete)
                terminalPages.removeIf { it.sourceRevision == obsolete }
            }

            // Re-offer queued work so a guard tile promoted to visible receives visible priority.
            demand.requestsByKey.forEach { (key, request) ->
                if (queue.contains(key)) {
                    queue.offer(request, demand.priorityByKey.getValue(key), demand.revision)
                }
            }
            reevaluateRetryWakeupLocked()
        }
        obsoleteRevisions.forEach { obsolete ->
            baseCache.invalidate { it.sourceRevision == obsolete }
            highCache.invalidate { it.sourceRevision == obsolete }
            scope.launch { rasterizer.closeSource(obsolete) }
        }
        synchronized(lock) {
            if (!closed && currentDemand === demand) {
                enqueueMissingLocked()
                pumpLocked()
                reevaluateRetryWakeupLocked()
            }
        }
    }

    fun state(key: PdfRasterKey): PdfRasterState = synchronized(lock) {
        stateLocked(key)
    }

    fun failure(key: PdfRasterKey): PdfRasterFailure? = synchronized(lock) { failures[key] }

    fun getBase(key: PdfBaseKey): PdfBitmapSnapshot<PdfBaseKey>? = baseCache.get(key)
    fun getHigh(key: PdfHighTileKey): PdfBitmapSnapshot<PdfHighTileKey>? = highCache.get(key)
    fun acquireDrawPass(): PdfBitmapDrawPass = recycleGuard.acquireDrawPass()

    fun addOnResourceReadyListener(listener: (PdfResourceReady) -> Unit) {
        synchronized(lock) { readyListeners += listener }
    }

    fun removeOnResourceReadyListener(listener: (PdfResourceReady) -> Unit) {
        synchronized(lock) { readyListeners -= listener }
    }

    fun snapshot(): PdfCoordinatorSnapshot = synchronized(lock) {
        val visibleKeys = currentDemand.visibleKeys
        PdfCoordinatorSnapshot(
            demandRevision = currentDemand.revision,
            visibleRequiredCount = visibleKeys.size,
            visibleHighRequiredCount = currentDemand.visibleHigh.size,
            guardRequiredCount = currentDemand.guardKeys.size,
            missingVisibleCount = visibleKeys.count { !isCachedLocked(it) && !hasTerminalFailureLocked(it) },
            queuedCount = queue.size(),
            queuedHighCount = queue.keys().count { it is PdfHighTileKey },
            renderingKey = renderingKey,
            renderingHighCount = if (renderingKey is PdfHighTileKey) 1 else 0,
            completedHighCount = completedHighCount,
            completedVisibleHighCount = completedVisibleHighCount,
            staleHighCompletionCount = staleHighCompletionCount,
            admissionFailureCount = admissionFailureCount,
            lastAdmissionFailureReason = lastAdmissionFailureReason,
            baseCacheEntries = baseCache.entryCount(),
            baseCacheBytes = baseCache.residentBytes(),
            baseCacheHitCount = baseCache.cacheHitCount(),
            baseCacheMissCount = baseCache.cacheMissCount(),
            baseCacheEvictionCount = baseCache.evictionCount(),
            highCacheEntries = highCache.entryCount(),
            highCacheBytes = highCache.residentBytes(),
            highCacheBudgetBytes = highCache.budgetBytes,
            highCacheHitCount = highCache.cacheHitCount(),
            highCacheMissCount = highCache.cacheMissCount(),
            highCacheEvictionCount = highCache.evictionCount(),
            pressureReplanCount = pressureReplanCount,
            protectedEvictionAttemptCount =
                baseCache.protectedEvictionAttemptCount() + highCache.protectedEvictionAttemptCount(),
            pressureReplanAwaitingRepublish = currentDemand.revision in pressureReplansByRevision,
            pressureReplanReason = pressureReplansByRevision[currentDemand.revision]?.reason,
            pressureFailedBucket = (pressureReplansByRevision[currentDemand.revision]?.failedKey as? PdfHighTileKey)
                ?.scaleBucketId,
            pressureSuggestedBucket = pressureReplansByRevision[currentDemand.revision]?.suggestedScaleBucket,
            terminalVisibleFailureCount = visibleKeys.count(::hasTerminalFailureLocked),
            recommendedHighTileEdgePx = workUnitPolicy.recommendedTileEdgePx,
            completedHighLifetimeCount = completedHighLifetimeCount,
        )
    }

    /** Read-only demand inspection for draw/planner consistency diagnostics. */
    fun visibleHighKeys(identity: PdfPageIdentity): Set<PdfHighTileKey> = synchronized(lock) {
        currentDemand.visibleHigh.asSequence()
            .map { it.key as PdfHighTileKey }
            .filter { it.identity == identity }
            .toCollection(LinkedHashSet())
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
                    currentDemand = PdfTileDemand.empty(currentDemand.revision + 1L)
                    queue.clear()
                    failures.clear()
                    terminalSources.clear()
                    terminalPages.clear()
                    pressureReplansByRevision.clear()
                    latestRevisionByPath.clear()
                    renderGeneration += 1L
                    cancelRetryWakeupLocked()
                }
                highCache.clear()
                baseCache.clear()
            }

            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            -> {
                val (visibleBase, visibleHigh, guards) = synchronized(lock) {
                    if (closed) return
                    Triple(currentVisibleBaseLocked(), currentVisibleHighLocked(), currentDemand.guardKeys)
                }
                highCache.evictGuard(guards, visibleHigh)
                highCache.trimToBytes(highCache.budgetBytes / 2L, visibleHigh)
                baseCache.trimToBytes(baseCache.budgetBytes / 2L, visibleBase)
            }
        }
    }

    /** Stops work for a detached viewport while preserving reusable cache entries. */
    fun clearDemand() {
        synchronized(lock) {
            if (closed) return
            currentDemand = PdfTileDemand.empty(currentDemand.revision + 1L)
            queue.clear()
            failures.clear()
            pressureReplansByRevision.clear()
            renderGeneration += 1L
            cancelRetryWakeupLocked()
        }
    }

    fun clear() {
        synchronized(lock) {
            currentDemand = PdfTileDemand.empty(currentDemand.revision + 1L)
            queue.clear()
            failures.clear()
            terminalSources.clear()
            terminalPages.clear()
            latestRevisionByPath.clear()
            pressureReplansByRevision.clear()
            renderGeneration += 1L
            cancelRetryWakeupLocked()
        }
        baseCache.clear()
        highCache.clear()
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            currentDemand = PdfTileDemand.empty(currentDemand.revision + 1L)
            queue.clear()
            failures.clear()
            terminalPages.clear()
            renderGeneration += 1L
            readyListeners.clear()
            workerJob?.cancel()
            cancelRetryWakeupLocked()
        }
        scope.cancel()
        baseCache.clear()
        highCache.clear()
        rasterizer.close()
    }

    private fun enqueueMissingLocked(blockedKey: PdfRasterKey? = null) {
        val cached = currentDemand.requiredKeys.filterTo(LinkedHashSet()) { isCachedLocked(it) }
        val missing = PdfDemandScheduler.missing(
            required = currentDemand.requiredKeys,
            cached = cached,
            queued = queue.keys(),
            rendering = setOfNotNull(renderingKey),
        )
        val now = uptimeMillis()
        missing.forEach { key ->
            if (key == blockedKey) return@forEach
            if (key is PdfHighTileKey && currentDemand.revision in pressureReplansByRevision) return@forEach
            val failure = failures[key]
            if (key.sourceRevision in terminalSources || isTerminalPageLocked(key) || failure?.terminal == true) {
                return@forEach
            }
            if (failure != null) {
                if (currentDemand.revision < failure.demandRevision) return@forEach
                if (failure.reason == PdfRasterFailureReason.RENDER_ERROR) {
                    if (now - failure.failedAtUptimeMs < failureCooldownMs) return@forEach
                } else if (currentDemand.revision <= failure.demandRevision) {
                    return@forEach
                }
            }
            queue.offer(
                request = currentDemand.requestsByKey.getValue(key),
                priority = currentDemand.priorityByKey.getValue(key),
                demandRevision = currentDemand.revision,
            )
        }
    }

    private fun pumpLocked() {
        if (closed || renderingKey != null) return
        while (true) {
            val job = queue.poll() ?: return
            val currentPriority = currentDemand.priorityByKey[job.key] ?: continue
            if (isCachedLocked(job.key) || hasTerminalFailureLocked(job.key)) continue
            if (currentPriority == PdfRasterPriority.GUARD_HIGH &&
                queue.any { it.priority.order < PdfRasterPriority.GUARD_HIGH.order }
            ) {
                queue.offer(job.request, currentPriority, currentDemand.revision)
                continue
            }
            val generation = renderGeneration
            renderingKey = job.key
            renderingGeneration = generation
            workerJob = scope.launch { render(job, generation) }
            return
        }
    }

    private fun render(job: PdfRasterQueueJob, generation: Long) {
        val recordTiming = BuildConfig.DEBUG && Log.isLoggable(TAG, Log.DEBUG)
        val startedNanos = if (recordTiming) SystemClock.elapsedRealtimeNanos() else 0L
        val result = rasterizer.rasterize(job.request) {
            synchronized(lock) {
                closed || generation != renderGeneration || renderingKey != job.key || job.key !in currentDemand.requiredKeys ||
                latestRevisionByPath[job.key.sourceRevision.canonicalPath] != job.key.sourceRevision
            }
        }
        complete(job, result, generation)
        if (recordTiming) {
            val bytes = (result as? PdfBackendRenderResult.Success)?.bitmap?.allocationByteCount ?: 0
            val outcome = when (result) {
                is PdfBackendRenderResult.Success -> "completed"
                PdfBackendRenderResult.OutOfMemory -> "out_of_memory"
                is PdfBackendRenderResult.RenderError -> "failed"
                PdfBackendRenderResult.InvalidSource -> "invalid_source"
                PdfBackendRenderResult.InvalidPage -> "invalid_page"
                PdfBackendRenderResult.StaleOrCanceled -> "canceled"
            }
            val durationMs = (SystemClock.elapsedRealtimeNanos() - startedNanos) / 1_000_000.0
            Log.d(
                TAG,
                "pdfRasterEvent quality=${if (job.key is PdfBaseKey) "BASE" else "HIGH"} outcome=$outcome " +
                    "durationMs=$durationMs bytes=$bytes nativeCall=true canceledBeforeStart=false",
            )
        }
    }

    private fun complete(job: PdfRasterQueueJob, result: PdfBackendRenderResult, generation: Long) {
        var readyEvent: PdfResourceReady? = null
        var listeners: List<(PdfResourceReady) -> Unit> = emptyList()
        var pressureEvent: PdfPressureReplan? = null
        var terminalRevision: PdfSourceRevision? = null
        var deferRetry = false
        synchronized(lock) {
            if (renderingKey != job.key || renderingGeneration != generation) {
                if (job.key is PdfHighTileKey) {
                    staleHighCompletionCount += 1L
                    workUnitPolicy.recordHighCompletion(stale = true)
                }
                (result as? PdfBackendRenderResult.Success)?.bitmap?.let(recycleGuard::retire)
                return
            }
            renderingKey = null
            renderingGeneration = null
            workerJob = null
            val currentDemandKey = !closed && generation == renderGeneration && job.key in currentDemand.requiredKeys &&
                latestRevisionByPath[job.key.sourceRevision.canonicalPath] == job.key.sourceRevision
            val sourceRevisionMatches = currentDemandKey &&
                PdfSourceRevision.from(job.request.sourceFile) == job.key.sourceRevision
            val stillCurrent = currentDemandKey && sourceRevisionMatches
            when (result) {
                is PdfBackendRenderResult.Success -> {
                    if (!stillCurrent) {
                        if (job.key is PdfHighTileKey) {
                            staleHighCompletionCount += 1L
                            workUnitPolicy.recordHighCompletion(stale = true)
                        }
                        recycleGuard.retire(result.bitmap)
                    } else {
                        val admission = admitLocked(job.request, result.bitmap)
                        if (admission == PdfCacheAdmission.ADMITTED) {
                            failures.remove(job.key)
                            if (job.key is PdfHighTileKey) {
                                completedHighCount += 1
                                completedHighLifetimeCount += 1L
                                workUnitPolicy.recordHighCompletion(stale = false)
                                if (currentDemand.visibleHigh.any { it.key == job.key }) {
                                    completedVisibleHighCount += 1
                                }
                            }
                            if (job.key in currentDemand.visibleKeys) {
                                readyEvent = PdfResourceReady(job.key, currentDemand.revision)
                                listeners = readyListeners.toList()
                            }
                        } else {
                            recycleGuard.retire(result.bitmap)
                            admissionFailureCount += 1L
                            lastAdmissionFailureReason = admission.name
                            failures[job.key] = PdfRasterFailure(
                                PdfRasterFailureReason.CACHE_ADMISSION,
                                uptimeMillis(),
                                currentDemand.revision,
                                terminal = false,
                            )
                            pressureEvent = pressureReplanForVisibleHighLocked(
                                failedKey = job.key,
                                reason = when (admission) {
                                    PdfCacheAdmission.TOO_LARGE -> PdfPressureReplanReason.CACHE_ENTRY_TOO_LARGE
                                    PdfCacheAdmission.PROTECTED_NO_SPACE -> PdfPressureReplanReason.PROTECTED_NO_SPACE
                                    PdfCacheAdmission.ADMITTED -> error("admitted result cannot trigger pressure replan")
                                },
                            )
                            deferRetry = true
                        }
                    }
                }

                PdfBackendRenderResult.OutOfMemory -> {
                    if (stillCurrent) {
                        failures[job.key] = PdfRasterFailure(
                            PdfRasterFailureReason.OUT_OF_MEMORY,
                            uptimeMillis(),
                            currentDemand.revision,
                            terminal = false,
                        )
                        pressureEvent = pressureReplanForVisibleHighLocked(
                            failedKey = job.key,
                            reason = PdfPressureReplanReason.OUT_OF_MEMORY,
                        )
                        deferRetry = true
                    }
                }

                is PdfBackendRenderResult.RenderError -> if (stillCurrent) {
                    failures[job.key] = PdfRasterFailure(
                        PdfRasterFailureReason.RENDER_ERROR,
                        uptimeMillis(),
                        currentDemand.revision,
                        terminal = false,
                    )
                    deferRetry = true
                }

                PdfBackendRenderResult.InvalidSource -> if (currentDemandKey) {
                    terminalSources += job.key.sourceRevision
                    failures[job.key] = PdfRasterFailure(
                        PdfRasterFailureReason.INVALID_SOURCE_OR_PAGE,
                        uptimeMillis(),
                        currentDemand.revision,
                        terminal = true,
                    )
                    queue.removeIf { it.key.sourceRevision == job.key.sourceRevision }
                    terminalRevision = job.key.sourceRevision
                }

                PdfBackendRenderResult.InvalidPage -> if (stillCurrent) {
                    terminalPages += PdfTerminalPage(job.key.identity, job.key.sourceRevision)
                    failures[job.key] = PdfRasterFailure(
                        PdfRasterFailureReason.INVALID_SOURCE_OR_PAGE,
                        uptimeMillis(),
                        currentDemand.revision,
                        terminal = true,
                    )
                    queue.removeIf {
                        it.key.identity == job.key.identity && it.key.sourceRevision == job.key.sourceRevision
                    }
                }

                PdfBackendRenderResult.StaleOrCanceled -> if (!stillCurrent && job.key is PdfHighTileKey) {
                    staleHighCompletionCount += 1L
                    workUnitPolicy.recordHighCompletion(stale = true)
                }
            }
            enqueueMissingLocked(blockedKey = job.key.takeIf { deferRetry })
            pumpLocked()
            reevaluateRetryWakeupLocked()
        }
        terminalRevision?.let { revision ->
            baseCache.invalidate { it.sourceRevision == revision }
            highCache.invalidate { it.sourceRevision == revision }
            rasterizer.closeSource(revision)
        }
        readyEvent?.let { event -> listeners.forEach { it(event) } }
        pressureEvent?.let(onPressureReplan)
    }

    private fun admitLocked(request: PdfRasterRequest, bitmap: Bitmap): PdfCacheAdmission = when (val key = request.key) {
        is PdfBaseKey -> baseCache.put(
            PdfBitmapSnapshot(key, bitmap, request.renderScale, uptimeMillis()),
            protectedKeys = currentVisibleBaseLocked(),
        )

        is PdfHighTileKey -> highCache.put(
            PdfBitmapSnapshot(key, bitmap, request.renderScale, uptimeMillis()),
            protectedKeys = currentVisibleHighLocked(),
            guardKeys = currentDemand.guardKeys,
        )
    }

    private fun pressureReplanLocked(
        failedKey: PdfRasterKey,
        reason: PdfPressureReplanReason,
    ): PdfPressureReplan? {
        highCache.evictGuard(currentDemand.guardKeys, currentVisibleHighLocked())
        highCache.evictUnprotected(currentVisibleHighLocked())
        baseCache.evictUnprotected(currentVisibleBaseLocked())
        if (failedKey !in currentDemand.requiredKeys) return null
        val currentBucket = (failedKey as? PdfHighTileKey)?.scaleBucketId ?: return null
        val lowerBucket = PdfScaleBucketPolicy.DEFAULT_BUCKETS.lastOrNull { bucket ->
            bucket < currentBucket
        } ?: return null
        if (currentDemand.revision in pressureReplansByRevision) return null
        queue.removeIf { it.key is PdfHighTileKey }
        pressureReplanCount += 1
        return PdfPressureReplan(currentDemand.revision, failedKey, lowerBucket, reason).also { replan ->
            pressureReplansByRevision[currentDemand.revision] = replan
        }
    }

    private fun pressureReplanForVisibleHighLocked(
        failedKey: PdfRasterKey,
        reason: PdfPressureReplanReason,
    ): PdfPressureReplan? {
        if (currentDemand.priorityByKey[failedKey] != PdfRasterPriority.VISIBLE_HIGH) return null
        return pressureReplanLocked(failedKey, reason)
    }

    private fun reevaluateRetryWakeupLocked() {
        if (closed) {
            cancelRetryWakeupLocked()
            return
        }
        val deadline = earliestRetryDeadlineLocked()
        if (deadline == null) {
            cancelRetryWakeupLocked()
            return
        }
        if (retryWakeupJob?.isActive == true && retryWakeupDeadlineMs == deadline) return

        cancelRetryWakeupLocked()
        val token = retryWakeupToken + 1L
        retryWakeupToken = token
        retryWakeupDeadlineMs = deadline
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val delayMs = (deadline - uptimeMillis()).coerceAtLeast(1L)
            delay(delayMs)
            synchronized(lock) {
                if (closed || token != retryWakeupToken) return@synchronized
                retryWakeupJob = null
                retryWakeupDeadlineMs = null
                enqueueMissingLocked()
                pumpLocked()
                if (uptimeMillis() >= deadline) reevaluateRetryWakeupLocked()
            }
        }
        retryWakeupJob = job
        job.start()
    }

    private fun cancelRetryWakeupLocked() {
        retryWakeupToken += 1L
        retryWakeupDeadlineMs = null
        retryWakeupJob?.cancel()
        retryWakeupJob = null
    }

    private fun earliestRetryDeadlineLocked(): Long? {
        val now = uptimeMillis()
        return currentDemand.visibleKeys.asSequence().mapNotNull { key ->
            val failure = failures[key] ?: return@mapNotNull null
            if (failure.reason != PdfRasterFailureReason.RENDER_ERROR || failure.terminal) return@mapNotNull null
            if (currentDemand.revision < failure.demandRevision) return@mapNotNull null
            if (key.sourceRevision in terminalSources || isTerminalPageLocked(key)) return@mapNotNull null
            if (isCachedLocked(key) || queue.contains(key) || renderingKey == key) return@mapNotNull null
            if (latestRevisionByPath[key.sourceRevision.canonicalPath] != key.sourceRevision) {
                return@mapNotNull null
            }
            val deadline = failure.failedAtUptimeMs + failureCooldownMs
            if (deadline < failure.failedAtUptimeMs || deadline < now) now else deadline
        }.minOrNull()
    }

    private fun stateLocked(key: PdfRasterKey): PdfRasterState = when {
        isCachedLocked(key) -> PdfRasterState.CACHED
        renderingKey == key -> PdfRasterState.RENDERING
        queue.contains(key) -> PdfRasterState.QUEUED
        else -> PdfRasterState.ABSENT
    }

    private fun isCachedLocked(key: PdfRasterKey): Boolean = when (key) {
        is PdfBaseKey -> baseCache.contains(key)
        is PdfHighTileKey -> highCache.contains(key)
    }

    private fun hasTerminalFailureLocked(key: PdfRasterKey): Boolean =
        key.sourceRevision in terminalSources || isTerminalPageLocked(key) || failures[key]?.terminal == true

    private fun isTerminalPageLocked(key: PdfRasterKey): Boolean =
        PdfTerminalPage(key.identity, key.sourceRevision) in terminalPages

    private fun currentVisibleBaseLocked(): Set<PdfBaseKey> =
        currentDemand.visibleBase.mapTo(LinkedHashSet()) { it.key as PdfBaseKey }

    private fun currentVisibleHighLocked(): Set<PdfHighTileKey> =
        currentDemand.visibleHigh.mapTo(LinkedHashSet()) { it.key as PdfHighTileKey }
}
