// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import android.content.ComponentCallbacks2
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.ink.RenderMemoryAllocator
import com.lavacrafter.notes.performance.CanvasPerformanceMetrics
import com.lavacrafter.notes.performance.RenderTaskProbe
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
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
    private val memoryAllocator: RenderMemoryAllocator? = null,
    private val memoryOwnerId: String = "history-test-${OWNER_SEQUENCE.incrementAndGet()}",
    residencyRecorder: () -> com.lavacrafter.notes.performance.CanvasMeasurementRecorder? =
        { com.lavacrafter.notes.performance.CanvasPerformanceMetrics.measurement },
) : AutoCloseable {
    private val probe = RenderTaskProbe("ink", memoryOwnerId, residencyRecorder)
    private val residency = com.lavacrafter.notes.performance.RenderResidencyProbe("ink", { probe.ownerId }, residencyRecorder)
    private var renderingStartedAtNanos: Long? = null

    fun setMeasurementOwner(ownerId: String) { probe.ownerId = ownerId }
    fun measurementMemory(): Map<String, Any?> = synchronized(lock) {
        com.lavacrafter.notes.performance.RenderAllocationProbe.snapshot("ink", probe.ownerId) + mapOf(
            "inFlightReservedBytes" to transientLeases.values.sumOf { it.snapshot()?.bytes ?: 0L },
            "inFlightBytes" to probe.runningEstimatedBytes,
            "inFlightScope" to "active-output-upper-bound;physical-allocation-reported-separately",
            "retiredGuardBytes" to recycleGuard.retiredByteCount(),
            "allocatorAccountingScope" to "connected-controlled-pixel-storage;excludes-pdfium-internals-ink-meshes-gpu-other-native",
            "scratchBytes" to 0L, "scratchScope" to "output-padding-included;native-ink-meshes-excluded",
            "workerTile" to renderingKey?.let { com.lavacrafter.notes.performance.rasterKeyLabel(it) },
            "workerStartedAtNanos" to renderingStartedAtNanos, "memoryOwnerId" to memoryOwnerId,
            "liveness" to mapOf("allocatorBlockedKeyCount" to allocatorBlockedKeys.size,
                "lastBudgetRetryGeneration" to lastBudgetRetryGeneration, "ownReleaseGeneration" to ownReleaseGeneration,
                "degradedReason" to degradedState?.reason?.name, "queuedCount" to queue.size(),
                "renderingKey" to renderingKey?.let { com.lavacrafter.notes.performance.rasterKeyLabel(it) }))
    }

    /** Measurement only: where each key stands now, and its last admission/removal. */
    fun measurementKeyStates(keys: Collection<HistoryRasterKey>): List<Map<String, Any?>> = synchronized(lock) {
        val demand = currentDemand
        keys.take(com.lavacrafter.notes.performance.RenderResidencyProbe.MAX_DESCRIBED_KEYS).map { key ->
            val state = when {
                when (key) { is HistoryHighKey -> highCache.peek(key); is HistoryBaseKey -> baseCache.peek(key) } -> "cached"
                renderingKey == key -> "rendering"
                queue.contains(key) -> "queued"
                key in allocatorBlockedKeys -> "blocked-global-budget"
                key in locallyBlockedKeys -> "blocked-local-budget"
                key in failures -> "failed"
                demand?.requestsByKey?.containsKey(key) == true -> "requested-not-queued"
                else -> "not-requested"
            }
            residency.describe(key) + mapOf("state" to state)
        }
    }
    private companion object {
        val OWNER_SEQUENCE = AtomicLong(0L)
    }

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
    private val transientLeases = LinkedHashMap<HistoryRasterKey, RenderMemoryAllocator.Lease>()
    private val bitmapBackedTransientKeys = HashSet<HistoryRasterKey>()
    private val residentLeases = LinkedHashMap<HistoryRasterKey, RenderMemoryAllocator.Lease>()
    private val residentKeysByLeaseId = LinkedHashMap<Long, HistoryRasterKey>()
    private var classifiedActiveResidentKeys = emptySet<HistoryRasterKey>()
    private val allocatorBlockedKeys = linkedSetOf<HistoryRasterKey>()
    private var lastBudgetRetryGeneration = Long.MIN_VALUE
    private var ownReleaseGeneration = Long.MIN_VALUE
    private val baseCache = HistoryBitmapCache<HistoryBaseKey>(
        baseCacheBytes,
        recycleGuard,
        preferGuardVictims = false,
        onEntryRemoved = ::onBaseCacheEntryRemoved,
    )
    private val highCache = HistoryBitmapCache<HistoryHighKey>(
        highCacheBytes,
        recycleGuard,
        preferGuardVictims = true,
        onEntryRemoved = ::onHighCacheEntryRemoved,
    )
    private val memoryConsumer = memoryAllocator?.registerConsumer(
        ownerId = memoryOwnerId,
        callbacks = RenderMemoryAllocator.ConsumerCallbacks(
            onReclaim = ::onAllocatorReclaim,
            onBudgetAvailable = ::onAllocatorBudgetAvailable,
            currentResidentBytes = ::currentCacheResidentBytesForAllocator,
        ),
    )
    private val queue = HistoryRasterQueue()
    private val failures = LinkedHashMap<HistoryRasterKey, Long>()
    private var currentDemand: HistoryTileDemand? = null
    private var minimumDemandRevision = Long.MIN_VALUE
    private var renderingKey: HistoryRasterKey? = null
    private var renderingGeneration: Long? = null
    private var workerJob: Job? = null
    private var renderGeneration = 0L
    private var committedHighKeys = emptySet<HistoryHighKey>()
    private var fallbackHighKeys = emptySet<HistoryHighKey>()
    private var mutationDirtyTargetKeys = emptySet<HistoryHighKey>()
    private var mutationTransitionKind = HistoryMutationKind.NONE
    private var continuityBaseKeys = emptySet<HistoryBaseKey>()
    private var indexedHighPresentation = HistoryHighPresentation(
        currentKeys = emptySet(),
        fallbackKeys = emptySet(),
        mutationKind = HistoryMutationKind.NONE,
    )
    private var presentationGeneration = 0L
    private var displayProtectedKeys = emptySet<HistoryRasterKey>()
    /** On screen when demand was last cleared (the view went inactive); hidden trims keep these. */
    private var shownBeforeClearKeys = emptySet<HistoryRasterKey>()
    private var displayedCurrentHighKeys = emptySet<HistoryHighKey>()
    /** Profile diagnostic captures by page id, built after the draw stamp ([flushTransitionDiagnostics]). Guarded by lock. */
    private val pendingTransitionDiagnostics = HashMap<Long, PendingTransitionDiagnostic>()
    private val locallyBlockedKeys = linkedSetOf<HistoryRasterKey>()

    internal data class PresentationToken(
        val revision: Long,
        val generation: Long,
        val page: HistoryPageIdentity,
        val viewport: HistoryRect,
        val selectedKeys: Set<HistoryRasterKey>,
    )
    internal data class PresentationDraw(val key: HistoryRasterKey, val regions: List<HistoryRect>)
    private var staleCompletionCount = 0L
    private var admissionFailureCount = 0L
    private var completedHighDemandRevision = Long.MIN_VALUE
    private var completedHighCount = 0
    private var allocatorPlanGeneration = 0L
    private var degradedState: HistoryDegradedState? = null
    private var closed = false

    fun measurementDemandPublishedAtNanos(): Long? = probe.demandPublishedAtNanos
    internal fun measurementPublicationStage(stage: String) {
        CanvasPerformanceMetrics.measurement?.stopPublicationStage(probe.ownerId, stage)
    }

    fun publishDemand(
        requestedDemand: HistoryTileDemand,
        reusablePages: Map<HistoryPageIdentity, HistoryPageIdentity> = emptyMap(),
    ): HistoryTileDemand {
        val demand = fitDemandToBudget(requestedDemand)
        residency.cause("demand")
        synchronized(lock) {
            if (closed || demand.revision < minimumDemandRevision) return demand
            val previousIdentity = currentDemand?.contentIdentity
            val retainedPageKeys = if (previousIdentity != null && previousIdentity != demand.contentIdentity &&
                demand.mutationKind == HistoryMutationKind.DESTRUCTIVE &&
                reusablePages.isNotEmpty() && reusablePages.keys.all { it.content == previousIdentity } &&
                reusablePages.values.all { it.content == demand.contentIdentity }
            ) {
                rekeyVerifiedPagesLocked(reusablePages)
                true
            } else false
            val admissionPlan = publishWorkingSet(demand)
            val previousDemand = currentDemand
            val previousTransitionKind = mutationTransitionKind
            val previouslyPresentedHigh = (committedHighKeys + fallbackHighKeys)
                .filterTo(linkedSetOf(), highCache::contains)
            currentDemand = demand
            displayedCurrentHighKeys = displayedCurrentHighKeys.filterTo(linkedSetOf(), highCache::contains)
            if (previousIdentity != demand.contentIdentity) displayedCurrentHighKeys = emptySet()
            if (previousDemand != demand) {
                shownBeforeClearKeys = emptySet()
                locallyBlockedKeys.clear()
                memoryConsumer?.cancelWaitingReservation()
            }
            probe.demand(demand.revision)
            measurementPublicationStage("history-owned")
            CanvasPerformanceMetrics.recordHistoryDemand(demand.visibleHigh.size, demand.guardHigh.size)
            minimumDemandRevision = demand.revision
            allocatorPlanGeneration = admissionPlan?.generation ?: allocatorPlanGeneration
            if (previousDemand?.revision != demand.revision) allocatorBlockedKeys.clear()
            allocatorBlockedKeys.removeIf { it !in demand.requestsByKey }
            degradedState = when {
                demand.budgetBlockedVisibleHighCount > 0 -> HistoryDegradedState(
                    demandRevision = demand.revision,
                    desiredHighBucket = demand.targetHighBucket,
                    desiredVisibleHighCount = demand.visibleHigh.size,
                    reason = HistoryDegradedReason.LOCAL_CACHE_LIMIT,
                    recoveryTrigger = "VIEWPORT_SHRINK_OR_LOWER_FEASIBLE_BUCKET",
                    allocatorGeneration = admissionPlan?.generation ?: allocatorPlanGeneration,
                )
                admissionPlan?.fitsProcessCap == false && demand.visibleHigh.isNotEmpty() -> HistoryDegradedState(
                    demandRevision = demand.revision,
                    desiredHighBucket = demand.targetHighBucket,
                    desiredVisibleHighCount = demand.visibleHigh.size,
                    reason = HistoryDegradedReason.WORKING_SET_EXCEEDS_PROCESS_CAP,
                    recoveryTrigger = "VIEWPORT_OR_WORKING_SET_CHANGE",
                    allocatorGeneration = admissionPlan.generation,
                )
                degradedState?.demandRevision != demand.revision -> null
                else -> degradedState
            }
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
                    fallbackHighKeys = if (retainedPageKeys) {
                        previouslyPresentedHigh.filterTo(linkedSetOf()) {
                            it.pageIdentity.content == demand.contentIdentity
                        }
                    } else emptySet()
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
            if (mutationTransitionKind.isRemovalRepair && demand.budgetBlockedVisibleHighCount == 0) {
                val retainedBytes = fallbackHighKeys.sumOf { highCache.get(it)?.allocationBytes ?: 0L }
                val targetBytes = demand.visibleHigh.filter { !highCache.contains(it.key as HistoryHighKey) }
                    .maxOfOrNull(HistoryRasterRequest::estimatedBytes) ?: 0L
                val peakReason = when {
                    retainedBytes + targetBytes > highCache.budgetBytes + transitionHeadroomBytes ->
                        HistoryDegradedReason.REPAIR_PEAK_EXCEEDS_LOCAL_LIMIT
                    memoryAllocator != null && retainedBytes + targetBytes > memoryAllocator.capBytes ->
                        HistoryDegradedReason.REPAIR_PEAK_EXCEEDS_PROCESS_CAP
                    else -> null
                }
                if (peakReason != null) {
                    degradedState = HistoryDegradedState(demand.revision, demand.targetHighBucket,
                        demand.visibleHigh.size, peakReason,
                        "VIEWPORT_OR_PRESENTATION_CHANGE", allocatorPlanGeneration)
                }
            }
            queue.removeIf { it.key !in demand.requestsByKey }
            probe.retain(demand.requestsByKey.keys + listOfNotNull(renderingKey), demand.revision)
            failures.keys.removeIf { it !in demand.requestsByKey || failures.getValue(it) < demand.revision }
            demand.requiredRequests.forEach { request ->
                if (queue.contains(request.key)) queue.offer(request, demand.revision)
            }
            tryCommitHighLocked()
            refreshDisplayProtectionLocked(demand)
            retagResidentLeasesLocked()
            refreshPresentationIndexLocked()
            enqueueMissingLocked()
            pumpLocked()
        }
        return demand
    }

    /** Only keys of page snapshots already verified by the render adapter may cross a revision. */
    private fun rekeyVerifiedPagesLocked(pages: Map<HistoryPageIdentity, HistoryPageIdentity>) {
        baseCache.keys().forEach { source ->
            val targetPage = pages[source.pageIdentity] ?: return@forEach
            val target = source.copy(pageIdentity = targetPage)
            if (baseCache.rekey(source, target) { it.copy(key = target) }) {
                moveResidentLeaseLocked(source, target)
            }
        }
        val untouched = untouchedFallbackTargetsLocked(pages)
        highCache.keys().forEach { source ->
            val targetPage = pages[source.pageIdentity] ?: return@forEach
            val target = source.copy(pageIdentity = targetPage)
            if (highCache.rekey(source, target) { it.copy(key = target) }) {
                moveResidentLeaseLocked(source, target)
            }
        }
        // After the exact tiles, which win over an older copy of the same tile.
        untouched.forEach { (source, target) ->
            if (!highCache.contains(target) && highCache.rekey(source, target) { it.copy(key = target) }) {
                moveResidentLeaseLocked(source, target)
            }
        }
        fun moved(source: HistoryHighKey): HistoryHighKey =
            pages[source.pageIdentity]?.let { source.copy(pageIdentity = it) } ?: untouched[source] ?: source
        committedHighKeys = committedHighKeys.mapTo(linkedSetOf(), ::moved)
        fallbackHighKeys = fallbackHighKeys.mapTo(linkedSetOf(), ::moved)
    }

    /**
     * While writing, demand holds no visible HIGH, so an unfinished transition still shows the tiles from before the
     * edit under their older content identity. Outside the transition's dirty bounds they hold exactly what the
     * verified page holds and cross with it; otherwise a page demand that ends right after a stroke would evict every
     * HIGH tile on screen, and none could be rastered again until the pen rests.
     */
    private fun untouchedFallbackTargetsLocked(
        pages: Map<HistoryPageIdentity, HistoryPageIdentity>,
    ): Map<HistoryHighKey, HistoryHighKey> {
        val transition = currentDemand?.takeIf { mutationTransitionKind.isBoundedTransition } ?: return emptyMap()
        return buildMap {
            fallbackHighKeys.forEach { source ->
                if (source.pageIdentity in pages) return@forEach
                val (_, targetPage) = pages.entries.firstOrNull { it.key.sameStablePage(source.pageIdentity) } ?: return@forEach
                // The padded bitmap, as in HistoryTileDemand.mutationDirtyVisibleHighKeys.
                val rastered = highCache.inspect(source)?.renderDocumentRect ?: return@forEach
                val dirty = transition.mutationDirtyBoundsByPageId[source.pageIdentity.pageId].orEmpty()
                if (dirty.none(rastered::intersects)) put(source, source.copy(pageIdentity = targetPage))
            }
        }
    }

    private fun moveResidentLeaseLocked(source: HistoryRasterKey, target: HistoryRasterKey) {
        residentLeases.remove(source)?.let { lease ->
            residentLeases[target] = lease
            residentKeysByLeaseId[lease.id] = target
        }
    }

    fun getBase(key: HistoryBaseKey): HistoryBitmapSnapshot<HistoryBaseKey>? = baseCache.get(key)
    fun getHigh(key: HistoryHighKey): HistoryBitmapSnapshot<HistoryHighKey>? = highCache.get(key)
    /** Content-exact resident lookup; regional reuse across revisions is handled separately. */
    fun highCoverage(page: HistoryPageIdentity, region: HistoryRect): List<HistoryBitmapSnapshot<HistoryHighKey>> =
        highCache.intersecting(page, region)
    fun getContinuityBase(pageIdentity: HistoryPageIdentity): HistoryBitmapSnapshot<HistoryBaseKey>? {
        val key = synchronized(lock) {
            continuityBaseKeys.firstOrNull { it.pageIdentity.sameStablePage(pageIdentity) }
        } ?: return null
        return baseCache.get(key)
    }
    fun acquireDrawPass(): HistoryBitmapDrawPass = recycleGuard.acquireDrawPass()

    /** Pin only contributing resources before drawing; cache removal never grants capacity early. */
    fun protectPresentation(revision: Long, page: HistoryPageIdentity, viewport: HistoryRect,
                            selectedKeys: Set<HistoryRasterKey>): PresentationToken? = synchronized(lock) {
        val demand = currentDemand ?: return@synchronized null
        if (closed || demand.revision != revision || page.content != demand.contentIdentity) return@synchronized null
        val valid = selectedKeys.filterTo(linkedSetOf()) { key ->
            key.pageIdentity.sameStablePage(page) && isCached(key) &&
                (key.pageIdentity.content == demand.contentIdentity || key in fallbackHighKeys || key in continuityBaseKeys)
        }
        displayProtectedKeys = displayProtectedKeys + valid
        retagResidentLeasesLocked()
        PresentationToken(revision, presentationGeneration, page, viewport, valid)
    }

    /** A raster/cache hit cannot retire a source. Only successful, identity-bound draws do. */
    fun acknowledgePresentation(token: PresentationToken?, drawnKeys: Set<HistoryRasterKey>) {
        val draws = drawnKeys.mapNotNull { key ->
            val snapshot = when (key) {
                is HistoryHighKey -> highCache.get(key)
                is HistoryBaseKey -> baseCache.get(key)
            } ?: return@mapNotNull null
            PresentationDraw(key, listOf(snapshot.coreDocumentRect))
        }
        acknowledgePresentationRegions(token, draws)
    }

    fun acknowledgePresentationRegions(token: PresentationToken?, draws: List<PresentationDraw>) {
        if (token == null) return
        residency.cause("presentation")
        synchronized(lock) {
            val demand = currentDemand ?: return
            if (closed || token.revision != demand.revision || token.generation != presentationGeneration ||
                token.page.content != demand.contentIdentity) return
            val validDraws = draws.filter { it.key in token.selectedKeys && isCached(it.key) && it.regions.isNotEmpty() }
            val successful = validDraws.mapTo(linkedSetOf()) { it.key }
            val currentHigh = successful.filterIsInstance<HistoryHighKey>()
                .filter { key ->
                    if (key.pageIdentity != token.page) return@filter false
                    val snapshot = highCache.get(key) ?: return@filter false
                    val visible = snapshot.coreDocumentRect.intersection(token.viewport) ?: return@filter false
                    val drawn = validDraws.filter { draw -> draw.key.pageIdentity == token.page &&
                        when (val other = draw.key) {
                            is HistoryHighKey -> highCache.get(other)?.renderScale
                            is HistoryBaseKey -> baseCache.get(other)?.renderScale
                        }?.let { it + 1e-6f >= snapshot.renderScale } == true }.flatMap { it.regions }
                    remainingHistoryRects(listOf(visible), drawn).let { it.exact && it.rects.isEmpty() }
                }
            val newlyDisplayed = currentHigh.any { it !in displayedCurrentHighKeys }
            displayedCurrentHighKeys = displayedCurrentHighKeys + currentHigh
            val dirty = if (mutationTransitionKind.isRemovalRepair)
                demand.mutationDirtyBoundsByPageId[token.page.pageId].orEmpty() else emptyList()
            val target = coverageTargetScaleLocked(demand)
            // In every transition the renderer draws newer content first, so an older source is shown only where newer
            // draws leave room. Such a source finer than the target is replaced by current-content draws that meet the
            // target, as in a settled frame. Without this the finer tile kept from before a zoom-out was never replaced,
            // and the transition never ended, both after an append and after an erase. A removal's dirty bounds stay excluded from what an older
            // source must have replaced (`safe` below); it never draws there.
            val olderSourceTarget = target ?: demand.targetHighBucket.rasterScale
            // A committed current HIGH tile cached as empty (no ink reaches it) draws nothing, so it never yields a proven
            // draw, yet it covers its region as exactly as a drawn tile: the tile is current-content and exact, the draw
            // selection already lets it own its pixels (the renderer reads the same committed set), and canFinish below
            // already accepts it as done. Without this a coarser source whose footprint overlaps an empty tile is never
            // replaced and the repair transition never ends.
            // Read once per acknowledgement, on first use: replaced() runs for every protected, fallback and continuity
            // source, and reading every committed tile again for each of them was sources x committed cache lookups
            // under this lock on every drawn frame of a transition.
            val emptyCurrentTiles by lazy(LazyThreadSafetyMode.NONE) {
                committedHighKeys.mapNotNull { key ->
                    if (key.pageIdentity != token.page) return@mapNotNull null
                    highCache.get(key)?.takeIf { it.bitmap == null }?.let { it.coreDocumentRect to it.renderScale }
                }
            }
            fun emptyCurrentRegions(sourceScale: Float): List<HistoryRect> =
                emptyCurrentTiles.mapNotNull { (rect, scale) -> rect.takeIf { scale + 1e-6f >= sourceScale } }
            fun replaced(key: HistoryRasterKey): Boolean {
                if (key in successful || !key.pageIdentity.sameStablePage(token.page)) return false
                val snapshot = when (key) {
                    is HistoryHighKey -> highCache.get(key)
                    is HistoryBaseKey -> baseCache.get(key)
                } ?: return true
                val visible = snapshot.coreDocumentRect.intersection(token.viewport) ?: return true
                val safe = remainingHistoryRects(listOf(visible), if (key.pageIdentity != token.page) dirty else emptyList())
                if (!safe.exact) return false
                // A source finer than the target is replaced by draws that meet the target.
                val sourceTarget = if (key.pageIdentity.content != token.page.content) olderSourceTarget else target
                val sourceScale = minOf(snapshot.renderScale, sourceTarget ?: snapshot.renderScale)
                val replacements = validDraws.filter { it.key.pageIdentity == token.page }.flatMap { draw ->
                    val replacementSnapshot = when (val replacement = draw.key) {
                        is HistoryHighKey -> highCache.get(replacement)
                        is HistoryBaseKey -> baseCache.get(replacement)
                    }
                    if (replacementSnapshot == null || replacementSnapshot.renderScale + 1e-6f < sourceScale)
                        emptyList() else draw.regions
                } + emptyCurrentRegions(sourceScale)
                val remaining = remainingHistoryRects(safe.rects, replacements)
                return remaining.exact && remaining.rects.isEmpty()
            }
            val retired = (displayProtectedKeys + fallbackHighKeys + continuityBaseKeys)
                .filterTo(linkedSetOf(), ::replaced)
            // Finer retired sources lose protection but stay resident as reclaimable cache, so a
            // return to their scale can still reuse them.
            val finer = if (target == null) emptySet() else retired.filterTo(linkedSetOf()) { key ->
                key is HistoryHighKey && (highCache.get(key)?.renderScale ?: 0f) >
                    target + com.lavacrafter.notes.ink.HistoryTileQualityContract.DENSITY_EPSILON
            }
            displayProtectedKeys = (displayProtectedKeys - retired) + successful
            fallbackHighKeys = fallbackHighKeys - retired.filterIsInstance<HistoryHighKey>().toSet()
            continuityBaseKeys = continuityBaseKeys - retired.filterIsInstance<HistoryBaseKey>().toSet()
            if (retired.isNotEmpty()) {
                highCache.invalidate { it in retired && it !in finer && it !in demand.requestsByKey }
                baseCache.invalidate { it in retired && it !in demand.requestsByKey }
            }
            val canFinish = mutationTransitionKind.isBoundedTransition && fallbackHighKeys.isEmpty() &&
                demand.visibleHighKeys.isNotEmpty() && demand.visibleHighKeys.all {
                    it in displayedCurrentHighKeys || (highCache.contains(it) && highCache.get(it)?.bitmap == null) }
            if (!canFinish && mutationTransitionKind.isBoundedTransition && probe.isRecording) {
                // Transition diagnostic only (Profile builds). Only references are captured here: the evidence is
                // built in flushTransitionDiagnostics after the frame's draw stamp, so it is not part of a measured
                // response. The latest acknowledgement of each page wins.
                pendingTransitionDiagnostics[token.page.pageId] = PendingTransitionDiagnostic(
                    demand.revision, mutationTransitionKind.name, demand, token, validDraws, successful, retired.size,
                    dirty, target, displayedCurrentHighKeys, fallbackHighKeys, continuityBaseKeys, committedHighKeys)
            }
            if (canFinish) {
                pendingTransitionDiagnostics.clear()
                probe.transitionFinished(demand.revision, mutationTransitionKind.name)
                mutationTransitionKind = HistoryMutationKind.NONE
                mutationDirtyTargetKeys = emptySet()
                retireAllContinuityBasesLocked()
            }
            if (retired.isNotEmpty() || canFinish || newlyDisplayed) {
                presentationGeneration += 1L
                failures.keys.removeAll(locallyBlockedKeys)
                locallyBlockedKeys.clear()
                retagResidentLeasesLocked()
                refreshPresentationIndexLocked()
                highCache.trimToBytes(highCache.budgetBytes, protectedHighKeysLocked(), demand.guardHighKeys)
                publishWorkingSet(demand)
                enqueueMissingLocked()
                pumpLocked()
            }
        }
    }

    /** References captured by an acknowledgement that did not end a bounded transition (Profile diagnostic only). */
    private class PendingTransitionDiagnostic(
        val revision: Long,
        val mutationKind: String,
        val demand: HistoryTileDemand,
        val token: PresentationToken,
        val validDraws: List<PresentationDraw>,
        val successful: Set<HistoryRasterKey>,
        val retiredNow: Int,
        val dirty: List<HistoryRect>,
        val target: Float?,
        val displayed: Set<HistoryHighKey>,
        val fallbackHigh: Set<HistoryHighKey>,
        val continuityBase: Set<HistoryBaseKey>,
        val committed: Set<HistoryHighKey>,
    )

    /**
     * Transition diagnostic (Profile builds): records, per page, why the last acknowledgement did not end the
     * bounded transition. The host calls this after the frame's draw stamp, so building the evidence is not part of
     * what a response measures. Reads use [HistoryBitmapCache.inspect] so LRU order and hit counts stay as release.
     * Captures from a demand revision that moved on, or a transition that has since finished, are dropped.
     */
    fun flushTransitionDiagnostics() {
        // Captures exist only while recording, so release frames return here without taking the lock.
        if (!probe.isRecording) return
        val pending = synchronized(lock) {
            if (pendingTransitionDiagnostics.isEmpty()) return
            val revision = currentDemand?.revision
            val live = mutationTransitionKind.isBoundedTransition
            pendingTransitionDiagnostics.values.filter { live && it.revision == revision }
                .also { pendingTransitionDiagnostics.clear() }
        }
        pending.forEach { probe.transitionPending(it.token.page.pageId, it.revision, it.mutationKind, transitionEvidence(it)) }
    }

    private fun inspect(key: HistoryRasterKey): HistoryBitmapSnapshot<*>? = when (key) {
        is HistoryHighKey -> highCache.inspect(key)
        is HistoryBaseKey -> baseCache.inspect(key)
    }

    private fun transitionEvidence(capture: PendingTransitionDiagnostic): Map<String, Any?> {
        val token = capture.token
        val label: (Any) -> String = { com.lavacrafter.notes.performance.rasterKeyLabel(it) }
        // Mirrors replaced() in acknowledgePresentationRegions; keep the two in step.
        fun emptyCurrentRegions(sourceScale: Float): List<HistoryRect> = capture.committed.mapNotNull { key ->
            if (key.pageIdentity != token.page) return@mapNotNull null
            highCache.inspect(key)?.takeIf { it.bitmap == null && it.renderScale + 1e-6f >= sourceScale }?.coreDocumentRect
        }
        fun tileState(key: HistoryHighKey): String {
            val snapshot = highCache.inspect(key)
            return "${label(key)}:" + when {
                snapshot == null -> "absent"
                snapshot.bitmap == null -> "empty"
                key in capture.displayed -> "displayed"
                else -> "undisplayed(selected=${key in token.selectedKeys},drawn=${key in capture.successful}," +
                    "scale=${snapshot.renderScale})"
            }
        }
        fun fallbackState(key: HistoryRasterKey): String {
            val snapshot = inspect(key) ?: return "${label(key)}:absent"
            if (!key.pageIdentity.sameStablePage(token.page)) return "${label(key)}:other-page"
            val visible = snapshot.coreDocumentRect.intersection(token.viewport)
                ?: return "${label(key)}:not-visible"
            val safe = remainingHistoryRects(listOf(visible),
                if (key.pageIdentity != token.page) capture.dirty else emptyList())
            val sourceScale = minOf(snapshot.renderScale, capture.target ?: snapshot.renderScale)
            val replacements = capture.validDraws.filter { it.key.pageIdentity == token.page }.flatMap { draw ->
                val replacement = inspect(draw.key)
                if (replacement == null || replacement.renderScale + 1e-6f < sourceScale) emptyList() else draw.regions
            } + emptyCurrentRegions(sourceScale)
            val remaining = remainingHistoryRects(safe.rects, replacements)
            return "${label(key)}:scale=${snapshot.renderScale},drawnNow=${key in capture.successful}," +
                "safeExact=${safe.exact},remainingExact=${remaining.exact},remainingRects=${remaining.rects.size}," +
                "replacementRects=${replacements.size}"
        }
        val visibleHigh = capture.demand.visibleHighKeys
        val undisplayed = visibleHigh.filter { highCache.inspect(it).let { s -> s == null || s.bitmap != null } &&
            it !in capture.displayed }
        return linkedMapOf(
            "pageId" to token.page.pageId,
            "visibleHigh" to visibleHigh.size,
            "visibleEmpty" to visibleHigh.count { highCache.inspect(it)?.bitmap == null && highCache.peek(it) },
            "displayed" to visibleHigh.count { it in capture.displayed },
            "undisplayed" to undisplayed.take(6).map(::tileState),
            "fallbackHigh" to capture.fallbackHigh.size,
            "fallbackStates" to capture.fallbackHigh.take(4).map(::fallbackState),
            "continuityBase" to capture.continuityBase.size,
            "continuityStates" to capture.continuityBase.take(2).map(::fallbackState),
            "retiredNow" to capture.retiredNow,
            "successfulDraws" to capture.successful.size,
            "selected" to token.selectedKeys.size,
            "dirtyRects" to capture.dirty.size,
            "minimumRepairScale" to capture.demand.minimumRepairScale,
            "budgetBlocked" to capture.demand.budgetBlockedVisibleHighCount,
        )
    }

    fun displayProtectedBytes(): Long = synchronized(lock) {
        highCache.residentBytes(displayProtectedKeys.filterIsInstance<HistoryHighKey>().toSet()) +
            baseCache.residentBytes(displayProtectedKeys.filterIsInstance<HistoryBaseKey>().toSet())
    }

    fun committedHighKeys(): Set<HistoryHighKey> = synchronized(lock) { committedHighKeys.toSet() }

    fun highPresentation(): HistoryHighPresentation = synchronized(lock) {
        indexedHighPresentation
    }

    fun presentationGeneration(): Long = synchronized(lock) { presentationGeneration }
    fun displayedHighKeys(): Set<HistoryHighKey> = synchronized(lock) { displayedCurrentHighKeys }

    fun mutationTransitionKind(): HistoryMutationKind = synchronized(lock) { mutationTransitionKind }

    fun hasPendingWork(): Boolean = synchronized(lock) { renderingKey != null || queue.size() > 0 }

    fun residentBitmapBytes(): Long = baseCache.residentBytes() + highCache.residentBytes()

    fun highCacheBudgetBytes(): Long = highCache.budgetBytes

    fun transitionHeadroomBytes(): Long = transitionHeadroomBytes

    /** Stops detached/empty viewport work without discarding content-reusable snapshots. */
    fun clearDemand() {
        residency.cause("clear-demand")
        synchronized(lock) {
            if (closed) return
            clearDemandLocked()
        }
    }

    private fun clearDemandLocked() {
        invalidateDemandRevisionLocked()
        shownBeforeClearKeys = shownBeforeClearKeys + protectedHighKeysLocked() + protectedBaseKeysLocked()
        currentDemand = null
        displayProtectedKeys = emptySet()
        displayedCurrentHighKeys = emptySet()
        pendingTransitionDiagnostics.clear()
        locallyBlockedKeys.clear()
        queue.clear()
        failures.clear()
        committedHighKeys = emptySet()
        fallbackHighKeys = emptySet()
        mutationDirtyTargetKeys = emptySet()
        mutationTransitionKind = HistoryMutationKind.NONE
        continuityBaseKeys = emptySet()
        allocatorBlockedKeys.clear()
        degradedState = null
        renderGeneration += 1L
        retagResidentLeasesLocked()
        refreshPresentationIndexLocked()
        memoryConsumer?.clearWorkingSet()
    }

    fun snapshot(): HistoryCoordinatorSnapshot {
        val allocatorSnapshot = memoryAllocator?.snapshot(includeShadowAccounting = false)
        return synchronized(lock) {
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
            allocatorPlanGeneration = allocatorPlanGeneration,
            allocatorGrantedBytes = allocatorSnapshot?.grantedBytes ?: 0L,
            allocatorCapBytes = allocatorSnapshot?.capBytes ?: 0L,
            degradedState = degradedState,
        )
        }
    }

    @Suppress("DEPRECATION")
    fun trimMemory(level: Int) {
        residency.cause("memory-pressure:$level")
        synchronized(lock) {
            if (closed) return
            when (level) {
                // Hidden or in the background: keep only what is on screen (or was, when the view
                // went inactive first) so returning shows it at once. MODERATE and COMPLETE release all.
                ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
                ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
                -> {
                    val keptHigh = protectedHighKeysLocked() + shownBeforeClearKeys.filterIsInstance<HistoryHighKey>()
                    val keptBase = protectedBaseKeysLocked() + shownBeforeClearKeys.filterIsInstance<HistoryBaseKey>()
                    clearDemandLocked()
                    shownBeforeClearKeys = keptHigh + keptBase
                    highCache.trimToBytes(0L, protectedKeys = keptHigh)
                    baseCache.trimToBytes(0L, protectedKeys = keptBase)
                }

                ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
                ComponentCallbacks2.TRIM_MEMORY_MODERATE,
                -> {
                    queue.clear()
                    failures.clear()
                    invalidateDemandRevisionLocked()
                    currentDemand = null
                    shownBeforeClearKeys = emptySet()
                    displayProtectedKeys = emptySet()
                    displayedCurrentHighKeys = emptySet()
                    locallyBlockedKeys.clear()
                    committedHighKeys = emptySet()
                    fallbackHighKeys = emptySet()
                    mutationDirtyTargetKeys = emptySet()
                    mutationTransitionKind = HistoryMutationKind.NONE
                    continuityBaseKeys = emptySet()
                    allocatorBlockedKeys.clear()
                    degradedState = null
                    renderGeneration += 1L
                    classifiedActiveResidentKeys = emptySet()
                    refreshPresentationIndexLocked()
                    baseCache.clear()
                    highCache.clear()
                    releaseOrphanedResidentLeasesLocked()
                    memoryConsumer?.clearWorkingSet()
                }

                // Still in the foreground: LOW releases other buckets and, for a pane
                // without demand (hidden or inactive), everything; CRITICAL also releases guard tiles
                // and adjacent-page bases, so only what is or may be presented stays.
                ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
                ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
                -> {
                    val demand = currentDemand
                    val prefetch = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
                    val keptHigh = protectedHighKeysLocked() + committedHighKeys + fallbackHighKeys +
                        if (prefetch) demand?.guardHighKeys.orEmpty() else emptySet()
                    val keptBase = protectedBaseKeysLocked() + continuityBaseKeys +
                        if (prefetch) demand?.nearPageBase.orEmpty().map { it.key }.filterIsInstance<HistoryBaseKey>() else emptyList()
                    highCache.trimToBytes(0L, protectedKeys = keptHigh)
                    baseCache.trimToBytes(0L, protectedKeys = keptBase)
                    shownBeforeClearKeys = shownBeforeClearKeys.filterTo(linkedSetOf()) { it in keptHigh || it in keptBase }
                    queue.removeIf { job -> job.key !in keptHigh && job.key !in keptBase }
                    highCache.trimToBytes(
                        highCache.budgetBytes / 2L,
                         protectedKeys = protectedHighKeysLocked(),
                        guardKeys = demand?.guardHighKeys.orEmpty(),
                    )
                    baseCache.trimToBytes(
                        baseCache.budgetBytes / 2L,
                         protectedKeys = protectedBaseKeysLocked(),
                    )
                }
            }
        }
    }

    fun clear() {
        residency.cause("clear")
        synchronized(lock) {
            if (closed) return
            queue.clear()
            failures.clear()
            invalidateDemandRevisionLocked()
            currentDemand = null
            displayProtectedKeys = emptySet()
            shownBeforeClearKeys = emptySet()
            displayedCurrentHighKeys = emptySet()
            locallyBlockedKeys.clear()
            committedHighKeys = emptySet()
            fallbackHighKeys = emptySet()
            mutationDirtyTargetKeys = emptySet()
            mutationTransitionKind = HistoryMutationKind.NONE
            continuityBaseKeys = emptySet()
            allocatorBlockedKeys.clear()
            degradedState = null
            presentationGeneration += 1L
            renderGeneration += 1L
            classifiedActiveResidentKeys = emptySet()
            refreshPresentationIndexLocked()
            baseCache.clear()
            highCache.clear()
            releaseOrphanedResidentLeasesLocked()
            memoryConsumer?.clearWorkingSet()
        }
    }

    override fun close() {
        residency.cause("close")
        synchronized(lock) {
            if (closed) return
            closed = true
            queue.clear()
            failures.clear()
            invalidateDemandRevisionLocked()
            currentDemand = null
            displayProtectedKeys = emptySet()
            displayedCurrentHighKeys = emptySet()
            locallyBlockedKeys.clear()
            committedHighKeys = emptySet()
            fallbackHighKeys = emptySet()
            mutationDirtyTargetKeys = emptySet()
            mutationTransitionKind = HistoryMutationKind.NONE
            continuityBaseKeys = emptySet()
            allocatorBlockedKeys.clear()
            degradedState = null
            renderGeneration += 1L
            classifiedActiveResidentKeys = emptySet()
            refreshPresentationIndexLocked()
            workerJob?.cancel()
            memoryConsumer?.clearWorkingSet()
        }
        rasterizer.close()
        scope.cancel()
        ownedDispatcher?.close()
        baseCache.clear()
        highCache.clear()
        synchronized(lock) {
            releaseOrphanedResidentLeasesLocked()
        }
        // In-flight native work owns its reservation until it returns, even after close.
        memoryConsumer?.unregisterConsumer()
        synchronized(lock) {
            residentLeases.clear()
            residentKeysByLeaseId.clear()
        }
    }

    private fun enqueueMissingLocked() {
        val demand = currentDemand ?: return
        // REPAIR_PEAK_* suspends every HistoryHighKey, not just mutationDirtyTargetKeys: a peak over the
        // limit means not even one new tile fits, so any new HIGH raster could evict the fallback HIGH
        // that is still being held. Intentionally conservative.
        demand.requiredRequests.forEach { request ->
            if (request.key is HistoryHighKey &&
                (demand.budgetBlockedVisibleHighCount > 0 ||
                    degradedState?.reason == HistoryDegradedReason.WORKING_SET_EXCEEDS_PROCESS_CAP ||
                    degradedState?.reason == HistoryDegradedReason.REPAIR_PEAK_EXCEEDS_LOCAL_LIMIT ||
                    degradedState?.reason == HistoryDegradedReason.REPAIR_PEAK_EXCEEDS_PROCESS_CAP)
            ) return@forEach
            if (request.key in allocatorBlockedKeys || request.key in locallyBlockedKeys) return@forEach
            if (isCached(request.key) || queue.contains(request.key) || renderingKey == request.key ||
                failures[request.key] == demand.revision
            ) return@forEach
            probe.queued(request.key, demand.revision, request.estimatedBytes, request.priority.name)
            queue.offer(request, demand.revision)
        }
    }

    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    private fun pumpLocked() {
        if (closed || renderingKey != null) return
        while (true) {
            val job = queue.poll() ?: return
            val demand = currentDemand ?: return
            if (job.key !in demand.requestsByKey || isCached(job.key) || failures[job.key] == demand.revision ||
                job.key in locallyBlockedKeys) continue
            // A viewport expansion may retain previously queued same-content keys. Capacity
            // suspension applies to those jobs too, not just to newly enqueued requests.
            if (job.key is HistoryHighKey && (demand.budgetBlockedVisibleHighCount > 0 ||
                    degradedState?.reason == HistoryDegradedReason.WORKING_SET_EXCEEDS_PROCESS_CAP ||
                    degradedState?.reason == HistoryDegradedReason.REPAIR_PEAK_EXCEEDS_LOCAL_LIMIT ||
                    degradedState?.reason == HistoryDegradedReason.REPAIR_PEAK_EXCEEDS_PROCESS_CAP)) continue
            if (job.key in allocatorBlockedKeys) {
                queue.offer(job.request, demand.revision)
                return
            }
            val lease = when (val reservation = reserveForRasterLocked(job.request, demand.revision)) {
                null -> null
                is RenderMemoryAllocator.Reservation.Granted -> reservation.lease
                is RenderMemoryAllocator.Reservation.Denied -> {
                    allocatorBlockedKeys += job.key
                    probe.finish(job.key, demand.revision, "rejected", "budget")
                    if (job.request.priority == HistoryRasterPriority.VISIBLE_HIGH) {
                        degradedState = HistoryDegradedState(
                            demandRevision = demand.revision,
                            desiredHighBucket = demand.targetHighBucket,
                            desiredVisibleHighCount = demand.visibleHigh.size,
                            reason = HistoryDegradedReason.GLOBAL_BUDGET,
                            recoveryTrigger = "ALLOCATOR_BUDGET_RELEASE_GENERATION",
                            allocatorGeneration = reservation.generation,
                        )
                    }
                    return
                }
            }
            val generation = renderGeneration
            renderingKey = job.key
            if (residency.active) renderingStartedAtNanos = android.os.SystemClock.elapsedRealtimeNanos()
            renderingGeneration = generation
            if (lease != null) transientLeases[job.key] = lease
            workerJob = scope.launch(start = kotlinx.coroutines.CoroutineStart.ATOMIC) { render(job, generation) }
            return
        }
    }

    private fun render(job: HistoryRasterQueueJob, generation: Long) {
        probe.event(job.key, job.demandRevision, "raster-start", bytes = job.request.estimatedBytes)
        if (job.key is HistoryHighKey) CanvasPerformanceMetrics.recordHistoryHighRasterStart()
        val result = try {
            com.lavacrafter.notes.performance.NativeRasterProbe.trace(probe, job.key, job.demandRevision) { try {
                rasterizer.rasterize(job.request) {
                    synchronized(lock) {
                        shouldCancelRasterLocked(job, generation)
                    }
                }
            } catch (_: OutOfMemoryError) {
                HistoryRasterResult.Failure
            } catch (_: Exception) {
                HistoryRasterResult.Failure
            } }
        } catch (error: Throwable) {
            // Any other Error still propagates, but only after the worker slot and transient lease
            // are returned: unregisterConsumer() never reclaims a live lease.
            complete(job, HistoryRasterResult.Failure, generation)
            throw error
        }
        probe.event(
            job.key,
            job.demandRevision,
            "raster-end",
            bytes = (result as? HistoryRasterResult.Success)?.bitmap?.let {
                maxOf(it.allocationByteCount.toLong(), it.byteCount.toLong())
            },
        )
        if (job.key is HistoryHighKey && result is HistoryRasterResult.Success) {
            CanvasPerformanceMetrics.recordHistoryHighRasterCompletion()
        }
        complete(job, result, generation)
    }

    private fun complete(job: HistoryRasterQueueJob, result: HistoryRasterResult, generation: Long) {
        var ready: HistoryResourceReady? = null
        var probeStage: String? = null
        var probeReason: String? = null
        var probeBytes: Long? = null
        residency.cause("worker-complete")
        synchronized(lock) {
            (result as? HistoryRasterResult.Success)?.bitmap?.let { bitmap ->
                val consumer = memoryConsumer
                val lease = transientLeases[job.key]
                if (consumer != null && lease != null) {
                    transientLeases[job.key] = recycleGuard.bindLease(bitmap, consumer, lease)
                    bitmapBackedTransientKeys += job.key
                }
            }
            if (renderingKey != job.key || renderingGeneration != generation) {
                staleCompletionCount += 1L
                recycleResult(result)
                releaseTransientLeaseLocked(job.key)
                probe.finish(job.key, job.demandRevision, "stale", "render-generation")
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
                    probeBytes = result.bitmap?.let { maxOf(it.allocationByteCount.toLong(), it.byteCount.toLong()) }
                    val snapshot = HistoryBitmapSnapshot(
                        key = job.key,
                        bitmap = result.bitmap,
                        renderDocumentRect = job.request.renderDocumentRect,
                        coreDocumentRect = job.request.coreDocumentRect,
                        coreBitmapRect = job.request.coreBitmapRect,
                        renderScale = job.request.renderScale,
                        renderedStrokeIds = result.renderedStrokeIds,
                    )
                    val leaseReady = prepareResidentLeaseLocked(job.key, snapshot.allocationBytes)
                    val admission = if (leaseReady) {
                        admitLocked(snapshot)
                    } else {
                        AdmissionResult(HistoryCacheAdmission.PROTECTED_NO_SPACE)
                    }
                    if (admission.admission == HistoryCacheAdmission.ADMITTED) {
                        probeStage = "admitted"
                        probe.event(job.key, demand!!.revision, "admitted", bytes = probeBytes ?: 0L)
                        transientLeases.remove(job.key)?.let { lease ->
                            bitmapBackedTransientKeys.remove(job.key)
                            val bytes = lease.snapshot()?.bytes ?: 0L
                            memoryConsumer?.retag(
                                lease,
                                memoryRequest(
                                    job.request,
                                    allocatorPriority(job.request.priority),
                                    resourceKindFor(job.key),
                                    RenderMemoryAllocator.Residency.RESIDENT,
                                    demand.revision,
                                ).copy(bytes = bytes),
                            )
                            if (result.bitmap == null) {
                                memoryConsumer?.release(lease)
                            } else {
                                residentLeases[job.key] = lease
                                residentKeysByLeaseId[lease.id] = job.key
                            }
                        }
                        allocatorBlockedKeys.remove(job.key)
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
                        probeStage = "rejected"
                        probeReason = if (leaseReady) admission.admission.name.lowercase() else "budget"
                        admissionFailureCount += 1L
                        result.bitmap?.let(recycleGuard::retireUnadmitted)
                        releaseTransientLeaseLocked(job.key)
                        // Both calls above return this output's own charge now; that release is
                        // not new capacity for retrying the output it just rejected.
                        ownReleaseGeneration = memoryAllocator?.snapshot()?.generation ?: ownReleaseGeneration
                        if (currentRequest != null && leaseReady) failures[job.key] = demand.revision
                        if (!leaseReady) allocatorBlockedKeys += job.key
                        if (job.key is HistoryHighKey && job.key in demand.visibleHighKeys) {
                            degradedState = HistoryDegradedState(
                                demandRevision = demand.revision,
                                desiredHighBucket = demand.targetHighBucket,
                                desiredVisibleHighCount = demand.visibleHigh.size,
                                reason = if (leaseReady) {
                                    HistoryDegradedReason.CACHE_ADMISSION
                                } else {
                                    HistoryDegradedReason.GLOBAL_BUDGET
                                },
                                recoveryTrigger = if (leaseReady) {
                                    "VIEWPORT_OR_PRESENTATION_CHANGE"
                                } else {
                                    "ALLOCATOR_BUDGET_RELEASE_GENERATION"
                                },
                                // Releasing our rejected output is not new admission capacity.
                                // Ignore that very callback; require a subsequent real release.
                                allocatorGeneration = memoryAllocator?.snapshot()?.generation ?: allocatorPlanGeneration,
                            )
                        }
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
                    probeStage = "stale"
                    probeReason = "demand-changed"
                    staleCompletionCount += 1L
                    recycleResult(result)
                    releaseTransientLeaseLocked(job.key)
                }

                HistoryRasterResult.Failure -> {
                    probeStage = "rejected"
                    probeReason = "native-render-error"
                    releaseTransientLeaseLocked(job.key)
                    if (contentStillCurrent && currentRequest != null) {
                        failures[job.key] = demand.revision
                        if (job.key is HistoryHighKey && job.key in demand.visibleHighKeys) {
                            degradedState = HistoryDegradedState(
                                demandRevision = demand.revision,
                                desiredHighBucket = demand.targetHighBucket,
                                desiredVisibleHighCount = demand.visibleHigh.size,
                                reason = HistoryDegradedReason.RASTER_FAILURE,
                                recoveryTrigger = "NEW_DEMAND_REVISION",
                                allocatorGeneration = allocatorPlanGeneration,
                            )
                        }
                    }
                }
                HistoryRasterResult.StaleOrCanceled -> {
                    probeStage = "stale"
                    probeReason = "canceled"
                    releaseTransientLeaseLocked(job.key)
                    staleCompletionCount += 1L
                }
            }
            clearRecoveredDegradedStateLocked()
            retagResidentLeasesLocked()
            refreshPresentationIndexLocked()
            if (!closed) {
                enqueueMissingLocked()
                pumpLocked()
            }
        }
        try {
            ready?.let {
                probe.event(job.key, it.demandRevision, "notify-dispatched")
                com.lavacrafter.notes.performance.RenderNotificationProbe.trace(probe.notificationToken(job.key, it.demandRevision)) { onResourceReady(it) }
            }
        } finally {
            if (probeStage != "admitted") probeStage?.let { probe.event(job.key, job.demandRevision, it, probeReason, probeBytes) }
            probe.closeAttempt(job.key)
        }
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
        residency.cause("admit")
        return admitByKindLocked(snapshot, demand).also {
            if (it.admission == HistoryCacheAdmission.ADMITTED) residency.admitted(snapshot.key)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun admitByKindLocked(snapshot: HistoryBitmapSnapshot<HistoryRasterKey>, demand: HistoryTileDemand): AdmissionResult {
        return when (snapshot.key) {
            is HistoryBaseKey -> {
                val typedSnapshot = snapshot as HistoryBitmapSnapshot<HistoryBaseKey>
                var admission = baseCache.put(
                    typedSnapshot,
                    protectedKeys = protectedBaseKeysLocked(),
                )
                var presentationChanged = false
                if (admission == HistoryCacheAdmission.PROTECTED_NO_SPACE &&
                    snapshot.key in demand.visibleBaseKeys && continuityBaseKeys.isNotEmpty() &&
                    continuityBaseKeys.none { it in displayProtectedKeys } &&
                    (mutationTransitionKind == HistoryMutationKind.NONE ||
                        mutationTransitionKind.isRemovalRepair)
                ) {
                    retireContinuityBaseForPageLocked(snapshot.key.pageIdentity)
                    presentationChanged = true
                    admission = baseCache.put(
                        typedSnapshot,
                        protectedKeys = protectedBaseKeysLocked(),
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
                        protectedKeys = protectedHighKeysLocked(),
                        guardKeys = demand.guardHighKeys,
                    )
                }
                var admission = highCache.put(
                    typedSnapshot,
                    protectedKeys = protectedHighKeysLocked(),
                    guardKeys = demand.guardHighKeys,
                    maxResidentBytes = if (snapshot.key in demand.visibleHighKeys) {
                        highCache.budgetBytes + transitionHeadroomBytes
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
                    val victims = fallbackHighKeys.filter { it !in displayProtectedKeys }.sortedByDescending { fallback ->
                        if (fallback.coreDocumentRectOrNull()?.intersects(incomingCore) == true) 1 else 0
                    }
                    for (victim in victims) {
                        fallbackHighKeys = fallbackHighKeys - victim
                        highCache.invalidate { it == victim }
                        presentationGeneration += 1L
                        presentationChanged = true
                        admission = highCache.put(
                            typedSnapshot,
                            protectedKeys = protectedHighKeysLocked(),
                            guardKeys = demand.guardHighKeys,
                        )
                        if (admission != HistoryCacheAdmission.PROTECTED_NO_SPACE) break
                    }
                }
                if (admission == HistoryCacheAdmission.PROTECTED_NO_SPACE) {
                    locallyBlockedKeys += snapshot.key
                    memoryConsumer?.cancelWaitingReservation()
                }
                AdmissionResult(admission, presentationChanged)
            }
        }
    }

    private fun tryCommitHighLocked(): Boolean {
        val demand = currentDemand ?: return false
        if (demand.visibleHighKeys.isEmpty() || demand.budgetBlockedVisibleHighCount > 0) {
            // Editing already took effect via vector repair; BASE readiness is not HIGH repair.
            return false
        }
        val previousCurrent = committedHighKeys
        val previousFallback = fallbackHighKeys
        if (mutationTransitionKind.isBoundedTransition) {
            committedHighKeys = demand.visibleHighKeys.filterTo(linkedSetOf()) {
                highCache.contains(it) && (mutationTransitionKind == HistoryMutationKind.APPEND || it !in mutationDirtyTargetKeys ||
                    (mutationTransitionKind.isRemovalRepair && highCache.get(it)?.renderScale?.let { scale ->
                        scale + 1e-6f >= demand.minimumRepairScale
                    } == true))
            }
            // Admission changes candidates only. Actual regional draws own source retirement.
        } else {
            updateSameContentPresentationLocked(demand)
            return previousCurrent != committedHighKeys || previousFallback != fallbackHighKeys
        }
        val changed = previousCurrent != committedHighKeys || previousFallback != fallbackHighKeys
        if (changed) presentationGeneration += 1L
        return changed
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
                    if (source in displayProtectedKeys) displayProtectedKeys = (displayProtectedKeys - source) + target
                    residentLeases.remove(source)?.let { lease ->
                        residentLeases[target] = lease
                        residentKeysByLeaseId[lease.id] = target
                        retagLeaseLocked(target, lease, RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH)
                }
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
        val previousCurrent = committedHighKeys
        val previousFallback = fallbackHighKeys
        committedHighKeys = demand.visiblePresentationHighKeys.filterTo(linkedSetOf(), highCache::contains)
        // Raster demand does not decide presentation quality. Query all resident buckets by
        // content-exact page and document region, including earlier grids and guard coverage.
        fallbackHighKeys = demand.visiblePresentationHighKeys.groupBy { it.pageIdentity }.flatMap { (page, targets) ->
            val rects = targets.mapNotNull { it.coreDocumentRectOrNull() }
            if (rects.isEmpty()) emptyList() else {
                val bounds = HistoryRect(rects.minOf { it.left }, rects.minOf { it.top },
                    rects.maxOf { it.right }, rects.maxOf { it.bottom })
                highCache.intersecting(page, bounds).filter { snapshot -> rects.any(snapshot.coreDocumentRect::intersects) }
                    .map { it.key }
            }
        }.filterTo(linkedSetOf()) { it !in committedHighKeys }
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

    private fun invalidateDemandRevisionLocked() {
        if (currentDemand == null || minimumDemandRevision == Long.MAX_VALUE) return
        minimumDemandRevision += 1L
    }

    private fun HistoryBaseKey.isReusableFor(content: HistoryContentIdentity): Boolean =
        pageIdentity.content.copy(contentRevision = content.contentRevision) == content

    /**
     * Same page across a content change. Strokes may differ by revision or by the hidden set (a lasso move);
     * whether an old tile's content still holds is proven by the bounded transition, not here.
     */
    private fun HistoryPageIdentity.sameStablePage(other: HistoryPageIdentity): Boolean =
        pageId == other.pageId && pageIndex == other.pageIndex && documentRect == other.documentRect &&
            content.copy(contentRevision = other.content.contentRevision, hiddenStrokeIds = other.content.hiddenStrokeIds) ==
            other.content

    private fun HistoryHighKey.isSameLogicalTile(other: HistoryHighKey): Boolean =
        scaleBucket == other.scaleBucket && tileX == other.tileX && tileY == other.tileY &&
            pageIdentity.sameStablePage(other.pageIdentity)

    private fun HistoryHighKey.coreDocumentRectOrNull(): HistoryRect? = HistoryTilePlanner.coreRectFor(this)

    private val HistoryMutationKind.isBoundedTransition: Boolean
        get() = this == HistoryMutationKind.APPEND || isRemovalRepair

    private val HistoryMutationKind.isRemovalRepair: Boolean
        get() = this == HistoryMutationKind.REMOVE || this == HistoryMutationKind.MIXED

    private fun publishWorkingSet(demand: HistoryTileDemand): RenderMemoryAllocator.AdmissionPlan? {
        val consumer = memoryConsumer ?: return null
        val requests = buildList {
            demand.visibleHigh.forEach { request ->
                add(memoryRequest(request, RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH,
                    RenderMemoryAllocator.ResourceKind.WORKING_SET, RenderMemoryAllocator.Residency.RESIDENT,
                    demand.revision))
            }
            demand.visibleBase.forEach { request ->
                add(memoryRequest(request, RenderMemoryAllocator.Priority.VISIBLE_FALLBACK_BASE,
                    RenderMemoryAllocator.ResourceKind.WORKING_SET, RenderMemoryAllocator.Residency.RESIDENT,
                    demand.revision))
            }
            demand.visibleHigh.filter { !highCache.contains(it.key as HistoryHighKey) }
                .maxByOrNull { it.estimatedBytes }?.let { next ->
                    add(memoryRequest(next, RenderMemoryAllocator.Priority.TRANSITION_HEADROOM,
                        RenderMemoryAllocator.ResourceKind.WORKING_SET, RenderMemoryAllocator.Residency.TRANSIENT,
                        demand.revision).copy(tag = "next-replacement"))
                }
        }
        return consumer.publishWorkingSet(requests)
    }

    private fun reserveForRasterLocked(
        request: HistoryRasterRequest,
        demandRevision: Long,
    ): RenderMemoryAllocator.Reservation? = memoryConsumer?.reserve(
        memoryRequest(
            request = request,
            priority = allocatorPriority(request.priority),
            resourceKind = RenderMemoryAllocator.ResourceKind.SCRATCH,
            residency = RenderMemoryAllocator.Residency.TRANSIENT,
            demandRevision = demandRevision,
        ),
    )

    private fun prepareResidentLeaseLocked(key: HistoryRasterKey, actualBytes: Long): Boolean {
        val consumer = memoryConsumer ?: return true
        val lease = transientLeases[key] ?: return false
        if (actualBytes > (lease.snapshot()?.bytes ?: 0L)) return false
        if (!consumer.resize(lease, actualBytes.coerceAtLeast(0L))) return false
        return consumer.transfer(lease, RenderMemoryAllocator.Residency.RESIDENT)
    }

    private fun releaseTransientLeaseLocked(key: HistoryRasterKey) {
        val bitmapOwned = bitmapBackedTransientKeys.remove(key)
        transientLeases.remove(key)?.let { if (!bitmapOwned) memoryConsumer?.release(it) }
    }

    private fun onBaseCacheEntryRemoved(snapshot: HistoryBitmapSnapshot<HistoryBaseKey>) {
        residency.removed(snapshot.key, snapshot.allocationBytes)
        releaseResidentLease(snapshot.key)
    }

    private fun onHighCacheEntryRemoved(snapshot: HistoryBitmapSnapshot<HistoryHighKey>) {
        if (BuildConfig.DEBUG) HistoryRenderDebugDiagnostics.recordHighRemoval(snapshot.key)
        residency.removed(snapshot.key, snapshot.allocationBytes)
        releaseResidentLease(snapshot.key)
    }

    private fun releaseResidentLease(key: HistoryRasterKey) {
        synchronized(lock) {
            displayProtectedKeys = displayProtectedKeys - key
            if (key is HistoryHighKey) displayedCurrentHighKeys = displayedCurrentHighKeys - key
            residentLeases.remove(key)?.let { residentKeysByLeaseId.remove(it.id) }
        }
        // The guard retains the physical charge through delayed retirement.
    }

    /** Terminal clears remove logical indices only. Guard callbacks own physical release. */
    private fun releaseOrphanedResidentLeasesLocked() {
        if (residentLeases.isEmpty()) {
            residentKeysByLeaseId.clear()
            return
        }
        residentLeases.clear()
        residentKeysByLeaseId.clear()
    }

    private fun retagResidentLeasesLocked() {
        val demand = currentDemand
        val nearPageBaseKeys = demand?.nearPageBase.orEmpty().mapTo(linkedSetOf()) { it.key }
        val activeKeys = buildSet<HistoryRasterKey> {
            addAll(demand?.visibleHighKeys.orEmpty())
            addAll(demand?.visibleBaseKeys.orEmpty())
            addAll(committedHighKeys)
            addAll(fallbackHighKeys)
            addAll(continuityBaseKeys)
            addAll(demand?.guardHighKeys.orEmpty())
            addAll(nearPageBaseKeys)
            addAll(displayProtectedKeys)
        }
        val affectedKeys = classifiedActiveResidentKeys + activeKeys
        affectedKeys.forEach { key ->
            val lease = residentLeases[key] ?: return@forEach
            val priority = when {
                key in demand?.visibleHighKeys.orEmpty() || key in committedHighKeys ->
                    RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH
                key in demand?.visibleBaseKeys.orEmpty() -> RenderMemoryAllocator.Priority.VISIBLE_FALLBACK_BASE
                key in fallbackHighKeys || key in continuityBaseKeys -> RenderMemoryAllocator.Priority.TRANSITION_HEADROOM
                key in demand?.guardHighKeys.orEmpty() -> RenderMemoryAllocator.Priority.GUARD
                key in nearPageBaseKeys -> RenderMemoryAllocator.Priority.ADJACENT_BASE
                else -> RenderMemoryAllocator.Priority.OLD_BUCKET
            }
            retagLeaseLocked(key, lease, priority)
        }
        classifiedActiveResidentKeys = activeKeys
    }

    private fun retagLeaseLocked(
        key: HistoryRasterKey,
        lease: RenderMemoryAllocator.Lease,
        priority: RenderMemoryAllocator.Priority,
    ) {
        val consumer = memoryConsumer ?: return
        val bytes = lease.snapshot()?.bytes ?: return
        val sourceRequest = currentDemand?.requestsByKey?.get(key)
        val request = if (sourceRequest != null) {
            memoryRequest(
                sourceRequest,
                priority,
                resourceKindFor(key),
                RenderMemoryAllocator.Residency.RESIDENT,
                currentDemand?.revision ?: 0L,
            ).copy(bytes = bytes)
        } else {
            RenderMemoryAllocator.Request(
                ownerId = memoryOwnerId,
                paneId = memoryOwnerId,
                documentId = historyDocumentId(key),
                resourceKind = resourceKindFor(key),
                priority = priority,
                bucket = historyBucket(key),
                demandRevision = currentDemand?.revision ?: 0L,
                bytes = bytes,
                residency = RenderMemoryAllocator.Residency.RESIDENT,
                tag = key.toString(),
            )
        }
        consumer.retag(lease, request.copy(reclaimable = request.reclaimable && isReclaimableLocked(key)))
    }

    // Must match what onAllocatorReclaim will actually drop. An advertised-but-refused lease
    // keeps another owner's waiter eligible forever and stalls every same-priority admission.
    private fun isReclaimableLocked(key: HistoryRasterKey): Boolean =
        key !in displayProtectedKeys && key !in currentDemand?.visibleKeys.orEmpty()

    private fun onAllocatorReclaim(request: RenderMemoryAllocator.ReclaimRequest) {
        scope.launch {
            residency.cause(com.lavacrafter.notes.performance.RenderResidencyProbe.reclaimCause(
                request.incomingOwnerId, request.incomingPriority.name))
            synchronized(lock) {
                if (closed) return@synchronized
                val keys = request.leaseIds.mapNotNullTo(linkedSetOf()) { residentKeysByLeaseId[it] }
                    .filterTo(linkedSetOf(), ::isReclaimableLocked)
                residency.reclaimRequested(request.incomingOwnerId, request.incomingTag, request.incomingPriority.name,
                    request.targetBytes, request.leaseIds.size, keys.size)
                if (keys.isEmpty()) return@synchronized
                baseCache.invalidate { it in keys }
                highCache.invalidate { it in keys }
                val previousCurrent = committedHighKeys
                val previousFallback = fallbackHighKeys
                committedHighKeys = committedHighKeys - keys.filterIsInstance<HistoryHighKey>().toSet()
                fallbackHighKeys = fallbackHighKeys - keys.filterIsInstance<HistoryHighKey>().toSet()
                continuityBaseKeys = continuityBaseKeys - keys.filterIsInstance<HistoryBaseKey>().toSet()
                if (previousCurrent != committedHighKeys || previousFallback != fallbackHighKeys) {
                    presentationGeneration += 1L
                }
                classifiedActiveResidentKeys = classifiedActiveResidentKeys - keys
                retagResidentLeasesLocked()
                refreshPresentationIndexLocked()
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
                if (degradedState?.reason == HistoryDegradedReason.GLOBAL_BUDGET &&
                    generation > (degradedState?.allocatorGeneration ?: Long.MAX_VALUE)
                ) {
                    degradedState = null
                }
                if (degradedState?.reason == HistoryDegradedReason.WORKING_SET_EXCEEDS_PROCESS_CAP) {
                    currentDemand?.let { demand ->
                        val plan = publishWorkingSet(demand)
                        if (plan != null) {
                            allocatorPlanGeneration = plan.generation
                            if (plan.fitsProcessCap) degradedState = null
                            else degradedState = degradedState?.copy(allocatorGeneration = plan.generation)
                        }
                    }
                }
                enqueueMissingLocked()
                pumpLocked()
            }
        }
    }

    private fun clearRecoveredDegradedStateLocked() {
        val demand = currentDemand ?: return
        if (degradedState == null || demand.visibleHighKeys.isEmpty()) return
        if (demand.budgetBlockedVisibleHighCount == 0 &&
            demand.visibleHighKeys.all(highCache::contains) &&
            committedHighKeys.containsAll(demand.visibleHighKeys)
        ) {
            degradedState = null
            allocatorBlockedKeys.clear()
        }
    }

    /** The renderer's draw order uses the same target, so protection follows what is drawn. */
    private fun coverageTargetScaleLocked(demand: HistoryTileDemand): Float? = demand.targetHighBucket.rasterScale
        .takeIf { mutationTransitionKind == HistoryMutationKind.NONE && demand.mutationKind == HistoryMutationKind.NONE }

    private fun protectedHighKeysLocked(): Set<HistoryHighKey> =
        currentDemand?.visibleHighKeys.orEmpty() + displayProtectedKeys.filterIsInstance<HistoryHighKey>()

    private fun protectedBaseKeysLocked(): Set<HistoryBaseKey> =
        currentDemand?.visibleBaseKeys.orEmpty() + displayProtectedKeys.filterIsInstance<HistoryBaseKey>()

    /** Page-local bounded selection, not a pin of every bucket ever intersecting this viewport. */
    private fun refreshDisplayProtectionLocked(demand: HistoryTileDemand) {
        val regionsByPage = demand.visiblePresentationHighKeys.groupBy { it.pageIdentity }
            .mapValues { (_, keys) -> keys.mapNotNull { demand.requestsByKey[it]?.coreDocumentRect ?: it.coreDocumentRectOrNull() } }
            .toMutableMap()
        demand.visibleBase.forEach { request ->
            regionsByPage.putIfAbsent(request.key.pageIdentity, listOf(request.coreDocumentRect))
        }
        val next = linkedSetOf<HistoryRasterKey>()
        regionsByPage.forEach { (page, regions) ->
            if (regions.isEmpty()) return@forEach
            val bounds = HistoryRect(regions.minOf { it.left }, regions.minOf { it.top },
                regions.maxOf { it.right }, regions.maxOf { it.bottom })
            val dirty = if (mutationTransitionKind.isRemovalRepair)
                demand.mutationDirtyBoundsByPageId[page.pageId].orEmpty() else emptyList()
            val candidates = (highCache.intersecting(page, bounds) + fallbackHighKeys.filter {
                it.pageIdentity.sameStablePage(page) }.mapNotNull(highCache::get)).distinctBy { it.key }
                .sortedWith(historyCoverageOrder(coverageTargetScaleLocked(demand))
                    .thenByDescending { it.key.pageIdentity == page })
            val claimed = mutableListOf<HistoryRect>()
            candidates.forEach { snapshot ->
                val visible = regions.mapNotNull(snapshot.coreDocumentRect::intersection)
                val invalid = if (snapshot.key.pageIdentity != page) dirty else emptyList()
                val contribution = remainingHistoryRects(visible, claimed + invalid)
                if (!contribution.exact || contribution.rects.isNotEmpty()) next += snapshot.key
                val safe = remainingHistoryRects(visible, invalid)
                if (safe.exact) claimed += safe.rects
            }
            if (remainingHistoryRects(regions, claimed).rects.isNotEmpty()) {
                next += demand.visibleBaseKeys.filter { it.pageIdentity == page && baseCache.contains(it) }
                next += continuityBaseKeys.filter { it.pageIdentity.sameStablePage(page) && baseCache.contains(it) }
            }
        }
        // Keep last displayed contributions until a draw proves their replacement, but drop off-
        // viewport or identity-invalid protection on demand changes.
        val retained = displayProtectedKeys.filter { key ->
            regionsByPage.any { (page, regions) -> key.pageIdentity.sameStablePage(page) &&
                (key.pageIdentity.content == demand.contentIdentity || key in fallbackHighKeys || key in continuityBaseKeys) &&
                regions.any { region -> when (key) {
                    is HistoryHighKey -> highCache.get(key)?.coreDocumentRect?.intersects(region) == true
                    is HistoryBaseKey -> baseCache.get(key)?.coreDocumentRect?.intersects(region) == true
                } } }
        }
        displayProtectedKeys = next + retained
    }

    /** Rebuilt only with presentation mutations; draw reads page-local lists without global scans. */
    private fun refreshPresentationIndexLocked() {
        if (indexedHighPresentation.mutationKind == mutationTransitionKind &&
            indexedHighPresentation.currentKeys == committedHighKeys &&
            indexedHighPresentation.fallbackKeys == fallbackHighKeys
        ) return
        val current = committedHighKeys.toSet()
        val fallback = fallbackHighKeys.toSet()
        indexedHighPresentation = HistoryHighPresentation(
            currentKeys = current,
            fallbackKeys = fallback,
            mutationKind = mutationTransitionKind,
            currentKeysByPageId = current.groupBy { it.pageIdentity.pageId },
            fallbackKeysByPageId = fallback.groupBy { it.pageIdentity.pageId },
        )
    }

    private fun memoryRequest(
        request: HistoryRasterRequest,
        priority: RenderMemoryAllocator.Priority,
        resourceKind: RenderMemoryAllocator.ResourceKind,
        residency: RenderMemoryAllocator.Residency,
        demandRevision: Long,
    ): RenderMemoryAllocator.Request = RenderMemoryAllocator.Request(
        ownerId = memoryOwnerId,
        paneId = memoryOwnerId,
        documentId = historyDocumentId(request.key),
        resourceKind = resourceKind,
        priority = priority,
        bucket = historyBucket(request.key),
        demandRevision = demandRevision,
        bytes = request.estimatedBytes,
        residency = residency,
        tag = request.key.toString(),
        reclaimable = residency == RenderMemoryAllocator.Residency.RESIDENT,
    )

    private fun allocatorPriority(priority: HistoryRasterPriority): RenderMemoryAllocator.Priority = when (priority) {
        HistoryRasterPriority.VISIBLE_HIGH -> RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH
        HistoryRasterPriority.VISIBLE_BASE -> RenderMemoryAllocator.Priority.VISIBLE_FALLBACK_BASE
        HistoryRasterPriority.GUARD_HIGH -> RenderMemoryAllocator.Priority.GUARD
        HistoryRasterPriority.NEAR_PAGE_BASE -> RenderMemoryAllocator.Priority.ADJACENT_BASE
    }

    private fun resourceKindFor(key: HistoryRasterKey): RenderMemoryAllocator.ResourceKind = when (key) {
        is HistoryBaseKey -> RenderMemoryAllocator.ResourceKind.BASE
        is HistoryHighKey -> RenderMemoryAllocator.ResourceKind.HIGH
    }

    private fun historyDocumentId(key: HistoryRasterKey): String =
        "${key.pageIdentity.content.noteId}:${key.pageIdentity.content.branchId}"

    private fun historyBucket(key: HistoryRasterKey): String = when (key) {
        is HistoryBaseKey -> key.rasterScale.permille.toString()
        is HistoryHighKey -> key.scaleBucket.permille.toString()
    }

    private fun currentCacheResidentBytesForAllocator(): Long =
        recycleGuard.residentByteCount()
}
