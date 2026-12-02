// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import com.lavacrafter.notes.ink.quickRejectCompat
import android.os.Build
import com.lavacrafter.notes.BuildConfig
import androidx.ink.brush.ExperimentalInkCustomBrushApi
import androidx.ink.nativeloader.InkInternalOnlyApi
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import com.lavacrafter.notes.canvas.geometry.StrokeSpaceHelper
import com.lavacrafter.notes.ink.HistoryRenderRequestClass
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.ink.HistoryTileCachedEvent
import com.lavacrafter.notes.ink.HistoryTileFrameDiagnostics
import com.lavacrafter.notes.ink.HistoryTileQualityContract
import com.lavacrafter.notes.ink.HistoryPrefetchEnvironment
import com.lavacrafter.notes.ink.HistoryPrefetchThermalLevel
import com.lavacrafter.notes.ink.HistoryViewportInteraction
import com.lavacrafter.notes.ink.InkHistoryRenderState
import com.lavacrafter.notes.ink.InkHistoryRenderer
import com.lavacrafter.notes.ink.RenderMemoryCoordinator
import com.lavacrafter.notes.ink.RenderMemoryAllocator
import com.lavacrafter.notes.ink.confirmRenderedStrokes
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.performance.CanvasPerformanceMetrics
import com.lavacrafter.notes.performance.LayerQualityCollector
import com.lavacrafter.notes.performance.QualityRect
import com.lavacrafter.notes.performance.disjointQualityRects
import com.lavacrafter.notes.performance.toQualityRect
import java.util.concurrent.atomic.AtomicLong

/** BASE continuity plus atomically committed HIGH detail; [render] never starts raster work. */
@OptIn(ExperimentalInkCustomBrushApi::class)
internal class BaseHighInkHistoryRenderer(
    baseCacheBytes: Long,
    highCacheBytes: Long,
    transitionHeadroomBytes: Long = highCacheBytes,
    rasterizer: HistoryRasterizer = AndroidHistoryRasterizer(),
    memoryAllocator: RenderMemoryAllocator? = null,
    memoryOwnerId: String = "history-test-${OWNER_SEQUENCE.incrementAndGet()}",
    private val costProbe: HistoryEditCostProbe? = null,
    /**
     * P7-D4 (Phase 7 record §17.43–§17.47), off in production. The mechanism is correct and
     * tested (HistoryTilePlannerTest, HistoryPinchResidencyTest), but the device A/B found no
     * benefit: warm pinch ink gaps are tiles evicted under the shared process budget, and the
     * intermediate tiles it replaces were usually still resident. Disabled as useless, not broken.
     */
    private val reuseResidentHighWhileZooming: Boolean = false,
    /** Test seam for the measurement recorder the coordinator's task and residency probes write to. */
    measurementRecorder: () -> com.lavacrafter.notes.performance.CanvasMeasurementRecorder? =
        { com.lavacrafter.notes.performance.CanvasPerformanceMetrics.measurement },
) : InkHistoryRenderer {
    private data class MutationAnalysis(
        val dirtyBoundsByPageId: Map<Long, List<HistoryRect>>,
        val appendStrokeIds: Set<Int> = emptySet(),
    )

    companion object {
        private const val BASE_CACHE_RATIO = 0.45f
        private const val MAX_DRAW_LOOKUP_KEYS = 64
        private val OWNER_SEQUENCE = AtomicLong(0L)

        fun create(context: Context): BaseHighInkHistoryRenderer {
            val memoryBudget = RenderMemoryCoordinator.resolveBudget(context)
            val sharedCap = memoryBudget.totalBytes.toLong()
            return BaseHighInkHistoryRenderer(
                // BASE/HIGH ratios remain planning hints only; the shared broker owns admission.
                baseCacheBytes = sharedCap,
                highCacheBytes = sharedCap,
                transitionHeadroomBytes = memoryBudget.historyScratchBytes.toLong(),
                memoryAllocator = RenderMemoryCoordinator.allocator(context),
                memoryOwnerId = "history-${OWNER_SEQUENCE.incrementAndGet()}",
            )
        }
    }

    private val demandRevision = AtomicLong(0L)
    private val stableScaleBucket = HistoryStableScaleBucket()
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var vectorRendererCache: CanvasStrokeRenderer? = null
    private var constructionDiagnostic: com.lavacrafter.notes.performance.NativeConstructionDiagnosticSink? = null
    private var constructionTicket: Long? = null
    private val vectorRenderer: CanvasStrokeRenderer
        get() = vectorRendererCache ?: run {
            val forcePath = com.lavacrafter.notes.performance.ScreenVectorRenderingDiagnostics.forcePathRendering
            createScreenVectorRenderer(forcePath).also {
                vectorRendererCache = it
                constructionDiagnostic = com.lavacrafter.notes.performance.NativeConstructionDiagnostics.observer
                constructionTicket = constructionDiagnostic?.rendererCreated(
                    if (forcePath) "screen-vector-path" else "screen-vector-default")
            }
        }
    // Default stays the SDK's mesh-capable strategy; Path is only the explicit Profile A/B arm.
    @OptIn(InkInternalOnlyApi::class)
    private fun createScreenVectorRenderer(forcePath: Boolean): CanvasStrokeRenderer =
        if (forcePath) CanvasStrokeRenderer.create(forcePathRendering = true) else CanvasStrokeRenderer.create()
    private var closed = false
    private val coordinator = HistoryRenderCoordinator(
        rasterizer = rasterizer,
        baseCacheBytes = baseCacheBytes,
        highCacheBytes = highCacheBytes,
        transitionHeadroomBytes = transitionHeadroomBytes,
        onResourceReady = ::onResourceReady,
        memoryAllocator = memoryAllocator,
        memoryOwnerId = memoryOwnerId,
        residencyRecorder = measurementRecorder,
    )

    private var scene: HistoryInkSceneSnapshot? = null
    private var mutationSourceScene: HistoryInkSceneSnapshot? = null
    private var sourceMutationKind: HistoryMutationKind = HistoryMutationKind.NONE
    private var sourceMutationAnalysis: MutationAnalysis? = null
    private val provenMutationIdentities = linkedSetOf<HistoryContentIdentity>()
    private var demand: HistoryTileDemand? = null
    private var preparedViewport: HistoryRect? = null
    private var preparedStableScale: Float? = null
    private var preparedVectors: Map<HistoryPageIdentity, HistoryVectorDrawPlan> = emptyMap()
    private var preparedPresentationGeneration = Long.MIN_VALUE
    private var successfulPresentationDraws: MutableList<HistoryRenderCoordinator.PresentationDraw>? = null
    private var pendingPlanRebuildCount = 0
    private var activeDrawViewport: HistoryRect? = null
    /**
     * The strokes a bitmap shows in its core outside [excluded] (inside [included], when given). Deliberately not
     * scoped to a viewport: the draw confirms a candidate only if the canvas clip (core minus exclusions, inside the
     * view) does not reject it, so the same plan serves every frame of a pan over the same tiles (PR-8B review R2).
     */
    private data class ConfirmationPlan(
        val snapshot: HistoryBitmapSnapshot<*>, val pageIdentity: HistoryPageIdentity,
        val excluded: List<HistoryRect>, val included: List<HistoryRect>?,
        val candidates: List<HistoryVectorCandidate>,
    )
    private data class ConfirmationKey(val key: HistoryRasterKey, val insideDirty: Boolean)
    private val confirmationPlans = LinkedHashMap<ConfirmationKey, ConfirmationPlan>()
    /** Tests only: the prepared confirmation plans, compared by identity to see what a prepare rebuilt. */
    internal fun confirmationPlansForTest(): List<Any> = confirmationPlans.values.toList()
    internal fun mutationTransitionForTest(): Pair<HistoryMutationKind, Set<HistoryHighKey>> =
        coordinator.mutationTransitionKind() to coordinator.highPresentation().fallbackKeys
    private var preparedInkTileCount = 0
    @Volatile private var readyCallback: ((HistoryTileCachedEvent) -> Unit)? = null
    /** Measurement-only content bounds of one page; [chunks] are the stroke blocks they were built from. */
    private class MeasuredPageBounds(
        val documentRect: HistoryRect,
        val chunks: List<List<HistoryStrokeSnapshot>>,
        val chunkRects: List<List<QualityRect>?>,
        val rects: List<QualityRect>?,
    )
    private val measuredBoundsByPage = HashMap<Long, MeasuredPageBounds>()
    private var activeQualityCollector: LayerQualityCollector? = null

    override fun measurementDemandRevision(): Long = demand?.revision ?: 0L
    override fun measurementDemandPublishedAtNanos(): Long? = coordinator.measurementDemandPublishedAtNanos()
    override fun setMeasurementOwner(ownerId: String) { coordinator.setMeasurementOwner(ownerId) }
    override fun flushMeasurementDiagnostics() { coordinator.flushTransitionDiagnostics() }

    override fun usesEventDrivenDemand(): Boolean = true

    override fun needsSynchronousContentPreparation(state: InkHistoryRenderState): Boolean {
        if (closed) return false
        if (state.viewportRect == null) return false
        val identity = HistorySceneSnapshotFactory.identityFor(state) ?: return false
        // A viewport change can draw from the existing BASE/HIGH scene. A different content
        // identity cannot: the non-append render fallback deliberately fails closed.
        if (scene?.identity != identity || demand?.contentIdentity != identity) return true
        if (demand?.mutationKind?.isRemovalRepair == true &&
            preparedPresentationGeneration != coordinator.presentationGeneration()) return true
        val viewport = HistoryRect.from(state.viewportRect)
        if (viewport == preparedViewport) return false
        // Vector candidates are viewport-scoped. Refresh them before an edit/cold-vector draw,
        // rather than querying or scanning page ink during render when the posted plan lags input.
        if (coordinator.mutationTransitionKind().isBoundedTransition) return true
        return HistoryTilePlanner.visiblePages(checkNotNull(scene), viewport).any { page ->
            val base = demand?.requiredRequests?.firstOrNull {
                it.key is HistoryBaseKey && it.page.identity == page.identity
            }?.key as? HistoryBaseKey
            (base == null || coordinator.getBase(base) == null) && coordinator.getContinuityBase(page.identity) == null
        }
    }

    override fun prepare(state: InkHistoryRenderState) {
        prepareDemand(state)?.invoke()
    }

    override fun prepareDemand(state: InkHistoryRenderState): (() -> Unit)? {
        if (closed) return null
        val costStarted = if (costProbe != null) System.nanoTime() else 0L
        val complete = try { prepareFrameDemand(state) } catch (error: Throwable) {
            costProbe?.prepared(System.nanoTime() - costStarted, state.contentRevision)
            throw error
        }
        val demandCost = if (costProbe != null) System.nanoTime() - costStarted else 0L
        if (complete == null) {
            costProbe?.prepared(demandCost, state.contentRevision)
            return null
        }
        return {
            val tailStarted = if (costProbe != null) System.nanoTime() else 0L
            try { if (!closed) complete() } finally {
                costProbe?.prepared(demandCost + System.nanoTime() - tailStarted, state.contentRevision)
            }
        }
    }

    private fun prepareFrameDemand(state: InkHistoryRenderState): (() -> Unit)? {
        readyCallback = state.onHistoryTileCached
        val viewport = state.viewportRect?.let(HistoryRect::from)
        val identity = HistorySceneSnapshotFactory.identityFor(state)
        if (viewport == null || identity == null) {
            preparedVectors = emptyMap()
            confirmationPlans.clear()
            demand = null
            preparedViewport = null
            preparedStableScale = null
            coordinator.clearDemand()
            return null
        }
        val currentScene = scene
        if (mutationSourceScene != null && !coordinator.mutationTransitionKind().isBoundedTransition) {
            clearMutationSource()
        }
        val captured = if (currentScene?.identity == identity) {
            currentScene.copy(
                sceneGeneration = state.sceneGeneration,
                invertYAxis = state.viewportTransform.invertYAxis,
            )
        } else {
            HistorySceneSnapshotFactory.capture(state, previous = currentScene)
        } ?: run {
            // A content write can win the small gap between state publication and snapshot lock
            // acquisition. Keep the last committed presentation available until the matching
            // state arrives; render() can bridge an append-safe handoff from that scene.
            if (currentScene == null) {
                demand = null
                preparedViewport = null
                preparedStableScale = null
                coordinator.clearDemand()
            }
            return null
        }
        scene = captured
        var stepMutationKind = mutationKind(currentScene, captured, state.historyInvalidationScope)
        val reusablePages = if (currentScene != null && currentScene.identity != captured.identity &&
            state.historyInvalidationScope == HistoryInvalidationScope.PageMaterialization &&
            stepMutationKind == HistoryMutationKind.DESTRUCTIVE
        ) {
            verifiedUnchangedPages(currentScene, captured)
        } else emptyMap()
        val stepMutationAnalysis = when (stepMutationKind) {
            HistoryMutationKind.APPEND -> captured.mutationFromPrevious?.let(::analyzeAppendMutation)
            HistoryMutationKind.REMOVE -> captured.mutationFromPrevious?.let(::analyzeRemovalMutation)
            HistoryMutationKind.MIXED -> captured.mutationFromPrevious?.let(::analyzeMixedMutation)
            else -> null
        }
        when (stepMutationKind) {
            HistoryMutationKind.APPEND,
            HistoryMutationKind.REMOVE,
            HistoryMutationKind.MIXED,
            -> if (mutationSourceScene == null) {
                if (currentScene != null && stepMutationAnalysis != null) {
                    mutationSourceScene = currentScene
                    sourceMutationKind = stepMutationKind
                    sourceMutationAnalysis = stepMutationAnalysis
                } else {
                    clearMutationSource()
                    stepMutationKind = HistoryMutationKind.DESTRUCTIVE
                }
            } else if (stepMutationAnalysis != null) {
                if (sourceMutationKind != stepMutationKind) sourceMutationKind = HistoryMutationKind.MIXED
                sourceMutationAnalysis = sourceMutationAnalysis?.merge(stepMutationAnalysis)
                    ?: stepMutationAnalysis
                if (sourceMutationKind != HistoryMutationKind.APPEND) {
                    sourceMutationAnalysis = sourceMutationAnalysis?.copy(appendStrokeIds = emptySet())
                }
            } else {
                clearMutationSource()
                stepMutationKind = HistoryMutationKind.DESTRUCTIVE
            }
            HistoryMutationKind.DESTRUCTIVE -> clearMutationSource()
            HistoryMutationKind.NONE -> Unit
        }
        val mutationAnalysis = sourceMutationAnalysis
        if (mutationSourceScene != null && mutationAnalysis == null) clearMutationSource()
        val mutationKind = if (mutationAnalysis != null) sourceMutationKind else stepMutationKind
        if (mutationKind.isBoundedTransition && currentScene != null) provenMutationIdentities += currentScene.identity

        val motionState = HistoryMotionPolicy.stateFor(state.viewportInteraction, state.deferCacheMisses)
        val motionPlan = HistoryMotionPolicy.planFor(motionState, state.historySmallPan, state.highRequiredWhileMoving)
        // An explicit shared raster target (canvas path) is never frozen by the old stable bucket;
        // hold-stable only applies to standalone use without one (canvas-joint-phase3.md).
        val requestedHighBucket = stableScaleBucket.select(
            requiredScale = if (mutationKind.isRemovalRepair) maxOf(state.rasterTargetScale ?: state.stableRenderScale, state.viewportTransform.safeScale)
                else state.rasterTargetScale ?: state.stableRenderScale,
            holdStable = state.rasterTargetScale == null && motionPlan.holdStableHighBucket && !mutationKind.isRemovalRepair,
        )
        val completionStamp = HistoryCompletionStamp(
            anchorGeneration = state.historyCoverageAnchorGeneration,
            sceneGeneration = state.sceneGeneration,
            contentRevision = state.contentRevision,
            noteId = state.noteId,
            branchId = state.activeBranchId,
            reuseContextSignature = state.historyCoverageReuseContextSignature,
        )
        val revision = demandRevision.incrementAndGet()
        val lookaheadBand = HistoryMotionPolicy.lookaheadBand(viewport, motionState, state.historySmallPan,
            state.highRequiredWhileMoving, state.prefetchEnvironment.allowsSpeculativeWork, state.scrollDirection)
        // Lower buckets must not end a clear removal repair by replacing it with blurry pixels.
        val candidateBuckets = if (mutationKind.isRemovalRepair) listOf(requestedHighBucket)
            else feasibleBucketCandidates(requestedHighBucket)
        val planned = candidateBuckets.asSequence().map { highBucket ->
            HistoryTilePlanner.plan(
                scene = captured,
                viewport = viewport,
                targetHighBucket = highBucket,
                includeVisibleHigh = motionPlan.enqueueVisibleHigh,
                guardPolicy = if (motionPlan.includeHighGuard && state.prefetchEnvironment.allowsSpeculativeWork) {
                    HistoryHighGuardPolicy.ONE_RING
                } else {
                    HistoryHighGuardPolicy.NONE
                },
                includeAdjacentBase = motionPlan.includeAdjacentBase && state.prefetchEnvironment.allowsSpeculativeWork,
                completionStamp = completionStamp,
                demandRevision = revision,
                mutationKind = mutationKind,
                mutationDirtyBoundsByPageId = mutationAnalysis?.dirtyBoundsByPageId.orEmpty(),
                appendStrokeIds = mutationAnalysis?.appendStrokeIds.orEmpty(),
                lookaheadBand = lookaheadBand,
            )
        }.firstOrNull { candidate ->
            val visibleBytes = candidate.visibleHigh.sumOf(HistoryRasterRequest::estimatedBytes)
            val dirtyBytes = candidate.visibleHigh.asSequence()
                 .filter { it.key in candidate.mutationDirtyVisibleHighKeys }
                 .maxOfOrNull(HistoryRasterRequest::estimatedBytes) ?: 0L
            visibleBytes <= coordinator.highCacheBudgetBytes() &&
                (!mutationKind.isBoundedTransition || dirtyBytes <= coordinator.transitionHeadroomBytes())
        } ?: HistoryTilePlanner.plan(
            scene = captured,
            viewport = viewport,
            targetHighBucket = candidateBuckets.last(),
            includeVisibleHigh = motionPlan.enqueueVisibleHigh,
            guardPolicy = HistoryHighGuardPolicy.NONE,
            includeAdjacentBase = motionPlan.includeAdjacentBase && state.prefetchEnvironment.allowsSpeculativeWork,
            completionStamp = completionStamp,
            demandRevision = revision,
            mutationKind = mutationKind,
            mutationDirtyBoundsByPageId = mutationAnalysis?.dirtyBoundsByPageId.orEmpty(),
            appendStrokeIds = mutationAnalysis?.appendStrokeIds.orEmpty(),
        )
        val reusable = if (reuseResidentHighWhileZooming &&
            motionState == HistoryMotionState.ZOOM_UNSETTLED && state.highRequiredWhileMoving &&
            coordinator.mutationTransitionKind() == HistoryMutationKind.NONE) {
            HistoryTilePlanner.reuseResidentHigh(planned, viewport, state.viewportTransform.safeScale,
                coordinator.highCacheBudgetBytes(),
                isResident = { coordinator.getHigh(it) != null },
                residentIntersecting = { page, region -> coordinator.highCoverage(page, region).map { it.key } })
        } else planned
        demand = coordinator.publishDemand(reusable.copy(
            minimumRepairScale = if (mutationKind.isRemovalRepair) state.viewportTransform.safeScale else 0f,
        ), reusablePages)
        coordinator.measurementPublicationStage("history-demand-returned")
        return {
            // Read before the presentation: a concurrent admission must leave the plan stale,
            // not stamp old coverage with a newer generation and suppress its next refresh.
            preparedPresentationGeneration = coordinator.presentationGeneration()
            val selected = coordinator.highPresentation()
            provenMutationIdentities.retainAll((selected.currentKeys + selected.fallbackKeys)
                .mapTo(hashSetOf()) { it.pageIdentity.content }.apply {
                    mutationSourceScene?.identity?.let(::add)
                })
            updateVectorPlans(captured, viewport, selected, mutationKind, mutationAnalysis)
            coordinator.measurementPublicationStage("history-vectors-built")
            preparedInkTileCount = demand?.visibleHigh?.count { request ->
                request.page.chunkedStrokes().intersectsAny(request.renderDocumentRect)
            } ?: 0
            preparedViewport = viewport
            preparedStableScale = state.stableRenderScale
            if (!coordinator.mutationTransitionKind().isBoundedTransition) clearMutationSource()
            state.onHistoryInvalidationConsumed?.invoke(state.contentRevision)
            coordinator.measurementPublicationStage("history-prepared")
        }
    }

    private fun updateVectorPlans(captured: HistoryInkSceneSnapshot, viewport: HistoryRect,
                                  selected: HistoryHighPresentation, mutationKind: HistoryMutationKind,
                                  mutationAnalysis: MutationAnalysis?) {
        val started = if (costProbe != null) System.nanoTime() else 0L
        val previous = preparedVectors
        val displayedKeys = coordinator.displayedHighKeys()
        preparedVectors = buildMap {
            // Draws only ever look up plans for pages visible in this viewport (Phase 8B handoff
            // from #137/#138): planning every page made each edit and each transition-time viewport
            // change scale with document length instead of the screen.
            val sourcePages = if (mutationKind == HistoryMutationKind.APPEND) {
                mutationSourceScene?.let { HistoryTilePlanner.visiblePages(it, viewport) }.orEmpty()
            } else emptyList()
            (HistoryTilePlanner.visiblePages(captured, viewport) + sourcePages).forEach { page ->
                val dirty = if (mutationKind.isRemovalRepair) mutationAnalysis?.dirtyBoundsByPageId?.get(page.identity.pageId)
                    .orEmpty() else emptyList()
                val appendIds = if (page.identity.content == captured.identity) mutationAnalysis?.appendStrokeIds.orEmpty()
                    else emptySet()
                val replacements = selected.currentKeysFor(page.identity.pageId)
                    .filter { it in displayedKeys && it.pageIdentity.sameStablePage(page.identity) &&
                        it.coreDocumentRectOrNull()?.intersects(viewport) == true }
                    .mapNotNull(coordinator::getHigh)
                    .filter { it.isDrawable && (!mutationKind.isRemovalRepair ||
                        mutationAnalysis?.dirtyBoundsByPageId?.get(page.identity.pageId).orEmpty()
                            .none(it.coreDocumentRect::intersects) ||
                        it.renderScale + HistoryTileQualityContract.DENSITY_EPSILON >= (demand?.minimumRepairScale ?: 0f)) }
                    .map { it.coreDocumentRect }
                val old = previous[page.identity]
                val plan = old?.takeIf { it.viewport == viewport && it.dirtyRects == dirty &&
                    it.excludedRepairRects == replacements && it.appendIds == appendIds }
                    ?: HistoryVectorDrawPlan(page.identity, viewport, dirty, replacements, appendIds, page).also {
                        pendingPlanRebuildCount++
                    }
                put(page.identity, plan)
            }
        }
        // Confirmation records are scoped to this region plan, not every tile that once appeared
        // in the viewport. A replaced region (new dirty or append set) must shed both its candidates and its old
        // records. A viewport-only change keeps them: confirmation plans span the bitmap core, not the viewport, and
        // confirmationPlan() still checks snapshot, page, exclusions and inclusions before reusing one. Comparing the
        // vector plans themselves cleared on every pan frame, since a new viewport builds new plan instances
        // (PR-9B review).
        val regionReplaced = preparedVectors.any { (identity, plan) ->
            val old = previous[identity]
            old != null && old !== plan && (old.dirtyRects != plan.dirtyRects || old.appendIds != plan.appendIds)
        }
        if (regionReplaced) confirmationPlans.clear()
        else confirmationPlans.entries.removeIf { (_, plan) -> plan.pageIdentity !in preparedVectors }
        prepareConfirmationPlans(captured, viewport, selected)
        costProbe?.planned(System.nanoTime() - started)
    }

    private fun prepareConfirmationPlans(captured: HistoryInkSceneSnapshot, viewport: HistoryRect,
                                         presentation: HistoryHighPresentation) {
        HistoryTilePlanner.visiblePages(captured, viewport).forEach { page ->
            val dirty = if (presentation.mutationKind.isRemovalRepair)
                demand?.mutationDirtyBoundsByPageId?.get(page.identity.pageId).orEmpty() else emptyList()
            val current = (presentation.currentKeysFor(page.identity.pageId) +
                if (presentation.mutationKind == HistoryMutationKind.NONE) coordinator.highCoverage(page.identity, viewport).map { it.key }
                else emptyList()).distinct()
                .filter { it.pageIdentity.sameStablePage(page.identity) &&
                    it.coreDocumentRectOrNull()?.intersects(viewport) == true }
                .mapNotNull(coordinator::getHigh).filter { it.isDrawable &&
                    (dirty.none(it.coreDocumentRect::intersects) ||
                        it.renderScale + HistoryTileQualityContract.DENSITY_EPSILON >= (demand?.minimumRepairScale ?: 0f)) }
            // Empty current tiles own their pixels in the draw selection (see highDraws) but never draw, so they stay
            // out of currentRects / allRects: the BASE exclusions follow the actual draws only.
            val emptyCurrent = presentation.currentKeysFor(page.identity.pageId)
                .filter { it.pageIdentity.sameStablePage(page.identity) &&
                    it.coreDocumentRectOrNull()?.intersects(viewport) == true }
                .mapNotNull(coordinator::getHigh).filter { it.isCurrentEmpty(page.identity) &&
                    (dirty.none(it.coreDocumentRect::intersects) ||
                        it.renderScale + HistoryTileQualityContract.DENSITY_EPSILON >= (demand?.minimumRepairScale ?: 0f)) }
            val fallback = presentation.fallbackKeysFor(page.identity.pageId)
                .filter { it.pageIdentity.sameStablePage(page.identity) &&
                    it.coreDocumentRectOrNull()?.intersects(viewport) == true }
                .mapNotNull(coordinator::getHigh).filter { it.isDrawable }.sortedByDescending { it.renderScale }
            val currentRects = current.map { it.coreDocumentRect }
            val allRects = currentRects + fallback.map { it.coreDocumentRect }
            val base = (demand?.visibleBaseByPageId?.get(page.identity.pageId)?.key as? HistoryBaseKey)
                ?.let(coordinator::getBase)
            val continuity = coordinator.getContinuityBase(page.identity)
            for (snapshot in listOfNotNull(base, continuity).distinct()) {
                if (snapshot.isDrawable) confirmationPlan(snapshot, page, allRects + dirty, null)
            }
            if (base?.isDrawable == true && dirty.isNotEmpty() &&
                base.renderScale + HistoryTileQualityContract.DENSITY_EPSILON >= (demand?.minimumRepairScale ?: 0f)) {
                confirmationPlan(base, page, currentRects, dirty)
            }
            // The viewport being prepared, not the previous one (preparedViewport is assigned after this runs).
            highDraws(current + emptyCurrent, fallback, dirty, page.identity, viewport, targetScale = demand?.takeIf {
                presentation.mutationKind == HistoryMutationKind.NONE && it.mutationKind == HistoryMutationKind.NONE
            }?.targetHighBucket?.rasterScale).forEach { draw ->
                confirmationPlan(draw.snapshot, page, draw.excluded, null)
            }
        }
    }

    override fun render(
        canvas: Canvas,
        state: InkHistoryRenderState,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
    ) {
        if (closed) return
        costProbe?.begin(state.contentRevision, coordinator.presentationGeneration(), canvas.isHardwareAccelerated)
        try {
            prepareDrawMeasurement(state)
            renderFrame(canvas, state, strokeDrawer)
        } finally {
            activeQualityCollector = null
            activeDrawViewport = null
            costProbe?.end()
        }
    }

    private fun prepareDrawMeasurement(state: InkHistoryRenderState) {
        costProbe?.planRebuildCount = pendingPlanRebuildCount
        pendingPlanRebuildCount = 0
        activeDrawViewport = state.viewportRect?.let(HistoryRect::from)
        activeQualityCollector = state.qualityCollector
        state.qualityCollector?.let { collector -> com.lavacrafter.notes.performance.MeasurementTrace.section("p9b:m-capacity") {
            val started = android.os.SystemClock.elapsedRealtimeNanos()
            val snapshot = coordinator.snapshot()
            val layout = state.pageLayout
            val pages = layout?.visiblePageSpecs(state.viewportRect ?: RectF()).orEmpty()
                .map { layout!!.pageRect(it).toQualityRect() }
            collector.capacity = mapOf(
                "localCacheCapBytes" to snapshot.highCacheBudgetBytes,
                "residentBytes" to snapshot.baseCacheBytes + snapshot.highCacheBytes,
            "displayProtectedBytes" to coordinator.displayProtectedBytes(), "displayProtectionSupported" to true,
                "localProtectedBytes" to snapshot.committedHighBytes,
                "processCapBytes" to snapshot.allocatorCapBytes, "allocatorGrantedBytes" to snapshot.allocatorGrantedBytes,
                "queuedCount" to snapshot.queuedCount, "rendering" to (snapshot.renderingKey != null),
                "admissionFailureCount" to snapshot.admissionFailureCount,
                "failureReason" to snapshot.degradedState?.reason?.name,
                "plannedVisibleTargetTileCount" to (demand?.visibleHigh?.size ?: 0),
                "plannedTargetBytes" to (demand?.visibleHigh?.sumOf(HistoryRasterRequest::estimatedBytes) ?: 0L),
                "plannedRasterScale" to demand?.targetHighBucket?.rasterScale,
                "targetScale" to collector.liveScale,
            ) + coordinator.measurementMemory() + com.lavacrafter.notes.performance.visibleRasterCapacity(
                pages, collector.viewport, maxOf(collector.liveScale, demand?.targetHighBucket?.rasterScale?.toDouble() ?: collector.liveScale),
                padding = HistoryTilePlanner.HIGH_RENDER_PADDING_PX)
            collector.addMeasurementCost(android.os.SystemClock.elapsedRealtimeNanos() - started)
        } }
    }

    private fun renderFrame(canvas: Canvas, state: InkHistoryRenderState,
                            strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?) {
        val viewport = state.viewportRect?.let(HistoryRect::from) ?: return
        val stateIdentity = HistorySceneSnapshotFactory.identityFor(state) ?: return
        val preparedScene = scene ?: return
        val currentScene = preparedScene.takeIf { it.identity == stateIdentity } ?: run {
            drawRetainedAppendFallback(canvas, state, preparedScene, viewport, strokeDrawer)
            return
        }
        val currentDemand = demand?.takeIf { it.contentIdentity == currentScene.identity } ?: run {
            drawCurrentVectorFallback(canvas, state, currentScene, viewport, strokeDrawer)
            return
        }
        val visiblePages = HistoryTilePlanner.visiblePages(currentScene, viewport)
        activeQualityCollector?.requiredLazy { measuredRequired(currentScene, visiblePages) }
        val presentation = coordinator.highPresentation()
        val committedKeys = presentation.currentKeys
        val fallbackKeys = presentation.fallbackKeys
        val viewportAheadOfPlan = viewport != preparedViewport
        // A stale viewport may already have a resident guard or previously visible HIGH tile.
        // Enumerate only the actual visible fixed-grid keys, never scan the cache or raster here.
        val actualVisibleKeys: Set<HistoryHighKey>? = if (viewportAheadOfPlan) {
            val keys = linkedSetOf<HistoryHighKey>()
            var overflow = false
            for (page in visiblePages) {
                val pageKeys = HistoryTilePlanner.visibleHighKeys(
                    page, viewport, currentDemand.targetHighBucket, MAX_DRAW_LOOKUP_KEYS - keys.size,
                )
                if (pageKeys == null) {
                    overflow = true
                    break
                }
                keys += pageKeys
            }
            keys.takeUnless { overflow }
        } else null
        val allowUnplannedHigh = viewportAheadOfPlan && actualVisibleKeys != null &&
            presentation.mutationKind == HistoryMutationKind.NONE &&
            currentDemand.mutationKind == HistoryMutationKind.NONE &&
            // Input defers *new raster work*, not safe draws from resident tiles. A realtime
            // stroke can start while the viewport has moved ahead of its event-driven plan.
            state.viewportInteraction != HistoryViewportInteraction.Zoom &&
            !state.viewportScaleUnsettled && !state.pdfZoomingOutActive &&
            state.stableRenderScale == preparedStableScale
        val renderedStrokeIds = linkedSetOf<Int>()
        val drawnSources = if (BuildConfig.DEBUG && HistoryRenderDebugDiagnostics.isTracing(state.noteId)) {
            linkedMapOf<HistoryHighKey, String>()
        } else null
        val baseSources = if (drawnSources != null) linkedMapOf<Long, String>() else null
        val drawnAheadOfPlanKeys = if (viewportAheadOfPlan) linkedSetOf<HistoryHighKey>() else null
        var drawnHighCount = 0
        var baseFallbackCount = 0
        var continuityBaseCount = 0
        var minimumVisibleEffectiveDensity: Float? = null
        var belowVisibleDensityFloorCount = 0
        var measuredHighCoverageComplete = visiblePages.isNotEmpty()

        coordinator.acquireDrawPass().use {
            val rootSave = canvas.save()
            try {
                canvas.concat(state.viewportTransform.documentToScreenMatrix())
                canvas.clipRect(viewport.toRectF())
                visiblePages.forEach { page ->
                    val plannedHighSnapshots = presentation.currentKeysFor(page.identity.pageId).asSequence()
                        .filter { key ->
                            key.pageIdentity.sameStablePage(page.identity) &&
                                key.coreDocumentRectOrNull()?.intersects(viewport) == true
                        }
                        .mapNotNull(coordinator::getHigh)
                        .filter { snapshot ->
                            !presentation.mutationKind.isRemovalRepair ||
                                currentDemand.mutationDirtyBoundsByPageId[page.identity.pageId].orEmpty()
                                    .none(snapshot.coreDocumentRect::intersects) ||
                                snapshot.renderScale + HistoryTileQualityContract.DENSITY_EPSILON >= state.viewportTransform.safeScale
                        }
                        .toList()
                    val unplannedHighSnapshots = if (allowUnplannedHigh) {
                        actualVisibleKeys.orEmpty().asSequence()
                            .filter { it.pageIdentity == page.identity && it !in committedKeys }
                            .mapNotNull(coordinator::getHigh)
                            .filter { it.isDrawable }
                            .toList()
                    } else emptyList()
                    val residentCoverage = if (presentation.mutationKind == HistoryMutationKind.NONE &&
                        currentDemand.mutationKind == HistoryMutationKind.NONE) coordinator.highCoverage(page.identity, viewport)
                        .filter { it.isDrawable } else emptyList()
                    val highSnapshots = (plannedHighSnapshots + unplannedHighSnapshots + residentCoverage)
                        .distinctBy { it.key }.filter { measuredContentValid(it.key.pageIdentity) }
                    val fallbackSnapshots = presentation.fallbackKeysFor(page.identity.pageId).asSequence()
                        .filter { key ->
                            key.pageIdentity.sameStablePage(page.identity) &&
                                key.coreDocumentRectOrNull()?.intersects(viewport) == true
                        }
                        .mapNotNull(coordinator::getHigh)
                        .filter { it.isDrawable }
                        .filter { measuredContentValid(it.key.pageIdentity) }
                        .sortedByDescending { it.renderScale }
                        .toList()
                     val dirtyForSelection = currentDemand.mutationDirtyBoundsByPageId[page.identity.pageId].orEmpty()
                     val sourceExclusions = when {
                         presentation.mutationKind.isRemovalRepair -> dirtyForSelection
                         presentation.mutationKind == HistoryMutationKind.APPEND -> dirtyForSelection.flatMap { dirty ->
                             highSnapshots.filter { it.isDrawable && it.renderScale + 1e-6f >= state.viewportTransform.safeScale }
                                 .mapNotNull { it.coreDocumentRect.intersection(dirty) }
                         }
                         else -> emptyList()
                     }
                     val selectedDraws = highDraws(highSnapshots, fallbackSnapshots, sourceExclusions,
                         page.identity, viewport, targetScale = currentDemand.targetHighBucket.rasterScale.takeIf {
                             presentation.mutationKind == HistoryMutationKind.NONE &&
                                 currentDemand.mutationKind == HistoryMutationKind.NONE })
                     val currentHighCoreRects = selectedDraws.filter { it.snapshot.key.pageIdentity == page.identity }
                         .map { it.snapshot.coreDocumentRect }
                    val highCoreRects = currentHighCoreRects + fallbackSnapshots.map { it.coreDocumentRect }
                    val baseRequest = currentDemand.visibleBaseByPageId[page.identity.pageId]
                        ?.takeIf { it.key.pageIdentity == page.identity }
                    val currentBaseSnapshot = (baseRequest?.key as? HistoryBaseKey)?.let(coordinator::getBase)
                    val continuityBaseSnapshot = coordinator.getContinuityBase(page.identity)
                     val mutationDirtyRects = currentDemand.mutationDirtyBoundsByPageId[page.identity.pageId].orEmpty()
                     val token = coordinator.protectPresentation(currentDemand.revision, page.identity, viewport,
                         selectedDraws.mapTo(linkedSetOf<HistoryRasterKey>()) { it.snapshot.key }.apply {
                             currentBaseSnapshot?.let { add(it.key) }
                             continuityBaseSnapshot?.let { add(it.key) }
                         })
                     successfulPresentationDraws = mutableListOf()
                    var displayedBaseSnapshot: HistoryBitmapSnapshot<HistoryBaseKey>? = null
                    var needsRemovalVectorFallback = false
                    when (presentation.mutationKind) {
                        HistoryMutationKind.REMOVE, HistoryMutationKind.MIXED -> {
                            if (continuityBaseSnapshot != null) {
                                continuityBaseCount += 1
                                displayedBaseSnapshot = continuityBaseSnapshot
                                drawBase(
                                    canvas,
                                    continuityBaseSnapshot,
                                    excludedRects = highCoreRects + mutationDirtyRects,
                                    page = page, confirmed = renderedStrokeIds,
                                )
                            } else if (currentBaseSnapshot != null) {
                                displayedBaseSnapshot = currentBaseSnapshot
                                drawBase(
                                    canvas,
                                    currentBaseSnapshot,
                                    excludedRects = highCoreRects + mutationDirtyRects,
                                    page = page, confirmed = renderedStrokeIds,
                                )
                            } else {
                                baseFallbackCount += 1
                                drawVectorFallback(
                                    canvas,
                                    state,
                                    page,
                                    highCoreRects + mutationDirtyRects,
                                    strokeDrawer,
                                    renderedStrokeIds,
                                )
                                needsRemovalVectorFallback = mutationDirtyRects.isNotEmpty()
                            }
                            if (currentBaseSnapshot?.isDrawable == true && mutationDirtyRects.isNotEmpty() &&
                                currentBaseSnapshot.renderScale + HistoryTileQualityContract.DENSITY_EPSILON >=
                                state.viewportTransform.safeScale) {
                                displayedBaseSnapshot = currentBaseSnapshot
                                drawBase(
                                    canvas,
                                    currentBaseSnapshot,
                                    excludedRects = currentHighCoreRects,
                                    includedClipRects = mutationDirtyRects,
                                    page = page, confirmed = renderedStrokeIds,
                                )
                            } else needsRemovalVectorFallback = mutationDirtyRects.isNotEmpty()
                        }

                        else -> {
                            val baseSnapshot = if (presentation.mutationKind == HistoryMutationKind.APPEND) {
                                continuityBaseSnapshot
                            } else {
                                currentBaseSnapshot ?: continuityBaseSnapshot
                            }
                            if (baseSnapshot == null) {
                                baseFallbackCount += 1
                                if (presentation.mutationKind != HistoryMutationKind.APPEND) {
                                    drawVectorFallback(canvas, state, page, highCoreRects, strokeDrawer, renderedStrokeIds)
                                } else {
                                    mutationSourceScene?.pagesById?.get(page.identity.pageId)?.let { sourcePage ->
                                        drawVectorFallback(
                                            canvas,
                                            state,
                                            sourcePage,
                                            highCoreRects,
                                            strokeDrawer,
                                            renderedStrokeIds,
                                        )
                                    }
                                }
                            } else {
                                if (baseSnapshot === continuityBaseSnapshot) continuityBaseCount += 1
                                displayedBaseSnapshot = baseSnapshot
                                drawBase(canvas, baseSnapshot, excludedRects = highCoreRects,
                                    page = page, confirmed = renderedStrokeIds)
                            }
                        }
                    }
                    val pageDemandHigh = if (viewportAheadOfPlan) {
                        actualVisibleKeys?.filterTo(linkedSetOf()) { it.pageIdentity == page.identity }.orEmpty()
                    } else currentDemand.visiblePresentationHighKeysByPageId[page.identity.pageId].orEmpty()
                    baseSources?.set(page.identity.pageId, if (displayedBaseSnapshot == null) "VECTOR" else "BASE")
                    val baseContributesVisiblePixels = (viewportAheadOfPlan && actualVisibleKeys == null) ||
                        pageDemandHigh.isEmpty() || !pageDemandHigh.all { key ->
                            key in committedKeys || (allowUnplannedHigh && highSnapshots.any { it.key == key && it.isDrawable })
                        }
                    if (baseContributesVisiblePixels && displayedBaseSnapshot != null) {
                        val density = displayedBaseSnapshot.renderScale / state.viewportTransform.safeScale
                        minimumVisibleEffectiveDensity = minOf(minimumVisibleEffectiveDensity ?: density, density)
                        if (density + HistoryTileQualityContract.DENSITY_EPSILON <
                            HistoryTileQualityContract.MIN_VISIBLE_EFFECTIVE_DENSITY
                        ) belowVisibleDensityFloorCount += 1
                    }
                     val measuredDenseRects = if (activeQualityCollector != null) mutableListOf<QualityRect>() else null
                    selectedDraws.forEach { draw ->
                        val snapshot = draw.snapshot
                        if (drawHigh(canvas, snapshot, draw.excluded, page = page, confirmed = renderedStrokeIds)) {
                            if (measuredDenseRects != null && snapshot.renderScale + 1e-6 >= state.viewportTransform.safeScale) {
                                var pieces = listOf(snapshot.coreDocumentRect.toRectF().toQualityRect())
                                val rasterExclusions = draw.excluded + if (snapshot.key.pageIdentity != page.identity &&
                                    presentation.mutationKind == HistoryMutationKind.APPEND) mutationDirtyRects else emptyList()
                                rasterExclusions.forEach { excluded ->
                                    pieces = pieces.flatMap { it.subtract(excluded.toRectF().toQualityRect()) }
                                }
                                measuredDenseRects += pieces
                            }
                            drawnHighCount += 1
                            drawnAheadOfPlanKeys?.add(snapshot.key)
                            drawnSources?.set(snapshot.key, if (snapshot in fallbackSnapshots) "FALLBACK_HIGH"
                                else if (snapshot in unplannedHighSnapshots) "CACHE_HIGH" else "CURRENT_HIGH")
                            val density = snapshot.renderScale / state.viewportTransform.safeScale
                            minimumVisibleEffectiveDensity = minOf(minimumVisibleEffectiveDensity ?: density, density)
                            if (density + HistoryTileQualityContract.DENSITY_EPSILON <
                                HistoryTileQualityContract.MIN_VISIBLE_EFFECTIVE_DENSITY
                            ) belowVisibleDensityFloorCount += 1
                        }
                    }
                    // Every draw of this page proves replacement together (P7-D3); acknowledging
                    // inside the loop cleared the record after the first tile.
                    coordinator.acknowledgePresentationRegions(token, successfulPresentationDraws.orEmpty())
                    successfulPresentationDraws = null
                    if (measuredDenseRects != null) {
                        val region = page.identity.documentRect.intersection(viewport)
                        measuredHighCoverageComplete = measuredHighCoverageComplete && region != null &&
                            com.lavacrafter.notes.ink.rasterRegionsCover(region.toRectF().toQualityRect(), measuredDenseRects)
                    }
                    if (presentation.mutationKind == HistoryMutationKind.APPEND) {
                        drawAppendVectorTail(
                            canvas = canvas,
                            state = state,
                            page = page,
                            appendStrokeIds = currentDemand.appendStrokeIds,
                            excludedCoreRects = currentHighCoreRects,
                            strokeDrawer = strokeDrawer,
                            renderedStrokeIds = renderedStrokeIds,
                        )
                    } else if (presentation.mutationKind.isRemovalRepair && needsRemovalVectorFallback) {
                        drawMutationVectorFallback(
                            canvas = canvas,
                            state = state,
                            page = page,
                            dirtyRects = mutationDirtyRects,
                            excludedCoreRects = currentHighCoreRects,
                            strokeDrawer = strokeDrawer,
                            renderedStrokeIds = renderedStrokeIds,
                        )
                    }
                }
                if (drawnSources != null && baseSources != null) {
                    HistoryRenderDebugDiagnostics.recordFrame(
                        state = state,
                        plannedViewport = preparedViewport,
                        demandRevision = currentDemand.revision,
                        presentation = presentation,
                        visibleKeys = if (viewportAheadOfPlan) actualVisibleKeys.orEmpty() else currentDemand.visiblePresentationHighKeys,
                        drawnSources = drawnSources,
                        baseSources = baseSources,
                        getHigh = coordinator::getHigh,
                    )
                }
             } finally {
                 successfulPresentationDraws = null
                canvas.restoreToCount(rootSave)
            }
        }
        state.confirmRenderedStrokes(renderedStrokeIds)

        val diagnosticStarted = if (costProbe != null) System.nanoTime() else 0L
        // Frame coverage is a presentation question. FAST_MOVE may have no raster requests while
        // every visible HIGH tile is already in the cache.
        val visibleHighKeys = if (viewportAheadOfPlan) actualVisibleKeys.orEmpty() else currentDemand.visiblePresentationHighKeys
        val uncommittedTargetKeys = if (activeQualityCollector != null) ArrayList<HistoryHighKey>() else null
        val committedCurrentCount = visibleHighKeys.count { key ->
            (if (viewportAheadOfPlan) key in drawnAheadOfPlanKeys.orEmpty() ||
                (key in committedKeys && coordinator.getHigh(key)?.let { it.bitmap == null } == true)
            else key in committedKeys && coordinator.getHigh(key) != null)
                .also { committed -> if (!committed) uncommittedTargetKeys?.add(key) }
        }
        val coordinatorSnapshot = coordinator.snapshot()
        val exactMissCount = if (viewportAheadOfPlan && actualVisibleKeys == null) 1 else
            (visibleHighKeys.size - committedCurrentCount).coerceAtLeast(0)
        activeQualityCollector?.let { collector ->
            collector.allHighTilesComplete = measuredHighCoverageComplete
            // Attribution for a frame short of HIGH (Phase 7 §17.51); a superset of its holes, since
            // finer or fallback tiles may still cover an uncommitted target.
            if (!measuredHighCoverageComplete) {
                val keys = uncommittedTargetKeys.orEmpty()
                val aheadUnknown = viewportAheadOfPlan && actualVisibleKeys == null
                collector.missingTargets(
                    com.lavacrafter.notes.performance.MeasurementTrace.section("p9b:m-missing-targets") { coordinator.measurementKeyStates(keys) } +
                        if (aheadUnknown) listOf(mapOf("state" to "viewport-ahead-of-plan-keys-unknown")) else emptyList(),
                    keys.size + if (aheadUnknown) 1 else 0,
                )
            }
        }
        val visibleInkTileCount = if (!viewportAheadOfPlan && currentDemand.visibleHigh.isNotEmpty()) {
            preparedInkTileCount
        } else {
            // During FAST_MOVE only already-presented tiles have known ink contents. Never scan
            // the whole scene per frame merely to label unrequested raster work.
            visibleHighKeys.count { key -> coordinator.getHigh(key)?.renderedStrokeIds?.isNotEmpty() == true }
        }
        val visibleEmptyTileCount = visibleHighKeys.count { key ->
            (key in committedKeys || allowUnplannedHigh) && coordinator.getHigh(key)?.bitmap == null
        }
        val frameDiagnostics = HistoryTileFrameDiagnostics(
                frameId = state.historyFrameId,
                visibleTileCount = visibleHighKeys.size + if (viewportAheadOfPlan && actualVisibleKeys == null) 1 else 0,
                visibleTileRange = visibleHighKeys.boundsLabel(),
                // Draw-only BASE/HIGH never performs a synchronous current-frame raster.
                renderedCurrentCount = 0,
                exactHitCount = committedCurrentCount,
                cacheMissSkipCount = exactMissCount,
                staleResultCount = coordinatorSnapshot.staleCompletionCount.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                skippedTileCount = coordinatorSnapshot.budgetBlockedVisibleHighCount,
                staleTileCount = coordinatorSnapshot.failedRequestCount,
                interacting = state.isInteracting,
                scaleUnsettled = state.viewportScaleUnsettled,
                zoomOut = state.pdfZoomingOutActive,
                viewportRect = RectF(state.viewportRect),
                fallback075Count = baseFallbackCount,
                visiblePageIds = visiblePages.mapTo(linkedSetOf()) { it.identity.pageId },
                visibleInkTileCount = visibleInkTileCount,
                visibleEmptyTileCount = visibleEmptyTileCount,
                nonExactTileCount = exactMissCount,
                // A missing BASE is synchronously covered by the current immutable vector scene.
                visibleUncoveredTileCount = 0,
                visibleFallbackTileCount = baseFallbackCount,
                visibleExactMissTileCount = exactMissCount,
                protectedVisibleTileCount = committedCurrentCount,
                presentationMode = if (drawnHighCount > 0) "BASE+HIGH" else "BASE",
                presentationGeneration = coordinatorSnapshot.presentationGeneration,
                presentationBarrierActive = exactMissCount > 0,
                currentCoverageComplete = visiblePages.all { page ->
                    val request = currentDemand.visibleBaseByPageId[page.identity.pageId]
                        ?.takeIf { it.key.pageIdentity == page.identity }
                    val key = request?.key as? HistoryBaseKey
                    key != null && (coordinator.getBase(key) != null || coordinator.getContinuityBase(page.identity) != null)
                },
                pendingExactComplete = exactMissCount == 0,
                targetRequiredTileCount = visibleHighKeys.size + if (viewportAheadOfPlan && actualVisibleKeys == null) 1 else 0,
                targetExactCandidateCount = committedCurrentCount,
                replacementCommitted = visibleHighKeys.isNotEmpty() && exactMissCount == 0,
                minimumReachableViewportScale = state.minimumReachableViewportScale,
                visibleQualityMissTileCount = coordinatorSnapshot.budgetBlockedVisibleHighCount +
                    belowVisibleDensityFloorCount,
                visibleBelowDensityTileCount = belowVisibleDensityFloorCount,
                minimumVisibleEffectiveDensity = minimumVisibleEffectiveDensity,
                belowVisibleDensityFloorCount = belowVisibleDensityFloorCount,
                continuityBasePageCount = continuityBaseCount,
                protectedVisibleBytesKb = (coordinatorSnapshot.committedHighBytes / 1024L).toInt(),
                cacheOverBudgetKb = ((coordinatorSnapshot.highCacheBytes - coordinatorSnapshot.highCacheBudgetBytes)
                    .coerceAtLeast(0L) / 1024L).toInt(),
                cacheTrimBlockedByProtection = coordinatorSnapshot.budgetBlockedVisibleHighCount > 0,
                nonVisiblePrefetchSuppressedByOverflow = coordinatorSnapshot.budgetBlockedVisibleHighCount > 0,
        )
        if (BuildConfig.DEBUG) {
            HistoryRenderDebugDiagnostics.publish(state, frameDiagnostics, coordinatorSnapshot)
        }
        state.onHistoryTileFrameDiagnostics?.invoke(frameDiagnostics)
        costProbe?.let { it.diagnosticsNanos += System.nanoTime() - diagnosticStarted }
    }

    override fun prefetch(state: InkHistoryRenderState) = Unit
    override fun hasPendingPrefetchWork(): Boolean = coordinator.hasPendingWork()
    override fun cacheRevision(): Long = coordinator.presentationGeneration()

    override fun cancelPrefetch(reason: String) = Unit

    override fun clearDemand() {
        preparedVectors = emptyMap()
        confirmationPlans.clear()
        demand = null
        preparedViewport = null
        preparedStableScale = null
        coordinator.clearDemand()
    }

    override fun clearCache() {
        preparedVectors = emptyMap()
        confirmationPlans.clear()
        scene = null
        clearMutationSource()
        demand = null
        preparedViewport = null
        preparedStableScale = null
        stableScaleBucket.reset()
        coordinator.clear()
    }

    @Suppress("DEPRECATION")
    override fun trimMemory(level: Int) {
        if (level == ComponentCallbacks2.TRIM_MEMORY_COMPLETE ||
            level == ComponentCallbacks2.TRIM_MEMORY_MODERATE ||
            level == ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        ) {
            preparedVectors = emptyMap()
            confirmationPlans.clear()
            scene = null
            clearMutationSource()
            demand = null
            preparedViewport = null
            preparedStableScale = null
            stableScaleBucket.reset()
        }
        coordinator.trimMemory(level)
    }
    override fun residentBitmapBytes(): Long = coordinator.residentBitmapBytes()
    override fun close() {
        if (closed) return
        closed = true
        preparedVectors = emptyMap()
        confirmationPlans.clear()
        // A detached View can remain reachable while Compose/HWUI retires it. Do not
        // keep its immutable Ink scenes or SDK mesh cache alive for that entire interval.
        scene = null
        clearMutationSource()
        demand = null
        preparedViewport = null
        preparedStableScale = null
        successfulPresentationDraws = null
        activeQualityCollector = null
        activeDrawViewport = null
        measuredBoundsByPage.clear()
        vectorRendererCache = null
        constructionTicket?.let { constructionDiagnostic?.rendererClosed(it) }
        constructionTicket = null
        constructionDiagnostic = null
        readyCallback = null
        coordinator.close()
        RenderMemoryCoordinator.unregisterHistoryRenderer(this)
    }

    private fun drawBase(
        canvas: Canvas,
        snapshot: HistoryBitmapSnapshot<HistoryBaseKey>,
        excludedRects: List<HistoryRect>,
        includedClipRects: List<HistoryRect>? = null,
        page: HistoryPageSnapshot,
        confirmed: MutableSet<Int>,
    ) {
        val bitmap = snapshot.bitmap?.takeUnless(Bitmap::isRecycled) ?: return
        val save = canvas.save()
        try {
            canvas.clipRect(snapshot.coreDocumentRect.toRectF())
            if (includedClipRects != null) canvas.clipHistoryRects(includedClipRects, page)
            excludedRects.forEach { canvas.clipOutHistoryRect(it.toRectF()) }
            if (canvas.quickRejectCompat(snapshot.coreDocumentRect.toRectF())) return
             canvas.drawBitmap(bitmap, null, snapshot.renderDocumentRect.toRectF(), bitmapPaint)
             recordPresentationDraw(canvas, snapshot, excludedRects, includedClipRects)
            confirmBitmapIds(canvas, snapshot, page, excludedRects, includedClipRects, confirmed)
            activeQualityCollector?.draw(snapshot.coreDocumentRect.toRectF().toQualityRect(), snapshot.renderScale.toDouble(),
                contentValid = measuredContentValid(snapshot.key.pageIdentity),
                included = includedClipRects?.map { it.toRectF().toQualityRect() },
                excluded = excludedRects.map { it.toRectF().toQualityRect() }, resource = bitmap)
        } finally {
            canvas.restoreToCount(save)
        }
    }

    /**
     * Content bounds of the visible pages for the quality denominator. Called when the frame's quality is
     * finished, after the draw stamp: computing them while preparing put several milliseconds of
     * measurement-only work into every edit's response (Phase 8B §9.2).
     *
     * Cached per page and, inside a page, per immutable stroke chunk (PR-8B review R1): a content change
     * rebuilds only the chunks it replaced on the pages now visible, instead of every stroke in the scene.
     */
    private fun measuredRequired(scene: HistoryInkSceneSnapshot, visiblePages: List<HistoryPageSnapshot>): List<QualityRect>? {
        var started = 0L
        val bounds = visiblePages.map { page ->
            val chunks = page.chunkedStrokes().chunks
            val cached = measuredBoundsByPage[page.identity.pageId]
            if (cached != null && cached.documentRect == page.identity.documentRect && cached.chunks.size == chunks.size &&
                cached.chunks.indices.all { cached.chunks[it] === chunks[it] }) return@map cached.rects
            if (started == 0L) started = android.os.SystemClock.elapsedRealtimeNanos()
            measurePageBounds(page, chunks, cached).also { measuredBoundsByPage[page.identity.pageId] = it }.rects
        }
        if (started != 0L) {
            measuredBoundsByPage.keys.retainAll(scene.pagesById.keys)
            CanvasPerformanceMetrics.measurement?.cost(android.os.SystemClock.elapsedRealtimeNanos() - started,
                kind = "scene-content-bounds")
        }
        return if (bounds.any { it == null }) null else bounds.filterNotNull().flatten()
    }

    private fun measurePageBounds(page: HistoryPageSnapshot, chunks: List<List<HistoryStrokeSnapshot>>,
                                  previous: MeasuredPageBounds?): MeasuredPageBounds {
        val pageRect = page.identity.documentRect.toRectF().toQualityRect()
        val reusable = java.util.IdentityHashMap<List<HistoryStrokeSnapshot>, List<QualityRect>?>()
        if (previous != null && previous.documentRect == page.identity.documentRect) {
            previous.chunks.forEachIndexed { index, chunk -> reusable[chunk] = previous.chunkRects[index] }
        }
        val chunkRects = chunks.map { chunk ->
            if (reusable.containsKey(chunk)) reusable[chunk] else com.lavacrafter.notes.performance.pageClippedQualityRects(
                chunk.map { stroke -> (stroke.documentBounds ?: page.identity.documentRect).toRectF().toQualityRect() },
                pageRect)
        }
        // The union of the chunks' disjoint unions is the page's union; one sweep merges them.
        val rects = if (!pageRect.valid || chunkRects.any { it == null }) null
            else com.lavacrafter.notes.performance.disjointQualityRects(chunkRects.flatMap { it.orEmpty() })
        return MeasuredPageBounds(page.identity.documentRect, chunks, chunkRects, rects)
    }

    private fun measuredContentValid(identity: HistoryPageIdentity): Boolean {
        val current = scene ?: return false
        if (identity.content == current.identity) return true
        mutationSourceScene ?: return false
        // The existing bounded transition proof owns the exclusions recorded by each draw call.
        // A stable page number alone is not a content proof.
        return identity.content in provenMutationIdentities && sourceMutationAnalysis != null &&
            sourceMutationKind.isBoundedTransition &&
            current.pagesById[identity.pageId]?.identity?.documentRect == identity.documentRect
    }

    private fun recordPresentationDraw(canvas: Canvas, snapshot: HistoryBitmapSnapshot<*>,
                                       excluded: List<HistoryRect>, included: List<HistoryRect>?) {
        val draws = successfulPresentationDraws ?: return
        val viewport = activeDrawViewport ?: return
        val clip = android.graphics.Rect()
        if (!canvas.getClipBounds(clip)) return
        // getClipBounds rounds to whole local (document) units, which shaves fractional tile edges
        // and left every proof short of exact (P7-D3). The clips that matter are passed in; the
        // integer bound, outset by one unit, only guards against an unexpected outer clip.
        val clipRect = HistoryRect(clip.left - 1f, clip.top - 1f, clip.right + 1f, clip.bottom + 1f)
        val visible = snapshot.coreDocumentRect.intersection(viewport)?.intersection(clipRect) ?: return
        val regions = remainingHistoryRects(included?.mapNotNull { it.intersection(visible) } ?: listOf(visible), excluded)
        // Fragment overflow cannot create a false proof of replacement. Keep the source protected.
        if (regions.exact && regions.rects.isNotEmpty()) draws +=
            HistoryRenderCoordinator.PresentationDraw(snapshot.key, regions.rects)
    }

    private data class HighDraw(val snapshot: HistoryBitmapSnapshot<HistoryHighKey>, val excluded: List<HistoryRect>)

    /**
     * Highest content-valid density owns each pixel, not the requested/current bucket, unless a
     * target is given: then the closest tile at or above it does ([historyCoverageOrder]).
     *
     * A current-content tile cached as empty (no bitmap: no ink reaches it) owns its pixels too, but draws
     * nothing and is never returned. Without that, a coarser source whose footprint overlaps an empty tile
     * keeps a "contribution" there, is drawn every frame and can never be proven replaced (Phase 8B C4).
     */
    private fun highDraws(current: List<HistoryBitmapSnapshot<HistoryHighKey>>,
                          fallback: List<HistoryBitmapSnapshot<HistoryHighKey>>,
                           dirty: List<HistoryRect>, page: HistoryPageIdentity,
                           viewport: HistoryRect = preparedViewport ?: page.documentRect,
                           targetScale: Float? = null): List<HighDraw> {
        val claimed = mutableListOf<HistoryRect>()
        return (current + fallback).distinctBy { it.key }
            .filter { it.isDrawable || it.isCurrentEmpty(page) }
            // Newer content claims its area first (Phase 10 W1, record §4.6 and §4.10). An older but finer
            // tile, e.g. one kept from before a zoom-out, lacks strokes written since it was
            // rasterized, and the append tail draws only the current transition's strokes.
            .sortedWith(compareByDescending<HistoryBitmapSnapshot<HistoryHighKey>> {
                it.key.pageIdentity.content.contentRevision
            }.then(historyCoverageOrder(targetScale))
                .thenByDescending { it.key.pageIdentity == page })
             .mapNotNull { snapshot ->
                 val invalid = if (snapshot.key.pageIdentity == page) emptyList() else dirty
                 val draw = HighDraw(snapshot, claimed.toList() + invalid)
                 val visible = snapshot.coreDocumentRect.intersection(viewport) ?: return@mapNotNull null
                 val contribution = remainingHistoryRects(listOf(visible), draw.excluded)
                 if (contribution.exact && contribution.rects.isEmpty()) return@mapNotNull null
                // Old removal coverage must not claim dirty pixels and hide a current repair.
                var safe = listOf(snapshot.coreDocumentRect)
                invalid.forEach { cut -> safe = safe.flatMap { rect -> subtract(rect, cut) } }
                claimed += safe
                draw.takeIf { snapshot.isDrawable }
            }
    }

    /** Cached, current-content raster that produced no pixels: the tile is exact and blank. */
    private fun HistoryBitmapSnapshot<HistoryHighKey>.isCurrentEmpty(page: HistoryPageIdentity): Boolean =
        bitmap == null && key.pageIdentity == page

    private fun subtract(rect: HistoryRect, cut: HistoryRect): List<HistoryRect> {
        val overlap = rect.intersection(cut) ?: return listOf(rect)
        return listOf(HistoryRect(rect.left, rect.top, rect.right, overlap.top),
            HistoryRect(rect.left, overlap.bottom, rect.right, rect.bottom),
            HistoryRect(rect.left, overlap.top, overlap.left, overlap.bottom),
            HistoryRect(overlap.right, overlap.top, rect.right, overlap.bottom)).filter { it.isValid }
    }

    private fun drawHigh(
        canvas: Canvas,
        snapshot: HistoryBitmapSnapshot<HistoryHighKey>,
        excludedCoreRects: List<HistoryRect> = emptyList(),
        page: HistoryPageSnapshot,
        confirmed: MutableSet<Int>,
    ): Boolean {
        val bitmap = snapshot.bitmap?.takeUnless(Bitmap::isRecycled) ?: return false
        if (sourceRect(snapshot, bitmap) == null) return false
        val save = canvas.save()
        return try {
            canvas.clipRect(snapshot.coreDocumentRect.toRectF())
            excludedCoreRects.forEach { canvas.clipOutHistoryRect(it.toRectF()) }
            if (canvas.quickRejectCompat(snapshot.coreDocumentRect.toRectF())) return false
            // Retain the padded bitmap's original pixel transform. Cropping to the core and
            // drawing its antialiased fractional edge loses alpha at cross-grid tile seams.
            val left = snapshot.coreDocumentRect.left - snapshot.coreBitmapRect.left / snapshot.renderScale
            val top = snapshot.coreDocumentRect.top - snapshot.coreBitmapRect.top / snapshot.renderScale
             canvas.drawBitmap(bitmap, null, RectF(left, top, left + bitmap.width / snapshot.renderScale,
                 top + bitmap.height / snapshot.renderScale), bitmapPaint)
             recordPresentationDraw(canvas, snapshot, excludedCoreRects, null)
            confirmBitmapIds(canvas, snapshot, page, excludedCoreRects, null, confirmed)
            activeQualityCollector?.draw(snapshot.coreDocumentRect.toRectF().toQualityRect(), snapshot.renderScale.toDouble(),
                contentValid = measuredContentValid(snapshot.key.pageIdentity),
                excluded = excludedCoreRects.map { it.toRectF().toQualityRect() }, resource = bitmap)
            true
        } finally {
            canvas.restoreToCount(save)
        }
    }

    private fun drawVectorFallback(
        canvas: Canvas,
        state: InkHistoryRenderState,
        page: HistoryPageSnapshot,
        highCoreRects: List<HistoryRect>,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
        renderedStrokeIds: MutableSet<Int>,
    ) {
        CanvasPerformanceMetrics.recordHistoryRenderFallback()
        drawPageVectorStrokes(
            canvas = canvas,
            state = state,
            page = page,
            excludedCoreRects = highCoreRects,
            includedClipRects = null,
            includedStrokeIds = null,
            strokeDrawer = strokeDrawer,
            renderedStrokeIds = renderedStrokeIds,
        )
    }

    /**
     * Keeps newly finished strokes in the history View while their dirty HIGH tiles are built.
     * The old tiles and this vector tail are replaced together by one later history draw, so the
     * realtime View never has to hand directly to a differently sampled bitmap.
     */
    private fun drawAppendVectorTail(
        canvas: Canvas,
        state: InkHistoryRenderState,
        page: HistoryPageSnapshot,
        appendStrokeIds: Set<Int>,
        excludedCoreRects: List<HistoryRect> = emptyList(),
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
        renderedStrokeIds: MutableSet<Int>,
    ) {
        if (appendStrokeIds.isEmpty()) return
        drawPageVectorStrokes(
            canvas = canvas,
            state = state,
            page = page,
            excludedCoreRects = excludedCoreRects,
            includedClipRects = null,
            includedStrokeIds = appendStrokeIds,
            strokeDrawer = strokeDrawer,
            renderedStrokeIds = renderedStrokeIds,
        )
    }

    /** Replaces only pixels invalidated by a removal while safe source bitmaps cover the rest. */
    private fun drawMutationVectorFallback(
        canvas: Canvas,
        state: InkHistoryRenderState,
        page: HistoryPageSnapshot,
        dirtyRects: List<HistoryRect>,
        excludedCoreRects: List<HistoryRect>,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
        renderedStrokeIds: MutableSet<Int>,
    ) {
        if (dirtyRects.isEmpty()) return
        CanvasPerformanceMetrics.recordHistoryRenderFallback()
        drawPageVectorStrokes(
            canvas = canvas,
            state = state,
            page = page,
            excludedCoreRects = excludedCoreRects,
            includedClipRects = dirtyRects,
            includedStrokeIds = null,
            strokeDrawer = strokeDrawer,
            renderedStrokeIds = renderedStrokeIds,
        )
    }

    private fun drawPageVectorStrokes(
        canvas: Canvas,
        state: InkHistoryRenderState,
        page: HistoryPageSnapshot,
        excludedCoreRects: List<HistoryRect>,
        includedClipRects: List<HistoryRect>?,
        includedStrokeIds: Set<Int>?,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
        renderedStrokeIds: MutableSet<Int>,
    ) {
        val vectorStarted = if (costProbe != null) System.nanoTime() else 0L
        val pageRect = page.identity.documentRect.toRectF()
        val pageSave = canvas.save()
        var measurementFailed = false
        var measurementDrawn = false
        val measuredSubset = if (activeQualityCollector != null && includedStrokeIds != null) mutableListOf<QualityRect>() else null
        try {
            val clipStarted = if (costProbe != null) System.nanoTime() else 0L
            canvas.clipRect(pageRect)
            if (includedClipRects != null) {
                canvas.clipHistoryRects(includedClipRects, page)
            }
            excludedCoreRects.forEach { canvas.clipOutHistoryRect(it.toRectF()) }
            costProbe?.let { it.clipNanos += System.nanoTime() - clipStarted }
            if (canvas.quickRejectCompat(pageRect)) return
            val candidates = preparedVectors[page.identity]?.takeIf {
                it.viewport == state.viewportRect?.let(HistoryRect::from)
            }
            val selected = when {
                includedStrokeIds != null -> candidates?.takeIf { it.appendIds == includedStrokeIds }?.append
                includedClipRects != null -> candidates?.takeIf { it.dirtyRects == includedClipRects &&
                    it.excludedRepairRects == excludedCoreRects }?.repair
                else -> candidates?.visible
            } ?: page.chunkedStrokes().queryRegions(
                includedClipRects ?: listOfNotNull(state.viewportRect?.let(HistoryRect::from)), includedStrokeIds)
                .map { HistoryVectorCandidate(it, (it.coverageBounds ?: page.identity.documentRect).toRectF()) }
            costProbe?.let { probe ->
                probe.candidateCount += selected.size
                if (includedClipRects != null) {
                    probe.dirtyRegionCount += candidates?.dirtyRects?.size ?: 0
                    val area = candidates?.remaining?.area
                    if (area == null || probe.remainingRepairArea < 0) probe.remainingRepairArea = -1.0
                    else probe.remainingRepairArea += area
                }
            }
            // Every stroke on a page uses the same coordinate-space transform. Reuse it for the
            // whole draw instead of allocating native Matrix/arrays for each candidate.
            var globalMatrix: android.graphics.Matrix? = null
            var localMatrix: android.graphics.Matrix? = null
            var visited = 0
            selected
                .forEach { candidate ->
                    val sampleCandidate = costProbe != null && visited++ % 64 == costProbe.sampleOffset
                    val iterationStarted = if (sampleCandidate) System.nanoTime() else 0L
                    try {
                        val snapshot = candidate.snapshot
                        if (canvas.quickRejectCompat(candidate.bounds)) return@forEach
                        val stroke = snapshot.stroke
                        val buildsMatrix = if (stroke.coordinateSpace == StrokeCoordinateSpace.PageLocal)
                            localMatrix == null else globalMatrix == null
                        val matrixStarted = if (costProbe != null && buildsMatrix) System.nanoTime() else 0L
                        val matrix = if (stroke.coordinateSpace == StrokeCoordinateSpace.PageLocal) {
                            localMatrix ?: StrokeSpaceHelper.strokeToScreenMatrix(stroke, pageRect, state.viewportTransform)
                                ?.also { localMatrix = it; costProbe?.let { p -> p.matrixBuildCount++ } }
                        } else {
                            globalMatrix ?: StrokeSpaceHelper.strokeToScreenMatrix(stroke, pageRect, state.viewportTransform)
                                ?.also { globalMatrix = it; costProbe?.let { p -> p.matrixBuildCount++ } }
                        } ?: run { measurementFailed = true; return@forEach }
                        if (matrixStarted != 0L) costProbe?.let { it.matrixNanos += System.nanoTime() - matrixStarted }
                        val strokeSave = canvas.save()
                        try {
                            if (stroke.coordinateSpace == StrokeCoordinateSpace.PageLocal) {
                                canvas.translate(pageRect.left, pageRect.top)
                            }
                            val sdkStarted = if (sampleCandidate) System.nanoTime() else 0L
                            try {
                                if (strokeDrawer != null) strokeDrawer(stroke.inkStroke)
                                else vectorRenderer.draw(canvas, stroke.inkStroke, matrix)
                            } catch (failure: RuntimeException) {
                                costProbe?.let { it.sdkFailedStrokeCount++ }
                                throw failure
                            } finally {
                                if (sampleCandidate) costProbe?.let { probe ->
                                    probe.sampledSdkNanos += System.nanoTime() - sdkStarted
                                    probe.sdkTimedStrokeCount++
                                }
                            }
                            costProbe?.let { it.drawnStrokeCount++ }
                            renderedStrokeIds += stroke.id
                            measurementDrawn = true
                            measuredSubset?.add((snapshot.documentBounds ?: page.identity.documentRect).toRectF().toQualityRect())
                        } catch (_: RuntimeException) {
                            measurementFailed = true
                            // A malformed stroke must not prevent the rest of history from drawing.
                        } finally {
                            canvas.restoreToCount(strokeSave)
                        }
                    } finally {
                        if (sampleCandidate) costProbe?.let {
                            it.sampledIterationNanos += System.nanoTime() - iterationStarted
                            it.sampledCandidateCount++
                        }
                    }
                }
            if (measurementDrawn) {
                val regions = if (measuredSubset == null) listOfNotNull(preparedViewport
                    ?.intersection(page.identity.documentRect)?.toRectF()?.toQualityRect()) else disjointQualityRects(measuredSubset)
                if (regions == null) activeQualityCollector?.required(null)
                regions.orEmpty().forEach { rect -> activeQualityCollector?.draw(rect,
                    state.viewportTransform.safeScale.toDouble(), vector = true,
                    contentValid = !measurementFailed && measuredContentValid(page.identity),
                    included = includedClipRects?.map { it.toRectF().toQualityRect() },
                    excluded = excludedCoreRects.map { it.toRectF().toQualityRect() }) }
            }
        } finally {
            canvas.restoreToCount(pageSave)
            costProbe?.let { it.vectorNanos += System.nanoTime() - vectorStarted }
        }
    }

    private fun drawCurrentVectorFallback(
        canvas: Canvas,
        state: InkHistoryRenderState,
        currentScene: HistoryInkSceneSnapshot,
        viewport: HistoryRect,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
    ) {
        val renderedStrokeIds = linkedSetOf<Int>()
        val visiblePages = HistoryTilePlanner.visiblePages(currentScene, viewport)
        activeQualityCollector?.requiredLazy { measuredRequired(currentScene, visiblePages) }
        val save = canvas.save()
        try {
            canvas.concat(state.viewportTransform.documentToScreenMatrix())
            canvas.clipRect(viewport.toRectF())
            visiblePages.forEach { page ->
                drawVectorFallback(canvas, state, page, emptyList(), strokeDrawer, renderedStrokeIds)
            }
        } finally {
            canvas.restoreToCount(save)
        }
        state.confirmRenderedStrokes(renderedStrokeIds)
        val frameDiagnostics = HistoryTileFrameDiagnostics(
                frameId = state.historyFrameId,
                visibleTileCount = 0,
                visibleTileRange = "vector",
                renderedCurrentCount = 0,
                exactHitCount = 0,
                cacheMissSkipCount = 0,
                staleResultCount = 0,
                skippedTileCount = 0,
                staleTileCount = 0,
                interacting = state.isInteracting,
                scaleUnsettled = state.viewportScaleUnsettled,
                zoomOut = state.pdfZoomingOutActive,
                viewportRect = RectF(state.viewportRect),
                fallback075Count = visiblePages.size,
                visiblePageIds = visiblePages.mapTo(linkedSetOf()) { it.identity.pageId },
                visibleUncoveredTileCount = 0,
                visibleFallbackTileCount = visiblePages.size,
                presentationMode = "VectorFallback",
                currentCoverageComplete = false,
                minimumReachableViewportScale = state.minimumReachableViewportScale,
        )
        if (BuildConfig.DEBUG) {
            HistoryRenderDebugDiagnostics.publish(state, frameDiagnostics, coordinator.snapshot())
        }
        state.onHistoryTileFrameDiagnostics?.invoke(frameDiagnostics)
    }

    /**
     * A coordinated draw can race the content event that prepares its next immutable scene. Keep
     * the last committed append-safe scene visible and bridge only the declared handoff strokes;
     * destructive/removal changes fail closed rather than showing stale pixels.
     */
    private fun drawRetainedAppendFallback(
        canvas: Canvas,
        state: InkHistoryRenderState,
        retainedScene: HistoryInkSceneSnapshot,
        viewport: HistoryRect,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
    ) {
        val mutation = state.historyInvalidationScope as? HistoryInvalidationScope.StrokeMutation ?: return
        val stateIdentity = HistorySceneSnapshotFactory.identityFor(state) ?: return
        if (!mutation.appendSafeBaseAllowed || mutation.addedStrokes.isEmpty() || mutation.removedStrokes.isNotEmpty() ||
            retainedScene.identity.copy(contentRevision = stateIdentity.contentRevision) != stateIdentity
        ) return

        drawCurrentVectorFallback(canvas, state, retainedScene, viewport, strokeDrawer)
        val renderedStrokeIds = linkedSetOf<Int>()
        val save = canvas.save()
        try {
            canvas.concat(state.viewportTransform.documentToScreenMatrix())
            canvas.clipRect(viewport.toRectF())
            mutation.addedStrokes.forEach { stroke ->
                if (stroke.id in state.hiddenStrokeIds) return@forEach
                val page = if (stroke.pageId != 0L) {
                    retainedScene.pagesById[stroke.pageId]
                } else {
                    retainedScene.pages.firstOrNull { it.identity.pageIndex == stroke.pageIndex }
                } ?: return@forEach
                val pageRect = page.identity.documentRect.toRectF()
                val matrix = StrokeSpaceHelper.strokeToScreenMatrix(stroke, pageRect, state.viewportTransform)
                    ?: return@forEach
                val strokeSave = canvas.save()
                try {
                    canvas.clipRect(pageRect)
                    if (stroke.coordinateSpace == StrokeCoordinateSpace.PageLocal) {
                        canvas.translate(pageRect.left, pageRect.top)
                    }
                    if (strokeDrawer != null) strokeDrawer(stroke.inkStroke)
                    else vectorRenderer.draw(canvas, stroke.inkStroke, matrix)
                    renderedStrokeIds += stroke.id
                } catch (_: RuntimeException) {
                    // The retained committed scene remains valid when one handoff stroke is malformed.
                } finally {
                    canvas.restoreToCount(strokeSave)
                }
            }
        } finally {
            canvas.restoreToCount(save)
        }
        state.confirmRenderedStrokes(renderedStrokeIds)
    }

    private fun onResourceReady(event: HistoryResourceReady) {
        val key = event.key
        val scale = when (key) {
            is HistoryBaseKey -> key.rasterScale.rasterScale
            is HistoryHighKey -> key.scaleBucket.rasterScale
        }
        readyCallback?.invoke(
            HistoryTileCachedEvent(
                requestClass = HistoryRenderRequestClass.VisibleExact,
                anchorGeneration = event.completionStamp.anchorGeneration,
                sceneGeneration = event.completionStamp.sceneGeneration,
                contentRevision = event.completionStamp.contentRevision,
                noteId = event.completionStamp.noteId,
                branchId = event.completionStamp.branchId,
                reuseContextSignature = event.completionStamp.reuseContextSignature,
                pageId = key.pageIdentity.pageId,
                scaleBucketBits = scale.toBits(),
                tileX = (key as? HistoryHighKey)?.tileX ?: -1,
                tileY = (key as? HistoryHighKey)?.tileY ?: -1,
                affectsCurrentPresentation = event.affectsCurrentPresentation,
            ),
        )
    }

    private fun sourceRect(snapshot: HistoryBitmapSnapshot<HistoryHighKey>, bitmap: Bitmap): Rect? {
        val core = snapshot.coreBitmapRect
        val left = core.left.coerceIn(0, bitmap.width)
        val top = core.top.coerceIn(0, bitmap.height)
        val right = core.right.coerceIn(left, bitmap.width)
        val bottom = core.bottom.coerceIn(top, bitmap.height)
        return Rect(left, top, right, bottom).takeIf { it.width() > 0 && it.height() > 0 }
    }

    private fun HistoryHighKey.coreDocumentRectOrNull(): HistoryRect? = HistoryTilePlanner.coreRectFor(this)

    @Suppress("DEPRECATION")
    private fun Canvas.clipOutHistoryRect(rect: RectF) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            clipOutRect(rect)
        } else {
            clipRect(rect, Region.Op.DIFFERENCE)
        }
    }

    private fun Canvas.clipHistoryRects(rects: List<HistoryRect>, page: HistoryPageSnapshot) {
        val plan = preparedVectors[page.identity]
        val path = plan?.takeIf { it.dirtyRects == rects }?.dirtyPath ?: Path().apply {
            rects.forEach { addRect(it.toRectF(), Path.Direction.CW) }
        }
        clipPath(path)
    }

    private fun Set<HistoryHighKey>.boundsLabel(): String {
        if (isEmpty()) return "empty"
        return "x=${minOf { it.tileX }}..${maxOf { it.tileX }},y=${minOf { it.tileY }}..${maxOf { it.tileY }}"
    }

    private fun mutationKind(
        previous: HistoryInkSceneSnapshot?,
        current: HistoryInkSceneSnapshot,
        invalidationScope: HistoryInvalidationScope,
    ): HistoryMutationKind {
        if (previous == null || previous.identity == current.identity) return HistoryMutationKind.NONE
        val mutation = invalidationScope as? HistoryInvalidationScope.StrokeMutation
            ?: return HistoryMutationKind.DESTRUCTIVE
        if (previous.identity.copy(contentRevision = current.identity.contentRevision) != current.identity) {
            return hiddenStrokeChangeKind(previous, current, mutation)
        }
        current.mutationFromPrevious?.let { capturedMutation ->
            val actualAdded = capturedMutation.added.mapTo(hashSetOf()) {
                it.stroke.stroke.id to it.stroke.sourceInstanceId
            }
            val actualRemoved = capturedMutation.removed.mapTo(hashSetOf()) {
                it.stroke.stroke.id to it.stroke.sourceInstanceId
            }
            val declaredAdded = mutation.addedStrokes.mapTo(hashSetOf()) {
                it.id to System.identityHashCode(it)
            }
            val declaredRemoved = mutation.removedStrokes.mapTo(hashSetOf()) {
                it.id to System.identityHashCode(it)
            }
            return when {
                mutation.appendSafeBaseAllowed && actualRemoved.isEmpty() && actualAdded.isNotEmpty() &&
                    actualAdded == declaredAdded && declaredRemoved.isEmpty() -> HistoryMutationKind.APPEND
                actualRemoved.isEmpty() && actualAdded.isNotEmpty() && actualAdded == declaredAdded &&
                    declaredRemoved.isEmpty() -> HistoryMutationKind.MIXED
                actualAdded.isEmpty() && actualRemoved.isNotEmpty() &&
                    actualRemoved == declaredRemoved && declaredAdded.isEmpty() -> HistoryMutationKind.REMOVE
                actualAdded.isNotEmpty() && actualRemoved.isNotEmpty() &&
                    actualAdded == declaredAdded && actualRemoved == declaredRemoved -> HistoryMutationKind.MIXED
                else -> HistoryMutationKind.DESTRUCTIVE
            }
        }
        // A full snapshot cannot certify a continuous journal, even if IDs look append/remove-only.
        return HistoryMutationKind.DESTRUCTIVE
    }

    /**
     * #164: the hidden stroke set changed, possibly together with journaled stroke edits (a committed lasso move).
     * The factory accepted the declared hidden change against both identities and the edits against the journal,
     * and turned hiding into scene removals and showing into scene insertions; only a delta capture carries
     * [HistoryInkSceneSnapshot.mutationFromPrevious]. Re-shown strokes go back to their own history order, never
     * the tail, so additions are MIXED repair rather than an append.
     */
    private fun hiddenStrokeChangeKind(
        previous: HistoryInkSceneSnapshot,
        current: HistoryInkSceneSnapshot,
        mutation: HistoryInvalidationScope.StrokeMutation,
    ): HistoryMutationKind {
        val hiddenChange = mutation.hiddenChange ?: return HistoryMutationKind.DESTRUCTIVE
        val captured = current.mutationFromPrevious ?: return HistoryMutationKind.DESTRUCTIVE
        if (previous.identity.copy(
                contentRevision = current.identity.contentRevision,
                hiddenStrokeIds = current.identity.hiddenStrokeIds,
            ) != current.identity ||
            hiddenChange.before != previous.identity.hiddenStrokeIds ||
            hiddenChange.after != current.identity.hiddenStrokeIds
        ) return HistoryMutationKind.DESTRUCTIVE
        return when {
            captured.added.isNotEmpty() -> HistoryMutationKind.MIXED
            captured.removed.isNotEmpty() -> HistoryMutationKind.REMOVE
            // Nothing on any page changed; no region to repair, and no proof to keep the old tiles by.
            else -> HistoryMutationKind.DESTRUCTIVE
        }
    }

    /** A Full/unknown mutation never enters here. Compare complete page-local ink, not IDs alone. */
    private fun verifiedUnchangedPages(
        previous: HistoryInkSceneSnapshot,
        current: HistoryInkSceneSnapshot,
    ): Map<HistoryPageIdentity, HistoryPageIdentity> {
        if (previous.identity.copy(contentRevision = current.identity.contentRevision) != current.identity ||
            previous.invertYAxis != current.invertYAxis
        ) return emptyMap()
        return previous.pages.mapNotNull { oldPage ->
            val newPage = current.pagesById[oldPage.identity.pageId] ?: return@mapNotNull null
            if (oldPage.identity.pageIndex != newPage.identity.pageIndex ||
                oldPage.identity.documentRect != newPage.identity.documentRect ||
                oldPage.strokes.size != newPage.strokes.size
            ) return@mapNotNull null
            val oldStrokes = oldPage.strokeSequence().iterator()
            val newStrokes = newPage.strokeSequence().iterator()
            while (oldStrokes.hasNext()) {
                val old = oldStrokes.next()
                val next = newStrokes.next()
                if (old.sourceInstanceId != next.sourceInstanceId ||
                    old.stroke.inkStroke !== next.stroke.inkStroke || old.stroke != next.stroke ||
                    old.documentBounds != next.documentBounds
                ) return@mapNotNull null
            }
            oldPage.identity to newPage.identity
        }.toMap()
    }

    private fun analyzeAppendMutation(mutation: HistorySceneMutation): MutationAnalysis? {
        if (mutation.added.isEmpty() || mutation.removed.isNotEmpty()) return null
        val dirtyBounds = linkedMapOf<Long, MutableList<HistoryRect>>()
        mutation.added.forEach { added ->
            dirtyBounds.getOrPut(added.pageId, ::mutableListOf) +=
                dirtyBoundsFor(added.stroke, added.pageDocumentRect)
        }
        return MutationAnalysis(
            dirtyBoundsByPageId = boundedDirtyBounds(dirtyBounds),
            appendStrokeIds = mutation.added.mapTo(linkedSetOf()) { it.stroke.stroke.id },
        )
    }

    private fun analyzeRemovalMutation(mutation: HistorySceneMutation): MutationAnalysis? {
        if (mutation.removed.isEmpty() || mutation.added.isNotEmpty()) return null
        val dirtyBounds = linkedMapOf<Long, MutableList<HistoryRect>>()
        mutation.removed.forEach { removed ->
            dirtyBounds.getOrPut(removed.pageId, ::mutableListOf) +=
                dirtyBoundsFor(removed.stroke, removed.pageDocumentRect)
        }
        return MutationAnalysis(dirtyBoundsByPageId = boundedDirtyBounds(dirtyBounds))
    }

    private fun analyzeMixedMutation(mutation: HistorySceneMutation): MutationAnalysis {
        val dirty = linkedMapOf<Long, MutableList<HistoryRect>>()
        (mutation.added + mutation.removed).forEach { change ->
            dirty.getOrPut(change.pageId, ::mutableListOf) += dirtyBoundsFor(change.stroke, change.pageDocumentRect)
        }
        return MutationAnalysis(boundedDirtyBounds(dirty))
    }

    private fun boundedDirtyBounds(dirty: Map<Long, List<HistoryRect>>) = dirty.mapNotNull { (pageId, rects) ->
        // A page absent from current frozen geometry has no surviving content to repair.
        val pageRect = scene?.pagesById?.get(pageId)?.identity?.documentRect ?: return@mapNotNull null
        pageId to HistoryDirtyRegionSet.merge(emptyList(), rects, pageRect)
    }.toMap()

    private fun MutationAnalysis.merge(other: MutationAnalysis): MutationAnalysis {
        val mergedBounds = linkedMapOf<Long, MutableList<HistoryRect>>()
        dirtyBoundsByPageId.forEach { (pageId, bounds) ->
            mergedBounds.getOrPut(pageId, ::mutableListOf).addAll(bounds)
        }
        other.dirtyBoundsByPageId.forEach { (pageId, bounds) ->
            mergedBounds.getOrPut(pageId, ::mutableListOf).addAll(bounds)
        }
        return MutationAnalysis(
            dirtyBoundsByPageId = boundedDirtyBounds(mergedBounds),
            appendStrokeIds = appendStrokeIds + other.appendStrokeIds,
        )
    }

    private fun feasibleBucketCandidates(requested: HistoryScaleBucketId): List<HistoryScaleBucketId> {
        val configured = HistoryScaleBucketPolicy.DEFAULT_BUCKETS.filter { it <= requested }.asReversed()
        val candidates = if (configured.firstOrNull() == requested) configured else listOf(requested) + configured
        if (candidates.isNotEmpty() && candidates.last().permille <= 1) return candidates.distinct()
        val dynamicLower = generateSequence((candidates.lastOrNull()?.permille ?: requested.permille) / 2) { previous ->
            (previous / 2).takeIf { it >= 1 }
        }.map(::HistoryScaleBucketId).toList()
        return (candidates + dynamicLower + HistoryScaleBucketId(1)).distinct()
    }

    /**
     * Same page across a content change. Strokes may differ by revision or by the hidden set (a lasso move, #164);
     * whether an old tile's content still holds is proven by the bounded transition, not here.
     */
    private fun HistoryPageIdentity.sameStablePage(other: HistoryPageIdentity): Boolean =
        pageId == other.pageId && pageIndex == other.pageIndex && documentRect == other.documentRect &&
            content.copy(contentRevision = other.content.contentRevision, hiddenStrokeIds = other.content.hiddenStrokeIds) ==
            other.content

    private fun HistoryRect.expanded(amount: Float): HistoryRect = HistoryRect(
        left = left - amount,
        top = top - amount,
        right = right + amount,
        bottom = bottom + amount,
    )

    private fun confirmBitmapIds(canvas: Canvas, snapshot: HistoryBitmapSnapshot<*>, page: HistoryPageSnapshot,
                                 excluded: List<HistoryRect>, included: List<HistoryRect>?, confirmed: MutableSet<Int>) {
        val started = if (costProbe != null) System.nanoTime() else 0L
        val viewport = activeDrawViewport ?: return
        val plan = confirmationPlan(snapshot, page, excluded, included, drawPath = true)
        costProbe?.let { it.confirmationCandidateCount += plan.candidates.size }
        // The plan spans the bitmap's whole core (a page BASE: the whole page), so the viewport test comes first:
        // it is plain arithmetic, while quickReject crosses into native code for every candidate.
        plan.candidates.forEach { candidate ->
            val bounds = candidate.bounds
            if (bounds.left < viewport.right && bounds.right > viewport.left &&
                bounds.top < viewport.bottom && bounds.bottom > viewport.top &&
                !canvas.quickRejectCompat(bounds)) confirmed += candidate.snapshot.stroke.id
        }
        costProbe?.let { it.confirmationNanos += System.nanoTime() - started }
    }

    /**
     * [drawPath]: called while drawing. A rebuild there is work [prepareConfirmationPlans] should have done
     * ahead of the draw; it is counted and traced so the draw path's misses can be read (PR-8B review R2).
     */
    private fun confirmationPlan(snapshot: HistoryBitmapSnapshot<*>, page: HistoryPageSnapshot,
                                 excluded: List<HistoryRect>, included: List<HistoryRect>?,
                                 drawPath: Boolean = false): ConfirmationPlan {
        val key = ConfirmationKey(snapshot.key, included != null)
        val existing = confirmationPlans[key]
        return existing?.takeIf { it.snapshot === snapshot && it.pageIdentity == page.identity &&
            it.excluded == excluded && it.included == included }
            ?: if (drawPath) {
                costProbe?.let { it.confirmationPlanDrawMissCount++ }
                com.lavacrafter.notes.performance.MeasurementTrace.section("p9b:confirmation-plan-draw-miss") {
                    buildConfirmationPlan(key, snapshot, page, excluded, included)
                }
            } else buildConfirmationPlan(key, snapshot, page, excluded, included)
    }

    private fun buildConfirmationPlan(key: ConfirmationKey, snapshot: HistoryBitmapSnapshot<*>, page: HistoryPageSnapshot,
                                      excluded: List<HistoryRect>,
                                      included: List<HistoryRect>?): ConfirmationPlan {
        return run {
                val clips = (included ?: listOf(snapshot.coreDocumentRect)).mapNotNull {
                    it.intersection(snapshot.coreDocumentRect)
                }
                val remaining = remainingHistoryRects(clips, excluded)
                val candidates = page.chunkedStrokes().queryRegions(remaining.rects, snapshot.renderedStrokeIds)
                    .map { HistoryVectorCandidate(it, (it.coverageBounds ?: page.identity.documentRect).toRectF()) }
                ConfirmationPlan(snapshot, page.identity, excluded, included, candidates).also {
                    if (confirmationPlans.size >= MAX_DRAW_LOOKUP_KEYS * 2) {
                        confirmationPlans.remove(confirmationPlans.keys.first())
                    }
                    confirmationPlans[key] = it
                }
            }
    }

    private fun clearMutationSource() {
        mutationSourceScene = null
        sourceMutationKind = HistoryMutationKind.NONE
        sourceMutationAnalysis = null
        provenMutationIdentities.clear()
    }

    private fun dirtyBoundsFor(stroke: HistoryStrokeSnapshot, pageDocumentRect: HistoryRect): HistoryRect {
        val brushRadius = (stroke.stroke.brush.size.takeIf { it.isFinite() && it > 0f } ?: 0f) * 0.5f + 2f
        return stroke.documentBounds?.takeIf(HistoryRect::isValid)?.expanded(brushRadius)
            ?.takeIf(HistoryRect::isValid)
            ?: pageDocumentRect
    }

    private val HistoryMutationKind.isBoundedTransition: Boolean
        get() = this == HistoryMutationKind.APPEND || isRemovalRepair

    private val HistoryMutationKind.isRemovalRepair: Boolean
        get() = this == HistoryMutationKind.REMOVE || this == HistoryMutationKind.MIXED

    private val HistoryPrefetchEnvironment.allowsSpeculativeWork: Boolean
        get() = runtimeActive && !powerSaveMode && thermalLevel == HistoryPrefetchThermalLevel.Normal
}
