package com.lavacrafter.notes.ink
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
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.Log
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentType
import com.lavacrafter.notes.data.PageBackgroundData
import com.lavacrafter.notes.data.PageBackgroundKind
import com.lavacrafter.notes.data.hasVerifiedPdfSourceMetrics
import com.lavacrafter.notes.ink.pdf.PdfPageIdentity
import com.lavacrafter.notes.ink.pdf.PdfPageCoverageIndex
import com.lavacrafter.notes.ink.pdf.PdfDisplayLeaseCandidate
import com.lavacrafter.notes.ink.pdf.PdfDisplayLeaseKey
import com.lavacrafter.notes.ink.pdf.PdfDisplayLeaseManager
import com.lavacrafter.notes.ink.pdf.PdfDrawPerformanceTracker
import com.lavacrafter.notes.ink.pdf.PdfDrawTimingSummary
import com.lavacrafter.notes.ink.pdf.PdfDirectionalHighPrefetchPolicy
import com.lavacrafter.notes.ink.pdf.PdfPageTilePlanner
import com.lavacrafter.notes.ink.pdf.PdfPageTileRect
import com.lavacrafter.notes.ink.pdf.PdfPresentedHighQualityRegistry
import com.lavacrafter.notes.ink.pdf.PdfRenderCoordinator
import com.lavacrafter.notes.ink.pdf.PdfRenderDebugDiagnostics
import com.lavacrafter.notes.ink.pdf.PdfRenderDebugSnapshot
import com.lavacrafter.notes.ink.pdf.PdfRenderQuality
import com.lavacrafter.notes.ink.pdf.PdfRenderRequest
import com.lavacrafter.notes.ink.pdf.PdfRenderRequestClass
import com.lavacrafter.notes.ink.pdf.PdfRenderScalePolicy
import com.lavacrafter.notes.ink.pdf.PdfQualityScalePolicy
import com.lavacrafter.notes.ink.pdf.PdfIdleGuardBandPolicy
import com.lavacrafter.notes.ink.pdf.PdfMotionQualityPlan
import com.lavacrafter.notes.ink.pdf.PdfNearbyWholePagePlanPolicy
import com.lavacrafter.notes.ink.pdf.PdfViewportMotionState
import com.lavacrafter.notes.ink.pdf.PdfViewportMotionQualityPolicy
import com.lavacrafter.notes.ink.pdf.PdfVisibleFallbackPlanPolicy
import com.lavacrafter.notes.ink.pdf.PdfSnapshotRequestStatus
import com.lavacrafter.notes.ink.pdf.PdfSnapshotRequestResult
import com.lavacrafter.notes.ink.pdf.PdfPrefetchEnvironmentPolicy
import com.lavacrafter.notes.ink.pdf.PdfPrefetchEnvironmentPlan
import com.lavacrafter.notes.ink.pdf.PdfTileScheduleDiagnostics
import com.lavacrafter.notes.ink.pdf.PdfTileScheduleStats
import com.lavacrafter.notes.ink.pdf.PdfTileSubmissionBudget
import com.lavacrafter.notes.ink.pdf.PdfVisibleHighQualityBarrierPolicy
import com.lavacrafter.notes.ink.pdf.PdfSourceValidationStatus
import com.lavacrafter.notes.ink.pdf.PdfSourceRevision
import com.lavacrafter.notes.ink.pdf.PdfBaseKey
import com.lavacrafter.notes.ink.pdf.PdfHighTileKey
import com.lavacrafter.notes.ink.pdf.PdfRendererMode
import com.lavacrafter.notes.ink.pdf.PdfRendererModeSelector
import com.lavacrafter.notes.ink.pdf.PdfScaleBucketId
import com.lavacrafter.notes.ink.pdf.PdfScaleBucketPolicy
import com.lavacrafter.notes.ink.pdf.PdfSimpleMotionPolicy
import com.lavacrafter.notes.ink.pdf.PdfSimpleBitmapSnapshot
import com.lavacrafter.notes.ink.pdf.PdfSimpleCoordinatorSnapshot
import com.lavacrafter.notes.ink.pdf.PdfSimplePressureReplan
import com.lavacrafter.notes.ink.pdf.PdfSimpleRasterRequest
import com.lavacrafter.notes.ink.pdf.PdfSimpleResourceReady
import com.lavacrafter.notes.ink.pdf.PdfSimpleStableScaleBucket
import com.lavacrafter.notes.ink.pdf.PdfSimpleTileCoordinator
import com.lavacrafter.notes.ink.pdf.PdfSimpleTileDemand
import com.lavacrafter.notes.ink.pdf.PdfTileGuardDirection
import com.lavacrafter.notes.ink.pdf.PdfTileGuardPolicy
import com.lavacrafter.notes.ink.pdf.PdfTilePlanner
import com.lavacrafter.notes.ink.pdf.PdfViewportWorkingSetPolicy
import java.io.File
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/** Present completed NEAR_HIGH coverage immediately instead of waiting for the full visible grid. */
internal fun shouldPresentNearHighCoverage(coveredRegionCount: Int): Boolean = coveredRegionCount > 0

class PageBackgroundRenderer(context: Context) {
    companion object {
        private const val TAG: String = "PageBackgroundRenderer"
        private const val RENDER_SCALE_STEP: Float = 0.25f
        private const val LOW_QUALITY_WHOLE_PAGE_SCALE: Float = 0.60f
        // Phase 4: keep medium fallback visibly usable on large zoom factors.
        private const val MEDIUM_QUALITY_WHOLE_PAGE_SCALE: Float = 2.0f
        private const val IDLE_GUARD_BAND_ATTEMPT_MULTIPLIER: Int = 2
        private const val MAX_TRACKED_PDF_DRAW_PAGES: Int = 16
    }

    private enum class PdfFallbackSource(val logValue: String) {
        HIGH_WHOLE_PAGE("high_whole_page"),
        MEDIUM_WHOLE_PAGE("medium_whole_page"),
        NEAR_HIGH_WHOLE_PAGE("near_high_whole_page"),
        LOW_WHOLE_PAGE("low_whole_page"),
        NONE("none"),
    }

    private data class PdfFallbackResolution(
        val snapshot: com.lavacrafter.notes.ink.pdf.PdfBitmapSnapshot?,
        val source: PdfFallbackSource,
        val lowRequests: Int = 0,
        val mediumRequests: Int = 0,
    )

    private data class PdfHighQualityOverlayResult(
        val drawnTileCount: Int,
        val missingTileCount: Int,
    )

    private data class SimpleScheduledPage(
        val sourcePath: String,
        val sourcePageIndex: Int,
        val scaleBucket: PdfScaleBucketId,
        val visibleHighKeys: List<PdfHighTileKey>,
    )

    private data class PdfDrawTimingDiagnostic(
        val durationMs: Float?,
        val summary: PdfDrawTimingSummary?,
    )

    private data class NearbyPrefetchSignature(
        val noteId: Long,
        val centerPageIndex: Int,
        val contentRevision: Long,
        val pageCount: Int,
        val scrollDirection: ScrollDirection,
        val motionState: PdfViewportMotionState,
        val mediumRadius: Int,
        val lowRadius: Int,
        val stableRenderScaleBits: Int,
        val allowedSpeculativeQualities: Set<PdfRenderQuality>,
    )

    private val applicationContext: Context = context.applicationContext
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val paperFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val paperStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFE0E0E0.toInt()
        strokeWidth = 1f
    }
    private val unavailablePdfPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF9E9E9E.toInt()
        strokeWidth = 2f
    }
    private val unavailablePdfTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF757575.toInt()
        textSize = 22f
    }
    private val loadingPdfPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFF3F4F6.toInt()
    }
    private val loadingPdfTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF8A8F98.toInt()
        textSize = 18f
    }
    private val templatePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFD7DCE1.toInt()
        strokeWidth = 1f
    }
    private var lastNearbyWholePagePrefetchSignature: NearbyPrefetchSignature? = null
    private val lastPdfDrawDecisionSignatureByPage = LinkedHashMap<String, String>()
    private val lastPdfDrawOutcomeSignatureByPage = LinkedHashMap<String, String>()
    private val pdfDrawPerformanceTrackersByPage = LinkedHashMap<String, PdfDrawPerformanceTracker>()
    private val lastPdfTileScheduleSignatureByKey = LinkedHashMap<String, String>()
    private val lastPdfDemandPlanSignatureByPage = LinkedHashMap<String, String>()
    private var lastPdfScheduleSignature: String? = null
    private val pdfDisplayLeaseManager = PdfDisplayLeaseManager()
    private val pdfPresentedHighQualityRegistry = PdfPresentedHighQualityRegistry()
    private val simpleCoordinator: PdfSimpleTileCoordinator? = if (BuildConfig.ENABLE_PDF_BACKEND) {
        PdfSimpleTileCoordinator.create(applicationContext, ::onSimplePressureReplan)
    } else {
        null
    }
    private val simpleReadyListener: (PdfSimpleResourceReady) -> Unit = ::onSimpleResourceReady
    @Volatile
    private var simpleDemandRevision = 0L
    @Volatile
    private var simpleCacheRevision = 0L
    @Volatile
    private var simplePressureBucket: PdfScaleBucketId? = null
    private val simpleStableScaleBucket = PdfSimpleStableScaleBucket()
    private var simpleLastMode: PdfRendererMode? = null
    private var simpleLastPressureReplanRevision = Long.MIN_VALUE
    private var lastSimpleStateSignature: String? = null
    private var lastSimpleDemandDrawMismatchSignature: String? = null

    /** Existing canvas host bridge used to invalidate after Simple Tile cache admission. */
    internal var onSimplePdfResourceReady: (() -> Unit)? = null
    /** Invalidates after a new Simple demand so cache-hit-only settled plans are observable. */
    internal var onSimplePdfDemandPublished: (() -> Unit)? = null
    /** Requests one UI/control-plane plan cycle after an accepted pressure replan. */
    internal var onSimplePdfPressureReplan: (() -> Unit)? = null

    init {
        simpleCoordinator?.addOnResourceReadyListener(simpleReadyListener)
    }

    val cacheRevision: Long
        get() = when (PdfRendererModeSelector.current()) {
            PdfRendererMode.LEGACY -> PdfRenderCoordinator.shared(applicationContext)?.snapshotRevision ?: 0L
            PdfRendererMode.SIMPLE -> simpleCacheRevision
        }

    fun clearPrefetchState() {
        lastNearbyWholePagePrefetchSignature = null
        lastPdfDrawDecisionSignatureByPage.clear()
        lastPdfDrawOutcomeSignatureByPage.clear()
        pdfDrawPerformanceTrackersByPage.clear()
        lastPdfTileScheduleSignatureByKey.clear()
        lastPdfDemandPlanSignatureByPage.clear()
        lastPdfScheduleSignature = null
        pdfDisplayLeaseManager.clear()
        pdfPresentedHighQualityRegistry.clear()
        simplePressureBucket = null
        simpleStableScaleBucket.reset()
        simpleLastPressureReplanRevision = Long.MIN_VALUE
        lastSimpleStateSignature = null
        lastSimpleDemandDrawMismatchSignature = null
        simpleCoordinator?.clearDemand()
    }

    fun trimMemory(level: Int) {
        simpleCoordinator?.trimMemory(level)
    }

    /**
     * Event-driven request planning entry point. This is called from
     * HistoryCanvasView input/snapshot events, never from Canvas.onDraw().
     */
    fun scheduleViewport(state: InkHistoryRenderState) {
        if (!state.renderPageBackgrounds) return
        syncSimpleRendererMode()
        if (PdfRendererModeSelector.current() == PdfRendererMode.SIMPLE) {
            scheduleSimpleViewport(state)
            return
        }
        simpleCoordinator?.clearDemand()
        val coordinator = PdfRenderCoordinator.shared(applicationContext) ?: return
        val prefetchEnvironment = PdfPrefetchEnvironmentPolicy.resolve(state.prefetchEnvironment)
        if (state.deferCacheMisses) {
            coordinator.cancelNearHighWork(state.pdfViewportId)
            return
        }
        val noteId = state.noteId ?: return
        val layout = state.pageLayout ?: return
        val viewport = state.viewportRect ?: return
        val centerPageIndex = layout.nearestPageSpecForCanvasY(viewport.centerY())?.index ?: return
        coordinator.updateViewportContext(
            noteId = noteId,
            currentCanvasPageIndex = centerPageIndex,
            scrollDirection = state.scrollDirection,
            isFastScrolling = state.pdfMotion.state == PdfViewportMotionState.FAR_OR_FAST_MOVE,
            isInteracting = state.pdfMotion.state != PdfViewportMotionState.SETTLED,
            stableRenderScale = state.stableRenderScale,
            generation = state.viewportGeneration,
            viewportId = state.pdfViewportId,
        )
        if (state.pdfMotion.state != PdfViewportMotionState.SETTLED) {
            // Keep already-admitted visible HIGH work alive across pan generations.
            // It can cover the overlapping portion of the moving viewport; only
            // speculative HIGH work is safe to discard here.
            coordinator.cancelViewportHighQualityWork(viewportId = state.pdfViewportId, includeForeground = false)
        }

        val visibleSpecs = layout.visiblePageSpecs(viewport)
        val scheduleSignature = "${state.pdfMotion.state}|${state.pdfMotion.anchorPageIndex}|$centerPageIndex|${state.pdfMotion.pageDistance}|${state.pdfMotion.screenfulDistance.toBits()}|${state.pdfMotion.pagesPerSecond.toBits()}|${state.viewportGeneration}"
        if (scheduleSignature != lastPdfScheduleSignature && BuildConfig.DEBUG && Log.isLoggable(TAG, Log.DEBUG)) {
            lastPdfScheduleSignature = scheduleSignature
            Log.d(
                TAG,
                "pdfPlan state=${state.pdfMotion.state} anchor=${state.pdfMotion.anchorPageIndex} current=$centerPageIndex pageDistance=${state.pdfMotion.pageDistance} screenfulDistance=${state.pdfMotion.screenfulDistance} pagesPerSecond=${state.pdfMotion.pagesPerSecond} generation=${state.viewportGeneration}",
            )
        }
        val motionPlan = PdfViewportMotionQualityPolicy.planFor(state.pdfMotion.state)
        val refinementPages = state.pdfHighQualityAllowedPages
        // A visible fallback is always admitted before refinement. This makes a
        // cold-cache frame converge to content instead of blank paper.
        visibleSpecs.forEach { spec ->
            val requestData = resolvePageRequestData(state, spec.index) ?: return@forEach
            val mediumScale = PdfQualityScalePolicy.scaleFor(PdfRenderQuality.MEDIUM, state.viewportTransform.safeScale)
            val medium = buildMediumQualityWholePageRequest(
                noteId, spec.index, requestData.sourcePath, requestData.sourceFile,
                requestData.sourcePageIndex, requestData.pageRectLocal, state.pdfViewportId,
                visible = true, nearVisible = true, requestedScale = mediumScale,
            )
            val lowScale = PdfQualityScalePolicy.scaleFor(PdfRenderQuality.LOW, state.viewportTransform.safeScale)
            val low = buildLowQualityWholePageRequest(
                noteId, spec.index, requestData.sourcePath, requestData.sourceFile,
                requestData.sourcePageIndex, requestData.pageRectLocal, state.pdfViewportId,
                visible = true, nearVisible = true, requestedScale = lowScale,
            )
            if (coordinator.peekSnapshot(medium) == null && coordinator.peekSnapshot(low) == null) {
                val mediumMotionFallbackAdmitted =
                    state.pdfMotion.state != PdfViewportMotionState.FAR_OR_FAST_MOVE ||
                        coordinator.shouldAdmitMediumMotionFallback(medium, state.pdfMotion.pagesPerSecond)
                val fallbackPlan = PdfViewportMotionQualityPolicy.planFor(
                    state.pdfMotion.state,
                    mediumMotionFallbackAdmitted = mediumMotionFallbackAdmitted,
                )
                PdfVisibleFallbackPlanPolicy.qualitiesFor(fallbackPlan.preferredVisibleFallback).forEach { quality ->
                    requestPdfSnapshot(coordinator, if (quality == PdfRenderQuality.LOW) low else medium)
                }
            }
        }

        if (state.pdfMotion.state in setOf(
                PdfViewportMotionState.FAR_OR_FAST_MOVE,
                PdfViewportMotionState.ZOOM_UNSETTLED,
                PdfViewportMotionState.REALTIME_INK,
            )
        ) {
            coordinator.cancelNearHighWork(state.pdfViewportId, includeVisible = false)
        }

        var settledHighQualityBarrierOpen = state.pdfMotion.state != PdfViewportMotionState.SETTLED
        when (state.pdfMotion.state) {
            PdfViewportMotionState.SETTLED -> {
                val highScheduleStats = if (coordinator.hasCompletePublishedVisibleHighQualityDemand(state.pdfViewportId)) {
                    // The draw pass already published complete current HIGH coverage. Avoid
                    // issuing cache-hit requests merely because another UI event woke planning.
                    PdfTileScheduleStats()
                } else {
                    scheduleVisibleTiles(
                        state, coordinator, refinementPages,
                        motionPlan.refinementQuality ?: return, motionPlan.visibleRefinementLimit,
                        maxScheduleAttemptsPerPage = motionPlan.visibleRefinementLimit * 8,
                        stopOnRejected = true,
                    )
                }
                // A settled viewport owns the foreground HIGH barrier.  Do not let guard-band or
                // nearby work compete with it when this pass made no final coverage progress.
                val highQualityBarrierOpen = PdfVisibleHighQualityBarrierPolicy.allowsSpeculativeWork(
                    scheduleStats = highScheduleStats,
                    hasOutstandingDemand = coordinator.hasOutstandingVisibleHighQualityDemand(state.pdfViewportId),
                )
                settledHighQualityBarrierOpen = highQualityBarrierOpen
                if (highQualityBarrierOpen) {
                    coordinator.clearVisibleHighQualityRetriesIfComplete(state.pdfViewportId)
                    scheduleIdleGuardBand(state, coordinator, prefetchEnvironment)
                    if (prefetchEnvironment.allowsSpeculative(PdfRenderQuality.NEAR_HIGH)) {
                        scheduleNearbyNearHighBands(state, coordinator, centerPageIndex)
                    }
                }
            }
            PdfViewportMotionState.SMALL_MOVE,
            PdfViewportMotionState.MEDIUM_MOVE -> {
                scheduleVisibleTiles(
                    state, coordinator, refinementPages,
                    motionPlan.refinementQuality ?: return, motionPlan.visibleRefinementLimit,
                    maxScheduleAttemptsPerPage = motionPlan.visibleRefinementLimit * 8,
                    stopOnRejected = true,
                )
            }
            PdfViewportMotionState.FAR_OR_FAST_MOVE -> Unit
            PdfViewportMotionState.ZOOM_UNSETTLED,
            PdfViewportMotionState.REALTIME_INK -> Unit
        }
        // On a settled viewport, lower-priority whole-page prefetch starts only after the visible
        // HIGH barrier opens. Moving viewports retain their motion policy and may use the bounded
        // nearby fallback path.
        if (settledHighQualityBarrierOpen) {
            prefetchNearbyWholePages(state, coordinator, noteId, centerPageIndex, motionPlan, prefetchEnvironment)
        }
    }

    private data class PdfPageRequestData(
        val sourcePath: String,
        val sourceFile: File,
        val sourcePageIndex: Int,
        val pageRectDocument: RectF,
        val pageRectLocal: RectF,
    )

    private fun resolvePageRequestData(state: InkHistoryRenderState, pageIndex: Int): PdfPageRequestData? {
        val noteId = state.noteId ?: return null
        val layout = state.pageLayout ?: return null
        val spec = layout.pageSpec(pageIndex) ?: return null
        val content = spec.content
        if (content.type != PageContentType.PDF) return null
        val sourcePath = content.sourcePath?.takeIf(String::isNotBlank) ?: return null
        val sourceFile = resolveSourceFile(state.noteContentFileStore, noteId, sourcePath)?.takeIf(File::exists) ?: return null
        val pageRect = layout.pageRect(spec)
        return PdfPageRequestData(
            sourcePath,
            sourceFile,
            content.sourcePageIndex,
            pageRect,
            RectF(0f, 0f, pageRect.width(), pageRect.height()),
        )
    }

    /**
     * Phase 6 event-only Simple Tile producer. The canvas draw path performs cache reads only;
     * every BASE/HIGH raster request starts from this viewport event.
     */
    private fun scheduleSimpleViewport(state: InkHistoryRenderState) {
        val coordinator = simpleCoordinator ?: return
        val noteId = state.noteId ?: return
        val layout = state.pageLayout ?: return
        val viewport = state.viewportRect ?: return
        if (state.deferCacheMisses) {
            coordinator.clearDemand()
            return
        }

        if (layout.visiblePageSpecs(viewport).none { spec ->
                resolvePageRequestData(state, spec.index) != null
            }
        ) {
            coordinator.clearDemand()
            return
        }

        val visibleBase = ArrayList<PdfSimpleRasterRequest>()
        val visibleHigh = ArrayList<PdfSimpleRasterRequest>()
        val guardHigh = ArrayList<PdfSimpleRasterRequest>()
        val nearPageBase = ArrayList<PdfSimpleRasterRequest>()
        val scheduledPages = ArrayList<SimpleScheduledPage>()
        val requiredScale = PdfRenderScalePolicy.targetScale(state.stableRenderScale)
        val motionPlan = PdfSimpleMotionPolicy.planFor(state.pdfMotion.state)
        val selectedBucket = simpleStableScaleBucket.selectForScheduling(
            requiredPhysicalScale = requiredScale,
            holdStableBucket = motionPlan.holdStableScaleBucket,
            pressureBucket = simplePressureBucket,
        )
        val guardDirection = simpleGuardDirection(state.scrollDirection)
        val visiblePageIndices = layout.visiblePageSpecs(viewport).map { it.index }

        layout.visiblePageSpecs(viewport).forEach { spec ->
            val data = resolvePageRequestData(state, spec.index) ?: return@forEach
            val visibleDocument = RectF(data.pageRectDocument)
            if (!visibleDocument.intersect(viewport)) return@forEach
            val identity = PdfPageIdentity(noteId, data.sourcePath, data.sourcePageIndex)
            val sourceRevision = PdfSourceRevision.from(data.sourceFile)
            val pageLocal = PdfPageTileRect(0f, 0f, data.pageRectLocal.width(), data.pageRectLocal.height())
            val visibleLocal = PdfPageTileRect(
                left = visibleDocument.left - data.pageRectDocument.left,
                top = visibleDocument.top - data.pageRectDocument.top,
                right = visibleDocument.right - data.pageRectDocument.left,
                bottom = visibleDocument.bottom - data.pageRectDocument.top,
            )
            visibleBase += PdfSimpleRasterRequest.base(
                key = PdfBaseKey(identity, sourceRevision),
                sourceFile = data.sourceFile,
                pageWidthPoints = pageLocal.width,
                pageHeightPoints = pageLocal.height,
            )
            val planned = PdfTilePlanner.plan(
                pageRect = pageLocal,
                visiblePageRect = visibleLocal,
                identity = identity,
                sourceRevision = sourceRevision,
                scaleBucketId = selectedBucket,
                guardPolicy = motionPlan.guardPolicy,
                guardDirection = guardDirection,
            )
            val plannedVisibleHigh = planned.visibleTileKeys.map { key ->
                PdfSimpleRasterRequest.highTile(key, data.sourceFile, pageLocal)
            }
            visibleHigh += when {
                motionPlan.enqueueNewVisibleHigh -> plannedVisibleHigh
                motionPlan.retainPendingVisibleHigh -> PdfSimpleMotionPolicy.pendingVisibleHigh(
                    planned = plannedVisibleHigh,
                    stateForKey = coordinator::state,
                )
                else -> emptyList()
            }
            guardHigh += planned.guardTileKeys.map { key ->
                PdfSimpleRasterRequest.highTile(key, data.sourceFile, pageLocal)
            }
            scheduledPages += SimpleScheduledPage(
                sourcePath = data.sourcePath,
                sourcePageIndex = data.sourcePageIndex,
                scaleBucket = selectedBucket,
                visibleHighKeys = planned.visibleTileKeys,
            )
        }

        if (motionPlan.prefetchAdjacentBase) {
            val firstVisible = visiblePageIndices.minOrNull()
            val lastVisible = visiblePageIndices.maxOrNull()
            val demandedBaseKeys = visibleBase.mapTo(LinkedHashSet()) { it.key }
            listOfNotNull(firstVisible?.minus(1), lastVisible?.plus(1))
                .filter { it in 0 until layout.pageCount && it !in visiblePageIndices }
                .distinct()
                .forEach { pageIndex ->
                    val data = resolvePageRequestData(state, pageIndex) ?: return@forEach
                    val identity = PdfPageIdentity(noteId, data.sourcePath, data.sourcePageIndex)
                    val key = PdfBaseKey(identity, PdfSourceRevision.from(data.sourceFile))
                    if (!demandedBaseKeys.add(key)) return@forEach
                    nearPageBase += PdfSimpleRasterRequest.base(
                        key = key,
                        sourceFile = data.sourceFile,
                        pageWidthPoints = data.pageRectLocal.width(),
                        pageHeightPoints = data.pageRectLocal.height(),
                    )
                }
        }

        coordinator.publishDemand(
            PdfSimpleTileDemand(
                revision = nextSimpleDemandRevision(),
                visibleBase = visibleBase,
                visibleHigh = visibleHigh,
                guardHigh = guardHigh,
                nearPageBase = nearPageBase,
            ),
        )
        // A fully warm demand has no ResourceReady callback. Request a draw through the existing
        // UI bridge so the draw-only path and its diagnostics reflect the newly published plan.
        if (BuildConfig.DEBUG) {
            scheduledPages.forEach { page ->
                publishSimpleDrawDiagnostics(
                    noteId = noteId,
                    sourcePath = page.sourcePath,
                    sourcePageIndex = page.sourcePageIndex,
                    viewportId = state.pdfViewportId,
                    viewportGeneration = state.viewportGeneration,
                    motionState = state.pdfMotion.state,
                    scaleBucket = page.scaleBucket,
                    targetScale = requiredScale,
                    visibleTileCount = page.visibleHighKeys.size,
                    cachedVisibleTileCount = page.visibleHighKeys.count { coordinator.getHigh(it) != null },
                )
            }
        }
        onSimplePdfDemandPublished?.invoke()
    }

    private fun nextSimpleDemandRevision(): Long {
        simpleDemandRevision += 1L
        return simpleDemandRevision
    }

    private fun simpleGuardDirection(scrollDirection: ScrollDirection): PdfTileGuardDirection = when (scrollDirection) {
        ScrollDirection.Up -> PdfTileGuardDirection.TOP
        ScrollDirection.Down -> PdfTileGuardDirection.BOTTOM
        ScrollDirection.None -> PdfTileGuardDirection.NONE
    }

    private fun onSimpleResourceReady(event: PdfSimpleResourceReady) {
        simpleCacheRevision += 1L
        // Guard completions warm cache only; they must not republish the same viewport demand.
        if (event.demandRevision == simpleDemandRevision) {
            // This callback is dispatched after cache admission, never from Canvas.onDraw(). The
            // existing public coordinator receives the wake-up through the state callback below.
            onSimplePdfResourceReady?.invoke()
        }
    }

    private fun onSimplePressureReplan(replan: PdfSimplePressureReplan) {
        if (replan.suggestedScaleBucket == null ||
            replan.demandRevision != simpleDemandRevision ||
            replan.demandRevision == simpleLastPressureReplanRevision
        ) return
        simpleLastPressureReplanRevision = replan.demandRevision
        simplePressureBucket = replan.suggestedScaleBucket
        Log.w(TAG, "simplePdfPressureReplan demandRevision=${replan.demandRevision} bucket=${replan.suggestedScaleBucket}")
        // The coordinator intentionally pauses HIGH work until new demand arrives. Route that
        // one republish through the UI control plane rather than scheduling from this callback.
        onSimplePdfPressureReplan?.invoke()
    }

    private fun syncSimpleRendererMode() {
        val mode = PdfRendererModeSelector.current()
        if (simpleLastMode == mode) return
        simpleLastMode = mode
        simplePressureBucket = null
        simpleStableScaleBucket.reset()
        simpleLastPressureReplanRevision = Long.MIN_VALUE
        simpleCoordinator?.clearDemand()
        if (BuildConfig.DEBUG && Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(TAG, "pdfRendererMode mode=$mode")
        }
    }

    private fun scheduleVisibleTiles(
        state: InkHistoryRenderState,
        coordinator: PdfRenderCoordinator,
        pageIndices: List<Int>,
        quality: PdfRenderQuality,
        limit: Int,
        requestClass: PdfRenderRequestClass = if (quality == PdfRenderQuality.HIGH) {
            PdfRenderRequestClass.VISIBLE_FOREGROUND
        } else {
            PdfRenderRequestClass.MOTION_REFINEMENT
        },
        highQualityWorkingSetViewport: RectF? = null,
        maxScheduleAttemptsPerPage: Int = Int.MAX_VALUE,
        stopOnRejected: Boolean = false,
    ): PdfTileScheduleStats {
        val viewport = state.viewportRect ?: return PdfTileScheduleStats()
        val noteId = state.noteId ?: return PdfTileScheduleStats()
        val scale = PdfQualityScalePolicy.scaleFor(quality, state.viewportTransform.safeScale)
        var submitted = 0
        var totalStats = PdfTileScheduleStats()
        val totalSubmissionLimit = if (quality == PdfRenderQuality.HIGH) {
            limit * pageIndices.size.coerceAtLeast(1)
        } else {
            limit
        }
        for (pageIndex in pageIndices) {
            if (submitted >= totalSubmissionLimit) break
            val data = resolvePageRequestData(state, pageIndex) ?: continue
            val visibleDocument = RectF(data.pageRectDocument)
            if (!visibleDocument.intersect(viewport)) continue
            val visibleLocal = RectF(
                visibleDocument.left - data.pageRectDocument.left,
                visibleDocument.top - data.pageRectDocument.top,
                visibleDocument.right - data.pageRectDocument.left,
                visibleDocument.bottom - data.pageRectDocument.top,
            )
            val workingSet = if (quality == PdfRenderQuality.HIGH) {
                val referenceDocument = RectF(data.pageRectDocument)
                if (!referenceDocument.intersect(highQualityWorkingSetViewport ?: viewport)) continue
                val referenceLocal = RectF(
                    referenceDocument.left - data.pageRectDocument.left,
                    referenceDocument.top - data.pageRectDocument.top,
                    referenceDocument.right - data.pageRectDocument.left,
                    referenceDocument.bottom - data.pageRectDocument.top,
                )
                resolveHighQualityWorkingSet(
                    state = state,
                    coordinator = coordinator,
                    noteId = noteId,
                    pageRect = data.pageRectLocal,
                    visibleRect = referenceLocal,
                )
            } else {
                null
            }
            val pageSubmissionLimit = minOf(limit, workingSet?.maxTileSubmissionsPerPass ?: limit)
            val budget = PdfTileSubmissionBudget(
                maxAccepted = pageSubmissionLimit,
                maxAttempts = maxScheduleAttemptsPerPage,
                stopOnRejected = stopOnRejected,
            )
            val renderScale = workingSet?.actualScale ?: scale
            val targetScale = workingSet?.requiredScale
                ?: if (quality == PdfRenderQuality.HIGH) scale else PdfRenderScalePolicy.targetScale(state.viewportTransform.safeScale)
            val tileSize = workingSet?.tileSizePx ?: 512
            val pageIdentity = PdfPageIdentity(noteId, data.sourcePath, data.sourcePageIndex)
            val pageSourceRevision = PdfSourceRevision.from(data.sourceFile)
            val pageCoverageIndex = if (quality == PdfRenderQuality.NEAR_HIGH) {
                coordinator.capturePageCoverageIndex(pageIdentity, pageSourceRevision)
            } else {
                null
            }
            val tiles = visibleRectTiles(data.pageRectLocal, visibleLocal, renderScale, tileSize)
                .sortedBy { tile ->
                    val dx = tile.centerX() - visibleLocal.centerX()
                    val dy = tile.centerY() - visibleLocal.centerY()
                    dx * dx + dy * dy
                }
            for (tile in tiles) {
                if (submitted >= totalSubmissionLimit || !budget.canAttempt()) break
                val request = buildRenderRequest(
                    canvasPageIndex = pageIndex,
                    noteId = noteId,
                    sourcePath = data.sourcePath,
                    sourceFile = data.sourceFile,
                    viewportId = state.pdfViewportId,
                    sourcePageIndex = data.sourcePageIndex,
                    identity = pageIdentity,
                    sourceRevision = pageSourceRevision,
                    pageRect = data.pageRectLocal,
                    visibleRect = tile,
                    renderScale = renderScale,
                    targetScale = targetScale,
                    quality = quality,
                    visible = requestClass == PdfRenderRequestClass.VISIBLE_FOREGROUND ||
                        requestClass == PdfRenderRequestClass.MOTION_REFINEMENT,
                    requestClass = requestClass,
                ) ?: continue
                if (quality == PdfRenderQuality.NEAR_HIGH &&
                    (pageCoverageIndex?.resolveNearHighQuality(request)?.isComplete == true ||
                        !coordinator.shouldAdmitMotionRefinement(request, state.pdfMotion.pagesPerSecond))
                ) {
                    continue
                }
                val result = requestPdfSnapshot(coordinator, request)
                budget.record(result)
                if (result.status == PdfSnapshotRequestStatus.ENQUEUED) {
                    submitted++
                }
            }
            totalStats += budget.snapshot()
        }
        logPdfTileScheduleIfNeeded(
            requestClass = requestClass,
            quality = quality,
            pageCount = pageIndices.size,
            stats = totalStats,
            viewportGeneration = state.viewportGeneration,
            historyFrameId = state.historyFrameId,
        )
        return totalStats
    }

    private fun requestPdfSnapshot(
        coordinator: PdfRenderCoordinator,
        request: PdfRenderRequest,
    ): PdfSnapshotRequestResult {
        // Coordinator owns exact-cache, queued, and in-flight de-duplication.  Never memoize an
        // ENQUEUED/IN_FLIGHT/COOLDOWN/REJECTED result here: those statuses are observations of a
        // changing scheduler, not stable properties of this history frame.
        return coordinator.requestSnapshot(request)
    }

    private fun scheduleIdleGuardBand(
        state: InkHistoryRenderState,
        coordinator: PdfRenderCoordinator,
        environment: PdfPrefetchEnvironmentPlan,
    ) {
        val viewport = state.viewportRect ?: return
        if (coordinator.hasOutstandingVisibleHighQualityDemand(state.pdfViewportId)) return
        val layout = state.pageLayout ?: return
        val expanded = RectF(
            viewport.left - viewport.width() * 0.55f,
            viewport.top - viewport.height() * 0.55f,
            viewport.right + viewport.width() * 0.55f,
            viewport.bottom + viewport.height() * 0.55f,
        )
        val guardPlan = PdfIdleGuardBandPolicy.resolve(state.viewportTransform.safeScale)
        if (!environment.allowsSpeculative(guardPlan.quality)) return
        val guardPages = if (guardPlan.quality == PdfRenderQuality.HIGH) {
            // Keep HIGH guard keys on the same per-page grid as the current onDraw viewport.
            layout.visiblePageSpecs(viewport).map { it.index }
        } else {
            layout.visiblePageSpecs(expanded).map { it.index }
        }
        if (guardPages.isNotEmpty()) scheduleVisibleTiles(
            state.copy(viewportRect = expanded),
            coordinator,
            guardPages,
            guardPlan.quality,
            guardPlan.tileLimit,
            PdfRenderRequestClass.IDLE_GUARD_BAND,
            highQualityWorkingSetViewport = if (guardPlan.quality == PdfRenderQuality.HIGH) viewport else null,
            maxScheduleAttemptsPerPage = guardPlan.tileLimit * IDLE_GUARD_BAND_ATTEMPT_MULTIPLIER,
            stopOnRejected = true,
        )
    }

    private fun scheduleNearbyNearHighBands(
        state: InkHistoryRenderState,
        coordinator: PdfRenderCoordinator,
        centerPageIndex: Int,
    ) {
        if (coordinator.hasOutstandingVisibleHighQualityDemand(state.pdfViewportId)) return
        val layout = state.pageLayout ?: return
        val noteId = state.noteId ?: return
        val scale = PdfQualityScalePolicy.scaleFor(PdfRenderQuality.NEAR_HIGH, state.viewportTransform.safeScale)
        val bandHeight = (state.viewportRect?.height() ?: 0f).coerceAtLeast(1f)
        var submitted = 0
        val directionSign = when (state.scrollDirection) {
            ScrollDirection.Down -> 1
            ScrollDirection.Up -> -1
            ScrollDirection.None -> 1
        }
        val candidates = buildList {
            for (distance in 1..3) add(centerPageIndex + distance * directionSign)
            for (distance in 1..3) add(centerPageIndex - distance * directionSign)
        }.filter { it in 0 until layout.pageCount }.distinct()
        candidates.forEach { pageIndex ->
            if (submitted >= 2) return
            val data = resolvePageRequestData(state, pageIndex) ?: return@forEach
            val local = data.pageRectLocal
            val band = if (pageIndex > centerPageIndex) {
                RectF(0f, 0f, local.width(), minOf(local.height(), bandHeight))
            } else {
                RectF(0f, (local.height() - bandHeight).coerceAtLeast(0f), local.width(), local.height())
            }
            visibleRectTiles(local, band, scale, 512).take(1).forEach { tile ->
                val request = buildRenderRequest(
                    canvasPageIndex = pageIndex,
                    noteId = noteId,
                    sourcePath = data.sourcePath,
                    sourceFile = data.sourceFile,
                    viewportId = state.pdfViewportId,
                    sourcePageIndex = data.sourcePageIndex,
                    pageRect = local,
                    visibleRect = tile,
                    renderScale = scale,
                    targetScale = PdfRenderScalePolicy.targetScale(state.viewportTransform.safeScale),
                    quality = PdfRenderQuality.NEAR_HIGH,
                    visible = false,
                    requestClass = PdfRenderRequestClass.NEARBY_PREFETCH,
                ) ?: return@forEach
                if (coordinator.prefetchIfAccepted(request)) submitted++
            }
        }
    }

    /** Shared by HIGH scheduling and onDraw so their cache-key grid inputs cannot diverge. */
    private fun resolveHighQualityWorkingSet(
        state: InkHistoryRenderState,
        coordinator: PdfRenderCoordinator,
        noteId: Long,
        pageRect: RectF,
        visibleRect: RectF,
    ): com.lavacrafter.notes.ink.pdf.PdfViewportWorkingSet {
        val planned = PdfViewportWorkingSetPolicy.resolve(
            visiblePageLocal = PdfPageTileRect(
                visibleRect.left - pageRect.left,
                visibleRect.top - pageRect.top,
                visibleRect.right - pageRect.left,
                visibleRect.bottom - pageRect.top,
            ),
            pageWidthPoints = pageRect.width(),
            pageHeightPoints = pageRect.height(),
            requestedRenderScale = PdfRenderScalePolicy.targetScale(state.renderScaleBucket ?: 1f),
            highQualityBudgetBytes = coordinator.highQualityCacheBudgetBytes(),
            visiblePageCount = state.pdfHighQualityAllowedPages.size.coerceAtLeast(1),
            activeViewportCount = coordinator.activeViewportCount(noteId),
        )
        return planned.copy(
            tileSizePx = coordinator.constrainHighQualityTileSize(
                state.pdfViewportId,
                planned.requiredScale,
                planned.tileSizePx,
            ),
        )
    }

    fun renderPage(
        canvas: Canvas,
        pageIndex: Int,
        pageRect: RectF,
        viewportRect: RectF?,
        state: InkHistoryRenderState,
    ) {
        syncSimpleRendererMode()
        if (PdfRendererModeSelector.current() == PdfRendererMode.SIMPLE) {
            renderSimplePdfPage(canvas, pageIndex, pageRect, viewportRect, state)
            return
        }
        val pageContent = state.pageLayout?.pageSpec(pageIndex)?.content
            ?: state.pageContentsByPageIndex[pageIndex]
        val coordinator = PdfRenderCoordinator.shared(applicationContext)
        val bitmapDrawPass = coordinator?.acquireBitmapDrawPass()

        try {
            drawPaperBackground(canvas, pageRect)

        pageContent?.background?.let { background ->
            drawPageTemplate(canvas, pageRect, background)
        }

        if (pageContent?.type != PageContentType.PDF) {
            return
        }

        if (!pageContent.background.hasVerifiedPdfSourceMetrics(pageRect.width(), pageRect.height())) {
            drawUnreadablePdfPlaceholder(canvas, pageRect)
            return
        }

        val noteId = state.noteId
        val sourcePath = pageContent.sourcePath
        if (!BuildConfig.ENABLE_PDF_BACKEND || coordinator == null || noteId == null || sourcePath.isNullOrBlank()) {
            return
        }

        val sourceFile = resolveSourceFile(state.noteContentFileStore, noteId, sourcePath)
        if (sourceFile == null || !sourceFile.exists()) {
            Log.w(TAG, "Unable to resolve PDF source for noteId=$noteId sourcePath=$sourcePath")
            return
        }
        val visibleRect = visibleRectForPage(pageRect, viewportRect) ?: return

        val identity = PdfPageIdentity(noteId, sourcePath, pageContent.sourcePageIndex)
        val expectedWidth = pageContent.background.pdfSourceWidth ?: return
        val expectedHeight = pageContent.background.pdfSourceHeight ?: return
        when (coordinator.validateSource(identity, sourceFile, expectedWidth, expectedHeight)) {
            PdfSourceValidationStatus.PENDING -> {
                drawRetainedOrLoadingPdf(
                    canvas = canvas,
                    pageRect = pageRect,
                    visibleRect = visibleRect,
                    coordinator = coordinator,
                    viewportId = state.pdfViewportId,
                    identity = identity,
                    sourceFile = sourceFile,
                    canvasPageIndex = pageIndex,
                    displayScale = state.viewportTransform.safeScale,
                )
                return
            }
            PdfSourceValidationStatus.INVALID -> {
                drawUnreadablePdfPlaceholder(canvas, pageRect)
                return
            }
            PdfSourceValidationStatus.VALID -> Unit
        }

        val workingSet = resolveHighQualityWorkingSet(
            state = state,
            coordinator = coordinator,
            noteId = noteId,
            pageRect = pageRect,
            visibleRect = visibleRect,
        )
        val resolvedHighQualityScale = workingSet.actualScale

        val renderRequest = buildRenderRequest(
            canvasPageIndex = pageIndex,
            noteId = noteId,
            sourcePath = sourcePath,
            sourceFile = sourceFile,
            viewportId = state.pdfViewportId,
            sourcePageIndex = pageContent.sourcePageIndex,
            pageRect = pageRect,
            visibleRect = visibleRect,
            renderScale = resolvedHighQualityScale,
            targetScale = workingSet.requiredScale,
        ) ?: return
        if (!renderRequest.visible && !renderRequest.nearVisible) {
            return
        }

        val pdfZoomingOutActive = state.pdfZoomingOutActive
        val policy = PdfRenderPolicy.resolve(
            isInteracting = state.isInteracting,
            isFastScrolling = state.isFastScrolling,
            preferLowQualityPdf = state.preferLowQualityPdf,
            pdfZoomingOutActive = pdfZoomingOutActive,
            viewportScaleUnsettled = state.viewportScaleUnsettled,
            allowHighQualityRequests = state.pdfHighQualityAllowedPages.contains(pageIndex),
            deferCacheMisses = state.deferCacheMisses,
            motionState = state.pdfMotion.state,
        )

        logPdfDrawDecisionIfNeeded(
            noteId = noteId,
            sourcePath = sourcePath,
            sourcePageIndex = pageContent.sourcePageIndex,
            renderScaleBucket = state.renderScaleBucket ?: 1f,
            stableRenderScale = state.stableRenderScale,
            viewportGeneration = state.viewportGeneration,
            isInteracting = state.isInteracting,
            isFastScrolling = state.isFastScrolling,
            preferLowQualityPdf = state.preferLowQualityPdf,
            pdfZoomingOutActive = pdfZoomingOutActive,
            viewportScaleUnsettled = state.viewportScaleUnsettled,
            policy = policy,
            visibleRect = visibleRect,
            tileCount = if (policy.mayRequestHighQualityViewportTiles) {
                visibleRectTiles(pageRect, visibleRect, resolvedHighQualityScale, workingSet.tileSizePx).size
            } else {
                0
            },
        )

        drawPdfPage(
            canvas = canvas,
            pageRect = pageRect,
            coordinator = coordinator,
            noteId = noteId,
            sourcePath = sourcePath,
            sourceFile = sourceFile,
            identity = renderRequest.identity,
            sourceRevision = renderRequest.sourceRevision,
            sourcePageIndex = pageContent.sourcePageIndex,
            canvasPageIndex = pageIndex,
            visibleRect = visibleRect,
            actualScaleBucket = renderRequest.actualScaleBucket,
            requiredScaleBucket = renderRequest.requiredScaleBucket,
            tileSizePx = workingSet.tileSizePx,
            viewportId = state.pdfViewportId,
            viewportGeneration = state.viewportGeneration,
            motionState = state.pdfMotion.state,
            sceneGeneration = state.sceneGeneration,
            historyFrameId = state.historyFrameId,
            isFastScrolling = state.isFastScrolling,
            policy = policy,
            onCacheMissDeferred = state.onCacheMissDeferred,
            onPdfHighQualityCatchUpNeeded = state.onPdfHighQualityCatchUpNeeded,
        )
        } finally {
            bitmapDrawPass?.close()
        }
    }

    /** Draw-only Phase 6 Simple Tile canvas path: paper, BASE, then cached visible HIGH tiles. */
    private fun renderSimplePdfPage(
        canvas: Canvas,
        pageIndex: Int,
        pageRect: RectF,
        viewportRect: RectF?,
        state: InkHistoryRenderState,
    ) {
        val pageContent = state.pageLayout?.pageSpec(pageIndex)?.content
            ?: state.pageContentsByPageIndex[pageIndex]
        val coordinator = simpleCoordinator
        val drawPass = coordinator?.acquireDrawPass()
        try {
            drawPaperBackground(canvas, pageRect)
            pageContent?.background?.let { background -> drawPageTemplate(canvas, pageRect, background) }
            if (pageContent?.type != PageContentType.PDF) return
            if (!pageContent.background.hasVerifiedPdfSourceMetrics(pageRect.width(), pageRect.height())) {
                drawUnreadablePdfPlaceholder(canvas, pageRect)
                return
            }
            val noteId = state.noteId ?: return
            val sourcePath = pageContent.sourcePath?.takeIf(String::isNotBlank) ?: return
            if (!BuildConfig.ENABLE_PDF_BACKEND || coordinator == null) return
            val sourceFile = resolveSourceFile(state.noteContentFileStore, noteId, sourcePath)
                ?.takeIf(File::exists)
                ?: return
            val visibleRect = visibleRectForPage(pageRect, viewportRect) ?: return
            val identity = PdfPageIdentity(noteId, sourcePath, pageContent.sourcePageIndex)
            val sourceRevision = PdfSourceRevision.from(sourceFile)
            val base = coordinator.getBase(PdfBaseKey(identity, sourceRevision))
            if (base != null) {
                drawSimpleBaseBitmap(canvas, base, pageRect, visibleRect)
            }

            val pageLocal = PdfPageTileRect(0f, 0f, pageRect.width(), pageRect.height())
            val visibleLocal = PdfPageTileRect(
                left = visibleRect.left - pageRect.left,
                top = visibleRect.top - pageRect.top,
                right = visibleRect.right - pageRect.left,
                bottom = visibleRect.bottom - pageRect.top,
            )
            val selectedBucket = simpleStableScaleBucket.currentForDrawing(
                requiredPhysicalScale = PdfRenderScalePolicy.targetScale(state.stableRenderScale),
                pressureBucket = simplePressureBucket,
            )
            val keys = PdfTilePlanner.plan(
                pageRect = pageLocal,
                visiblePageRect = visibleLocal,
                identity = identity,
                sourceRevision = sourceRevision,
                scaleBucketId = selectedBucket,
            ).visibleTileKeys
            logSimpleDemandDrawMismatchIfNeeded(
                coordinator = coordinator,
                identity = identity,
                drawKeys = keys,
                selectedBucket = selectedBucket,
                pageIndex = pageIndex,
                viewportRect = viewportRect,
                visibleLocal = visibleLocal,
                motionState = state.pdfMotion.state,
            )
            var highDrawCount = 0
            keys.forEach { key ->
                val snapshot = coordinator.getHigh(key) ?: return@forEach
                if (drawSimpleHighTileBitmap(canvas, snapshot, pageRect, visibleRect, pageLocal)) {
                    highDrawCount += 1
                }
            }
            publishSimpleDrawDiagnostics(
                noteId = noteId,
                sourcePath = sourcePath,
                sourcePageIndex = pageContent.sourcePageIndex,
                viewportId = state.pdfViewportId,
                viewportGeneration = state.viewportGeneration,
                motionState = state.pdfMotion.state,
                scaleBucket = selectedBucket,
                targetScale = PdfRenderScalePolicy.targetScale(state.stableRenderScale),
                visibleTileCount = keys.size,
                cachedVisibleTileCount = highDrawCount,
            )
        } finally {
            drawPass?.close()
        }
    }

    private fun drawSimpleBaseBitmap(
        canvas: Canvas,
        snapshot: PdfSimpleBitmapSnapshot<PdfBaseKey>,
        pageRect: RectF,
        visibleRect: RectF,
    ) {
        if (snapshot.bitmap.isRecycled) return
        val destination = RectF(pageRect)
        if (!destination.intersect(visibleRect)) return
        val rawSource = android.graphics.Rect(
            kotlin.math.floor((destination.left - pageRect.left) * snapshot.renderScale).toInt(),
            kotlin.math.floor((destination.top - pageRect.top) * snapshot.renderScale).toInt(),
            kotlin.math.ceil((destination.right - pageRect.left) * snapshot.renderScale).toInt(),
            kotlin.math.ceil((destination.bottom - pageRect.top) * snapshot.renderScale).toInt(),
        )
        val source = android.graphics.Rect(
            rawSource.left.coerceIn(0, snapshot.bitmap.width),
            rawSource.top.coerceIn(0, snapshot.bitmap.height),
            rawSource.right.coerceIn(0, snapshot.bitmap.width),
            rawSource.bottom.coerceIn(0, snapshot.bitmap.height),
        )
        if (source.width() <= 0 || source.height() <= 0) return
        val scale = snapshot.renderScale
        val adjusted = RectF(destination).apply {
            left += (source.left - rawSource.left) / scale
            top += (source.top - rawSource.top) / scale
            right -= (rawSource.right - source.right) / scale
            bottom -= (rawSource.bottom - source.bottom) / scale
        }
        if (adjusted.width() > 0f && adjusted.height() > 0f) {
            canvas.drawBitmap(snapshot.bitmap, source, adjusted, bitmapPaint)
        }
    }

    private fun drawSimpleHighTileBitmap(
        canvas: Canvas,
        snapshot: PdfSimpleBitmapSnapshot<PdfHighTileKey>,
        pageRect: RectF,
        visibleRect: RectF,
        pageLocal: PdfPageTileRect,
    ): Boolean {
        if (snapshot.bitmap.isRecycled) return false
        val tile = PdfTilePlanner.tileRect(pageLocal, snapshot.key) ?: return false
        val destination = RectF(
            pageRect.left + tile.left,
            pageRect.top + tile.top,
            pageRect.left + tile.right,
            pageRect.top + tile.bottom,
        )
        if (!destination.intersect(visibleRect)) return false
        val scale = snapshot.key.scaleBucketId.rasterScale
        val tileLeft = snapshot.key.tileX * PdfTilePlanner.DEFAULT_HIGH_TILE_EDGE_PX
        val tileTop = snapshot.key.tileY * PdfTilePlanner.DEFAULT_HIGH_TILE_EDGE_PX
        val rawSource = android.graphics.Rect(
            kotlin.math.floor((destination.left - pageRect.left) * scale - tileLeft).toInt(),
            kotlin.math.floor((destination.top - pageRect.top) * scale - tileTop).toInt(),
            kotlin.math.ceil((destination.right - pageRect.left) * scale - tileLeft).toInt(),
            kotlin.math.ceil((destination.bottom - pageRect.top) * scale - tileTop).toInt(),
        )
        val source = android.graphics.Rect(
            rawSource.left.coerceIn(0, snapshot.bitmap.width),
            rawSource.top.coerceIn(0, snapshot.bitmap.height),
            rawSource.right.coerceIn(0, snapshot.bitmap.width),
            rawSource.bottom.coerceIn(0, snapshot.bitmap.height),
        )
        if (source.width() <= 0 || source.height() <= 0) return false
        val adjusted = RectF(destination).apply {
            left += (source.left - rawSource.left) / scale
            top += (source.top - rawSource.top) / scale
            right -= (rawSource.right - source.right) / scale
            bottom -= (rawSource.bottom - source.bottom) / scale
        }
        if (adjusted.width() <= 0f || adjusted.height() <= 0f) return false
        canvas.drawBitmap(snapshot.bitmap, source, adjusted, bitmapPaint)
        return true
    }

    private fun publishSimpleDrawDiagnostics(
        noteId: Long,
        sourcePath: String,
        sourcePageIndex: Int,
        viewportId: Long,
        viewportGeneration: Long,
        motionState: PdfViewportMotionState,
        scaleBucket: PdfScaleBucketId,
        targetScale: Float,
        visibleTileCount: Int,
        cachedVisibleTileCount: Int,
    ) {
        if (!BuildConfig.DEBUG) return
        val coordinatorSnapshot = simpleCoordinator?.snapshot()
        PdfRenderDebugDiagnostics.publish(
            PdfRenderDebugSnapshot(
                rendererMode = PdfRendererMode.SIMPLE.name,
                noteId = noteId,
                pageIndex = sourcePageIndex,
                viewportId = viewportId,
                viewportGeneration = viewportGeneration,
                motionState = motionState.name,
                demandRevision = simpleDemandRevision,
                effectiveScale = scaleBucket.rasterScale,
                visibleTileCount = visibleTileCount,
                cachedVisibleTileCount = cachedVisibleTileCount,
                missingVisibleTileCount = (visibleTileCount - cachedVisibleTileCount).coerceAtLeast(0),
                observedUptimeMs = SystemClock.elapsedRealtime(),
                coordinatorVisibleRequiredCount = coordinatorSnapshot?.visibleRequiredCount,
                coordinatorMissingVisibleCount = coordinatorSnapshot?.missingVisibleCount,
                coordinatorGuardRequiredCount = coordinatorSnapshot?.guardRequiredCount,
                coordinatorQueuedCount = coordinatorSnapshot?.queuedCount,
                coordinatorRenderingKeyPresent = coordinatorSnapshot?.renderingKey != null,
                baseCacheEntries = coordinatorSnapshot?.baseCacheEntries,
                baseCacheBytes = coordinatorSnapshot?.baseCacheBytes,
                highCacheEntries = coordinatorSnapshot?.highCacheEntries,
                highCacheBytes = coordinatorSnapshot?.highCacheBytes,
                pressureReplanCount = coordinatorSnapshot?.pressureReplanCount,
                protectedEvictionAttemptCount = coordinatorSnapshot?.protectedEvictionAttemptCount,
                pressureReplanAwaitingRepublish = coordinatorSnapshot?.pressureReplanAwaitingRepublish,
                terminalVisibleFailureCount = coordinatorSnapshot?.terminalVisibleFailureCount,
            ),
        )
        logSimplePdfDemandIfNeeded(
            noteId = noteId,
            sourcePath = sourcePath,
            sourcePageIndex = sourcePageIndex,
            viewportId = viewportId,
            viewportGeneration = viewportGeneration,
            motionState = motionState,
            demandRevision = simpleDemandRevision,
            targetScale = targetScale,
            effectiveScale = scaleBucket.rasterScale,
            visibleTileCount = visibleTileCount,
            cachedVisibleTileCount = cachedVisibleTileCount,
            coordinatorSnapshot = coordinatorSnapshot,
        )
        logSimpleProgressIfNeeded()
    }

    private fun logSimplePdfDemandIfNeeded(
        noteId: Long,
        sourcePath: String,
        sourcePageIndex: Int,
        viewportId: Long,
        viewportGeneration: Long,
        motionState: PdfViewportMotionState,
        demandRevision: Long,
        targetScale: Float,
        effectiveScale: Float,
        visibleTileCount: Int,
        cachedVisibleTileCount: Int,
        coordinatorSnapshot: PdfSimpleCoordinatorSnapshot?,
    ) {
        val missingVisibleTileCount = (visibleTileCount - cachedVisibleTileCount).coerceAtLeast(0)
        val demandKey = "simple|$noteId|$sourcePath|$sourcePageIndex|$viewportId"
        val planSignature = listOf(
            demandRevision,
            visibleTileCount,
            targetScale,
            effectiveScale,
            coordinatorSnapshot?.pressureReplanCount,
            coordinatorSnapshot?.pressureReplanAwaitingRepublish,
        ).joinToString("|")
        val metadata = "rendererMode=SIMPLE pressureReplanCount=${coordinatorSnapshot?.pressureReplanCount} " +
            "pressureReplanAwaitingRepublish=${coordinatorSnapshot?.pressureReplanAwaitingRepublish} " +
            "coordinatorVisibleRequiredCount=${coordinatorSnapshot?.visibleRequiredCount} " +
            "coordinatorMissingVisibleCount=${coordinatorSnapshot?.missingVisibleCount}"
        val observedUptimeMs = SystemClock.elapsedRealtime()
        if (lastPdfDemandPlanSignatureByPage[demandKey] != planSignature) {
            lastPdfDemandPlanSignatureByPage[demandKey] = planSignature
            Log.d(
                TAG,
                "pdfDemand phase=plan noteId=$noteId pageIndex=$sourcePageIndex viewportId=$viewportId " +
                    "viewportGeneration=$viewportGeneration motionState=${motionState.name} demandRevision=$demandRevision " +
                    "demandPublishedUptimeMs=$observedUptimeMs targetScale=$targetScale requiredScale=$targetScale " +
                    "effectiveScale=$effectiveScale visibleTileCount=$visibleTileCount " +
                    "cachedVisibleTileCount=$cachedVisibleTileCount missingVisibleTileCount=$missingVisibleTileCount " +
                    "guardTileCount=${coordinatorSnapshot?.guardRequiredCount ?: 0} $metadata",
            )
        }
        Log.d(
            TAG,
            "pdfDemand phase=progress noteId=$noteId pageIndex=$sourcePageIndex viewportId=$viewportId " +
                "viewportGeneration=$viewportGeneration motionState=${motionState.name} demandRevision=$demandRevision " +
                "targetScale=$targetScale requiredScale=$targetScale effectiveScale=$effectiveScale " +
                "observedUptimeMs=$observedUptimeMs visibleTileCount=$visibleTileCount " +
                "cachedVisibleTileCount=$cachedVisibleTileCount missingVisibleTileCount=$missingVisibleTileCount " +
                "guardTileCount=${coordinatorSnapshot?.guardRequiredCount ?: 0} $metadata",
        )
        if (visibleTileCount > 0 && cachedVisibleTileCount >= visibleTileCount && missingVisibleTileCount == 0) {
            Log.d(
                TAG,
                "pdfDemand phase=complete noteId=$noteId pageIndex=$sourcePageIndex viewportId=$viewportId " +
                    "viewportGeneration=$viewportGeneration motionState=${motionState.name} demandRevision=$demandRevision " +
                    "targetScale=$targetScale requiredScale=$targetScale effectiveScale=$effectiveScale " +
                    "observedUptimeMs=$observedUptimeMs visibleTileCount=$visibleTileCount " +
                    "cachedVisibleTileCount=$cachedVisibleTileCount missingVisibleTileCount=$missingVisibleTileCount " +
                    "guardTileCount=${coordinatorSnapshot?.guardRequiredCount ?: 0} $metadata",
            )
        }
    }

    private fun logSimpleProgressIfNeeded() {
        val snapshot = simpleCoordinator?.snapshot() ?: return
        val signature = listOf(
            simpleDemandRevision,
            snapshot.visibleRequiredCount,
            snapshot.missingVisibleCount,
            snapshot.queuedCount,
            snapshot.renderingKey != null,
            snapshot.pressureReplanCount,
            snapshot.pressureReplanAwaitingRepublish,
            snapshot.terminalVisibleFailureCount,
        ).joinToString("|")
        if (signature == lastSimpleStateSignature) return
        lastSimpleStateSignature = signature
        if (BuildConfig.DEBUG && Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(
                TAG,
                "simplePdfState mode=SIMPLE demandRevision=${snapshot.demandRevision} " +
                    "visibleRequired=${snapshot.visibleRequiredCount} missingVisible=${snapshot.missingVisibleCount} " +
                    "queued=${snapshot.queuedCount} rendering=${snapshot.renderingKey != null} " +
                    "pressureReplans=${snapshot.pressureReplanCount} " +
                    "pressureAwaitingRepublish=${snapshot.pressureReplanAwaitingRepublish} " +
                    "terminalVisibleFailures=${snapshot.terminalVisibleFailureCount}",
            )
        }
    }

    private fun logSimpleDemandDrawMismatchIfNeeded(
        coordinator: PdfSimpleTileCoordinator,
        identity: PdfPageIdentity,
        drawKeys: List<PdfHighTileKey>,
        selectedBucket: PdfScaleBucketId,
        pageIndex: Int,
        viewportRect: RectF?,
        visibleLocal: PdfPageTileRect,
        motionState: PdfViewportMotionState,
    ) {
        if (motionState == PdfViewportMotionState.ZOOM_UNSETTLED ||
            motionState == PdfViewportMotionState.REALTIME_INK ||
            motionState == PdfViewportMotionState.FAR_OR_FAST_MOVE
        ) return
        val demandKeys = coordinator.visibleHighKeys(identity)
        val onlyInDraw = drawKeys.toSet() - demandKeys
        if (onlyInDraw.isEmpty()) return
        val signature = "$identity|$selectedBucket|$onlyInDraw|$demandKeys|$simpleDemandRevision|$motionState"
        if (signature == lastSimpleDemandDrawMismatchSignature) return
        lastSimpleDemandDrawMismatchSignature = signature
        Log.w(
            TAG,
            "simplePdfDemandDrawMismatch page=$pageIndex identity=$identity bucket=$selectedBucket " +
                "onlyInDraw=$onlyInDraw onlyInDemand=${demandKeys - drawKeys.toSet()} " +
                "viewport=$viewportRect visibleLocal=$visibleLocal demandRevision=$simpleDemandRevision " +
                "motion=$motionState",
        )
    }

    private fun drawPdfPage(
        canvas: Canvas,
        pageRect: RectF,
        coordinator: PdfRenderCoordinator,
        noteId: Long,
        sourcePath: String,
        sourceFile: File,
        identity: PdfPageIdentity,
        sourceRevision: PdfSourceRevision,
        sourcePageIndex: Int,
        canvasPageIndex: Int,
        visibleRect: RectF,
        actualScaleBucket: Float,
        requiredScaleBucket: Float,
        tileSizePx: Int,
        viewportId: Long,
        viewportGeneration: Long,
        motionState: PdfViewportMotionState,
        sceneGeneration: Long,
        historyFrameId: Long,
        isFastScrolling: Boolean,
        policy: PdfRenderPolicy,
        onCacheMissDeferred: (() -> Unit)?,
        onPdfHighQualityCatchUpNeeded: ((Long) -> Unit)?,
    ) {
        val drawStartedAtNanos = if (isPdfPerformanceDiagnosticsEnabled()) {
            SystemClock.elapsedRealtimeNanos()
        } else {
            0L
        }
        val tileRects = prioritizeHighQualityTiles(
            visibleRectTiles(pageRect, visibleRect, actualScaleBucket, tileSizePx),
            visibleRect,
        )
        val highQualityRequests = tileRects.mapNotNull { tileRect ->
            buildRenderRequest(
                noteId = noteId,
                sourcePath = sourcePath,
                sourceFile = sourceFile,
                viewportId = viewportId,
                sourcePageIndex = sourcePageIndex,
                identity = identity,
                sourceRevision = sourceRevision,
                canvasPageIndex = canvasPageIndex,
                pageRect = pageRect,
                visibleRect = tileRect,
                renderScale = actualScaleBucket,
                targetScale = requiredScaleBucket,
            )
        }
        val visiblePageLocal = PdfPageTileRect(
            left = visibleRect.left - pageRect.left,
            top = visibleRect.top - pageRect.top,
            right = visibleRect.right - pageRect.left,
            bottom = visibleRect.bottom - pageRect.top,
        )
        val pageCoverageIndex = coordinator.capturePageCoverageIndex(
            identity = identity,
            sourceRevision = sourceRevision,
            targetRegion = visiblePageLocal,
        )
        val currentHighQualityCoverage = highQualityRequests.map(pageCoverageIndex::resolveHighQuality)
        val leaseKey = PdfDisplayLeaseKey(viewportId, identity)
        val previousLeaseKeys = pdfDisplayLeaseManager.current(leaseKey)
            ?.takeIf { it.sourceRevision == sourceRevision }
            ?.takeIf { it.quality == PdfRenderQuality.HIGH && it.isComplete }
            ?.bitmapKeys
            ?.filter { it.quality == PdfRenderQuality.HIGH && !it.isWholePage }
            ?.toSet()
            .orEmpty()
        val retainedPresentedKeys = pdfPresentedHighQualityRegistry.retainedKeys(
            key = leaseKey,
            sourceRevision = sourceRevision,
            visibleRegion = visiblePageLocal,
        )
        coordinator.protectVisibleHighQualityRequests(
            viewportId = viewportId,
            noteId = noteId,
            generation = viewportGeneration,
            frameId = historyFrameId,
            requests = highQualityRequests,
            retainedPresentedKeys = previousLeaseKeys + retainedPresentedKeys,
        )
        fun presentationCoverage(): com.lavacrafter.notes.ink.pdf.PdfResolvedHighQualityCoverage {
            val currentKeys = currentHighQualityCoverage.flatMapTo(linkedSetOf()) { resolved ->
                resolved.coveredRegions.map { it.snapshot.cacheKey }
            }
            return pageCoverageIndex.resolveHighQualityFromKeys(
                targetRegion = visiblePageLocal,
                keys = currentKeys + previousLeaseKeys + retainedPresentedKeys,
            )
        }
        val initialPresentationCoverage = presentationCoverage()
        val initialHighQualityComplete = initialPresentationCoverage.isComplete
        val initialUncoveredRegions = initialPresentationCoverage.uncoveredRegions
            .ifEmpty { if (initialHighQualityComplete) emptyList() else listOf(visiblePageLocal) }
        var deferredCacheMissTriggered = false
        val requestedHighQualityTiles = highQualityRequests.size
        if (policy.preferWholePageFallback) {
            val fallbackResolution = if (initialHighQualityComplete) {
                PdfFallbackResolution(null, PdfFallbackSource.NONE)
            } else {
                resolveWholePageFallbackSnapshot(
                    coordinator = coordinator,
                    noteId = noteId,
                    sourcePath = sourcePath,
                    sourceFile = sourceFile,
                    sourcePageIndex = sourcePageIndex,
                    canvasPageIndex = canvasPageIndex,
                    pageRect = pageRect,
                    viewportId = viewportId,
                    policy = policy,
                    isFastScrolling = isFastScrolling,
                    displayScale = requiredScaleBucket,
                )
            }
            if (fallbackResolution.snapshot != null) {
                coordinator.protectVisibleFallbackSnapshot(
                    viewportId = viewportId,
                    generation = viewportGeneration,
                    snapshot = fallbackResolution.snapshot,
                )
                drawFallbackCoverage(
                    canvas = canvas,
                    snapshot = fallbackResolution.snapshot,
                    pageRect = pageRect,
                    visibleRect = visibleRect,
                    uncoveredRegions = initialUncoveredRegions,
                )
            } else {
                drawLoadingPdfCoverage(canvas, pageRect, visibleRect, initialUncoveredRegions)
                if (policy.shouldDeferCacheMisses) {
                    deferredCacheMissTriggered = true
                    onCacheMissDeferred?.invoke()
                }
            }
            val presentedNearKeys = drawNearHighQualityCoverage(
                canvas, pageRect, visibleRect, pageCoverageIndex, noteId, sourcePath, sourceFile,
                sourcePageIndex, canvasPageIndex, viewportId, requiredScaleBucket,
            )
            val presentedHighKeys = drawHighQualityCoverage(
                initialPresentationCoverage.coveredRegions,
                canvas,
                pageRect,
                visibleRect,
            )
            pdfPresentedHighQualityRegistry.recordPresented(
                key = leaseKey,
                sourceRevision = sourceRevision,
                visibleRegion = visiblePageLocal,
                keys = presentedNearKeys + presentedHighKeys,
            )
            val completeTileCount = currentHighQualityCoverage.count { it.isComplete }
            val overlayResult = PdfHighQualityOverlayResult(
                drawnTileCount = completeTileCount,
                missingTileCount = (highQualityRequests.size - completeTileCount).coerceAtLeast(0),
            )
            updateDisplayLease(
                coordinator = coordinator,
                viewportId = viewportId,
                noteId = noteId,
                sourcePath = sourcePath,
                sourcePageIndex = sourcePageIndex,
                sourceFile = sourceFile,
                sceneGeneration = sceneGeneration,
                scaleBucket = actualScaleBucket,
                visiblePageLocal = visiblePageLocal,
                coverage = listOf(initialPresentationCoverage),
                fallbackResolution = fallbackResolution,
            )
            // Presented any-scale coverage is display-only. A retained lower-scale
            // tile must not suppress catch-up for the current HIGH request scale.
            val currentHighQualityComplete = currentHighQualityCoverage.isNotEmpty() &&
                currentHighQualityCoverage.all { it.isComplete }
            val catchUpReason = if (currentHighQualityComplete) null else policy.followUpCatchUpReason(
                missingHighQualityTiles = overlayResult.missingTileCount,
                requestedHighQualityTiles = requestedHighQualityTiles,
                maxHighQualityRequestsPerDraw = policy.maxHighQualityRequestsPerDraw,
                hasOutstandingVisibleHighQualityWork = coordinator.hasPendingVisibleHighQualityWork(viewportId),
            )
            if (catchUpReason != null) {
                onPdfHighQualityCatchUpNeeded?.invoke(0L)
            }
            val drawTiming = capturePdfDrawTiming(
                noteId = noteId,
                sourcePath = sourcePath,
                sourcePageIndex = sourcePageIndex,
                drawStartedAtNanos = drawStartedAtNanos,
            )
            logPdfDrawOutcomeIfNeeded(
                noteId = noteId,
                sourcePath = sourcePath,
                sourcePageIndex = sourcePageIndex,
                fallbackSource = fallbackResolution.source,
                highQualityCacheHits = overlayResult.drawnTileCount,
                missingHighQualityTiles = overlayResult.missingTileCount,
                lowRequestCount = fallbackResolution.lowRequests,
                mediumRequestCount = fallbackResolution.mediumRequests,
                highRequestCount = requestedHighQualityTiles,
                highQualitySkipReason = policy.highQualitySkipReason,
                catchUpReason = catchUpReason,
                cacheMissDeferred = deferredCacheMissTriggered,
                viewportId = viewportId,
                viewportGeneration = viewportGeneration,
                motionState = motionState,
                historyFrameId = historyFrameId,
                targetScale = requiredScaleBucket,
                effectiveScale = actualScaleBucket,
                tileSizePx = tileSizePx,
                coverageSnapshotReads = 1,
                coverageSnapshotCount = pageCoverageIndex.snapshotCount,
                highCoverageCandidates = pageCoverageIndex.highCandidateCount,
                nearHighCoverageCandidates = pageCoverageIndex.nearHighCandidateCount,
                drawDurationMs = drawTiming.durationMs,
                timingSummary = drawTiming.summary,
            )
            return
        }

        val fallbackResolution = if (initialHighQualityComplete) {
            PdfFallbackResolution(null, PdfFallbackSource.NONE)
        } else {
            resolveWholePageFallbackSnapshot(
                coordinator = coordinator,
                noteId = noteId,
                sourcePath = sourcePath,
                sourceFile = sourceFile,
                sourcePageIndex = sourcePageIndex,
                canvasPageIndex = canvasPageIndex,
                pageRect = pageRect,
                viewportId = viewportId,
                policy = policy,
                isFastScrolling = isFastScrolling,
                displayScale = requiredScaleBucket,
            )
        }
        if (fallbackResolution.snapshot != null) {
            coordinator.protectVisibleFallbackSnapshot(
                viewportId = viewportId,
                generation = viewportGeneration,
                snapshot = fallbackResolution.snapshot,
            )
            drawFallbackCoverage(
                canvas = canvas,
                snapshot = fallbackResolution.snapshot,
                pageRect = pageRect,
                visibleRect = visibleRect,
                uncoveredRegions = initialUncoveredRegions,
            )
        } else {
            drawLoadingPdfCoverage(canvas, pageRect, visibleRect, initialUncoveredRegions)
            if (policy.shouldDeferCacheMisses) {
                deferredCacheMissTriggered = true
                onCacheMissDeferred?.invoke()
            }
        }
        val wholePageFallbackKey = fallbackResolution.snapshot?.cacheKey?.takeIf { it.isWholePage }

        var highQualityCacheHits = 0
        var missingHighQualityTiles = 0
        for (index in highQualityRequests.indices) {
            // Coverage was resolved from the immutable page index above. Reusing the indexed list
            // avoids cache reads and a PdfRenderRequest-keyed Map for large visible grids.
            val highQualityCoverage = currentHighQualityCoverage[index]
            if (highQualityCoverage.isComplete) {
                highQualityCacheHits += 1
            } else {
                missingHighQualityTiles += 1
            }
            if (highQualityCoverage.coveredRegions.isEmpty() && wholePageFallbackKey == null && policy.shouldDeferCacheMisses) {
                deferredCacheMissTriggered = true
                onCacheMissDeferred?.invoke()
            }
        }
        val finalPresentationCoverage = presentationCoverage()
        val retainedMotionKeys = drawHighQualityCoverage(
            pageCoverageIndex.resolvePresentedQuality(visiblePageLocal, retainedPresentedKeys).coveredRegions,
            canvas,
            pageRect,
            visibleRect,
        )
        val presentedNearKeys = drawNearHighQualityCoverage(
            canvas, pageRect, visibleRect, pageCoverageIndex, noteId, sourcePath, sourceFile,
            sourcePageIndex, canvasPageIndex, viewportId, requiredScaleBucket,
        )
        val presentedHighKeys = drawHighQualityCoverage(
            finalPresentationCoverage.coveredRegions,
            canvas,
            pageRect,
            visibleRect,
        )
        pdfPresentedHighQualityRegistry.recordPresented(
            key = leaseKey,
            sourceRevision = sourceRevision,
            visibleRegion = visiblePageLocal,
            keys = retainedMotionKeys + presentedNearKeys + presentedHighKeys,
        )
        val finalHighQualityComplete = currentHighQualityCoverage.isNotEmpty() &&
            currentHighQualityCoverage.all { it.isComplete }
        updateDisplayLease(
            coordinator = coordinator,
            viewportId = viewportId,
            noteId = noteId,
            sourcePath = sourcePath,
            sourcePageIndex = sourcePageIndex,
            sourceFile = sourceFile,
            sceneGeneration = sceneGeneration,
            scaleBucket = actualScaleBucket,
            visiblePageLocal = visiblePageLocal,
            coverage = listOf(finalPresentationCoverage),
            fallbackResolution = fallbackResolution,
        )
        val catchUpReason = if (finalHighQualityComplete) null else policy.followUpCatchUpReason(
            missingHighQualityTiles = missingHighQualityTiles,
            requestedHighQualityTiles = requestedHighQualityTiles,
            maxHighQualityRequestsPerDraw = policy.maxHighQualityRequestsPerDraw,
            hasOutstandingVisibleHighQualityWork = coordinator.hasPendingVisibleHighQualityWork(viewportId),
        )
        if (catchUpReason != null) {
            onPdfHighQualityCatchUpNeeded?.invoke(0L)
        }
        val drawTiming = capturePdfDrawTiming(
            noteId = noteId,
            sourcePath = sourcePath,
            sourcePageIndex = sourcePageIndex,
            drawStartedAtNanos = drawStartedAtNanos,
        )
        logPdfDrawOutcomeIfNeeded(
            noteId = noteId,
            sourcePath = sourcePath,
            sourcePageIndex = sourcePageIndex,
            fallbackSource = fallbackResolution.source,
            highQualityCacheHits = highQualityCacheHits,
            missingHighQualityTiles = missingHighQualityTiles,
            lowRequestCount = fallbackResolution.lowRequests,
            mediumRequestCount = fallbackResolution.mediumRequests,
            highRequestCount = requestedHighQualityTiles,
            highQualitySkipReason = if (missingHighQualityTiles > 0) policy.highQualitySkipReason else null,
            catchUpReason = catchUpReason,
            cacheMissDeferred = deferredCacheMissTriggered,
            viewportId = viewportId,
            viewportGeneration = viewportGeneration,
            motionState = motionState,
            historyFrameId = historyFrameId,
            targetScale = requiredScaleBucket,
            effectiveScale = actualScaleBucket,
            tileSizePx = tileSizePx,
            coverageSnapshotReads = 1,
            coverageSnapshotCount = pageCoverageIndex.snapshotCount,
            highCoverageCandidates = pageCoverageIndex.highCandidateCount,
            nearHighCoverageCandidates = pageCoverageIndex.nearHighCandidateCount,
            drawDurationMs = drawTiming.durationMs,
            timingSummary = drawTiming.summary,
        )
    }

    private fun prefetchDirectionalHighQualityBand(
        coordinator: PdfRenderCoordinator,
        noteId: Long,
        sourcePath: String,
        sourceFile: File,
        sourcePageIndex: Int,
        canvasPageIndex: Int,
        pageRect: RectF,
        visibleRect: RectF,
        renderScale: Float,
        targetScale: Float,
        tileSizePx: Int,
        viewportId: Long,
        scrollDirection: ScrollDirection,
    ) {
        val visiblePageLocal = PdfPageTileRect(
            visibleRect.left - pageRect.left,
            visibleRect.top - pageRect.top,
            visibleRect.right - pageRect.left,
            visibleRect.bottom - pageRect.top,
        )
        val band = PdfDirectionalHighPrefetchPolicy.resolveBand(
            visiblePageLocal = visiblePageLocal,
            pageBounds = PdfPageTileRect(0f, 0f, pageRect.width(), pageRect.height()),
            scrollDirection = scrollDirection,
        ) ?: return
        val bandRect = RectF(
            pageRect.left + band.left,
            pageRect.top + band.top,
            pageRect.left + band.right,
            pageRect.top + band.bottom,
        )
        prioritizeHighQualityTiles(
            visibleRectTiles(pageRect, bandRect, renderScale, tileSizePx),
            bandRect,
        ).asSequence()
            .mapNotNull { tileRect ->
                buildRenderRequest(
                    canvasPageIndex = canvasPageIndex,
                    noteId = noteId,
                    sourcePath = sourcePath,
                    sourceFile = sourceFile,
                    viewportId = viewportId,
                    sourcePageIndex = sourcePageIndex,
                    pageRect = pageRect,
                    visibleRect = tileRect,
                    renderScale = renderScale,
                    targetScale = targetScale,
                    visible = false,
                    requestClass = PdfRenderRequestClass.NEARBY_PREFETCH,
                )
            }
            .take(2)
            .forEach(coordinator::prefetch)
    }

    private fun drawRetainedOrLoadingPdf(
        canvas: Canvas,
        pageRect: RectF,
        visibleRect: RectF,
        coordinator: PdfRenderCoordinator,
        viewportId: Long,
        identity: PdfPageIdentity,
        sourceFile: File,
        canvasPageIndex: Int,
        displayScale: Float,
    ) {
        val visiblePageLocal = PdfPageTileRect(
            left = visibleRect.left - pageRect.left,
            top = visibleRect.top - pageRect.top,
            right = visibleRect.right - pageRect.left,
            bottom = visibleRect.bottom - pageRect.top,
        )
        val lease = pdfDisplayLeaseManager.current(PdfDisplayLeaseKey(viewportId, identity))
            ?.takeIf { it.sourceRevision == sourceRevision(sourceFile) }
        val retainedWholePage = lease
            ?.takeIf { it.quality != PdfRenderQuality.HIGH }
            ?.let { coordinator.snapshotsForKeys(it.bitmapKeys).firstOrNull { snapshot -> snapshot.cacheKey.isWholePage } }
        if (retainedWholePage != null) {
            drawFallbackCoverage(
                canvas = canvas,
                snapshot = retainedWholePage,
                pageRect = pageRect,
                visibleRect = visibleRect,
                uncoveredRegions = listOf(visiblePageLocal),
            )
            return
        }
        val mediumScale = PdfQualityScalePolicy.scaleFor(PdfRenderQuality.MEDIUM, displayScale)
        val lowScale = PdfQualityScalePolicy.scaleFor(PdfRenderQuality.LOW, displayScale)
        val cachedWholePage = coordinator.peekSnapshot(
            buildMediumQualityWholePageRequest(
                identity.noteId, canvasPageIndex, identity.sourcePath, sourceFile, identity.pageIndex,
                pageRect, viewportId, visible = true, nearVisible = true, requestedScale = mediumScale,
            )
        ) ?: coordinator.peekSnapshot(
            buildLowQualityWholePageRequest(
                identity.noteId, canvasPageIndex, identity.sourcePath, sourceFile, identity.pageIndex,
                pageRect, viewportId, visible = true, nearVisible = true, requestedScale = lowScale,
            )
        )
        if (cachedWholePage != null) {
            drawFallbackCoverage(canvas, cachedWholePage, pageRect, visibleRect, listOf(visiblePageLocal))
            return
        }
        val coverage = lease?.let {
            coordinator.resolveHighQualityCoverageFromKeys(visiblePageLocal, it.bitmapKeys)
        }
        if (coverage != null) {
            drawHighQualityCoverage(coverage.coveredRegions, canvas, pageRect, visibleRect)
        }
        drawLoadingPdfCoverage(
            canvas = canvas,
            pageRect = pageRect,
            visibleRect = visibleRect,
            uncoveredRegions = coverage?.uncoveredRegions ?: listOf(visiblePageLocal),
        )
    }

    private fun drawHighQualityCoverage(
        coverage: List<com.lavacrafter.notes.ink.pdf.PdfResolvedSnapshotCoverage>,
        canvas: Canvas,
        pageRect: RectF,
        visibleRect: RectF,
    ): Set<com.lavacrafter.notes.ink.pdf.PdfBitmapCacheKey> {
        val drawnKeys = linkedSetOf<com.lavacrafter.notes.ink.pdf.PdfBitmapCacheKey>()
        coverage.forEach { covered ->
            val destinationRect = RectF(
                pageRect.left + covered.region.left,
                pageRect.top + covered.region.top,
                pageRect.left + covered.region.right,
                pageRect.top + covered.region.bottom,
            )
            if (!destinationRect.intersect(visibleRect)) {
                return@forEach
            }
            if (drawTileBitmap(
                canvas = canvas,
                snapshot = covered.snapshot,
                pageRect = pageRect,
                destinationRect = destinationRect,
            )) {
                drawnKeys += covered.snapshot.cacheKey
            }
        }
        return drawnKeys
    }

    private fun drawNearHighQualityCoverage(
        canvas: Canvas,
        pageRect: RectF,
        visibleRect: RectF,
        coverageIndex: PdfPageCoverageIndex,
        noteId: Long,
        sourcePath: String,
        sourceFile: File,
        sourcePageIndex: Int,
        canvasPageIndex: Int,
        viewportId: Long,
        displayScale: Float,
    ): Set<com.lavacrafter.notes.ink.pdf.PdfBitmapCacheKey> {
        val scale = PdfQualityScalePolicy.scaleFor(PdfRenderQuality.NEAR_HIGH, displayScale)
        val visibleTiles = visibleRectTiles(pageRect, visibleRect, scale, 512)
        val coverageByTile = visibleTiles.mapNotNull { tile ->
            val request = buildRenderRequest(
                canvasPageIndex = canvasPageIndex,
                noteId = noteId,
                sourcePath = sourcePath,
                sourceFile = sourceFile,
                viewportId = viewportId,
                sourcePageIndex = sourcePageIndex,
                identity = coverageIndex.identity,
                sourceRevision = coverageIndex.sourceRevision,
                pageRect = pageRect,
                visibleRect = tile,
                renderScale = scale,
                targetScale = PdfRenderScalePolicy.targetScale(displayScale),
                quality = PdfRenderQuality.NEAR_HIGH,
                requestClass = PdfRenderRequestClass.MOTION_REFINEMENT,
            ) ?: return@mapNotNull null
            coverageIndex.resolveNearHighQuality(request)
        }
        if (!shouldPresentNearHighCoverage(coverageByTile.sumOf { it.coveredRegions.size })) return emptySet()
        return coverageByTile.flatMapTo(linkedSetOf()) { coverage ->
            drawHighQualityCoverage(coverage.coveredRegions, canvas, pageRect, visibleRect)
        }
    }

    private fun drawFallbackCoverage(
        canvas: Canvas,
        snapshot: com.lavacrafter.notes.ink.pdf.PdfBitmapSnapshot,
        pageRect: RectF,
        visibleRect: RectF,
        uncoveredRegions: List<PdfPageTileRect>,
    ) {
        uncoveredRegions.forEach { region ->
            val destinationRect = RectF(
                pageRect.left + region.left,
                pageRect.top + region.top,
                pageRect.left + region.right,
                pageRect.top + region.bottom,
            )
            if (!destinationRect.intersect(visibleRect)) return@forEach
            drawTileBitmap(
                canvas = canvas,
                snapshot = snapshot,
                pageRect = pageRect,
                destinationRect = destinationRect,
            )
        }
    }

    private fun updateDisplayLease(
        coordinator: PdfRenderCoordinator,
        viewportId: Long,
        noteId: Long,
        sourcePath: String,
        sourcePageIndex: Int,
        sourceFile: File,
        sceneGeneration: Long,
        scaleBucket: Float,
        visiblePageLocal: PdfPageTileRect,
        coverage: List<com.lavacrafter.notes.ink.pdf.PdfResolvedHighQualityCoverage>,
        fallbackResolution: PdfFallbackResolution,
    ) {
        val key = PdfDisplayLeaseKey(
            viewportId = viewportId,
            identity = PdfPageIdentity(noteId, sourcePath, sourcePageIndex),
        )
        val previous = pdfDisplayLeaseManager.current(key)
        val highQualityComplete = coverage.isNotEmpty() && coverage.all { it.isComplete }
        val highQualityKeys = coverage.flatMapTo(linkedSetOf()) { resolved ->
            resolved.coveredRegions.map { it.snapshot.cacheKey }
        }
        val retainedAvailable = previous?.bitmapKeys?.let(coordinator::areSnapshotsAvailable) ?: false
        val resolution = pdfDisplayLeaseManager.resolve(
            PdfDisplayLeaseCandidate(
                key = key,
                quality = if (highQualityComplete) {
                    PdfRenderQuality.HIGH
                } else {
                    fallbackResolution.snapshot?.cacheKey?.quality ?: PdfRenderQuality.LOW
                },
                scaleBucket = scaleBucket,
                sceneGeneration = sceneGeneration,
                sourceRevision = PdfSourceRevision.from(sourceFile),
                coverageRegion = visiblePageLocal,
                bitmapKeys = if (highQualityComplete) highQualityKeys else setOfNotNull(fallbackResolution.snapshot?.cacheKey),
                isComplete = highQualityComplete || fallbackResolution.snapshot != null,
                retainedBitmapKeysAvailable = retainedAvailable,
                bitmapValid = fallbackResolution.snapshot?.bitmap?.isRecycled != true &&
                    coverage.all { resolved -> resolved.coveredRegions.all { !it.snapshot.bitmap.isRecycled } },
            )
        )
        resolution.lease.downgradeReason?.let { reason ->
            Log.w(
                TAG,
                "pdfDisplayLease downgrade reason=$reason viewportId=$viewportId noteId=$noteId page=$sourcePageIndex generation=$sceneGeneration scale=$scaleBucket",
            )
        }
    }

    private fun drawCachedHighQualityPdfTiles(
        canvas: Canvas,
        pageRect: RectF,
        coordinator: PdfRenderCoordinator,
        noteId: Long,
        sourcePath: String,
        sourceFile: File,
        viewportId: Long,
        sourcePageIndex: Int,
        canvasPageIndex: Int,
        tileRects: List<RectF>,
        visibleRect: RectF,
        scaleBucket: Float,
    ): PdfHighQualityOverlayResult {
        var drawnTileCount = 0
        tileRects.forEach { tileRect ->
            val request = buildRenderRequest(
                noteId = noteId,
                sourcePath = sourcePath,
                sourceFile = sourceFile,
                viewportId = viewportId,
                sourcePageIndex = sourcePageIndex,
                canvasPageIndex = canvasPageIndex,
                pageRect = pageRect,
                visibleRect = tileRect,
                renderScale = scaleBucket,
            ) ?: return@forEach
            val coverage = coordinator.resolveHighQualityCoverage(request)
            if (coverage.isComplete) drawnTileCount += 1
            drawHighQualityCoverage(coverage.coveredRegions, canvas, pageRect, visibleRect)
        }
        return PdfHighQualityOverlayResult(
            drawnTileCount = drawnTileCount,
            missingTileCount = (tileRects.size - drawnTileCount).coerceAtLeast(0),
        )
    }

    private fun resolveWholePageFallbackSnapshot(
        coordinator: PdfRenderCoordinator,
        noteId: Long,
        sourcePath: String,
        sourceFile: File,
        sourcePageIndex: Int,
        canvasPageIndex: Int,
        pageRect: RectF,
        viewportId: Long,
        policy: PdfRenderPolicy,
        isFastScrolling: Boolean,
        displayScale: Float,
    ): PdfFallbackResolution {
        val mediumScale = PdfQualityScalePolicy.scaleFor(PdfRenderQuality.MEDIUM, displayScale)
        val mediumQualityRequest = buildMediumQualityWholePageRequest(
            noteId = noteId,
            sourcePath = sourcePath,
            sourceFile = sourceFile,
            sourcePageIndex = sourcePageIndex,
            canvasPageIndex = canvasPageIndex,
            pageRect = pageRect,
            viewportId = viewportId,
            visible = true,
            nearVisible = true,
            requestedScale = mediumScale,
        )
        val lowScale = PdfQualityScalePolicy.scaleFor(PdfRenderQuality.LOW, displayScale)
        val lowQualityRequest = buildLowQualityWholePageRequest(
            noteId = noteId,
            sourcePath = sourcePath,
            sourceFile = sourceFile,
            sourcePageIndex = sourcePageIndex,
            canvasPageIndex = canvasPageIndex,
            pageRect = pageRect,
            viewportId = viewportId,
            visible = true,
            nearVisible = true,
            requestedScale = lowScale,
        )
        val cachedSnapshot = coordinator.peekSnapshot(mediumQualityRequest)
            ?: coordinator.peekSnapshot(lowQualityRequest)
        return PdfFallbackResolution(
            snapshot = cachedSnapshot,
            source = fallbackSourceFor(cachedSnapshot),
        )
    }

    private fun fallbackSourceFor(snapshot: com.lavacrafter.notes.ink.pdf.PdfBitmapSnapshot?): PdfFallbackSource {
        if (snapshot == null || !snapshot.cacheKey.isWholePage) {
            return PdfFallbackSource.NONE
        }
        return when (snapshot.cacheKey.quality) {
            PdfRenderQuality.HIGH -> PdfFallbackSource.HIGH_WHOLE_PAGE
            PdfRenderQuality.MEDIUM -> PdfFallbackSource.MEDIUM_WHOLE_PAGE
            PdfRenderQuality.NEAR_HIGH -> PdfFallbackSource.NEAR_HIGH_WHOLE_PAGE
            PdfRenderQuality.LOW -> PdfFallbackSource.LOW_WHOLE_PAGE
        }
    }

    private fun prefetchNearbyWholePages(
        state: InkHistoryRenderState,
        coordinator: PdfRenderCoordinator,
        noteId: Long,
        centerPageIndex: Int,
        motionPlan: PdfMotionQualityPlan,
        environment: PdfPrefetchEnvironmentPlan,
    ) {
        val plan = PdfNearbyWholePagePlanPolicy.plan(
            pageCount = state.pageLayout?.pageCount ?: return,
            centerPageIndex = centerPageIndex,
            scrollDirection = state.scrollDirection,
            mediumRadius = motionPlan.mediumNearbyRadius,
            lowRadius = motionPlan.lowNearbyRadius,
        )
        val signature = nearbyPrefetchSignature(state, centerPageIndex, motionPlan, environment)
        if (plan.isEmpty() || lastNearbyWholePagePrefetchSignature == signature) {
            return
        }
        plan.forEach { planned ->
            val data = resolvePageRequestData(state, planned.canvasPageIndex) ?: return@forEach
            if (!environment.allowsSpeculative(planned.quality)) return@forEach
            val scale = PdfQualityScalePolicy.scaleFor(planned.quality, state.stableRenderScale)
            val request = when (planned.quality) {
                PdfRenderQuality.LOW -> buildLowQualityWholePageRequest(
                    noteId, planned.canvasPageIndex, data.sourcePath, data.sourceFile,
                    data.sourcePageIndex, data.pageRectLocal, state.pdfViewportId,
                    visible = false, nearVisible = true, requestedScale = scale,
                )
                PdfRenderQuality.MEDIUM -> buildMediumQualityWholePageRequest(
                    noteId, planned.canvasPageIndex, data.sourcePath, data.sourceFile,
                    data.sourcePageIndex, data.pageRectLocal, state.pdfViewportId,
                    visible = false, nearVisible = true, requestedScale = scale,
                )
                else -> return@forEach
            }
            coordinator.prefetchIfAccepted(request)
        }
        lastNearbyWholePagePrefetchSignature = signature
    }

    private fun nearbyPrefetchSignature(
        state: InkHistoryRenderState,
        centerPageIndex: Int,
        motionPlan: PdfMotionQualityPlan,
        environment: PdfPrefetchEnvironmentPlan,
    ): NearbyPrefetchSignature {
        return NearbyPrefetchSignature(
            noteId = state.noteId ?: -1L,
            centerPageIndex = centerPageIndex,
            contentRevision = state.contentRevision,
            pageCount = state.pageLayout?.pageCount ?: 0,
            scrollDirection = state.scrollDirection,
            motionState = state.pdfMotion.state,
            mediumRadius = motionPlan.mediumNearbyRadius,
            lowRadius = motionPlan.lowNearbyRadius,
            stableRenderScaleBits = state.stableRenderScale.toBits(),
            allowedSpeculativeQualities = environment.allowedSpeculativeQualities,
        )
    }

    private fun visibleRectForPage(pageRect: RectF, viewportRect: RectF?): RectF? {
        val visibleRect = if (viewportRect != null) {
            RectF(pageRect).apply { intersect(viewportRect) }
        } else {
            RectF(pageRect)
        }
        return visibleRect.takeIf { it.width() > 0f && it.height() > 0f }
    }

    private fun drawTileBitmap(
        canvas: Canvas,
        snapshot: com.lavacrafter.notes.ink.pdf.PdfBitmapSnapshot,
        pageRect: RectF,
        destinationRect: RectF,
    ): Boolean {
        if (destinationRect.width() <= 0f || destinationRect.height() <= 0f) {
            return false
        }

        if (snapshot.cacheKey.isWholePage) {
            // Anchor whole-page fallback to the page rect so interaction-time
            // movement reuses the same page mapping instead of re-sampling a
            // cropped source rect each frame.
            return drawWholePageBitmap(
                canvas = canvas,
                snapshot = snapshot,
                pageRect = pageRect,
                clipRect = destinationRect,
            )
        }

        val key = snapshot.cacheKey
        val scale = key.scaleBucket.coerceAtLeast(0.001f)
        val pageLocalLeft = destinationRect.left - pageRect.left
        val pageLocalTop = destinationRect.top - pageRect.top
        val rawSrcRect = android.graphics.Rect(
            (pageLocalLeft * scale + key.offsetX).roundToInt(),
            (pageLocalTop * scale + key.offsetY).roundToInt(),
            ((pageLocalLeft + destinationRect.width()) * scale + key.offsetX).roundToInt(),
            ((pageLocalTop + destinationRect.height()) * scale + key.offsetY).roundToInt(),
        )

        val srcRect = android.graphics.Rect(
            rawSrcRect.left.coerceIn(0, snapshot.bitmap.width),
            rawSrcRect.top.coerceIn(0, snapshot.bitmap.height),
            rawSrcRect.right.coerceIn(0, snapshot.bitmap.width),
            rawSrcRect.bottom.coerceIn(0, snapshot.bitmap.height),
        )
        if (srcRect.width() <= 0 || srcRect.height() <= 0) {
            return false
        }

        val adjustedDestinationRect = RectF(destinationRect).apply {
            left += (srcRect.left - rawSrcRect.left) / scale
            top += (srcRect.top - rawSrcRect.top) / scale
            right -= (rawSrcRect.right - srcRect.right) / scale
            bottom -= (rawSrcRect.bottom - srcRect.bottom) / scale
        }
        if (adjustedDestinationRect.width() <= 0f || adjustedDestinationRect.height() <= 0f) {
            return false
        }

        canvas.drawBitmap(snapshot.bitmap, srcRect, adjustedDestinationRect, bitmapPaint)
        return true
    }

    private fun drawWholePageBitmap(
        canvas: Canvas,
        snapshot: com.lavacrafter.notes.ink.pdf.PdfBitmapSnapshot,
        pageRect: RectF,
        clipRect: RectF,
    ): Boolean {
        val drawMapping = resolveWholePageBitmapDrawMapping(snapshot, pageRect, clipRect) ?: return false
        canvas.drawBitmap(snapshot.bitmap, drawMapping.srcRect, drawMapping.destinationRect, bitmapPaint)
        return true
    }

    private fun buildRenderRequest(
        canvasPageIndex: Int,
        noteId: Long,
        sourcePath: String,
        sourceFile: File,
        viewportId: Long,
        sourcePageIndex: Int,
        identity: PdfPageIdentity = PdfPageIdentity(noteId, sourcePath, sourcePageIndex),
        sourceRevision: PdfSourceRevision = PdfSourceRevision.from(sourceFile),
        pageRect: RectF,
        visibleRect: RectF,
        renderScale: Float,
        targetScale: Float = renderScale,
        quality: PdfRenderQuality = PdfRenderQuality.HIGH,
        visible: Boolean = true,
        requestClass: PdfRenderRequestClass = PdfRenderRequestClass.VISIBLE_FOREGROUND,
    ): PdfRenderRequest? {
        val rawPageLocalLeft = visibleRect.left - pageRect.left
        val rawPageLocalTop = visibleRect.top - pageRect.top
        val rawPageLocalRight = visibleRect.right - pageRect.left
        val rawPageLocalBottom = visibleRect.bottom - pageRect.top

        // Align tile bounds to the render pixel grid so matrix translation, clip rect,
        // cache keys, and bitmap dimensions all describe the exact same area.
        val leftPx = floor(rawPageLocalLeft * renderScale).toInt()
        val topPx = floor(rawPageLocalTop * renderScale).toInt()
        val rightPx = ceil(rawPageLocalRight * renderScale).toInt()
        val bottomPx = ceil(rawPageLocalBottom * renderScale).toInt()
        val widthPx = (rightPx - leftPx).coerceAtLeast(1)
        val heightPx = (bottomPx - topPx).coerceAtLeast(1)
        val pageLocalLeft = leftPx / renderScale
        val pageLocalTop = topPx / renderScale
        val offsetX = -leftPx.toFloat()
        val offsetY = -topPx.toFloat()

        return PdfRenderRequest(
            identity = identity,
            sourceFile = sourceFile,
            sourceRevision = sourceRevision,
            viewportId = viewportId,
            canvasPageIndex = canvasPageIndex,
            widthPx = widthPx,
            heightPx = heightPx,
            quality = quality,
            scaleBucket = renderScale,
            requiredScaleBucket = targetScale,
            visible = visible,
            nearVisible = true,
            requestClass = requestClass,
            isWholePage = false,
            offsetX = offsetX,
            offsetY = offsetY,
            pageLocalLeft = pageLocalLeft,
            pageLocalTop = pageLocalTop,
            nativeWidthPoints = pageRect.width().roundToInt(),
            nativeHeightPoints = pageRect.height().roundToInt(),
        )
    }

    private fun buildLowQualityWholePageRequest(
        noteId: Long,
        canvasPageIndex: Int,
        sourcePath: String,
        sourceFile: File,
        sourcePageIndex: Int,
        pageRect: RectF,
        viewportId: Long,
        visible: Boolean,
        nearVisible: Boolean,
        requestedScale: Float = LOW_QUALITY_WHOLE_PAGE_SCALE,
    ): PdfRenderRequest {
        val renderSize = PdfRenderScalePolicy.fitWholePage(
            pageWidthPoints = pageRect.width(),
            pageHeightPoints = pageRect.height(),
            requestedScale = requestedScale,
        )
        return PdfRenderRequest(
            identity = PdfPageIdentity(
                noteId = noteId,
                sourcePath = sourcePath,
                pageIndex = sourcePageIndex,
            ),
            sourceFile = sourceFile,
            canvasPageIndex = canvasPageIndex,
            widthPx = renderSize.widthPx,
            heightPx = renderSize.heightPx,
            quality = PdfRenderQuality.LOW,
            scaleBucket = renderSize.scale,
            visible = visible,
            nearVisible = nearVisible,
            isWholePage = true,
            nativeWidthPoints = pageRect.width().roundToInt(),
            nativeHeightPoints = pageRect.height().roundToInt(),
            viewportId = viewportId,
            requestClass = if (visible) PdfRenderRequestClass.VISIBLE_FALLBACK else PdfRenderRequestClass.NEARBY_PREFETCH,
        )
    }

    private fun buildMediumQualityWholePageRequest(
        noteId: Long,
        canvasPageIndex: Int,
        sourcePath: String,
        sourceFile: File,
        sourcePageIndex: Int,
        pageRect: RectF,
        viewportId: Long,
        visible: Boolean,
        nearVisible: Boolean,
        requestedScale: Float = MEDIUM_QUALITY_WHOLE_PAGE_SCALE,
    ): PdfRenderRequest {
        val renderSize = PdfRenderScalePolicy.fitWholePage(
            pageWidthPoints = pageRect.width(),
            pageHeightPoints = pageRect.height(),
            requestedScale = requestedScale,
        )
        return PdfRenderRequest(
            identity = PdfPageIdentity(
                noteId = noteId,
                sourcePath = sourcePath,
                pageIndex = sourcePageIndex,
            ),
            sourceFile = sourceFile,
            canvasPageIndex = canvasPageIndex,
            widthPx = renderSize.widthPx,
            heightPx = renderSize.heightPx,
            quality = PdfRenderQuality.MEDIUM,
            scaleBucket = renderSize.scale,
            visible = visible,
            nearVisible = nearVisible,
            isWholePage = true,
            nativeWidthPoints = pageRect.width().roundToInt(),
            nativeHeightPoints = pageRect.height().roundToInt(),
            viewportId = viewportId,
            requestClass = if (visible) PdfRenderRequestClass.VISIBLE_FALLBACK else PdfRenderRequestClass.NEARBY_PREFETCH,
        )
    }

    private fun resolveSourceFile(
        fileStore: NoteContentFileStore?,
        noteId: Long,
        sourcePath: String,
    ): File? {
        val normalizedPath = sourcePath.removePrefix("./")
        if (fileStore != null) {
            val noteRelative = File(fileStore.noteDir(noteId), normalizedPath)
            if (noteRelative.exists()) {
                return noteRelative
            }

            val pdfRelativePath = normalizedPath.removePrefix("pdf/")
            val pdfAsset = File(fileStore.pdfAssetsDir(noteId), pdfRelativePath)
            if (pdfAsset.exists()) {
                return pdfAsset
            }

            return if (normalizedPath.startsWith("/")) File(normalizedPath) else noteRelative
        }

        val direct = File(normalizedPath)
        if (direct.exists()) {
            return direct
        }
        val pdfRelativePath = normalizedPath.removePrefix("pdf/")
        val fallback = File(File(noteId.toString(), "pdf"), pdfRelativePath)
        return fallback.takeIf { it.exists() }
    }

    private fun drawPaperBackground(canvas: Canvas, pageRect: RectF) {
        canvas.drawRect(pageRect, paperFillPaint)
        canvas.drawRect(pageRect, paperStrokePaint)
    }

    private fun drawUnreadablePdfPlaceholder(canvas: Canvas, pageRect: RectF) {
        canvas.drawLine(pageRect.left, pageRect.top, pageRect.right, pageRect.bottom, unavailablePdfPaint)
        canvas.drawLine(pageRect.right, pageRect.top, pageRect.left, pageRect.bottom, unavailablePdfPaint)
        canvas.drawText("PDF unavailable", pageRect.left + 20f, pageRect.top + 40f, unavailablePdfTextPaint)
    }

    private fun drawLoadingPdfCoverage(
        canvas: Canvas,
        pageRect: RectF,
        visibleRect: RectF,
        uncoveredRegions: List<PdfPageTileRect>,
    ) {
        var labelDrawn = false
        uncoveredRegions.forEach { region ->
            val destinationRect = RectF(
                pageRect.left + region.left,
                pageRect.top + region.top,
                pageRect.left + region.right,
                pageRect.top + region.bottom,
            )
            if (!destinationRect.intersect(visibleRect)) return@forEach
            canvas.drawRect(destinationRect, loadingPdfPaint)
            if (!labelDrawn && destinationRect.width() >= 120f && destinationRect.height() >= 40f) {
                canvas.drawText(
                    "Loading PDF…",
                    destinationRect.left + 16f,
                    destinationRect.top + 28f,
                    loadingPdfTextPaint,
                )
                labelDrawn = true
            }
        }
    }

    private fun sourceRevision(sourceFile: File): PdfSourceRevision {
        return PdfSourceRevision.from(sourceFile)
    }

    private fun drawPageTemplate(canvas: Canvas, pageRect: RectF, background: PageBackgroundData) {
        val spacing = background.params["spacingPx"]?.toFloatOrNull()?.coerceIn(8f, 256f) ?: 32f
        when (background.kind) {
            PageBackgroundKind.LINED -> drawHorizontalLines(canvas, pageRect, spacing)
            PageBackgroundKind.GRID -> {
                drawHorizontalLines(canvas, pageRect, spacing)
                var x = pageRect.left + spacing
                while (x < pageRect.right) {
                    canvas.drawLine(x, pageRect.top, x, pageRect.bottom, templatePaint)
                    x += spacing
                }
            }
            PageBackgroundKind.DOT -> {
                var y = pageRect.top + spacing
                while (y < pageRect.bottom) {
                    var x = pageRect.left + spacing
                    while (x < pageRect.right) {
                        canvas.drawCircle(x, y, 1.25f, templatePaint)
                        x += spacing
                    }
                    y += spacing
                }
            }
            PageBackgroundKind.CORNELL -> Unit
            PageBackgroundKind.BLANK,
            PageBackgroundKind.CUSTOM_IMAGE,
            PageBackgroundKind.PDF_PAGE -> Unit
        }
    }

    private fun drawHorizontalLines(canvas: Canvas, pageRect: RectF, spacing: Float) {
        var y = pageRect.top + spacing
        while (y < pageRect.bottom) {
            canvas.drawLine(pageRect.left, y, pageRect.right, y, templatePaint)
            y += spacing
        }
    }

    private fun prioritizeHighQualityTiles(tileRects: List<RectF>, visibleRect: RectF): List<RectF> {
        val centerX = visibleRect.centerX()
        val centerY = visibleRect.centerY()
        return tileRects.sortedBy { tileRect ->
            val dx = tileRect.centerX() - centerX
            val dy = tileRect.centerY() - centerY
            dx * dx + dy * dy
        }
    }

    private fun logPdfDrawDecisionIfNeeded(
        noteId: Long,
        sourcePath: String,
        sourcePageIndex: Int,
        renderScaleBucket: Float,
        stableRenderScale: Float,
        viewportGeneration: Long,
        isInteracting: Boolean,
        isFastScrolling: Boolean,
        preferLowQualityPdf: Boolean,
        pdfZoomingOutActive: Boolean,
        viewportScaleUnsettled: Boolean,
        policy: PdfRenderPolicy,
        visibleRect: RectF,
        tileCount: Int,
    ) {
        if (!BuildConfig.DEBUG || !Log.isLoggable(TAG, Log.DEBUG)) {
            return
        }
        val pageKey = "$noteId|$sourcePath|$sourcePageIndex"
        val highRequestMode = if (policy.mayRequestHighQualityViewportTiles) {
            if (policy.preferWholePageFallback) "request-limited-visible-tiles" else "request-visible-tiles"
        } else if (policy.preferWholePageFallback) {
            "disabled"
        } else {
            "peek-only"
        }
        val fallbackMode = when {
            pdfZoomingOutActive -> if (isFastScrolling) "zoom-out-peek-whole-page" else "zoom-out-request-whole-page"
            policy.preferWholePageFallback -> if (policy.shouldDeferCacheMisses) "peek-whole-page-only" else "request-whole-page-only"
            isFastScrolling -> "peek-medium-then-low"
            else -> "request-medium-then-low"
        }
        val signature = listOf(
            renderScaleBucket,
            stableRenderScale,
            viewportGeneration,
            isInteracting,
            isFastScrolling,
            preferLowQualityPdf,
            pdfZoomingOutActive,
            viewportScaleUnsettled,
            policy.preferWholePageFallback,
            policy.mayRequestHighQualityViewportTiles,
            policy.highQualitySkipReason.orEmpty(),
            tileCount,
            visibleRect.left.roundToInt(),
            visibleRect.top.roundToInt(),
            visibleRect.right.roundToInt(),
            visibleRect.bottom.roundToInt(),
        ).joinToString("|")
        if (lastPdfDrawDecisionSignatureByPage[pageKey] == signature) {
            return
        }
        lastPdfDrawDecisionSignatureByPage[pageKey] = signature
        Log.d(
            TAG,
            "drawPdfPage noteId=$noteId page=$sourcePageIndex renderScaleBucket=$renderScaleBucket stableRenderScale=$stableRenderScale viewportGeneration=$viewportGeneration isInteracting=$isInteracting isFastScrolling=$isFastScrolling preferLowQualityPdf=$preferLowQualityPdf pdfZoomingOutActive=$pdfZoomingOutActive viewportScaleUnsettled=$viewportScaleUnsettled fallbackMode=$fallbackMode highRequestMode=$highRequestMode highSkipReason=${policy.highQualitySkipReason} tileCount=$tileCount visibleRect=[${visibleRect.left.roundToInt()},${visibleRect.top.roundToInt()},${visibleRect.right.roundToInt()},${visibleRect.bottom.roundToInt()}]"
        )
    }

    private fun isPdfPerformanceDiagnosticsEnabled(): Boolean {
        return BuildConfig.DEBUG && Log.isLoggable(TAG, Log.DEBUG)
    }

    private fun capturePdfDrawTiming(
        noteId: Long,
        sourcePath: String,
        sourcePageIndex: Int,
        drawStartedAtNanos: Long,
    ): PdfDrawTimingDiagnostic {
        if (drawStartedAtNanos == 0L || !isPdfPerformanceDiagnosticsEnabled()) {
            return PdfDrawTimingDiagnostic(durationMs = null, summary = null)
        }
        val durationMs = ((SystemClock.elapsedRealtimeNanos() - drawStartedAtNanos).coerceAtLeast(0L)) /
            1_000_000f
        val pageKey = "$noteId|$sourcePath|$sourcePageIndex"
        var tracker = pdfDrawPerformanceTrackersByPage[pageKey]
        if (tracker == null) {
            if (pdfDrawPerformanceTrackersByPage.size >= MAX_TRACKED_PDF_DRAW_PAGES) {
                val oldestKey = pdfDrawPerformanceTrackersByPage.keys.firstOrNull()
                if (oldestKey != null) pdfDrawPerformanceTrackersByPage.remove(oldestKey)
            }
            tracker = PdfDrawPerformanceTracker()
            pdfDrawPerformanceTrackersByPage[pageKey] = tracker
        }
        return PdfDrawTimingDiagnostic(
            durationMs = durationMs,
            summary = tracker.record(durationMs),
        )
    }

    private fun logPdfTileScheduleIfNeeded(
        requestClass: PdfRenderRequestClass,
        quality: PdfRenderQuality,
        pageCount: Int,
        stats: PdfTileScheduleStats,
        viewportGeneration: Long,
        historyFrameId: Long,
    ) {
        if (!isPdfPerformanceDiagnosticsEnabled()) return
        val key = "${requestClass.name}|${quality.name}"
        val signature = PdfTileScheduleDiagnostics.signature(
            requestClass = requestClass,
            quality = quality,
            pageCount = pageCount,
            stats = stats,
        )
        if (lastPdfTileScheduleSignatureByKey[key] == signature) return
        lastPdfTileScheduleSignatureByKey[key] = signature
        Log.d(
            TAG,
            "pdfTileSchedule generation=$viewportGeneration historyFrameId=$historyFrameId requestClass=$requestClass quality=$quality pageCount=$pageCount attempted=${stats.attempted} enqueued=${stats.enqueued} cacheHits=${stats.cacheHits} inFlight=${stats.inFlight} cooldown=${stats.cooldown} rejected=${stats.rejected} rejectedReasons=${stats.rejectedReasons}",
        )
    }

    private fun logPdfDrawOutcomeIfNeeded(
        noteId: Long,
        sourcePath: String,
        sourcePageIndex: Int,
        fallbackSource: PdfFallbackSource,
        highQualityCacheHits: Int,
        missingHighQualityTiles: Int,
        lowRequestCount: Int,
        mediumRequestCount: Int,
        highRequestCount: Int,
        highQualitySkipReason: String?,
        catchUpReason: String?,
        cacheMissDeferred: Boolean,
        viewportId: Long,
        viewportGeneration: Long,
        motionState: PdfViewportMotionState,
        historyFrameId: Long,
        targetScale: Float,
        effectiveScale: Float,
        tileSizePx: Int,
        coverageSnapshotReads: Int,
        coverageSnapshotCount: Int,
        highCoverageCandidates: Int,
        nearHighCoverageCandidates: Int,
        drawDurationMs: Float?,
        timingSummary: PdfDrawTimingSummary?,
    ) {
        if (BuildConfig.DEBUG) {
            PdfRenderDebugDiagnostics.publish(
                PdfRenderDebugSnapshot(
                    rendererMode = PdfRendererMode.LEGACY.name,
                    noteId = noteId,
                    pageIndex = sourcePageIndex,
                    viewportId = viewportId,
                    viewportGeneration = viewportGeneration,
                    motionState = motionState.name,
                    demandRevision = viewportGeneration,
                    effectiveScale = effectiveScale,
                    visibleTileCount = highRequestCount,
                    cachedVisibleTileCount = highQualityCacheHits,
                    missingVisibleTileCount = missingHighQualityTiles,
                    observedUptimeMs = SystemClock.elapsedRealtime(),
                ),
            )
        }
        if (!isPdfPerformanceDiagnosticsEnabled()) {
            return
        }
        val pageKey = "$noteId|$sourcePath|$sourcePageIndex|$viewportId|outcome"
        val outcome = when {
            highQualityCacheHits > 0 && fallbackSource != PdfFallbackSource.NONE -> "cache_plus_fallback_hit"
            highQualityCacheHits > 0 -> "cache_hit"
            fallbackSource != PdfFallbackSource.NONE -> "fallback_hit"
            else -> "total_miss"
        }
        val signature = listOf(
            outcome,
            fallbackSource.logValue,
            highQualityCacheHits,
            missingHighQualityTiles,
            lowRequestCount,
            mediumRequestCount,
            highRequestCount,
            highQualitySkipReason.orEmpty(),
            catchUpReason.orEmpty(),
            cacheMissDeferred,
            targetScale,
            effectiveScale,
            tileSizePx,
            coverageSnapshotReads,
            coverageSnapshotCount,
            highCoverageCandidates,
            nearHighCoverageCandidates,
        ).joinToString("|")
        val outcomeChanged = lastPdfDrawOutcomeSignatureByPage[pageKey] != signature
        if (!outcomeChanged && timingSummary == null) {
            return
        }
        if (outcomeChanged) {
            lastPdfDrawOutcomeSignatureByPage[pageKey] = signature
        }
        val timingWindow = timingSummary?.let { summary ->
            " timingSamples=${summary.sampleCount} timingP50Ms=${summary.p50Ms} timingP95Ms=${summary.p95Ms} timingMaxMs=${summary.maxMs} timingOver16Ms=${summary.over16MsCount} timingOver32Ms=${summary.over32MsCount}"
        }.orEmpty()
        logPdfDemandIfNeeded(
            noteId = noteId,
            sourcePath = sourcePath,
            sourcePageIndex = sourcePageIndex,
            viewportId = viewportId,
            viewportGeneration = viewportGeneration,
            motionState = motionState,
            demandRevision = viewportGeneration,
            visibleTileCount = highRequestCount,
            cachedVisibleTileCount = highQualityCacheHits,
            missingVisibleTileCount = missingHighQualityTiles,
            guardTileCount = nearHighCoverageCandidates,
            targetScale = targetScale,
            effectiveScale = effectiveScale,
            tileSizePx = tileSizePx,
        )
        Log.d(
            TAG,
            "pdfDrawResult noteId=$noteId pageIndex=$sourcePageIndex viewportId=$viewportId viewportGeneration=$viewportGeneration motionState=${motionState.name} demandRevision=$viewportGeneration historyFrameId=$historyFrameId targetScale=$targetScale effectiveScale=$effectiveScale tileSizePx=$tileSizePx visibleTileCount=$highRequestCount cachedVisibleTileCount=$highQualityCacheHits missingVisibleTileCount=$missingHighQualityTiles guardTileCount=$nearHighCoverageCandidates baseDrawCount=${if (fallbackSource != PdfFallbackSource.NONE) 1 else 0} highTileDrawCount=$highQualityCacheHits coverageSnapshotReads=$coverageSnapshotReads coverageSnapshotCount=$coverageSnapshotCount highCoverageCandidates=$highCoverageCandidates nearHighCoverageCandidates=$nearHighCoverageCandidates drawDurationMs=$drawDurationMs outcome=$outcome fallbackSource=${fallbackSource.logValue} highCacheHits=$highQualityCacheHits missingHighTiles=$missingHighQualityTiles lowRequests=$lowRequestCount mediumRequests=$mediumRequestCount highRequests=$highRequestCount highSkipReason=$highQualitySkipReason catchUpReason=$catchUpReason cacheMissDeferred=$cacheMissDeferred$timingWindow",
        )
    }

    private fun logPdfDemandIfNeeded(
        noteId: Long,
        sourcePath: String,
        sourcePageIndex: Int,
        viewportId: Long,
        viewportGeneration: Long,
        motionState: PdfViewportMotionState,
        demandRevision: Long,
        visibleTileCount: Int,
        cachedVisibleTileCount: Int,
        missingVisibleTileCount: Int,
        guardTileCount: Int,
        targetScale: Float,
        effectiveScale: Float,
        tileSizePx: Int,
    ) {
        val demandKey = "$noteId|$sourcePath|$sourcePageIndex|$viewportId"
        val planSignature = listOf(
            demandRevision,
            visibleTileCount,
            guardTileCount,
            targetScale,
            effectiveScale,
            tileSizePx,
        ).joinToString("|")
        val observedUptimeMs = SystemClock.elapsedRealtime()
        if (lastPdfDemandPlanSignatureByPage[demandKey] != planSignature) {
            lastPdfDemandPlanSignatureByPage[demandKey] = planSignature
            Log.d(
                TAG,
                "pdfDemand phase=plan noteId=$noteId pageIndex=$sourcePageIndex viewportId=$viewportId " +
                    "viewportGeneration=$viewportGeneration motionState=${motionState.name} demandRevision=$demandRevision " +
                    "demandPublishedUptimeMs=$observedUptimeMs targetScale=$targetScale requiredScale=$targetScale " +
                    "effectiveScale=$effectiveScale visibleTileCount=$visibleTileCount " +
                    "cachedVisibleTileCount=$cachedVisibleTileCount missingVisibleTileCount=$missingVisibleTileCount " +
                    "guardTileCount=$guardTileCount tileSizePx=$tileSizePx",
            )
        }
        Log.d(
            TAG,
            "pdfDemand phase=progress noteId=$noteId pageIndex=$sourcePageIndex viewportId=$viewportId " +
                "viewportGeneration=$viewportGeneration motionState=${motionState.name} demandRevision=$demandRevision " +
                "targetScale=$targetScale requiredScale=$targetScale effectiveScale=$effectiveScale " +
                "observedUptimeMs=$observedUptimeMs visibleTileCount=$visibleTileCount " +
                "cachedVisibleTileCount=$cachedVisibleTileCount missingVisibleTileCount=$missingVisibleTileCount " +
                "guardTileCount=$guardTileCount tileSizePx=$tileSizePx",
        )
        if (visibleTileCount > 0 && cachedVisibleTileCount >= visibleTileCount && missingVisibleTileCount == 0) {
            Log.d(
                TAG,
                "pdfDemand phase=complete noteId=$noteId pageIndex=$sourcePageIndex viewportId=$viewportId " +
                    "viewportGeneration=$viewportGeneration motionState=${motionState.name} demandRevision=$demandRevision " +
                    "targetScale=$targetScale requiredScale=$targetScale effectiveScale=$effectiveScale " +
                    "observedUptimeMs=$observedUptimeMs visibleTileCount=$visibleTileCount " +
                    "cachedVisibleTileCount=$cachedVisibleTileCount missingVisibleTileCount=$missingVisibleTileCount " +
                    "guardTileCount=$guardTileCount tileSizePx=$tileSizePx",
            )
        }
    }

    private fun visibleRectTiles(
        pageRect: RectF,
        visibleRect: RectF,
        renderScale: Float,
        tileSizePx: Int,
    ): List<RectF> {
        val pageLocalVisible = PdfPageTileRect(
            left = visibleRect.left - pageRect.left,
            top = visibleRect.top - pageRect.top,
            right = visibleRect.right - pageRect.left,
            bottom = visibleRect.bottom - pageRect.top,
        )
        return PdfPageTilePlanner.tilesForVisiblePage(
            visiblePageLocal = pageLocalVisible,
            pageWidthPoints = pageRect.width(),
            pageHeightPoints = pageRect.height(),
            renderScale = renderScale,
            tileSizePx = tileSizePx,
        ).map { tile ->
            val local = tile.pageLocalRect()
            RectF(
                pageRect.left + local.left,
                pageRect.top + local.top,
                pageRect.left + local.right,
                pageRect.top + local.bottom,
            )
        }
    }
}
