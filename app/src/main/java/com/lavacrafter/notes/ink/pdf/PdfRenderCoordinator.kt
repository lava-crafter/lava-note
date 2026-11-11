package com.lavacrafter.notes.ink.pdf

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.ink.RenderMemoryAllocator
import com.lavacrafter.notes.ink.RenderMemoryCoordinator
import com.lavacrafter.notes.ink.rasterRegionsCover
import com.lavacrafter.notes.performance.QualityRect
import com.lavacrafter.notes.performance.RenderTaskProbe
import java.util.LinkedHashSet
import java.util.concurrent.atomic.AtomicLong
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
 * Event-driven HIGH tile scheduler. It deliberately has one queue, one native worker, and no UI
 * dependency; Phase 6 owns publishing viewport demand and translating ResourceReady events.
 */
internal class PdfRenderCoordinator(
    private val rasterizer: PdfRasterizer,
    highCacheBytes: Long,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val uptimeMillis: () -> Long = SystemClock::uptimeMillis,
    private val failureCooldownMs: Long = DEFAULT_FAILURE_COOLDOWN_MS,
    private val onPressureReplan: (PdfPressureReplan) -> Unit = {},
    private val memoryAllocator: RenderMemoryAllocator? = null,
    private val memoryOwnerId: String = "pdf-test-${OWNER_SEQUENCE.incrementAndGet()}",
    private val transitionHeadroomBytes: Long? = null,
) : AutoCloseable {
    private val probe = RenderTaskProbe("pdf", memoryOwnerId)
    private val residency = com.lavacrafter.notes.performance.RenderResidencyProbe("pdf", { probe.ownerId })
    private var renderingStartedAtNanos: Long? = null

    fun setMeasurementOwner(ownerId: String) { probe.ownerId = ownerId }
    fun measurementMemory(): Map<String, Any?> = synchronized(lock) {
        com.lavacrafter.notes.performance.RenderAllocationProbe.snapshot("pdf", probe.ownerId) + mapOf(
            "inFlightReservedBytes" to transientLeases.values.sumOf { it.snapshot()?.bytes ?: 0L },
            "inFlightBytes" to probe.runningEstimatedBytes,
            "inFlightScope" to "active-output-upper-bound;physical-allocation-reported-separately",
            "retiredGuardBytes" to recycleGuard.retiredByteCount(),
            "allocatorAccountingScope" to "connected-controlled-pixel-storage;excludes-pdfium-internals-ink-meshes-gpu-other-native",
            "scratchBytes" to 0L, "scratchScope" to "no-separate-canvas-output-scratch;uncontrolled-native-excluded",
            "workerTile" to renderingKey?.let { com.lavacrafter.notes.performance.rasterKeyLabel(it) },
            "workerStartedAtNanos" to renderingStartedAtNanos, "memoryOwnerId" to memoryOwnerId,
            "liveness" to mapOf("allocatorBlockedKeyCount" to allocatorBlockedKeys.size,
                "lastBudgetRetryGeneration" to lastBudgetRetryGeneration, "ownReleaseGeneration" to ownReleaseGeneration,
                "degradedReason" to degradedState?.reason?.name, "queuedCount" to queue.size(),
                "renderingKey" to renderingKey?.let { com.lavacrafter.notes.performance.rasterKeyLabel(it) }))
    }

    /** Measurement only (Phase 7 §17.51): where each key stands now, and its last admission/removal. */
    fun measurementKeyStates(keys: Collection<PdfRasterKey>): List<Map<String, Any?>> = synchronized(lock) {
        keys.take(com.lavacrafter.notes.performance.RenderResidencyProbe.MAX_DESCRIBED_KEYS).map { key ->
            val state = when {
                highCache.peek(key as PdfHighTileKey) -> "cached"
                renderingKey == key -> "rendering"
                queue.contains(key) -> "queued"
                key in allocatorBlockedKeys -> "blocked-global-budget"
                key in locallyBlockedKeys -> "blocked-local-budget"
                key in failures -> "failed"
                currentDemand.requestsByKey.containsKey(key) -> "requested-not-queued"
                else -> "not-requested"
            }
            residency.describe(key) + mapOf("state" to state)
        }
    }
    companion object {
        private const val TAG: String = "PdfRenderCoordinator"
        const val DEFAULT_FAILURE_COOLDOWN_MS: Long = 2_000L
        private val OWNER_SEQUENCE = AtomicLong(0L)

        fun create(
            context: Context,
            onPressureReplan: (PdfPressureReplan) -> Unit = {},
        ): PdfRenderCoordinator {
            val memoryBudget = RenderMemoryCoordinator.resolveBudget(context)
            val sharedCap = memoryBudget.totalBytes.toLong()
            return PdfRenderCoordinator(
                rasterizer = PdfPdfiumRasterizer(context),
                // The process broker, not a per-PDF hard partition, owns final admission across
                // one, two, or three panes.
                highCacheBytes = sharedCap,
                onPressureReplan = onPressureReplan,
                memoryAllocator = RenderMemoryCoordinator.allocator(context),
                memoryOwnerId = "pdf-${OWNER_SEQUENCE.incrementAndGet()}",
            )
        }
    }

    init {
        require(highCacheBytes > 0L) { "Cache budget must be positive" }
        require(failureCooldownMs >= 0L) { "failureCooldownMs must be non-negative" }
    }

    private val lock = Any()
    private val recycleGuard = PdfBitmapRecycleGuard()
    private val transientLeases = LinkedHashMap<PdfRasterKey, RenderMemoryAllocator.Lease>()
    private val bitmapBackedTransientKeys = HashSet<PdfRasterKey>()
    private val residentLeases = LinkedHashMap<PdfRasterKey, RenderMemoryAllocator.Lease>()
    private val allocatorBlockedKeys = LinkedHashSet<PdfRasterKey>()
    private val locallyBlockedKeys = LinkedHashSet<PdfRasterKey>()
    private var displayProtectedKeys = emptySet<PdfRasterKey>()
    /** On screen when demand was last cleared (the view went inactive); hidden trims keep these. */
    private var shownBeforeClearKeys = emptySet<PdfRasterKey>()
    private var presentationGeneration = 0L

    internal data class PresentationToken(
        val revision: Long, val generation: Long, val identity: PdfPageIdentity,
        val source: PdfSourceRevision, val pageRect: PdfPageTileRect, val region: PdfPageTileRect,
        val high: List<PdfBitmapSnapshot<PdfHighTileKey>>,
        /** Which page draw holds this selection; see [presentationHolds]. Null = no sibling tracking. */
        val owner: Any? = null,
    )
    /** Keys one presenting page still shows, for one demand revision of one source. */
    private data class PresentationHold(val revision: Long, val source: PdfSourceRevision, val keys: Set<PdfRasterKey>)
    /**
     * Display protection is keyed by raster, but rasters are keyed by source page. Pages that share a
     * source page (duplicates) present the same identity with different visible regions, so one page's
     * acknowledgement must not retire what a sibling page is still showing. Each owner records what
     * it holds; retirement skips keys a sibling of the same revision and source still holds.
     */
    private val presentationHolds = HashMap<Any, PresentationHold>()
    private fun resetDisplayProtectionLocked() {
        displayProtectedKeys = emptySet()
        presentationHolds.clear()
    }
    internal data class PresentationDraw(val key: PdfRasterKey, val regions: List<QualityRect>)
    private var ownReleaseGeneration = Long.MIN_VALUE
    private val highCache = PdfHighTileCache(highCacheBytes, recycleGuard, ::onHighCacheEntryRemoved)
    private val memoryConsumer = memoryAllocator?.registerConsumer(
        ownerId = memoryOwnerId,
        callbacks = RenderMemoryAllocator.ConsumerCallbacks(
            onReclaim = ::onAllocatorReclaim,
            onBudgetAvailable = ::onAllocatorBudgetAvailable,
            currentResidentBytes = ::currentCacheResidentBytesForAllocator,
        ),
    )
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
    private var allocatorPlanGeneration = 0L
    private var lastBudgetRetryGeneration = Long.MIN_VALUE
    private var degradedState: PdfDegradedState? = null
    /**
     * Set when the pump went past a budget refusal and started a tile that fits; see [pumpLocked]. Cleared when
     * that retry runs or the demand changes, so it never outlives the refusal it was set for.
     */
    private var retryBlockedOnCompletion = false
    private var closed = false

    fun publishDemand(demand: PdfTileDemand) {
        val obsoleteRevisions = LinkedHashSet<PdfSourceRevision>()
        residency.cause("demand")
        synchronized(lock) {
            if (closed || demand.revision < currentDemand.revision) return
            val admissionPlan = publishWorkingSet(demand)
            demand.requiredKeys.forEach { key ->
                val path = key.sourceRevision.canonicalPath
                val previous = latestRevisionByPath.put(path, key.sourceRevision)
                if (previous != null && previous != key.sourceRevision) obsoleteRevisions += previous
            }
            val demandChanged = currentDemand != demand
            currentDemand = demand
            if (demandChanged) {
                shownBeforeClearKeys = emptySet()
                failures.keys.removeAll(locallyBlockedKeys)
                locallyBlockedKeys.clear()
                pressureReplansByRevision.remove(demand.revision)
                memoryConsumer?.cancelWaitingReservation()
                presentationGeneration += 1L
            }
            demand.requestsByKey.values.distinctBy { it.key.identity }.forEach { request ->
                request.pageRect?.let { rect ->
                    highCache.invalidateGeometry(request.key.identity, rect)
                }
            }
            probe.demand(demand.revision)
            allocatorPlanGeneration = admissionPlan?.generation ?: allocatorPlanGeneration
            if (demandChanged) {
                allocatorBlockedKeys.clear()
                retryBlockedOnCompletion = false
            }
            allocatorBlockedKeys.removeIf { it !in demand.requiredKeys }
            if (admissionPlan?.fitsProcessCap == false && demand.visibleHigh.isNotEmpty()) {
                degradedState = PdfDegradedState(
                    demandRevision = demand.revision,
                    desiredBucket = (demand.visibleHigh.firstOrNull()?.key as? PdfHighTileKey)?.scaleBucketId,
                    reason = PdfDegradedReason.WORKING_SET_EXCEEDS_PROCESS_CAP,
                    recoveryTrigger = "VIEWPORT_SHRINK_OR_PROCESS_CAP_INCREASE",
                    allocatorGeneration = admissionPlan.generation,
                )
            } else if (demandChanged || degradedState?.demandRevision != demand.revision) {
                degradedState = null
            }
            if (completedHighDemandRevision != demand.revision) {
                completedHighDemandRevision = demand.revision
                completedHighCount = 0
                completedVisibleHighCount = 0
            }
            if (demand.revision !in pressureReplansByRevision) pressureReplansByRevision.clear()
            failures.keys.removeIf { it !in demand.requiredKeys }
            queue.removeIf { it.key !in demand.requiredKeys || it.key.sourceRevision in obsoleteRevisions }
            probe.retain(queue.keys().toSet() + listOfNotNull(renderingKey), demand.revision)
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
            refreshDisplayProtectionLocked()
            retagResidentLeasesLocked()
            reevaluateRetryWakeupLocked()
        }
        obsoleteRevisions.forEach { obsolete ->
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

    fun getHigh(key: PdfHighTileKey): PdfBitmapSnapshot<PdfHighTileKey>? = highCache.get(key)
    fun highCoverage(identity: PdfPageIdentity, revision: PdfSourceRevision,
                     pageRect: PdfPageTileRect, region: PdfPageTileRect): List<PdfBitmapSnapshot<PdfHighTileKey>> =
        highCache.intersecting(identity, revision, pageRect, region)
    fun acquireDrawPass(): PdfBitmapDrawPass = recycleGuard.acquireDrawPass()

    private fun PdfPageTileRect.qualityRect() = QualityRect(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble())

    /** Select and pin contributing coverage while serialized with local admission/reclaim. */
    fun selectPresentation(revision: Long, identity: PdfPageIdentity, source: PdfSourceRevision,
                           pageRect: PdfPageTileRect, region: PdfPageTileRect,
                           owner: Any? = null): PresentationToken? = synchronized(lock) {
        if (closed || revision != currentDemand.revision || latestRevisionByPath[source.canonicalPath] != source) return@synchronized null
        // Any resident bucket of the page may stand in for missing target tiles (Phase 9: no BASE floor).
        val high = selectHighLocked(identity, source, pageRect, region)
        val newlySelected = high.mapTo(linkedSetOf()) { it.key } - displayProtectedKeys
        displayProtectedKeys = displayProtectedKeys + newlySelected
        if (newlySelected.isNotEmpty()) retagResidentLeasesLocked(newlySelected)
        presentationGeneration += 1L
        if (owner != null) {
            presentationHolds.values.removeAll { it.revision != revision }
            presentationHolds[owner] = PresentationHold(revision, source, high.mapTo(hashSetOf()) { it.key })
        }
        PresentationToken(revision, presentationGeneration, identity, source, pageRect, region, high, owner)
    }

    fun acknowledgePresentation(token: PresentationToken?, successfulKeys: Set<PdfRasterKey>) {
        if (token == null) return
        val draws = token.high.filter { it.key in successfulKeys }.mapNotNull { snapshot ->
            PdfTilePlanner.tileRect(token.pageRect, snapshot.key)?.let {
                PresentationDraw(snapshot.key, listOf(it.qualityRect())) }
        }
        acknowledgePresentationRegions(token, draws)
    }

    fun acknowledgePresentationRegions(token: PresentationToken?, draws: List<PresentationDraw>) {
        if (token == null) return
        residency.cause("presentation")
        synchronized(lock) {
            if (closed || token.revision != currentDemand.revision || token.generation != presentationGeneration ||
                latestRevisionByPath[token.source.canonicalPath] != token.source) return
            val selectedKeys = token.high.map { it.key }
            val validDraws = draws.filter { it.key in selectedKeys && it.regions.isNotEmpty() }
            val successfulKeys = validDraws.mapTo(hashSetOf()) { it.key }
            val heldBySiblings = presentationHolds.filter { (owner, hold) ->
                owner != token.owner && hold.revision == token.revision && hold.source == token.source
            }.values.flatMapTo(hashSetOf()) { it.keys }
            val retired = displayProtectedKeys.filterTo(linkedSetOf()) { key ->
                if (key.identity != token.identity || key.sourceRevision != token.source || key in successfulKeys ||
                    key in heldBySiblings) return@filterTo false
                val snapshot = highCache.get(key as PdfHighTileKey) ?: return@filterTo true
                if (snapshot.pageRect != token.pageRect) return@filterTo false
                val core = PdfTilePlanner.tileRect(token.pageRect, key) ?: token.pageRect
                val visible = core.qualityRect().intersect(token.region.qualityRect()) ?: return@filterTo true
                val replacement = validDraws.filter { draw ->
                    val scale = token.high.firstOrNull { it.key == draw.key }?.renderScale ?: 0f
                    scale + 1e-6f >= snapshot.renderScale
                }.flatMap { it.regions }
                rasterRegionsCover(visible, replacement)
            }
            displayProtectedKeys = displayProtectedKeys - retired
            token.owner?.let { owner ->
                presentationHolds[owner]?.let { presentationHolds[owner] = it.copy(keys = it.keys - retired) }
            }
            if (retired.isEmpty()) return
            val disposable = retired.filterTo(hashSetOf()) { it !in currentDemand.requiredKeys }
            // Retirement ends display protection, not content reuse. Retain redundant buckets in
            // spare cache capacity so zooming back need not raster again. Only pressure evicts.
            if (disposable.isNotEmpty() && locallyBlockedKeys.isNotEmpty()) {
                highCache.invalidate { it in disposable }
                failures.keys.removeAll(locallyBlockedKeys)
                locallyBlockedKeys.clear()
                publishWorkingSet(currentDemand)
                enqueueMissingLocked()
                pumpLocked()
            }
            highCache.trimToBytes(highCache.budgetBytes, currentVisibleHighLocked())
            retagResidentLeasesLocked(retired)
        }
    }

    fun displayProtectedBytes(): Long = synchronized(lock) {
        displayProtectedKeys.sumOf { key -> highCache.get(key as PdfHighTileKey)?.allocationBytes ?: 0L }
    }

    private fun selectHighLocked(identity: PdfPageIdentity, source: PdfSourceRevision,
                                 pageRect: PdfPageTileRect, region: PdfPageTileRect): List<PdfBitmapSnapshot<PdfHighTileKey>> {
        val claimed = mutableListOf<QualityRect>()
        return highCache.intersecting(identity, source, pageRect, region).sortedWith(
                compareByDescending<PdfBitmapSnapshot<PdfHighTileKey>> { it.renderScale }
                    .thenByDescending { it.key in currentDemand.visibleKeys }).filter { snapshot ->
                val rect = PdfTilePlanner.tileRect(pageRect, snapshot.key)?.qualityRect()
                    ?.intersect(region.qualityRect()) ?: return@filter false
                val contributes = !rasterRegionsCover(rect, claimed)
                if (contributes) claimed += rect
                contributes
            }
    }

    private fun refreshDisplayProtectionLocked() {
        val demand = currentDemand
        // A visible page with no visible HIGH request (writing, far scrollbar, unsettled zoom) asks for no new
        // raster, but what it shows stays protected: nothing may clear still valid content (MP §0.3.2). Draws
        // retire such tiles once they leave the presented region (acknowledgePresentationRegions).
        val requestedPages = demand.visibleHigh.mapTo(hashSetOf()) { PdfVisiblePage(it.key.identity, it.key.sourceRevision) }
        val heldPages = demand.visiblePages - requestedPages
        displayProtectedKeys = displayProtectedKeys.filterTo(linkedSetOf()) { key ->
            PdfVisiblePage(key.identity, key.sourceRevision) in heldPages || demand.visibleHigh.any { target -> target.key.identity == key.identity && target.key.sourceRevision == key.sourceRevision &&
                target.pageRect?.let { page ->
                    val old = PdfTilePlanner.tileRect(page, key as PdfHighTileKey) ?: page
                    val current = PdfTilePlanner.tileRect(page, target.key as PdfHighTileKey) ?: page
                    old.qualityRect().intersect(current.qualityRect()) != null
                } == true }
        }
        demand.visibleHigh.groupBy { it.key.identity }.forEach { (identity, targets) ->
            val page = targets.first().pageRect ?: return@forEach
            targets.forEach { target ->
                val region = PdfTilePlanner.tileRect(page, target.key as PdfHighTileKey) ?: return@forEach
                displayProtectedKeys = displayProtectedKeys + selectHighLocked(identity, target.key.sourceRevision, page, region).map { it.key }
            }
        }
    }

    fun addOnResourceReadyListener(listener: (PdfResourceReady) -> Unit) {
        synchronized(lock) { readyListeners += listener }
    }

    fun removeOnResourceReadyListener(listener: (PdfResourceReady) -> Unit) {
        synchronized(lock) { readyListeners -= listener }
    }

    fun snapshot(): PdfCoordinatorSnapshot {
        val allocatorSnapshot = memoryAllocator?.snapshot(includeShadowAccounting = false)
        return synchronized(lock) {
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
            highCacheEntries = highCache.entryCount(),
            highCacheBytes = highCache.residentBytes(),
            highCacheBudgetBytes = highCache.budgetBytes,
            highCacheHitCount = highCache.cacheHitCount(),
            highCacheMissCount = highCache.cacheMissCount(),
            highCacheEvictionCount = highCache.evictionCount(),
            pressureReplanCount = pressureReplanCount,
            protectedEvictionAttemptCount = highCache.protectedEvictionAttemptCount(),
            pressureReplanAwaitingRepublish = currentDemand.revision in pressureReplansByRevision,
            pressureReplanReason = pressureReplansByRevision[currentDemand.revision]?.reason,
            pressureFailedBucket = (pressureReplansByRevision[currentDemand.revision]?.failedKey as? PdfHighTileKey)
                ?.scaleBucketId,
            pressureSuggestedBucket = pressureReplansByRevision[currentDemand.revision]?.suggestedScaleBucket,
            terminalVisibleFailureCount = visibleKeys.count(::hasTerminalFailureLocked),
            recommendedHighTileEdgePx = workUnitPolicy.recommendedTileEdgePx,
            completedHighLifetimeCount = completedHighLifetimeCount,
            allocatorPlanGeneration = allocatorPlanGeneration,
            allocatorGrantedBytes = allocatorSnapshot?.grantedBytes ?: 0L,
            allocatorCapBytes = allocatorSnapshot?.capBytes ?: 0L,
            degradedState = degradedState,
        )
        }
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
        residency.cause("memory-pressure:$level")
        when (level) {
            // Hidden or in the background: keep only what is on screen (or was, when the view went
            // inactive first) so returning shows it at once. Stale work stops and everything else,
            // open documents included, is released; MODERATE and COMPLETE release all.
            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
            ComponentCallbacks2.TRIM_MEMORY_MODERATE,
            -> {
                val releaseAll = level == ComponentCallbacks2.TRIM_MEMORY_COMPLETE ||
                    level == ComponentCallbacks2.TRIM_MEMORY_MODERATE
                val (kept, sources) = synchronized(lock) {
                    if (closed) return
                    val kept = if (releaseAll) emptySet() else currentVisibleHighLocked() + shownBeforeClearKeys
                    val sources = latestRevisionByPath.values.toList()
                    dropDemandLocked(shownAfter = kept)
                    terminalSources.clear()
                    terminalPages.clear()
                    latestRevisionByPath.clear()
                    kept to sources
                }
                if (releaseAll) highCache.clear() else highCache.evictUnprotected(kept.filterIsInstance<PdfHighTileKey>().toSet())
                closeSources(sources)
            }

            // Still in the foreground (Phase 6 §110.5): only the visible set stays; guard tiles, other
            // buckets and, for a pane without demand (hidden or inactive), everything else go.
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            -> {
                val visibleHigh = synchronized(lock) {
                    if (closed) return
                    currentVisibleHighLocked()
                }
                highCache.evictUnprotected(visibleHigh)
                synchronized(lock) {
                    shownBeforeClearKeys = shownBeforeClearKeys.filterTo(linkedSetOf(), ::isCachedLocked)
                    queue.removeIf { job -> job.key !in visibleHigh }
                }
                highCache.trimToBytes(highCache.budgetBytes / 2L, visibleHigh)
            }
        }
    }

    /**
     * Ends the current demand: no queued, blocked or failed work survives, and no presentation is
     * protected except through [shownAfter] (what a returning view can show at once).
     */
    private fun dropDemandLocked(shownAfter: Set<PdfRasterKey>) {
        shownBeforeClearKeys = shownAfter
        currentDemand = PdfTileDemand.empty(currentDemand.revision + 1L)
        resetDisplayProtectionLocked()
        locallyBlockedKeys.clear()
        queue.clear()
        failures.clear()
        pressureReplansByRevision.clear()
        allocatorBlockedKeys.clear()
        retryBlockedOnCompletion = false
        degradedState = null
        renderGeneration += 1L
        cancelRetryWakeupLocked()
        retagResidentLeasesLocked()
        memoryConsumer?.clearWorkingSet()
    }

    /** Drops this coordinator's document leases; the shared document closes after its last lease and reopens on demand. */
    private fun closeSources(sources: List<PdfSourceRevision>) {
        sources.forEach { source -> scope.launch { rasterizer.closeSource(source) } }
    }

    /** Stops work for a detached viewport while preserving reusable cache entries. */
    fun clearDemand(): Long = synchronized(lock) {
        residency.cause("clear-demand")
        if (closed) return@synchronized currentDemand.revision
        dropDemandLocked(shownAfter = shownBeforeClearKeys + currentVisibleHighLocked())
        currentDemand.revision
    }

    fun clear() {
        residency.cause("clear")
        synchronized(lock) {
            dropDemandLocked(shownAfter = emptySet())
            terminalSources.clear()
            terminalPages.clear()
            latestRevisionByPath.clear()
        }
        highCache.clear()
    }

    override fun close() {
        residency.cause("close")
        synchronized(lock) {
            if (closed) return
            closed = true
            currentDemand = PdfTileDemand.empty(currentDemand.revision + 1L)
            resetDisplayProtectionLocked()
            locallyBlockedKeys.clear()
            queue.clear()
            failures.clear()
            terminalPages.clear()
            allocatorBlockedKeys.clear()
            degradedState = null
            renderGeneration += 1L
            readyListeners.clear()
            workerJob?.cancel()
            cancelRetryWakeupLocked()
            memoryConsumer?.clearWorkingSet()
        }
        scope.cancel()
        highCache.clear()
        memoryConsumer?.unregisterConsumer()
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
            if (key in allocatorBlockedKeys || key in locallyBlockedKeys) return@forEach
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
            probe.queued(key, currentDemand.revision, currentDemand.requestsByKey.getValue(key).estimatedBytes, currentDemand.priorityByKey.getValue(key).name)
            queue.offer(
                request = currentDemand.requestsByKey.getValue(key),
                priority = currentDemand.priorityByKey.getValue(key),
                demandRevision = currentDemand.revision,
            )
        }
    }

    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    private fun pumpLocked() {
        if (closed || renderingKey != null) return
        var passedSizeRefusal = false
        while (true) {
            val job = queue.poll() ?: return
            val currentPriority = currentDemand.priorityByKey[job.key] ?: continue
            if (isCachedLocked(job.key) || hasTerminalFailureLocked(job.key) || job.key in locallyBlockedKeys) continue
            if (currentPriority == PdfRasterPriority.GUARD_HIGH) {
                if (queue.any { it.priority.order < PdfRasterPriority.GUARD_HIGH.order }) {
                    queue.offer(job.request, currentPriority, currentDemand.revision)
                    continue
                }
                // A visible tile refused by the allocator has left the queue until its recovery trigger; guard
                // tiles still wait for it, or they would take the memory it is waiting for (Phase 9 §12.4).
                if (allocatorBlockedKeys.any { currentDemand.priorityByKey[it] == PdfRasterPriority.VISIBLE_HIGH }) {
                    queue.offer(job.request, currentPriority, currentDemand.revision)
                    return
                }
            }
            // A blocked key leaves the queue; its recovery triggers (budget generation, new demand) enqueue it
            // again. Re-offering it would put it back at the head and hold every later tile (#139 review).
            if (job.key in allocatorBlockedKeys) continue
            val lease = when (val reservation = reserveForRasterLocked(job.request, currentPriority)) {
                null -> null
                is RenderMemoryAllocator.Reservation.Granted -> reservation.lease
                is RenderMemoryAllocator.Reservation.Denied -> {
                    allocatorBlockedKeys += job.key
                    probe.finish(job.key, currentDemand.revision, "rejected", "budget")
                    if (currentPriority == PdfRasterPriority.VISIBLE_HIGH) {
                        degradedState = PdfDegradedState(
                            demandRevision = currentDemand.revision,
                            desiredBucket = (job.key as PdfHighTileKey).scaleBucketId,
                            reason = PdfDegradedReason.GLOBAL_BUDGET,
                            recoveryTrigger = "ALLOCATOR_BUDGET_RELEASE_GENERATION",
                            allocatorGeneration = reservation.generation,
                        )
                    }
                    // Feasible progress without BASE (Phase 9, #139 review): a head refused for its size must
                    // not hold back a smaller tile of the same priority that fits what is free now. Lower
                    // priorities still wait, so the allocator keeps this priority as this owner's waiter.
                    // A grant drops this owner's allocator waiter, so the refused keys are retried when that
                    // tile completes (see complete()); otherwise a later release would never wake them. Without a
                    // grant the waiter stays and its budget generation wakes them as before.
                    val refusedForSize = reservation.requestedBytes > reservation.availableBytes
                    if (refusedForSize && queue.any { it.priority == currentPriority &&
                            it.request.estimatedBytes <= reservation.availableBytes && it.key !in allocatorBlockedKeys }) {
                        passedSizeRefusal = true
                        continue
                    }
                    return
                }
            }
            if (passedSizeRefusal) retryBlockedOnCompletion = true
            val generation = renderGeneration
            renderingKey = job.key
            if (residency.active) renderingStartedAtNanos = android.os.SystemClock.elapsedRealtimeNanos()
            renderingGeneration = generation
            if (lease != null) transientLeases[job.key] = lease
            // Even cancellation before dispatcher entry must reach reservation cleanup.
            workerJob = scope.launch(start = CoroutineStart.ATOMIC) { render(job, generation) }
            return
        }
    }

    private fun render(job: PdfRasterQueueJob, generation: Long) {
        probe.event(job.key, job.demandRevision, "raster-start", bytes = job.request.estimatedBytes)
        val recordTiming = BuildConfig.DEBUG && Log.isLoggable(TAG, Log.DEBUG)
        val startedNanos = if (recordTiming) SystemClock.elapsedRealtimeNanos() else 0L
        val result = try {
            com.lavacrafter.notes.performance.NativeRasterProbe.trace(probe, job.key, job.demandRevision) { try { rasterizer.rasterize(job.request) {
                synchronized(lock) {
                    closed || generation != renderGeneration || renderingKey != job.key || job.key !in currentDemand.requiredKeys ||
                    latestRevisionByPath[job.key.sourceRevision.canonicalPath] != job.key.sourceRevision
                }
            } } catch (_: OutOfMemoryError) {
                PdfBackendRenderResult.OutOfMemory
            } catch (error: Exception) {
                PdfBackendRenderResult.RenderError(error)
            } }
        } catch (error: Throwable) {
            // Any other Error still propagates, but only after the worker slot and transient lease
            // are returned: unregisterConsumer() never reclaims a live lease.
            complete(job, PdfBackendRenderResult.RenderError(error), generation)
            throw error
        }
        probe.event(
            job.key,
            job.demandRevision,
            "raster-end",
            bytes = (result as? PdfBackendRenderResult.Success)?.bitmap?.let {
                maxOf(it.allocationByteCount.toLong(), it.byteCount.toLong())
            },
        )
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
                "pdfRasterEvent quality=HIGH outcome=$outcome " +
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
        var probeStage: String? = null
        var probeReason: String? = null
        var probeBytes: Long? = null
        residency.cause("worker-complete")
        synchronized(lock) {
            (result as? PdfBackendRenderResult.Success)?.bitmap?.let { bitmap ->
                val consumer = memoryConsumer
                val lease = transientLeases[job.key]
                if (consumer != null && lease != null) {
                    transientLeases[job.key] = recycleGuard.bindLease(bitmap, consumer, lease)
                    bitmapBackedTransientKeys += job.key
                }
            }
            if (renderingKey != job.key || renderingGeneration != generation) {
                if (job.key is PdfHighTileKey) {
                    staleHighCompletionCount += 1L
                    workUnitPolicy.recordHighCompletion(stale = true)
                }
                (result as? PdfBackendRenderResult.Success)?.bitmap?.let(recycleGuard::retire)
                releaseTransientLeaseLocked(job.key)
                probe.finish(job.key, job.demandRevision, "stale", "render-generation")
                return
            }
            renderingKey = null
            renderingGeneration = null
            workerJob = null
            val currentDemandKey = !closed && generation == renderGeneration && job.key in currentDemand.requiredKeys &&
                latestRevisionByPath[job.key.sourceRevision.canonicalPath] == job.key.sourceRevision
            val sourceRevisionMatches = currentDemandKey &&
                PdfSourceRevision.from(job.request.sourceFile) == job.key.sourceRevision
            val stillCurrent = currentDemandKey && sourceRevisionMatches &&
                currentDemand.requestsByKey[job.key] == job.request
            when (result) {
                is PdfBackendRenderResult.Success -> {
                    if (!stillCurrent) {
                        if (job.key is PdfHighTileKey) {
                            staleHighCompletionCount += 1L
                            workUnitPolicy.recordHighCompletion(stale = true)
                        }
                        recycleGuard.retire(result.bitmap)
                        releaseTransientLeaseLocked(job.key)
                        probeStage = "stale"
                        probeReason = "demand-changed"
                    } else {
                        val leaseReady = prepareResidentLeaseLocked(
                            job.key,
                            maxOf(result.bitmap.allocationByteCount.toLong(), result.bitmap.byteCount.toLong()),
                        )
                        val admission = if (leaseReady) {
                            admitLocked(job.request, result.bitmap)
                        } else {
                            PdfCacheAdmission.PROTECTED_NO_SPACE
                        }
                        if (admission == PdfCacheAdmission.ADMITTED) {
                            probeStage = "admitted"
                            probeBytes = maxOf(result.bitmap.allocationByteCount.toLong(), result.bitmap.byteCount.toLong())
                            probe.event(job.key, currentDemand.revision, "admitted", bytes = probeBytes)
                            transientLeases.remove(job.key)?.let { lease ->
                                bitmapBackedTransientKeys.remove(job.key)
                                val bytes = lease.snapshot()?.bytes ?: 0L
                                memoryConsumer?.retag(
                                    lease,
                                    memoryRequest(
                                        job.request,
                                        allocatorPriority(currentDemand.priorityByKey.getValue(job.key)),
                                        resourceKindFor(job.key),
                                        RenderMemoryAllocator.Residency.RESIDENT,
                                        currentDemand.revision,
                                    ).copy(bytes = bytes, reclaimable = isReclaimableLocked(job.key)),
                                )
                                residentLeases[job.key] = lease
                            }
                            allocatorBlockedKeys.remove(job.key)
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
                            probeStage = "rejected"
                            probeReason = if (leaseReady) admission.name.lowercase() else "budget"
                            recycleGuard.retireUnadmitted(result.bitmap)
                            releaseTransientLeaseLocked(job.key)
                            // Both calls above return this output's own charge now; that release is
                            // not new capacity for retrying the output it just rejected.
                            ownReleaseGeneration = memoryAllocator?.snapshot(includeShadowAccounting = false)?.generation
                                ?: ownReleaseGeneration
                            admissionFailureCount += 1L
                            lastAdmissionFailureReason = if (leaseReady) admission.name else "GLOBAL_BUDGET_RESIZE"
                            if (!leaseReady) {
                                allocatorBlockedKeys += job.key
                                degradedState = PdfDegradedState(
                                    demandRevision = currentDemand.revision,
                                    desiredBucket = (job.key as? PdfHighTileKey)?.scaleBucketId,
                                    reason = PdfDegradedReason.GLOBAL_BUDGET,
                                    recoveryTrigger = "ALLOCATOR_BUDGET_RELEASE_GENERATION",
                                    allocatorGeneration = allocatorPlanGeneration,
                                )
                            } else {
                                locallyBlockedKeys += job.key
                                memoryConsumer?.cancelWaitingReservation()
                                degradedState = PdfDegradedState(
                                    demandRevision = currentDemand.revision,
                                    desiredBucket = (job.key as? PdfHighTileKey)?.scaleBucketId,
                                    reason = if (admission == PdfCacheAdmission.TOO_LARGE)
                                        PdfDegradedReason.CACHE_ENTRY_TOO_LARGE else PdfDegradedReason.PROTECTED_NO_SPACE,
                                    recoveryTrigger = "VIEWPORT_OR_PRESENTATION_CHANGE",
                                    allocatorGeneration = memoryAllocator?.snapshot()?.generation ?: allocatorPlanGeneration,
                                )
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
                            }
                            deferRetry = true
                        }
                    }
                }

                PdfBackendRenderResult.OutOfMemory -> {
                    probeStage = "rejected"
                    probeReason = "native-out-of-memory"
                    releaseTransientLeaseLocked(job.key)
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
                        degradedState = PdfDegradedState(
                            demandRevision = currentDemand.revision,
                            desiredBucket = (job.key as? PdfHighTileKey)?.scaleBucketId,
                            reason = PdfDegradedReason.OUT_OF_MEMORY,
                            recoveryTrigger = "REPUBLISH_SUGGESTED_BUCKET_THEN_RETRY_DESIRED_BUCKET",
                            allocatorGeneration = allocatorPlanGeneration,
                        )
                        deferRetry = true
                    }
                }

                is PdfBackendRenderResult.RenderError -> {
                    probeStage = "rejected"
                    probeReason = "native-render-error"
                    releaseTransientLeaseLocked(job.key)
                    if (stillCurrent) {
                    failures[job.key] = PdfRasterFailure(
                        PdfRasterFailureReason.RENDER_ERROR,
                        uptimeMillis(),
                        currentDemand.revision,
                        terminal = false,
                    )
                    deferRetry = true
                    }
                }

                PdfBackendRenderResult.InvalidSource -> {
                    probeStage = "rejected"
                    probeReason = "native-invalid-source"
                    releaseTransientLeaseLocked(job.key)
                    if (currentDemandKey) {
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
                }

                PdfBackendRenderResult.InvalidPage -> {
                    probeStage = "rejected"
                    probeReason = "native-invalid-page"
                    releaseTransientLeaseLocked(job.key)
                    if (stillCurrent) {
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
                }

                PdfBackendRenderResult.StaleOrCanceled -> {
                    probeStage = "stale"
                    probeReason = "canceled"
                    releaseTransientLeaseLocked(job.key)
                    if (!stillCurrent && job.key is PdfHighTileKey) {
                        staleHighCompletionCount += 1L
                        workUnitPolicy.recordHighCompletion(stale = true)
                    }
                }
            }
            clearRecoveredDegradedStateLocked()
            if (retryBlockedOnCompletion) {
                retryBlockedOnCompletion = false
                allocatorBlockedKeys.clear()
            }
            enqueueMissingLocked(blockedKey = job.key.takeIf { deferRetry })
            pumpLocked()
            reevaluateRetryWakeupLocked()
        }
        terminalRevision?.let { revision ->
            highCache.invalidate { it.sourceRevision == revision }
            rasterizer.closeSource(revision)
        }
        try {
            readyEvent?.let { event ->
                listeners.forEach {
                    probe.event(job.key, event.demandRevision, "notify-dispatched")
                    com.lavacrafter.notes.performance.RenderNotificationProbe.trace(probe.notificationToken(job.key, event.demandRevision)) { it(event) }
                }
            }
        } finally {
            if (probeStage != "admitted") probeStage?.let { probe.event(job.key, job.demandRevision, it, probeReason, probeBytes) }
            probe.closeAttempt(job.key)
        }
        pressureEvent?.let(onPressureReplan)
    }

    private fun admitLocked(request: PdfRasterRequest, bitmap: Bitmap): PdfCacheAdmission {
        residency.cause("admit")
        return admitByKindLocked(request, bitmap).also {
            if (it == PdfCacheAdmission.ADMITTED) residency.admitted(request.key)
        }
    }

    private fun admitByKindLocked(request: PdfRasterRequest, bitmap: Bitmap): PdfCacheAdmission = when (val key = request.key) {
        is PdfHighTileKey -> highCache.put(
            PdfBitmapSnapshot(key, bitmap, request.renderScale, uptimeMillis(), request.pageRect),
            protectedKeys = currentVisibleHighLocked(),
            guardKeys = currentDemand.guardKeys,
            maxResidentBytes = highCache.budgetBytes + if (key in currentDemand.visibleKeys &&
                displayProtectedKeys.any { it is PdfHighTileKey && it !in currentDemand.visibleKeys }) {
                transitionHeadroomBytes ?: maxOf(request.estimatedBytes,
                    displayProtectedKeys.filterIsInstance<PdfHighTileKey>()
                        .maxOfOrNull { highCache.get(it)?.allocationBytes ?: 0L } ?: 0L)
            } else 0L,
        )
    }

    private fun pressureReplanLocked(
        failedKey: PdfRasterKey,
        reason: PdfPressureReplanReason,
    ): PdfPressureReplan? {
        highCache.evictUnprotected(currentVisibleHighLocked())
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
            degradedState = PdfDegradedState(
                demandRevision = currentDemand.revision,
                desiredBucket = currentBucket,
                reason = when (reason) {
                    PdfPressureReplanReason.OUT_OF_MEMORY -> PdfDegradedReason.OUT_OF_MEMORY
                    PdfPressureReplanReason.CACHE_ENTRY_TOO_LARGE -> PdfDegradedReason.CACHE_ENTRY_TOO_LARGE
                    PdfPressureReplanReason.PROTECTED_NO_SPACE -> PdfDegradedReason.PROTECTED_NO_SPACE
                },
                recoveryTrigger = "REPUBLISH_SUGGESTED_BUCKET_THEN_RETRY_DESIRED_BUCKET",
                allocatorGeneration = allocatorPlanGeneration,
            )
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
            // Budget, local and pressure blocks have their own recovery triggers; a wakeup could not enqueue
            // these keys, so counting them would re-arm a 1 ms wakeup until the block clears (Phase 7 §17.25).
            if (key in allocatorBlockedKeys || key in locallyBlockedKeys) return@mapNotNull null
            if (key is PdfHighTileKey && currentDemand.revision in pressureReplansByRevision) return@mapNotNull null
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

    private fun isCachedLocked(key: PdfRasterKey): Boolean = highCache.contains(key as PdfHighTileKey)

    private fun hasTerminalFailureLocked(key: PdfRasterKey): Boolean =
        key.sourceRevision in terminalSources || isTerminalPageLocked(key) || failures[key]?.terminal == true

    private fun isTerminalPageLocked(key: PdfRasterKey): Boolean =
        PdfTerminalPage(key.identity, key.sourceRevision) in terminalPages

    private fun currentVisibleHighLocked(): Set<PdfHighTileKey> =
        currentDemand.visibleHigh.mapTo(LinkedHashSet()) { it.key as PdfHighTileKey } + displayProtectedKeys.filterIsInstance<PdfHighTileKey>()

    private fun publishWorkingSet(demand: PdfTileDemand): RenderMemoryAllocator.AdmissionPlan? {
        val consumer = memoryConsumer ?: return null
        val requests = buildList {
            demand.visibleHigh.forEach { request ->
                add(memoryRequest(request, RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH,
                    RenderMemoryAllocator.ResourceKind.WORKING_SET, RenderMemoryAllocator.Residency.RESIDENT,
                    demand.revision))
            }
            demand.visibleHigh.filter { !isCachedLocked(it.key) }.maxByOrNull { it.estimatedBytes }?.let { next ->
                add(memoryRequest(next, RenderMemoryAllocator.Priority.TRANSITION_HEADROOM,
                    RenderMemoryAllocator.ResourceKind.WORKING_SET, RenderMemoryAllocator.Residency.TRANSIENT,
                    demand.revision).copy(tag = "next-replacement"))
            }
        }
        return consumer.publishWorkingSet(requests)
    }

    private fun reserveForRasterLocked(
        request: PdfRasterRequest,
        priority: PdfRasterPriority,
    ): RenderMemoryAllocator.Reservation? {
        val consumer = memoryConsumer ?: return null
        return consumer.reserve(
            memoryRequest(
                request = request,
                priority = allocatorPriority(priority),
                resourceKind = RenderMemoryAllocator.ResourceKind.SCRATCH,
                residency = RenderMemoryAllocator.Residency.TRANSIENT,
                demandRevision = currentDemand.revision,
            ),
        )
    }

    private fun prepareResidentLeaseLocked(key: PdfRasterKey, actualBytes: Long): Boolean {
        val consumer = memoryConsumer ?: return true
        val lease = transientLeases[key] ?: return false
        // Rasterizers must honor the pre-allocation bound. Growing after allocation is not admission.
        if (actualBytes > (lease.snapshot()?.bytes ?: 0L)) return false
        if (!consumer.resize(lease, actualBytes.coerceAtLeast(0L))) return false
        return consumer.transfer(lease, RenderMemoryAllocator.Residency.RESIDENT)
    }

    private fun releaseTransientLeaseLocked(key: PdfRasterKey) {
        val bitmapOwned = bitmapBackedTransientKeys.remove(key)
        transientLeases.remove(key)?.let { if (!bitmapOwned) memoryConsumer?.release(it) }
    }

    private fun onHighCacheEntryRemoved(snapshot: PdfBitmapSnapshot<PdfHighTileKey>) {
        residency.removed(snapshot.key, snapshot.allocationBytes)
        releaseResidentLease(snapshot.key)
    }

    private fun releaseResidentLease(key: PdfRasterKey) {
        synchronized(lock) { residentLeases.remove(key) }
        // Physical recycling, not cache-key removal, owns the release callback.
    }

    private fun retagResidentLeasesLocked(affectedKeys: Set<PdfRasterKey>? = null) {
        val consumer = memoryConsumer ?: return
        val visibleHighKeys = currentDemand.visibleHigh.mapTo(linkedSetOf()) { it.key }
        val affected = affectedKeys ?: residentLeases.keys
        affected.forEach { key ->
            val lease = residentLeases[key] ?: return@forEach
            val request = currentDemand.requestsByKey[key]
            val priority = when {
                key in visibleHighKeys ->
                    RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH
                key in currentDemand.guardKeys -> RenderMemoryAllocator.Priority.GUARD
                else -> RenderMemoryAllocator.Priority.OLD_BUCKET
            }
            val bytes = lease.snapshot()?.bytes ?: return@forEach
            val reclaimable = isReclaimableLocked(key)
            if (request == null) {
                consumer.retag(lease, memoryRequestForKey(key, priority, bytes).copy(reclaimable = reclaimable))
            } else {
                consumer.retag(
                    lease,
                    memoryRequest(request, priority, resourceKindFor(key),
                        RenderMemoryAllocator.Residency.RESIDENT, currentDemand.revision).copy(bytes = bytes,
                            reclaimable = reclaimable),
                )
            }
        }
    }

    private fun memoryRequestForKey(
        key: PdfRasterKey,
        priority: RenderMemoryAllocator.Priority,
        bytes: Long,
    ): RenderMemoryAllocator.Request = RenderMemoryAllocator.Request(
        ownerId = memoryOwnerId,
        paneId = memoryOwnerId,
        documentId = "${key.identity.noteId}:${key.identity.sourcePath}",
        resourceKind = resourceKindFor(key),
        priority = priority,
        bucket = when (key) {
            is PdfHighTileKey -> key.scaleBucketId.scalePermille.toString()
        },
        demandRevision = currentDemand.revision,
        bytes = bytes,
        residency = RenderMemoryAllocator.Residency.RESIDENT,
        tag = key.toString(),
    )

    // Must match what onAllocatorReclaim will actually drop. An advertised-but-refused lease
    // keeps another owner's waiter eligible forever and stalls every same-priority admission.
    private fun isReclaimableLocked(key: PdfRasterKey): Boolean =
        key !in displayProtectedKeys && key !in currentDemand.visibleKeys

    private fun onAllocatorReclaim(request: RenderMemoryAllocator.ReclaimRequest) {
        scope.launch {
            residency.cause(com.lavacrafter.notes.performance.RenderResidencyProbe.reclaimCause(
                request.incomingOwnerId, request.incomingPriority.name))
            synchronized(lock) {
                if (closed) return@synchronized
                val keys = residentLeases.filterValues { it.id in request.leaseIds }.keys
                    .filterTo(hashSetOf(), ::isReclaimableLocked)
                residency.reclaimRequested(request.incomingOwnerId, request.incomingTag, request.incomingPriority.name,
                    request.targetBytes, request.leaseIds.size, keys.size)
                if (keys.isEmpty()) return@synchronized
                highCache.invalidate { it in keys }
                enqueueMissingLocked()
                pumpLocked()
            }
        }
    }

    private fun onAllocatorBudgetAvailable(generation: Long) {
        scope.launch {
            synchronized(lock) {
                if (closed) return@synchronized
                if (generation <= lastBudgetRetryGeneration || generation <= ownReleaseGeneration ||
                    generation <= (degradedState?.allocatorGeneration ?: Long.MIN_VALUE)) return@synchronized
                lastBudgetRetryGeneration = generation
                allocatorBlockedKeys.clear()
                if (degradedState?.reason == PdfDegradedReason.GLOBAL_BUDGET &&
                    generation > (degradedState?.allocatorGeneration ?: Long.MAX_VALUE)
                ) {
                    degradedState = null
                }
                enqueueMissingLocked()
                pumpLocked()
            }
        }
    }

    private fun clearRecoveredDegradedStateLocked() {
        if (degradedState == null || currentDemand.visibleHigh.isEmpty()) return
        if (currentDemand.visibleHigh.all { highCache.contains(it.key as PdfHighTileKey) } &&
            currentDemand.revision !in pressureReplansByRevision
        ) {
            degradedState = null
            allocatorBlockedKeys.clear()
        }
    }

    private fun memoryRequest(
        request: PdfRasterRequest,
        priority: RenderMemoryAllocator.Priority,
        resourceKind: RenderMemoryAllocator.ResourceKind,
        residency: RenderMemoryAllocator.Residency,
        demandRevision: Long,
    ): RenderMemoryAllocator.Request = RenderMemoryAllocator.Request(
        ownerId = memoryOwnerId,
        paneId = memoryOwnerId,
        documentId = "${request.key.identity.noteId}:${request.key.identity.sourcePath}",
        resourceKind = resourceKind,
        priority = priority,
        bucket = when (val key = request.key) {
            is PdfHighTileKey -> key.scaleBucketId.scalePermille.toString()
        },
        demandRevision = demandRevision,
        bytes = request.estimatedBytes,
        residency = residency,
        tag = request.key.toString(),
        reclaimable = residency == RenderMemoryAllocator.Residency.RESIDENT,
    )

    private fun allocatorPriority(priority: PdfRasterPriority): RenderMemoryAllocator.Priority = when (priority) {
        PdfRasterPriority.VISIBLE_HIGH -> RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH
        PdfRasterPriority.GUARD_HIGH -> RenderMemoryAllocator.Priority.GUARD
    }

    private fun resourceKindFor(key: PdfRasterKey): RenderMemoryAllocator.ResourceKind = when (key) {
        is PdfHighTileKey -> RenderMemoryAllocator.ResourceKind.HIGH
    }

    private fun currentCacheResidentBytesForAllocator(): Long =
        recycleGuard.residentByteCount()
}
