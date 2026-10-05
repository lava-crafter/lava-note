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


import android.content.ComponentCallbacks2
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
import com.lavacrafter.notes.ink.pdf.PdfPageTileRect
import com.lavacrafter.notes.ink.pdf.PdfRenderDebugDiagnostics
import com.lavacrafter.notes.ink.pdf.PdfRenderDebugSnapshot
import com.lavacrafter.notes.ink.pdf.PdfDrawPlan
import com.lavacrafter.notes.ink.pdf.PdfRenderScalePolicy
import com.lavacrafter.notes.ink.pdf.PdfViewportMotionState
import com.lavacrafter.notes.ink.pdf.PdfSourceRevision
import com.lavacrafter.notes.ink.pdf.PdfBaseKey
import com.lavacrafter.notes.ink.pdf.PdfHighTileKey
import com.lavacrafter.notes.ink.pdf.PdfScaleBucketId
import com.lavacrafter.notes.ink.pdf.PdfMotionPolicy
import com.lavacrafter.notes.ink.pdf.PdfBitmapSnapshot
import com.lavacrafter.notes.ink.pdf.PdfCoordinatorSnapshot
import com.lavacrafter.notes.ink.pdf.PdfPressureReplan
import com.lavacrafter.notes.ink.pdf.PdfRasterRequest
import com.lavacrafter.notes.ink.pdf.PdfResourceReady
import com.lavacrafter.notes.ink.pdf.PdfStableScaleBucket
import com.lavacrafter.notes.ink.pdf.PdfRenderCoordinator
import com.lavacrafter.notes.ink.pdf.PdfTileDemand
import com.lavacrafter.notes.ink.pdf.PdfTileGuardDirection
import com.lavacrafter.notes.ink.pdf.PdfTilePlanner
import com.lavacrafter.notes.ink.pdf.pdfDrawTiles
import com.lavacrafter.notes.performance.CanvasPerformanceMetrics
import com.lavacrafter.notes.performance.toQualityRect
import com.lavacrafter.notes.ink.pdf.pdfRasterTileEdgeForMotion
import java.io.File

class PageBackgroundRenderer internal constructor(
    context: Context,
    coordinatorFactory: (Context, (PdfPressureReplan) -> Unit) -> PdfRenderCoordinator?,
) {
    constructor(context: Context) : this(context, { applicationContext, onPressure ->
        if (BuildConfig.ENABLE_PDF_BACKEND) PdfRenderCoordinator.create(applicationContext, onPressure) else null
    })
    companion object {
        private const val TAG: String = "PageBackgroundRenderer"
    }

    private data class ScheduledPdfPage(
        val documentPageIndex: Int,
        val pageId: Long,
        val pageContentUpdatedAt: Long,
        val sourcePath: String,
        val sourcePageIndex: Int,
        val identity: PdfPageIdentity,
        val sourceRevision: PdfSourceRevision,
        val baseKey: PdfBaseKey,
        val targetScaleBucket: PdfScaleBucketId,
        val scaleBucket: PdfScaleBucketId,
        val fallbackBucket: PdfScaleBucketId?,
        val visibleHighKeys: List<PdfHighTileKey>,
        val fallbackHighKeys: List<PdfHighTileKey>,
        val pageRectDocument: PdfPageTileRect,
        val pageRectLocal: PdfPageTileRect,
        val visiblePageRect: PdfPageTileRect,
        val visibleHighWorkingSetBytes: Long,
    )

    /** Raster work is keyed by resources and motion, not by each sub-tile viewport sample. */
    internal data class PdfDemandSignature(
        val viewportId: Long,
        val viewportGeneration: Long,
        val motionState: PdfViewportMotionState,
        val selectedBucket: PdfScaleBucketId,
        val visibleBase: List<PdfRasterRequest>,
        val visibleHigh: List<PdfRasterRequest>,
        val guardHigh: List<PdfRasterRequest>,
        val nearPageBase: List<PdfRasterRequest>,
    ) {
        fun sameRasterWorkAs(other: PdfDemandSignature): Boolean =
            copy(viewportGeneration = other.viewportGeneration) == other
    }

    private data class PublishedPdfDrawPlans(
        val plans: Map<Int, PdfDrawPlan>,
        val highEnabled: Boolean,
    )

    private val pdfDiagnosticsEnabled = BuildConfig.DEBUG && BuildConfig.ENABLE_PDF_DEBUG_DIAGNOSTICS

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
    private val pdfCoordinator: PdfRenderCoordinator? = coordinatorFactory(applicationContext, ::onPdfPressureReplan)
    private val pdfReadyListener: (PdfResourceReady) -> Unit = ::onPdfResourceReady
    @Volatile
    private var pdfDemandRevision = 0L
    @Volatile
    private var renderingActive = true
    @Volatile
    private var pdfCacheRevision = 0L
    @Volatile
    private var pdfPressureBucket: PdfScaleBucketId? = null
    @Volatile
    private var pdfPressureOriginBucket: PdfScaleBucketId? = null
    /** Cached-only HIGH underlay from the immediately preceding target bucket. */
    @Volatile
    private var pdfPresentationFallbackBucket: PdfScaleBucketId? = null
    private val pdfStableScaleBucket = PdfStableScaleBucket()
    private var pdfLastPressureReplanRevision = Long.MIN_VALUE
    @Volatile
    private var pdfPressureReason: String? = null
    private var lastPdfStateSignature: String? = null
    private var lastPdfDemandDrawMismatchSignature: String? = null
    private var lastPdfDemandSignature: PdfDemandSignature? = null
    @Volatile
    private var pdfPlannedTileEdgePx = PdfTilePlanner.DEFAULT_HIGH_TILE_EDGE_PX
    private val pdfPlannedTileEdgeByBucket = mutableMapOf<PdfScaleBucketId, Int>()
    @Volatile
    private var publishedPdfDrawPlans = PublishedPdfDrawPlans(emptyMap(), highEnabled = false)
    private var measuredSourceRevision = 0L
    private val lastPdfDemandPlanSignatureByPage =
        if (pdfDiagnosticsEnabled) LinkedHashMap<String, String>() else null

    /** Existing canvas host bridge used to invalidate after PDF Tile cache admission. */
    internal var onPdfResourceReady: (() -> Unit)? = null
    /** Invalidates after new demand so cache-hit-only settled plans are observable. */
    internal var onPdfDemandPublished: (() -> Unit)? = null
    /** Requests one UI/control-plane plan cycle after an accepted pressure replan. */
    internal var onPdfPressureReplan: (() -> Unit)? = null

    init {
        pdfCoordinator?.addOnResourceReadyListener(pdfReadyListener)
        RenderMemoryCoordinator.registerPdfRenderer(this)
    }

    val cacheRevision: Long
        get() = pdfCacheRevision

    internal val measurementDemandRevision get() = pdfDemandRevision
    internal val measurementSourceRevision: Long
        get() = measuredSourceRevision
    internal fun setMeasurementOwner(ownerId: String) { pdfCoordinator?.setMeasurementOwner(ownerId) }
    internal fun populateMeasurementCapacity(collector: com.lavacrafter.notes.performance.LayerQualityCollector,
                                              state: InkHistoryRenderState) {
        val started = SystemClock.elapsedRealtimeNanos()
        val coordinator = pdfCoordinator ?: return
        val snapshot = coordinator.snapshot()
        val layout = state.pageLayout
        val pages = layout?.visiblePageSpecs(state.viewportRect ?: RectF()).orEmpty()
            .filter { it.content.type == PageContentType.PDF }.map { layout!!.pageRect(it).toQualityRect() }
        collector.allHighTilesComplete = pages.isNotEmpty()
        collector.capacity = mapOf(
            "localCacheCapBytes" to snapshot.highCacheBudgetBytes,
            "residentBytes" to snapshot.baseCacheBytes + snapshot.highCacheBytes,
            "displayProtectedBytes" to 0L, "displayProtectionSupported" to false,
            "processCapBytes" to snapshot.allocatorCapBytes, "allocatorGrantedBytes" to snapshot.allocatorGrantedBytes,
            "queuedCount" to snapshot.queuedCount, "missingVisibleCount" to snapshot.missingVisibleCount,
            "rendering" to (snapshot.renderingKey != null), "admissionFailureCount" to snapshot.admissionFailureCount,
            "failureReason" to (snapshot.degradedState?.reason?.name ?: snapshot.lastAdmissionFailureReason),
            "sourceRevisions" to publishedPdfDrawPlans.plans.values.map { it.sourceRevision.toString() },
            "targetScale" to collector.liveScale,
            // Planned density is distinct from the density of the bitmaps actually drawn.
            "pressureReason" to pdfPressureReason,
            "pressureRasterScale" to pdfPressureBucket?.rasterScale,
            "pressureOriginRasterScale" to pdfPressureOriginBucket?.rasterScale,
            "drawPlans" to publishedPdfDrawPlans.plans.values.map { plan -> mapOf(
                "pageId" to plan.pageId, "demandRevision" to plan.demandRevision,
                "desiredRasterScale" to plan.desiredTargetBucket.rasterScale,
                "plannedRasterScale" to plan.targetBucket.rasterScale,
                "fallbackRasterScale" to plan.fallbackBucket?.rasterScale,
                "plannedVisibleTileCount" to plan.targetTiles.size, "motionState" to plan.motionState.name,
            ) },
        ) + coordinator.measurementMemory() + com.lavacrafter.notes.performance.visibleRasterCapacity(
            pages, collector.viewport, collector.liveScale, pdfPlannedTileEdgePx)
        collector.addMeasurementCost(SystemClock.elapsedRealtimeNanos() - started)
    }
    internal fun clearRasterCachesForMeasurement(): Map<String, Any?> {
        check(BuildConfig.ENABLE_CANVAS_MEASUREMENT_DETAILS)
        pdfCoordinator?.clear()
        invalidatePdfDrawPlans()
        lastPdfDemandSignature = null
        pdfDemandRevision = pdfCoordinator?.snapshot()?.demandRevision ?: pdfDemandRevision
        val snapshot = pdfCoordinator?.snapshot()
        return mapOf("pdfRasterEntries" to ((snapshot?.baseCacheEntries ?: 0) + (snapshot?.highCacheEntries ?: 0)),
            "pdfRasterBytes" to ((snapshot?.baseCacheBytes ?: 0L) + (snapshot?.highCacheBytes ?: 0L)),
            "nativeHandleState" to "canvas-native-handle-cache-retained")
    }

    fun setRenderingActive(active: Boolean) {
        if (renderingActive == active) return
        if (active) {
            renderingActive = true
        } else {
            clearDemandForInactive()
        }
    }

    /** Stops viewport work while retaining reusable BASE/HIGH cache entries. */
    fun clearDemandForInactive() {
        if (!renderingActive) return
        renderingActive = false
        invalidatePdfDrawPlans()
        clearPdfDemand()
    }

    fun clearPrefetchState() {
        pdfPressureBucket = null
        pdfPressureOriginBucket = null
        pdfPresentationFallbackBucket = null
        pdfPlannedTileEdgePx = PdfTilePlanner.DEFAULT_HIGH_TILE_EDGE_PX
        pdfPlannedTileEdgeByBucket.clear()
        pdfStableScaleBucket.reset()
        pdfLastPressureReplanRevision = Long.MIN_VALUE
        pdfPressureReason = null
        lastPdfStateSignature = null
        lastPdfDemandDrawMismatchSignature = null
        lastPdfDemandSignature = null
        invalidatePdfDrawPlans()
        clearPdfDemand()
    }

    fun trimMemory(level: Int) {
        pdfCoordinator?.trimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            invalidatePdfDrawPlans()
            lastPdfDemandSignature = null
            pdfDemandRevision = maxOf(pdfDemandRevision, pdfCoordinator?.snapshot()?.demandRevision ?: 0L)
        }
    }

    private fun clearPdfDemand() {
        lastPdfDemandSignature = null
        pdfCoordinator?.clearDemand()?.let { clearedRevision ->
            pdfDemandRevision = maxOf(pdfDemandRevision, clearedRevision)
        }
    }

    private fun invalidatePdfDrawPlans() {
        publishedPdfDrawPlans = PublishedPdfDrawPlans(emptyMap(), highEnabled = false)
    }

    private fun suspendPdfHighDrawPlans() {
        val published = publishedPdfDrawPlans
        publishedPdfDrawPlans = PublishedPdfDrawPlans(published.plans, highEnabled = false)
    }

    private fun clearPdfDrawPlanAndDemand() {
        invalidatePdfDrawPlans()
        clearPdfDemand()
    }

    fun close() {
        invalidatePdfDrawPlans()
        pdfCoordinator?.removeOnResourceReadyListener(pdfReadyListener)
        pdfCoordinator?.close()
        RenderMemoryCoordinator.unregisterPdfRenderer(this)
    }

    /**
     * Event-driven request planning entry point. This is called from
     * HistoryCanvasView input/snapshot events, never from Canvas.onDraw().
     */
    fun scheduleViewport(state: InkHistoryRenderState) {
        if (!state.renderPageBackgrounds) {
            invalidatePdfDrawPlans()
            clearPdfDemand()
            return
        }
        if (!renderingActive) {
            CanvasPerformanceMetrics.recordSuspendedQueue()
            return
        }
        schedulePdfViewport(state)
    }

    private data class PdfPageRequestData(
        val sourcePath: String,
        val sourceFile: File,
        val sourcePageIndex: Int,
        val pageRectDocument: RectF,
        val pageRectLocal: RectF,
        val sourceRevision: PdfSourceRevision,
    )

    private fun resolvePageRequestData(state: InkHistoryRenderState, pageIndex: Int): PdfPageRequestData? {
        val noteId = state.noteId ?: return null
        val layout = state.pageLayout ?: return null
        val spec = layout.pageSpec(pageIndex) ?: return null
        val content = spec.content
        if (content.type != PageContentType.PDF) return null
        val sourcePath = content.sourcePath?.takeIf(String::isNotBlank) ?: return null
        val sourceFile = resolveSourceFile(state.noteContentFileStore, noteId, sourcePath) ?: return null
        val pageRect = layout.pageRect(spec)
        return PdfPageRequestData(
            sourcePath,
            sourceFile,
            content.sourcePageIndex,
            pageRect,
            RectF(0f, 0f, pageRect.width(), pageRect.height()),
            PdfSourceRevision.from(sourceFile).also {
                CanvasPerformanceMetrics.recordPdfSourceRevision()
            },
        )
    }

    /**
     * Phase 6 event-only PDF Tile producer. The canvas draw path performs cache reads only;
     * every BASE/HIGH raster request starts from this viewport event.
     */
    private fun schedulePdfViewport(state: InkHistoryRenderState) {
        val coordinator = pdfCoordinator ?: return invalidatePdfDrawPlans()
        val noteId = state.noteId ?: return clearPdfDrawPlanAndDemand()
        val layout = state.pageLayout ?: return clearPdfDrawPlanAndDemand()
        val viewport = state.viewportRect ?: return clearPdfDrawPlanAndDemand()
        if (state.deferCacheMisses) {
            clearPdfDemand()
            return
        }

        val visiblePageSpecs = layout.visiblePageSpecs(viewport)
        val visiblePdfPages = visiblePageSpecs.mapNotNull { spec ->
            resolvePageRequestData(state, spec.index)?.let { spec to it }
        }
        if (visiblePdfPages.isEmpty()) {
            clearPdfDrawPlanAndDemand()
            onPdfDemandPublished?.invoke()
            return
        }

        val visibleBase = ArrayList<PdfRasterRequest>()
        val visibleHigh = ArrayList<PdfRasterRequest>()
        val guardHigh = ArrayList<PdfRasterRequest>()
        val nearPageBase = ArrayList<PdfRasterRequest>()
        val scheduledPages = ArrayList<ScheduledPdfPage>(visiblePdfPages.size)
        val highTileEdgePx = pdfRasterTileEdgeForMotion(
            currentTileEdgePx = pdfPlannedTileEdgePx,
            recommendedTileEdgePx = coordinator.snapshot().recommendedHighTileEdgePx,
            motionState = state.pdfMotion.state,
        )
        pdfPlannedTileEdgePx = highTileEdgePx
        val requiredScale = PdfRenderScalePolicy.targetScale(state.rasterTargetScale ?: state.stableRenderScale)
        val previousTargetBucket = pdfStableScaleBucket.currentForDrawing(
            requiredPhysicalScale = requiredScale,
            pressureBucket = pdfPressureBucket,
        )
        val motionPlan = PdfMotionPolicy.planFor(
            state.pdfMotion.state,
            speculativeWorkAllowed = state.prefetchEnvironment.runtimeActive &&
                !state.prefetchEnvironment.powerSaveMode &&
                state.prefetchEnvironment.thermalLevel == HistoryPrefetchThermalLevel.Normal,
        )
        val normalBucket = pdfStableScaleBucket.selectForScheduling(
            requiredPhysicalScale = requiredScale,
            holdStableBucket = state.rasterTargetScale == null && motionPlan.holdStableScaleBucket,
            pressureBucket = null,
        )
        val retainedPressureBucket = pdfPressureOverrideForNormalBucket(
            pressureBucket = pdfPressureBucket,
            pressureOriginBucket = pdfPressureOriginBucket,
            normalBucket = normalBucket,
        )
        if (pdfPressureBucket != null && retainedPressureBucket == null) {
            pdfPressureBucket = null
            pdfPressureOriginBucket = null
            pdfPressureReason = null
        }
        val selectedBucket = retainedPressureBucket ?: normalBucket
        pdfPlannedTileEdgeByBucket[selectedBucket] = highTileEdgePx
        pdfPresentationFallbackBucket = pdfPresentationFallbackForTargetTransition(
            previousTarget = previousTargetBucket,
            newTarget = selectedBucket,
            currentFallback = pdfPresentationFallbackBucket,
        )
        val guardDirection = pdfGuardDirection(state.scrollDirection)
        val visiblePageIndices = visiblePageSpecs.map { spec -> spec.index }

        visiblePdfPages.forEach { (spec, data) ->
            val visibleDocument = RectF(data.pageRectDocument)
            if (!visibleDocument.intersect(viewport)) return@forEach
            val identity = PdfPageIdentity(noteId, data.sourcePath, data.sourcePageIndex)
            val sourceRevision = data.sourceRevision
            val baseKey = PdfBaseKey(identity, sourceRevision)
            val pageLocal = PdfPageTileRect(0f, 0f, data.pageRectLocal.width(), data.pageRectLocal.height())
            val visibleLocal = PdfPageTileRect(
                left = visibleDocument.left - data.pageRectDocument.left,
                top = visibleDocument.top - data.pageRectDocument.top,
                right = visibleDocument.right - data.pageRectDocument.left,
                bottom = visibleDocument.bottom - data.pageRectDocument.top,
            )
            visibleBase += PdfRasterRequest.base(
                key = baseKey,
                sourceFile = data.sourceFile,
                pageWidthPoints = pageLocal.width,
                pageHeightPoints = pageLocal.height,
            )
            CanvasPerformanceMetrics.recordPdfTilePlan()
            val planned = PdfTilePlanner.plan(
                pageRect = pageLocal,
                visiblePageRect = visibleLocal,
                identity = identity,
                sourceRevision = sourceRevision,
                scaleBucketId = selectedBucket,
                fixedTileEdgePx = highTileEdgePx,
                guardPolicy = motionPlan.guardPolicy,
                guardDirection = guardDirection,
            )
            val plannedVisibleHigh = planned.visibleTileKeys.map { key ->
                PdfRasterRequest.highTile(key, data.sourceFile, pageLocal)
            }
            visibleHigh += when {
                motionPlan.enqueueNewVisibleHigh -> plannedVisibleHigh
                motionPlan.retainPendingVisibleHigh -> PdfMotionPolicy.pendingVisibleHigh(
                    planned = plannedVisibleHigh,
                    stateForKey = coordinator::state,
                )
                else -> emptyList()
            }
            guardHigh += planned.guardTileKeys.map { key ->
                PdfRasterRequest.highTile(key, data.sourceFile, pageLocal)
            }
            val fallbackBucket = pdfPresentationDrawBuckets(
                target = selectedBucket,
                fallback = pdfPresentationFallbackBucket,
            ).firstOrNull { it != selectedBucket }
            val fallbackHighKeys = if (fallbackBucket != null) {
                val fallbackTileEdgePx = pdfPlannedTileEdgeByBucket[fallbackBucket] ?: highTileEdgePx
                CanvasPerformanceMetrics.recordPdfTilePlan()
                PdfTilePlanner.plan(
                    pageRect = pageLocal,
                    visiblePageRect = visibleLocal,
                    identity = identity,
                    sourceRevision = sourceRevision,
                    scaleBucketId = fallbackBucket,
                    fixedTileEdgePx = fallbackTileEdgePx,
                ).visibleTileKeys
            } else {
                emptyList()
            }
            scheduledPages.add(ScheduledPdfPage(
                documentPageIndex = spec.index,
                pageId = spec.pageId,
                pageContentUpdatedAt = spec.content.updatedAt,
                sourcePath = data.sourcePath,
                sourcePageIndex = data.sourcePageIndex,
                identity = identity,
                sourceRevision = sourceRevision,
                baseKey = baseKey,
                targetScaleBucket = normalBucket,
                scaleBucket = selectedBucket,
                fallbackBucket = fallbackBucket,
                visibleHighKeys = planned.visibleTileKeys,
                fallbackHighKeys = fallbackHighKeys,
                pageRectDocument = PdfPageTileRect(
                    data.pageRectDocument.left,
                    data.pageRectDocument.top,
                    data.pageRectDocument.right,
                    data.pageRectDocument.bottom,
                ),
                pageRectLocal = pageLocal,
                visiblePageRect = visibleLocal,
                visibleHighWorkingSetBytes = plannedVisibleHigh.sumOf(PdfRasterRequest::estimatedBytes),
            ))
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
                    val key = PdfBaseKey(identity, data.sourceRevision)
                    if (!demandedBaseKeys.add(key)) return@forEach
                    nearPageBase += PdfRasterRequest.base(
                        key = key,
                        sourceFile = data.sourceFile,
                        pageWidthPoints = data.pageRectLocal.width(),
                        pageHeightPoints = data.pageRectLocal.height(),
                    )
                }
        }

        val signature = PdfDemandSignature(
            viewportId = state.pdfViewportId,
            viewportGeneration = state.viewportGeneration,
            motionState = state.pdfMotion.state,
            selectedBucket = selectedBucket,
            visibleBase = visibleBase,
            visibleHigh = visibleHigh,
            guardHigh = guardHigh,
            nearPageBase = nearPageBase,
        )
        val demandChanged = lastPdfDemandSignature?.sameRasterWorkAs(signature) != true
        lastPdfDemandSignature = signature
        if (demandChanged) pdfDemandRevision += 1L
        val demandRevision = pdfDemandRevision
        val drawPlans = scheduledPages.associate { page ->
            page.documentPageIndex to PdfDrawPlan(
                noteId = noteId,
                branchId = state.activeBranchId,
                documentPageIndex = page.documentPageIndex,
                pageId = page.pageId,
                pageContentUpdatedAt = page.pageContentUpdatedAt,
                identity = page.identity,
                sourceRevision = page.sourceRevision,
                baseKey = page.baseKey,
                viewportId = state.pdfViewportId,
                viewportGeneration = state.viewportGeneration,
                demandRevision = demandRevision,
                layoutRenderSignature = layout.renderSignature,
                motionState = state.pdfMotion.state,
                desiredTargetBucket = page.targetScaleBucket,
                targetBucket = page.scaleBucket,
                fallbackBucket = page.fallbackBucket,
                targetTiles = pdfDrawTiles(page.visibleHighKeys, page.pageRectLocal),
                fallbackTiles = pdfDrawTiles(page.fallbackHighKeys, page.pageRectLocal),
                pageRectDocument = page.pageRectDocument,
                pageRectLocal = page.pageRectLocal,
                visiblePageRect = page.visiblePageRect,
                targetScale = requiredScale,
                targetVisibleWorkingSetBytes = page.visibleHighWorkingSetBytes,
            )
        }
        publishedPdfDrawPlans = PublishedPdfDrawPlans(drawPlans, highEnabled = true)
        measuredSourceRevision = drawPlans.values.map { it.sourceRevision }.distinct().sortedBy { it.canonicalPath }
            .fold(0L) { hash, revision -> 31L * hash + revision.hashCode() }
        if (demandChanged) {
            coordinator.publishDemand(
                PdfTileDemand(
                    revision = demandRevision,
                    visibleBase = visibleBase,
                    visibleHigh = visibleHigh,
                    guardHigh = guardHigh,
                    nearPageBase = nearPageBase,
                ),
            )
        }
        // A fully warm demand has no ResourceReady callback. Keep diagnostics at the latest
        // viewport generation even when its raster work set was unchanged.
        if (pdfDiagnosticsEnabled) {
            scheduledPages.forEach { page ->
                publishPdfDrawDiagnostics(
                    noteId = noteId,
                    sourcePath = page.sourcePath,
                    sourcePageIndex = page.sourcePageIndex,
                    viewportId = state.pdfViewportId,
                    viewportGeneration = state.viewportGeneration,
                    motionState = state.pdfMotion.state,
                    targetScaleBucket = page.targetScaleBucket,
                    scaleBucket = page.scaleBucket,
                    targetScale = requiredScale,
                    visibleTileCount = page.visibleHighKeys.size,
                    cachedVisibleTileCount = page.visibleHighKeys.count { coordinator.getHigh(it) != null },
                    drawnExactHighTileCount = 0,
                    visibleExactWorkingSetBytes = page.visibleHighWorkingSetBytes,
                )
            }
        }
        // Draw-plan publication still invalidates even if raster work is unchanged: a content or
        // layout event can change what is drawn without moving the viewport.
        onPdfDemandPublished?.invoke()
    }

    private fun pdfGuardDirection(scrollDirection: ScrollDirection): PdfTileGuardDirection = when (scrollDirection) {
        ScrollDirection.Up -> PdfTileGuardDirection.TOP
        ScrollDirection.Down -> PdfTileGuardDirection.BOTTOM
        ScrollDirection.None -> PdfTileGuardDirection.NONE
    }

    private fun onPdfResourceReady(event: PdfResourceReady) {
        CanvasPerformanceMetrics.recordPdfRasterCompletion(suspended = !renderingActive)
        if (!renderingActive) return
        pdfCacheRevision += 1L
        if (pdfDiagnosticsEnabled && event.key is PdfHighTileKey) {
            val identity = event.key.identity
            val signature = lastPdfDemandSignature
            if (signature != null && event.demandRevision == pdfDemandRevision) {
                PdfRenderDebugDiagnostics.publishVisibleHighCompletion(
                    com.lavacrafter.notes.ink.pdf.PdfVisibleHighCompletionEvidence(
                        noteId = identity.noteId,
                        sourcePath = identity.sourcePath,
                        pageIndex = identity.pageIndex,
                        demandRevision = event.demandRevision,
                        viewportId = signature.viewportId,
                        viewportGeneration = signature.viewportGeneration,
                        observedUptimeMs = SystemClock.elapsedRealtime(),
                    ),
                )
            }
        }
        // Guard completions warm cache only; they must not republish the same viewport demand.
        if (event.demandRevision == pdfDemandRevision) {
            // This callback is dispatched after cache admission, never from Canvas.onDraw(). The
            // existing public coordinator receives the wake-up through the state callback below.
            onPdfResourceReady?.invoke()
        }
    }

    private fun onPdfPressureReplan(replan: PdfPressureReplan) {
        if (!renderingActive) {
            CanvasPerformanceMetrics.recordSuspendedRetry()
            return
        }
        if (replan.suggestedScaleBucket == null ||
            replan.demandRevision != pdfDemandRevision ||
            replan.demandRevision == pdfLastPressureReplanRevision
        ) return
        pdfLastPressureReplanRevision = replan.demandRevision
        val failedBucket = (replan.failedKey as? PdfHighTileKey)?.scaleBucketId ?: return
        pdfPresentationFallbackBucket = pdfPresentationFallbackForTargetTransition(
            previousTarget = failedBucket,
            newTarget = replan.suggestedScaleBucket,
            currentFallback = pdfPresentationFallbackBucket,
        )
        pdfPressureOriginBucket = pdfPressureOriginBucketForReplan(
            pressureBucket = pdfPressureBucket,
            pressureOriginBucket = pdfPressureOriginBucket,
            failedBucket = failedBucket,
        )
        pdfPressureBucket = replan.suggestedScaleBucket
        pdfPressureReason = replan.reason.name
        suspendPdfHighDrawPlans()
        Log.w(TAG, "pdfPressureReplan demandRevision=${replan.demandRevision} bucket=${replan.suggestedScaleBucket}")
        // The coordinator intentionally pauses HIGH work until new demand arrives. Route that
        // one republish through the UI control plane rather than scheduling from this callback.
        onPdfPressureReplan?.invoke()
    }

    fun renderPage(
        canvas: Canvas,
        pageIndex: Int,
        pageRect: RectF,
        viewportRect: RectF?,
        state: InkHistoryRenderState,
    ) {
        renderPdfPage(canvas, pageIndex, pageRect, viewportRect, state)
    }

    /** Draw-only PDF canvas path: paper, then BASE/HIGH cache reads from a matching draw plan. */
    private fun renderPdfPage(
        canvas: Canvas,
        pageIndex: Int,
        pageRect: RectF,
        viewportRect: RectF?,
        state: InkHistoryRenderState,
    ) {
        val recordDrawTiming = BuildConfig.DEBUG && Log.isLoggable(TAG, Log.DEBUG)
        val drawStartedNanos = if (recordDrawTiming) SystemClock.elapsedRealtimeNanos() else 0L
        val pageContent = state.pageLayout?.pageSpec(pageIndex)?.content
            ?: state.pageContentsByPageIndex[pageIndex]
        val coordinator = pdfCoordinator
        var drawPass: AutoCloseable? = null
        var baseDrawCount = 0
        var highDrawCount = 0
        var measuredHighPageComplete = false
        try {
            drawPaperBackground(canvas, pageRect)
            pageContent?.background?.let { background -> drawPageTemplate(canvas, pageRect, background) }
            if (pageContent?.type != PageContentType.PDF) return
            CanvasPerformanceMetrics.recordPdfDraw()
            if (!pageContent.background.hasVerifiedPdfSourceMetrics(pageRect.width(), pageRect.height())) {
                drawUnreadablePdfPlaceholder(canvas, pageRect)
                return
            }
            val noteId = state.noteId ?: return
            val sourcePath = pageContent.sourcePath?.takeIf(String::isNotBlank) ?: return
            if (!BuildConfig.ENABLE_PDF_BACKEND || coordinator == null) return
            val visibleRect = visibleRectForPage(pageRect, viewportRect) ?: return
            val visibleLocal = PdfPageTileRect(
                left = visibleRect.left - pageRect.left,
                top = visibleRect.top - pageRect.top,
                right = visibleRect.right - pageRect.left,
                bottom = visibleRect.bottom - pageRect.top,
            )
            val pageSpec = state.pageLayout?.pageSpec(pageIndex) ?: return
            val canonicalPageRect = state.pageLayout.pageRect(pageSpec)
            val canonicalVisibleDocument = RectF(canonicalPageRect)
            val canonicalViewport = state.viewportRect
            if (canonicalViewport == null || !canonicalVisibleDocument.intersect(canonicalViewport)) {
                recordPdfPlanPending(noteId, pageIndex, null)
                return
            }
            val canonicalPageDocument = PdfPageTileRect(
                canonicalPageRect.left,
                canonicalPageRect.top,
                canonicalPageRect.right,
                canonicalPageRect.bottom,
            )
            val canonicalPageLocal = PdfPageTileRect(
                0f,
                0f,
                canonicalPageRect.width(),
                canonicalPageRect.height(),
            )
            val canonicalVisibleLocal = PdfPageTileRect(
                canonicalVisibleDocument.left - canonicalPageRect.left,
                canonicalVisibleDocument.top - canonicalPageRect.top,
                canonicalVisibleDocument.right - canonicalPageRect.left,
                canonicalVisibleDocument.bottom - canonicalPageRect.top,
            )
            val publishedPlans = publishedPdfDrawPlans
            val plan = publishedPlans.plans[pageIndex]
            if (plan == null) {
                recordPdfPlanPending(noteId, pageIndex, null)
                return
            }
            val sourceAndLayoutMatch = plan.matchesSourceAndLayout(
                noteId = noteId,
                branchId = state.activeBranchId,
                documentPageIndex = pageIndex,
                pageId = pageSpec.pageId,
                pageContentUpdatedAt = pageContent.updatedAt,
                sourcePath = sourcePath,
                sourcePageIndex = pageContent.sourcePageIndex,
                layoutRenderSignature = state.pageLayout.renderSignature,
                pageRectDocument = canonicalPageDocument,
                pageRectLocal = canonicalPageLocal,
            )
            if (!sourceAndLayoutMatch) {
                recordPdfPlanPending(noteId, pageIndex, plan)
                return
            }

            drawPass = coordinator.acquireDrawPass()
            val base = coordinator.getBase(plan.baseKey)
            if (base != null) {
                drawBaseBitmap(canvas, base, pageRect, visibleRect, state, canonicalPageRect)
                baseDrawCount = 1
            }
            if (!publishedPlans.highEnabled ||
                publishedPdfDrawPlans !== publishedPlans ||
                !plan.canPresentHighIn(state.pdfViewportId)
            ) {
                recordPdfPlanPending(noteId, pageIndex, plan)
                return
            }

            val exactPlan = plan.matchesViewport(
                state.pdfViewportId,
                state.viewportGeneration,
                canonicalVisibleLocal,
            )
            if (pdfDiagnosticsEnabled && exactPlan) {
                val targetKeys = plan.targetTiles.map { it.key }
                logPdfDemandDrawMismatchIfNeeded(
                    coordinator = coordinator,
                    identity = plan.identity,
                    drawKeys = targetKeys,
                    selectedBucket = plan.targetBucket,
                    pageIndex = pageIndex,
                    viewportRect = viewportRect,
                    visibleLocal = visibleLocal,
                    motionState = plan.motionState,
                )
            }

            plan.fallbackTiles.forEach { tile ->
                if (publishedPdfDrawPlans !== publishedPlans) return@forEach
                if (!tile.intersects(visibleLocal)) return@forEach
                val snapshot = coordinator.getHigh(tile.key) ?: return@forEach
                drawHighTileBitmap(canvas, snapshot, pageRect, visibleRect, tile.pageLocalRect, state, canonicalPageRect)
            }
            plan.targetTiles.forEach { tile ->
                if (publishedPdfDrawPlans !== publishedPlans) return@forEach
                if (!tile.intersects(visibleLocal)) return@forEach
                val snapshot = coordinator.getHigh(tile.key) ?: return@forEach
                if (drawHighTileBitmap(canvas, snapshot, pageRect, visibleRect, tile.pageLocalRect, state, canonicalPageRect)) {
                    highDrawCount += 1
                }
            }
            if (publishedPdfDrawPlans !== publishedPlans) {
                recordPdfPlanPending(noteId, pageIndex, plan)
                return
            }
            if (pdfDiagnosticsEnabled && exactPlan) {
                publishPdfDrawDiagnostics(
                    noteId = noteId,
                    sourcePath = sourcePath,
                    sourcePageIndex = pageContent.sourcePageIndex,
                    viewportId = plan.viewportId,
                    viewportGeneration = plan.viewportGeneration,
                    motionState = plan.motionState,
                    targetScaleBucket = plan.desiredTargetBucket,
                    scaleBucket = plan.targetBucket,
                    targetScale = plan.targetScale,
                    visibleTileCount = plan.targetTiles.size,
                    cachedVisibleTileCount = highDrawCount,
                    drawnExactHighTileCount = highDrawCount,
                    visibleExactWorkingSetBytes = plan.targetVisibleWorkingSetBytes,
                )
            }
            if (exactPlan) {
                CanvasPerformanceMetrics.recordPdfQuality(
                    noteId = noteId,
                    pageIndex = pageIndex,
                    targetBucket = plan.desiredTargetBucket.scalePermille,
                    drawnBucket = plan.targetBucket.scalePermille.takeIf { highDrawCount > 0 },
                    visibleTiles = plan.targetTiles.size,
                    drawnTiles = highDrawCount,
                )
            }
            if (state.qualityCollector != null) {
                measuredHighPageComplete =
                    exactPlan && highDrawCount == plan.targetTiles.size && highDrawCount > 0 &&
                    plan.targetBucket.rasterScale + 1e-6 >= state.viewportTransform.safeScale
            }
        } finally {
            if (pageContent?.type == PageContentType.PDF) state.qualityCollector?.let {
                it.allHighTilesComplete = it.allHighTilesComplete && measuredHighPageComplete
            }
            drawPass?.close()
            if (recordDrawTiming && pageContent?.type == PageContentType.PDF) {
                val drawDurationMs = (SystemClock.elapsedRealtimeNanos() - drawStartedNanos) / 1_000_000.0
                Log.d(
                    TAG,
                    "pdfDrawResult baseDrawCount=$baseDrawCount highTileDrawCount=$highDrawCount " +
                        "drawDurationMs=$drawDurationMs",
                )
            }
        }
    }

    private fun recordPdfPlanPending(noteId: Long, pageIndex: Int, plan: PdfDrawPlan?) {
        CanvasPerformanceMetrics.recordPdfQuality(
            noteId = noteId,
            pageIndex = pageIndex,
            targetBucket = plan?.desiredTargetBucket?.scalePermille ?: -1,
            drawnBucket = null,
            visibleTiles = maxOf(1, plan?.targetTiles?.size ?: 0),
            drawnTiles = 0,
        )
    }

    private fun drawBaseBitmap(
        canvas: Canvas,
        snapshot: PdfBitmapSnapshot<PdfBaseKey>,
        pageRect: RectF,
        visibleRect: RectF,
        state: InkHistoryRenderState,
        documentPageRect: RectF,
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
            state.qualityCollector?.draw(com.lavacrafter.notes.performance.pageDrawRectInDocument(
                adjusted.toQualityRect(), pageRect.toQualityRect(), documentPageRect.toQualityRect()), snapshot.renderScale.toDouble(), resource = snapshot.bitmap)
        }
    }

    private fun drawHighTileBitmap(
        canvas: Canvas,
        snapshot: PdfBitmapSnapshot<PdfHighTileKey>,
        pageRect: RectF,
        visibleRect: RectF,
        tile: PdfPageTileRect,
        state: InkHistoryRenderState,
        documentPageRect: RectF,
    ): Boolean {
        if (snapshot.bitmap.isRecycled) return false
        val destination = RectF(
            pageRect.left + tile.left,
            pageRect.top + tile.top,
            pageRect.left + tile.right,
            pageRect.top + tile.bottom,
        )
        if (!destination.intersect(visibleRect)) return false
        val scale = snapshot.key.scaleBucketId.rasterScale
        val tileLeft = snapshot.key.tileX * snapshot.key.fixedTileEdgePx
        val tileTop = snapshot.key.tileY * snapshot.key.fixedTileEdgePx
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
        state.qualityCollector?.draw(com.lavacrafter.notes.performance.pageDrawRectInDocument(
            adjusted.toQualityRect(), pageRect.toQualityRect(), documentPageRect.toQualityRect()), snapshot.renderScale.toDouble(), resource = snapshot.bitmap)
        return true
    }

    private fun publishPdfDrawDiagnostics(
        noteId: Long,
        sourcePath: String,
        sourcePageIndex: Int,
        viewportId: Long,
        viewportGeneration: Long,
        motionState: PdfViewportMotionState,
        targetScaleBucket: PdfScaleBucketId,
        scaleBucket: PdfScaleBucketId,
        targetScale: Float,
        visibleTileCount: Int,
        cachedVisibleTileCount: Int,
        drawnExactHighTileCount: Int,
        visibleExactWorkingSetBytes: Long,
    ) {
        if (!pdfDiagnosticsEnabled) return
        val coordinatorSnapshot = pdfCoordinator?.snapshot() ?: return
        val demandSignature = lastPdfDemandSignature
        val qualityDegraded = scaleBucket != targetScaleBucket || coordinatorSnapshot.degradedState != null
        PdfRenderDebugDiagnostics.publish(
            PdfRenderDebugSnapshot(
                noteId = noteId,
                sourcePath = sourcePath,
                pageIndex = sourcePageIndex,
                viewportId = viewportId,
                viewportGeneration = viewportGeneration,
                demandViewportGeneration = demandSignature?.viewportGeneration,
                motionState = motionState.name,
                demandMotionState = demandSignature?.motionState?.name,
                demandRevision = coordinatorSnapshot.demandRevision,
                coordinatorDemandRevision = coordinatorSnapshot.demandRevision,
                targetHighBucketPermille = targetScaleBucket.scalePermille,
                effectiveHighBucketPermille = scaleBucket.scalePermille,
                drawnHighBucketPermille = scaleBucket.scalePermille.takeIf { drawnExactHighTileCount > 0 },
                effectiveScale = scaleBucket.rasterScale,
                visibleTileCount = visibleTileCount,
                cachedVisibleTileCount = cachedVisibleTileCount,
                missingVisibleTileCount = (visibleTileCount - cachedVisibleTileCount).coerceAtLeast(0),
                drawnExactHighTileCount = drawnExactHighTileCount,
                visibleExactWorkingSetBytes = visibleExactWorkingSetBytes,
                observedUptimeMs = SystemClock.elapsedRealtime(),
                coordinatorVisibleRequiredCount = coordinatorSnapshot.visibleRequiredCount,
                coordinatorMissingVisibleCount = coordinatorSnapshot.missingVisibleCount,
                coordinatorGuardRequiredCount = coordinatorSnapshot.guardRequiredCount,
                coordinatorQueuedCount = coordinatorSnapshot.queuedCount,
                coordinatorQueuedHighCount = coordinatorSnapshot.queuedHighCount,
                coordinatorRenderingKeyPresent = coordinatorSnapshot.renderingKey != null,
                coordinatorRenderingHighCount = coordinatorSnapshot.renderingHighCount,
                coordinatorCompletedHighCount = coordinatorSnapshot.completedHighCount,
                coordinatorCompletedVisibleHighCount = coordinatorSnapshot.completedVisibleHighCount,
                coordinatorStaleHighCompletionCount = coordinatorSnapshot.staleHighCompletionCount,
                coordinatorAdmissionFailureCount = coordinatorSnapshot.admissionFailureCount,
                coordinatorLastAdmissionFailureReason = coordinatorSnapshot.lastAdmissionFailureReason,
                baseCacheEntries = coordinatorSnapshot.baseCacheEntries,
                baseCacheBytes = coordinatorSnapshot.baseCacheBytes,
                highCacheEntries = coordinatorSnapshot.highCacheEntries,
                highCacheBytes = coordinatorSnapshot.highCacheBytes,
                highCacheBudgetBytes = coordinatorSnapshot.highCacheBudgetBytes,
                pressureReplanCount = coordinatorSnapshot.pressureReplanCount,
                protectedEvictionAttemptCount = coordinatorSnapshot.protectedEvictionAttemptCount,
                pressureReplanAwaitingRepublish = coordinatorSnapshot.pressureReplanAwaitingRepublish,
                qualityDegraded = qualityDegraded,
                degradedReason = when {
                    coordinatorSnapshot.degradedState != null -> coordinatorSnapshot.degradedState.reason.name
                    coordinatorSnapshot.pressureReplanAwaitingRepublish ->
                        coordinatorSnapshot.pressureReplanReason?.name
                    qualityDegraded -> pdfPressureReason ?: "PRESSURE_BUCKET"
                    else -> null
                },
                recoveryCondition = when {
                    coordinatorSnapshot.degradedState != null -> coordinatorSnapshot.degradedState.recoveryTrigger
                    coordinatorSnapshot.pressureReplanAwaitingRepublish -> "REPUBLISH_SUGGESTED_BUCKET"
                    qualityDegraded -> "NORMAL_BUCKET_AT_OR_BELOW_PRESSURE_BUCKET"
                    else -> null
                },
                pressureFailedBucketPermille = coordinatorSnapshot.pressureFailedBucket?.scalePermille,
                pressureSuggestedBucketPermille = coordinatorSnapshot.pressureSuggestedBucket?.scalePermille,
                terminalVisibleFailureCount = coordinatorSnapshot.terminalVisibleFailureCount,
                allocatorPlanGeneration = coordinatorSnapshot.allocatorPlanGeneration,
                allocatorGrantedBytes = coordinatorSnapshot.allocatorGrantedBytes,
                allocatorCapBytes = coordinatorSnapshot.allocatorCapBytes,
            ),
        )
        logPdfDemandIfNeeded(
            noteId = noteId,
            sourcePath = sourcePath,
            sourcePageIndex = sourcePageIndex,
            viewportId = viewportId,
            viewportGeneration = viewportGeneration,
            motionState = motionState,
            demandRevision = pdfDemandRevision,
            targetScale = targetScale,
            effectiveScale = scaleBucket.rasterScale,
            visibleTileCount = visibleTileCount,
            cachedVisibleTileCount = cachedVisibleTileCount,
            coordinatorSnapshot = coordinatorSnapshot,
        )
        logPdfProgressIfNeeded()
    }

    private fun logPdfDemandIfNeeded(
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
        coordinatorSnapshot: PdfCoordinatorSnapshot?,
    ) {
        val missingVisibleTileCount = (visibleTileCount - cachedVisibleTileCount).coerceAtLeast(0)
        val demandKey = "pdf|$noteId|$sourcePath|$sourcePageIndex|$viewportId"
        val planSignature = listOf(
            demandRevision,
            visibleTileCount,
            targetScale,
            effectiveScale,
            coordinatorSnapshot?.pressureReplanCount,
            coordinatorSnapshot?.pressureReplanAwaitingRepublish,
        ).joinToString("|")
        val metadata = "pressureReplanCount=${coordinatorSnapshot?.pressureReplanCount} " +
            "pressureReplanAwaitingRepublish=${coordinatorSnapshot?.pressureReplanAwaitingRepublish} " +
            "coordinatorVisibleRequiredCount=${coordinatorSnapshot?.visibleRequiredCount} " +
            "coordinatorMissingVisibleCount=${coordinatorSnapshot?.missingVisibleCount}"
        val observedUptimeMs = SystemClock.elapsedRealtime()
        if (lastPdfDemandPlanSignatureByPage?.get(demandKey) != planSignature) {
            lastPdfDemandPlanSignatureByPage?.set(demandKey, planSignature)
            Log.d(
                TAG,
                "pdfDemand phase=plan noteId=$noteId pageIndex=$sourcePageIndex viewportId=$viewportId " +
                    "viewportGeneration=$viewportGeneration motionState=${motionState.name} demandRevision=$demandRevision " +
                    "demandPublishedUptimeMs=$observedUptimeMs targetScale=$targetScale " +
                    "effectiveScale=$effectiveScale visibleTileCount=$visibleTileCount " +
                    "cachedVisibleTileCount=$cachedVisibleTileCount missingVisibleTileCount=$missingVisibleTileCount " +
                    "guardTileCount=${coordinatorSnapshot?.guardRequiredCount ?: 0} $metadata",
            )
        }
        Log.d(
            TAG,
            "pdfDemand phase=progress noteId=$noteId pageIndex=$sourcePageIndex viewportId=$viewportId " +
                "viewportGeneration=$viewportGeneration motionState=${motionState.name} demandRevision=$demandRevision " +
                "targetScale=$targetScale effectiveScale=$effectiveScale " +
                "observedUptimeMs=$observedUptimeMs visibleTileCount=$visibleTileCount " +
                "cachedVisibleTileCount=$cachedVisibleTileCount missingVisibleTileCount=$missingVisibleTileCount " +
                "guardTileCount=${coordinatorSnapshot?.guardRequiredCount ?: 0} $metadata",
        )
        if (visibleTileCount > 0 && cachedVisibleTileCount >= visibleTileCount && missingVisibleTileCount == 0) {
            Log.d(
                TAG,
                "pdfDemand phase=complete noteId=$noteId pageIndex=$sourcePageIndex viewportId=$viewportId " +
                    "viewportGeneration=$viewportGeneration motionState=${motionState.name} demandRevision=$demandRevision " +
                    "targetScale=$targetScale effectiveScale=$effectiveScale " +
                    "observedUptimeMs=$observedUptimeMs visibleTileCount=$visibleTileCount " +
                    "cachedVisibleTileCount=$cachedVisibleTileCount missingVisibleTileCount=$missingVisibleTileCount " +
                    "guardTileCount=${coordinatorSnapshot?.guardRequiredCount ?: 0} $metadata",
            )
        }
    }

    private fun logPdfProgressIfNeeded() {
        val snapshot = pdfCoordinator?.snapshot() ?: return
        val signature = listOf(
            pdfDemandRevision,
            snapshot.visibleRequiredCount,
            snapshot.missingVisibleCount,
            snapshot.queuedCount,
            snapshot.renderingKey != null,
            snapshot.baseCacheHitCount,
            snapshot.baseCacheMissCount,
            snapshot.baseCacheEvictionCount,
            snapshot.highCacheHitCount,
            snapshot.highCacheMissCount,
            snapshot.highCacheEvictionCount,
            snapshot.pressureReplanCount,
            snapshot.protectedEvictionAttemptCount,
            snapshot.pressureReplanAwaitingRepublish,
            snapshot.terminalVisibleFailureCount,
        ).joinToString("|")
        if (signature == lastPdfStateSignature) return
        lastPdfStateSignature = signature
        if (BuildConfig.DEBUG && Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(
                TAG,
                "pdfState demandRevision=${snapshot.demandRevision} " +
                    "visibleRequired=${snapshot.visibleRequiredCount} missingVisible=${snapshot.missingVisibleCount} " +
                    "queued=${snapshot.queuedCount} rendering=${snapshot.renderingKey != null} " +
                    "baseCacheEntries=${snapshot.baseCacheEntries} baseCacheBytes=${snapshot.baseCacheBytes} " +
                    "baseCacheHitCount=${snapshot.baseCacheHitCount} baseCacheMissCount=${snapshot.baseCacheMissCount} " +
                    "baseCacheEvictionCount=${snapshot.baseCacheEvictionCount} " +
                    "highCacheEntries=${snapshot.highCacheEntries} highCacheBytes=${snapshot.highCacheBytes} " +
                    "highCacheHitCount=${snapshot.highCacheHitCount} highCacheMissCount=${snapshot.highCacheMissCount} " +
                    "highCacheEvictionCount=${snapshot.highCacheEvictionCount} " +
                    "protectedEvictionAttemptCount=${snapshot.protectedEvictionAttemptCount} " +
                    "pressureReplans=${snapshot.pressureReplanCount} " +
                    "pressureAwaitingRepublish=${snapshot.pressureReplanAwaitingRepublish} " +
                    "terminalVisibleFailures=${snapshot.terminalVisibleFailureCount}",
            )
        }
    }

    private fun logPdfDemandDrawMismatchIfNeeded(
        coordinator: PdfRenderCoordinator,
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
        val signature = "$identity|$selectedBucket|$onlyInDraw|$demandKeys|$pdfDemandRevision|$motionState"
        if (signature == lastPdfDemandDrawMismatchSignature) return
        lastPdfDemandDrawMismatchSignature = signature
        Log.w(
            TAG,
            "pdfDemandDrawMismatch page=$pageIndex identity=$identity bucket=$selectedBucket " +
                "onlyInDraw=$onlyInDraw onlyInDemand=${demandKeys - drawKeys.toSet()} " +
                "viewport=$viewportRect visibleLocal=$visibleLocal demandRevision=$pdfDemandRevision " +
                "motion=$motionState",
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

    private fun resolveSourceFile(
        fileStore: NoteContentFileStore?,
        noteId: Long,
        sourcePath: String,
    ): File? {
        val normalizedPath = sourcePath.removePrefix("./")
        if (fileStore != null) {
            val noteRelative = File(fileStore.noteDir(noteId), normalizedPath)
            if (pdfSourceFileExists(noteRelative)) {
                return noteRelative
            }

            val pdfRelativePath = normalizedPath.removePrefix("pdf/")
            val pdfAsset = File(fileStore.pdfAssetsDir(noteId), pdfRelativePath)
            if (pdfSourceFileExists(pdfAsset)) {
                return pdfAsset
            }

            return if (normalizedPath.startsWith("/")) {
                File(normalizedPath).takeIf(::pdfSourceFileExists)
            } else {
                null
            }
        }

        val direct = File(normalizedPath)
        if (pdfSourceFileExists(direct)) {
            return direct
        }
        val pdfRelativePath = normalizedPath.removePrefix("pdf/")
        val fallback = File(File(noteId.toString(), "pdf"), pdfRelativePath)
        return fallback.takeIf(::pdfSourceFileExists)
    }

    private fun pdfSourceFileExists(file: File): Boolean {
        CanvasPerformanceMetrics.recordPdfSourceFileCheck()
        return file.exists()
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

}

/** Returns a pressure fallback only while it belongs to the current stable normal bucket. */
internal fun pdfPressureOverrideForNormalBucket(
    pressureBucket: PdfScaleBucketId?,
    pressureOriginBucket: PdfScaleBucketId?,
    normalBucket: PdfScaleBucketId,
): PdfScaleBucketId? = pressureBucket?.takeIf { pressureOriginBucket == normalBucket }

/** Retains the original normal bucket across consecutive pressure fallbacks. */
internal fun pdfPressureOriginBucketForReplan(
    pressureBucket: PdfScaleBucketId?,
    pressureOriginBucket: PdfScaleBucketId?,
    failedBucket: PdfScaleBucketId,
): PdfScaleBucketId = if (pressureBucket == null || pressureOriginBucket == null) {
    failedBucket
} else {
    pressureOriginBucket
}

/** Keeps a one-step cached presentation underlay without changing demand selection. */
internal fun pdfPresentationFallbackForTargetTransition(
    previousTarget: PdfScaleBucketId,
    newTarget: PdfScaleBucketId,
    currentFallback: PdfScaleBucketId?,
): PdfScaleBucketId? = if (newTarget != previousTarget) previousTarget else currentFallback

/** Returns cached-HIGH draw order: optional previous presentation bucket, then target. */
internal fun pdfPresentationDrawBuckets(
    target: PdfScaleBucketId,
    fallback: PdfScaleBucketId?,
): List<PdfScaleBucketId> = listOfNotNull(fallback?.takeIf { it != target }, target)
