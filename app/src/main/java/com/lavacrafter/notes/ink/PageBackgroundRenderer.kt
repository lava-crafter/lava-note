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
import android.os.Handler
import android.os.Looper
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
import com.lavacrafter.notes.ink.pdf.PdfHighTileKey
import com.lavacrafter.notes.ink.pdf.PdfVisiblePage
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
import com.lavacrafter.notes.performance.QualityRect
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
        private val callbackHandler by lazy { Handler(Looper.getMainLooper()) }
    }

    private data class ScheduledPdfPage(
        val documentPageIndex: Int,
        val pageId: Long,
        val pageContentUpdatedAt: Long,
        val sourcePath: String,
        val sourcePageIndex: Int,
        val identity: PdfPageIdentity,
        val sourceRevision: PdfSourceRevision,
        val targetScaleBucket: PdfScaleBucketId,
        val scaleBucket: PdfScaleBucketId,
        val visibleHighKeys: List<PdfHighTileKey>,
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
        val visibleHigh: List<PdfRasterRequest>,
        val guardHigh: List<PdfRasterRequest>,
        val visiblePages: Set<PdfVisiblePage>,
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
    private val callbackGate = Any()
    private val callbackToken = Any()
    @Volatile private var callbacksClosed = false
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
    private val pdfStableScaleBucket = PdfStableScaleBucket()
    private var pdfLastPressureReplanRevision = Long.MIN_VALUE
    @Volatile
    private var pdfPressureReason: String? = null
    private var lastPdfStateSignature: String? = null
    private var lastPdfDemandDrawMismatchSignature: String? = null
    private var lastPdfDemandSignature: PdfDemandSignature? = null
    /** Shared-raster keys already reported, so a persistent conflict logs once, not per viewport event. */
    private val reportedRasterGeometryConflicts = HashSet<PdfHighTileKey>()
    @Volatile
    private var pdfPlannedTileEdgePx = PdfTilePlanner.DEFAULT_HIGH_TILE_EDGE_PX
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
        com.lavacrafter.notes.performance.MeasurementTrace.section("p9b:m-capacity") { populateMeasurementCapacityTraced(collector, state) }
    }

    private fun populateMeasurementCapacityTraced(collector: com.lavacrafter.notes.performance.LayerQualityCollector,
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
            "residentBytes" to snapshot.highCacheBytes,
            "displayProtectedBytes" to (pdfCoordinator?.displayProtectedBytes() ?: 0L), "displayProtectionSupported" to true,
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
        return mapOf("pdfRasterEntries" to (snapshot?.highCacheEntries ?: 0),
            "pdfRasterBytes" to (snapshot?.highCacheBytes ?: 0L),
            "nativeHandleState" to "canvas-native-handle-cache-retained")
    }

    fun setRenderingActive(active: Boolean) {
        if (callbacksClosed) return
        if (renderingActive == active) return
        if (active) {
            renderingActive = true
        } else {
            clearDemandForInactive()
        }
    }

    /** Stops viewport work while retaining reusable HIGH cache entries. */
    fun clearDemandForInactive() {
        if (!renderingActive) return
        renderingActive = false
        invalidatePdfDrawPlans()
        clearPdfDemand()
    }

    fun clearPrefetchState() {
        pdfPressureBucket = null
        pdfPressureOriginBucket = null
        pdfPlannedTileEdgePx = PdfTilePlanner.DEFAULT_HIGH_TILE_EDGE_PX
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

    private fun clearPdfDrawPlanAndDemand() {
        invalidatePdfDrawPlans()
        clearPdfDemand()
    }

    fun close() {
        // Admission/removal are atomic: a racing IO completion cannot enqueue
        // another callback that retains this disposed renderer and its View bridge.
        synchronized(callbackGate) {
            if (callbacksClosed) return
            callbacksClosed = true
            renderingActive = false
            callbackHandler.removeCallbacksAndMessages(callbackToken)
        }
        onPdfResourceReady = null
        onPdfDemandPublished = null
        onPdfPressureReplan = null
        lastPdfDemandSignature = null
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
        if (callbacksClosed) return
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
     * every HIGH raster request starts from this viewport event.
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

        val visibleHigh = ArrayList<PdfRasterRequest>()
        val guardHigh = ArrayList<PdfRasterRequest>()
        val scheduledPages = ArrayList<ScheduledPdfPage>(visiblePdfPages.size)
        val highTileEdgePx = pdfRasterTileEdgeForMotion(
            currentTileEdgePx = pdfPlannedTileEdgePx,
            recommendedTileEdgePx = coordinator.snapshot().recommendedHighTileEdgePx,
            motionState = state.pdfMotion.state,
        )
        pdfPlannedTileEdgePx = highTileEdgePx
        val requiredScale = PdfRenderScalePolicy.targetScale(state.rasterTargetScale ?: state.stableRenderScale)
        val speculativeWorkAllowed = state.prefetchEnvironment.runtimeActive &&
            !state.prefetchEnvironment.powerSaveMode &&
            state.prefetchEnvironment.thermalLevel == HistoryPrefetchThermalLevel.Normal
        val motionPlan = PdfMotionPolicy.planFor(
            state.pdfMotion.state,
            speculativeWorkAllowed = speculativeWorkAllowed,
            highRequiredWhileMoving = state.pdfMotion.highRequiredWhileMoving,
        )
        // An explicit shared raster target (canvas path) is never frozen by the old stable bucket;
        // hold-stable only applies to standalone use without one (canvas-joint-phase3.md).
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
        // Only the motion states P7-D opened to visible HIGH reuse finer resident tiles (§17.33);
        // settled and near motion still request the exact bucket.
        val reuseResidentHigh = state.pdfMotion.highRequiredWhileMoving && state.pdfMotion.state in setOf(
            PdfViewportMotionState.FAR_OR_FAST_MOVE, PdfViewportMotionState.ZOOM_UNSETTLED)
        val guardDirection = pdfGuardDirection(state.scrollDirection)
        val visiblePageIndices = visiblePageSpecs.map { spec -> spec.index }

        visiblePdfPages.forEach { (spec, data) ->
            val visibleDocument = RectF(data.pageRectDocument)
            if (!visibleDocument.intersect(viewport)) return@forEach
            val identity = PdfPageIdentity(noteId, data.sourcePath, data.sourcePageIndex)
            val sourceRevision = data.sourceRevision
            val pageLocal = PdfPageTileRect(0f, 0f, data.pageRectLocal.width(), data.pageRectLocal.height())
            val visibleLocal = PdfPageTileRect(
                left = visibleDocument.left - data.pageRectDocument.left,
                top = visibleDocument.top - data.pageRectDocument.top,
                right = visibleDocument.right - data.pageRectDocument.left,
                bottom = visibleDocument.bottom - data.pageRectDocument.top,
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
                motionPlan.enqueueNewVisibleHigh && reuseResidentHigh -> PdfMotionPolicy.reuseResidentHighWhileMoving(
                    planned = planned.visibleTileKeys,
                    pageRect = pageLocal,
                    visiblePageRect = visibleLocal,
                    selectedBucket = selectedBucket,
                    requiredScale = requiredScale,
                    isResident = { coordinator.getHigh(it) != null },
                    residentIntersecting = { tile ->
                        coordinator.highCoverage(identity, sourceRevision, pageLocal, tile).map { it.key }
                    },
                ).map { key -> PdfRasterRequest.highTile(key, data.sourceFile, pageLocal) }
                motionPlan.enqueueNewVisibleHigh -> plannedVisibleHigh
                motionPlan.enqueueUncoveredVisibleHigh -> PdfMotionPolicy.uncoveredVisibleHigh(
                    planned = planned.visibleTileKeys,
                    pageRect = pageLocal,
                    visiblePageRect = visibleLocal,
                    isResident = { coordinator.getHigh(it) != null },
                    residentIntersecting = { tile ->
                        coordinator.highCoverage(identity, sourceRevision, pageLocal, tile).mapNotNull { snapshot ->
                            PdfTilePlanner.tileRect(pageLocal, snapshot.key)
                        }
                    },
                ).map { key -> PdfRasterRequest.highTile(key, data.sourceFile, pageLocal) }
                motionPlan.retainPendingVisibleHigh -> PdfMotionPolicy.pendingVisibleHigh(
                    planned = plannedVisibleHigh,
                    stateForKey = coordinator::state,
                )
                else -> emptyList()
            }
            guardHigh += planned.guardTileKeys.map { key ->
                PdfRasterRequest.highTile(key, data.sourceFile, pageLocal)
            }
            scheduledPages.add(ScheduledPdfPage(
                documentPageIndex = spec.index,
                pageId = spec.pageId,
                pageContentUpdatedAt = spec.content.updatedAt,
                sourcePath = data.sourcePath,
                sourcePageIndex = data.sourcePageIndex,
                identity = identity,
                sourceRevision = sourceRevision,
                targetScaleBucket = normalBucket,
                scaleBucket = selectedBucket,
                visibleHighKeys = planned.visibleTileKeys,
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

        // The band the motion enters next, including pages not yet visible (P7-G, §17.36), and settled, one tile
        // row of each adjacent page (record §12.36): planned at the selected bucket as guard HIGH, after every
        // visible request. No draw plan for them.
        val guardBands = listOfNotNull(PdfMotionPolicy.lookaheadBand(viewport, state.pdfMotion.state,
            state.pdfMotion.highRequiredWhileMoving, speculativeWorkAllowed, guardDirection)) +
            PdfMotionPolicy.settledAdjacentBands(viewport, state.pdfMotion.state, speculativeWorkAllowed,
                tileEdgeDocument = highTileEdgePx / selectedBucket.rasterScale)
        val demandedHigh = (visibleHigh + guardHigh).mapTo(HashSet()) { it.key }
        guardBands.forEach { band ->
            layout.visiblePageSpecs(band).forEach { spec ->
                val data = resolvePageRequestData(state, spec.index) ?: return@forEach
                val bandDocument = RectF(data.pageRectDocument)
                if (!bandDocument.intersect(band)) return@forEach
                val pageLocal = PdfPageTileRect(0f, 0f, data.pageRectLocal.width(), data.pageRectLocal.height())
                val bandLocal = PdfPageTileRect(
                    left = bandDocument.left - data.pageRectDocument.left,
                    top = bandDocument.top - data.pageRectDocument.top,
                    right = bandDocument.right - data.pageRectDocument.left,
                    bottom = bandDocument.bottom - data.pageRectDocument.top,
                )
                PdfTilePlanner.plan(
                    pageRect = pageLocal,
                    visiblePageRect = bandLocal,
                    identity = PdfPageIdentity(noteId, data.sourcePath, data.sourcePageIndex),
                    sourceRevision = data.sourceRevision,
                    scaleBucketId = selectedBucket,
                    fixedTileEdgePx = highTileEdgePx,
                ).visibleTileKeys.forEach { key ->
                    if (demandedHigh.add(key)) guardHigh += PdfRasterRequest.highTile(key, data.sourceFile, pageLocal)
                }
            }
        }

        // Pages sharing a PDF source page (duplicates) share raster keys; the demand holds each
        // once while every page keeps its own draw plan below (issue #129).
        val dedupedDemand = PdfTileDemand.of(
            revision = 0L,
            visibleHigh = visibleHigh,
            guardHigh = guardHigh,
            visiblePages = scheduledPages.mapTo(linkedSetOf()) { PdfVisiblePage(it.identity, it.sourceRevision) },
            onGeometryConflict = ::reportSharedRasterGeometryConflict,
        )

        val signature = PdfDemandSignature(
            viewportId = state.pdfViewportId,
            viewportGeneration = state.viewportGeneration,
            motionState = state.pdfMotion.state,
            selectedBucket = selectedBucket,
            visibleHigh = dedupedDemand.visibleHigh,
            guardHigh = dedupedDemand.guardHigh,
            visiblePages = dedupedDemand.visiblePages,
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
                viewportId = state.pdfViewportId,
                viewportGeneration = state.viewportGeneration,
                demandRevision = demandRevision,
                layoutRenderSignature = layout.renderSignature,
                motionState = state.pdfMotion.state,
                desiredTargetBucket = page.targetScaleBucket,
                targetBucket = page.scaleBucket,
                fallbackBucket = null,
                targetTiles = pdfDrawTiles(page.visibleHighKeys, page.pageRectLocal),
                fallbackTiles = emptyList(),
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
            coordinator.publishDemand(dedupedDemand.copy(revision = demandRevision))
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

    /**
     * Two document pages share a raster key but disagree on geometry, so the cache cannot hold a
     * raster for both. The first claim is kept; the other page will not find its raster. Say so.
     */
    private fun reportSharedRasterGeometryConflict(claimed: PdfRasterRequest, rejected: PdfRasterRequest) {
        if (!reportedRasterGeometryConflicts.add(rejected.key)) return
        Log.w(TAG, "sharedRasterGeometryConflict key=${rejected.key} " +
            "claimed=${claimed.widthPx}x${claimed.heightPx}@${claimed.pageRect} " +
            "rejected=${rejected.widthPx}x${rejected.heightPx}@${rejected.pageRect}")
    }

    private fun pdfGuardDirection(scrollDirection: ScrollDirection): PdfTileGuardDirection = when (scrollDirection) {
        ScrollDirection.Up -> PdfTileGuardDirection.TOP
        ScrollDirection.Down -> PdfTileGuardDirection.BOTTOM
        ScrollDirection.None -> PdfTileGuardDirection.NONE
    }

    private fun onPdfResourceReady(event: PdfResourceReady) {
        CanvasPerformanceMetrics.recordPdfRasterCompletion(suspended = !renderingActive)
        if (!renderingActive) return
        dispatchPdfCallback { applyPdfResourceReady(event) }
    }

    /** Renderer state and the host's identity lookup both belong to Main. */
    private fun dispatchPdfCallback(callback: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (!callbacksClosed) callback()
            return
        }
        val notification = com.lavacrafter.notes.performance.RenderNotificationProbe.current()
        synchronized(callbackGate) {
            if (callbacksClosed) return
            callbackHandler.postAtTime(Runnable {
                if (!callbacksClosed) {
                    com.lavacrafter.notes.performance.RenderNotificationProbe.trace(notification, callback)
                }
            }, callbackToken, SystemClock.uptimeMillis())
        }
    }

    private fun applyPdfResourceReady(event: PdfResourceReady) {
        if (!renderingActive) return
        pdfCacheRevision += 1L
        if (pdfDiagnosticsEnabled) {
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
        dispatchPdfCallback { applyPdfPressureReplan(replan) }
    }

    private fun applyPdfPressureReplan(replan: PdfPressureReplan) {
        if (!renderingActive) {
            CanvasPerformanceMetrics.recordSuspendedRetry()
            return
        }
        if (replan.suggestedScaleBucket == null ||
            replan.demandRevision != pdfDemandRevision ||
            replan.demandRevision == pdfLastPressureReplanRevision
        ) return
        pdfLastPressureReplanRevision = replan.demandRevision
        val failedBucket = replan.failedKey.scaleBucketId
        pdfPressureOriginBucket = pdfPressureOriginBucketForReplan(
            pressureBucket = pdfPressureBucket,
            pressureOriginBucket = pdfPressureOriginBucket,
            failedBucket = failedBucket,
        )
        pdfPressureBucket = replan.suggestedScaleBucket
        pdfPressureReason = replan.reason.name
        // Pressure changes raster demand, not the validity of already resident coverage.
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

    /** Draw-only PDF canvas path: paper, then HIGH cache reads from a matching draw plan. */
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
        var highDrawCount = 0
        var measuredHighPageComplete = false
        var drawOutcome = "drawn"
        var planMatchesViewport: Boolean? = null
        try {
            drawPaperBackground(canvas, pageRect)
            pageContent?.background?.let { background -> drawPageTemplate(canvas, pageRect, background) }
            if (pageContent?.type != PageContentType.PDF) return
            CanvasPerformanceMetrics.recordPdfDraw()
            if (!pageContent.background.hasVerifiedPdfSourceMetrics(pageRect.width(), pageRect.height())) {
                drawOutcome = "unverified-source-metrics"
                drawUnreadablePdfPlaceholder(canvas, pageRect)
                return
            }
            drawOutcome = "missing-source-or-backend"
            val noteId = state.noteId ?: return
            val sourcePath = pageContent.sourcePath?.takeIf(String::isNotBlank) ?: return
            if (!BuildConfig.ENABLE_PDF_BACKEND || coordinator == null) return
            drawOutcome = "not-visible"
            val visibleRect = visibleRectForPage(pageRect, viewportRect) ?: return
            val visibleLocal = PdfPageTileRect(
                left = visibleRect.left - pageRect.left,
                top = visibleRect.top - pageRect.top,
                right = visibleRect.right - pageRect.left,
                bottom = visibleRect.bottom - pageRect.top,
            )
            drawOutcome = "missing-page-spec"
            val pageSpec = state.pageLayout?.pageSpec(pageIndex) ?: return
            val canonicalPageRect = state.pageLayout.pageRect(pageSpec)
            val canonicalVisibleDocument = RectF(canonicalPageRect)
            val canonicalViewport = state.viewportRect
            if (canonicalViewport == null || !canonicalVisibleDocument.intersect(canonicalViewport)) {
                drawOutcome = "canonical-not-visible"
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
                drawOutcome = "no-plan"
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
                drawOutcome = "plan-source-or-layout-mismatch"
                recordPdfPlanPending(noteId, pageIndex, plan)
                return
            }

            val canPresentHigh = publishedPlans.highEnabled && publishedPdfDrawPlans === publishedPlans &&
                plan.canPresentHighIn(state.pdfViewportId)
            // Nothing to present: do not select (a selection replaces this page's presentation hold).
            if (!canPresentHigh) {
                drawOutcome = "high-not-presentable"
                recordPdfPlanPending(noteId, pageIndex, plan)
                return
            }
            drawPass = coordinator.acquireDrawPass()
            // Finish this immutable frame selection under its draw pass.
            val token = coordinator.selectPresentation(plan.demandRevision, plan.identity, plan.sourceRevision,
                plan.pageRectLocal, visibleLocal, owner = plan.viewportId to plan.documentPageIndex)
            val coverage = token?.high.orEmpty()
            val successfulDraws = mutableListOf<PdfRenderCoordinator.PresentationDraw>()
            val outerClip = pdfCanvasClipBounds(canvas)

            val exactPlan = plan.matchesViewport(
                state.pdfViewportId,
                state.viewportGeneration,
                canonicalVisibleLocal,
            )
            planMatchesViewport = exactPlan
            drawOutcome = "drawn"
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

            val claimed = mutableListOf<PdfPageTileRect>()
            // Debug diagnostics only (9B record §23): why a settled draw presents fewer exact tiles than its plan.
            val drawTrace = if (pdfDiagnosticsEnabled && exactPlan && plan.motionState == PdfViewportMotionState.SETTLED) {
                ArrayList<String>(coverage.size)
            } else null
            coverage.forEach { snapshot ->
                val rect = PdfTilePlanner.tileRect(plan.pageRectLocal, snapshot.key)
                if (rect == null) {
                    drawTrace?.add("${pdfDiagnosticKey(snapshot.key)}:no-tile-rect")
                    return@forEach
                }
                lastPdfBitmapDrawReason = null
                val regions = drawHighTileBitmap(canvas, snapshot, pageRect, visibleRect, rect, state, canonicalPageRect, outerClip, claimed)
                drawTrace?.add("${pdfDiagnosticKey(snapshot.key)}@${snapshot.renderScale}" +
                    "${if (snapshot.key in plan.targetVisibleTileKeys) "T" else "-"}:" +
                    "${lastPdfBitmapDrawReason ?: "?"}/${regions.size}")
                if (regions.isNotEmpty()) {
                    successfulDraws += PdfRenderCoordinator.PresentationDraw(snapshot.key, regions)
                    if (snapshot.key in plan.targetVisibleTileKeys) highDrawCount += 1
                }
                claimed += rect
            }
            if (drawTrace != null && highDrawCount < plan.targetTiles.size) {
                logPdfDrawShortfall(canvas, noteId, pageIndex, plan, highDrawCount, drawTrace, pageRect, visibleRect,
                    outerClip, coverage.size)
            }
            coordinator.acknowledgePresentationRegions(token, successfulDraws)
            if (publishedPdfDrawPlans !== publishedPlans) {
                drawOutcome = "plan-replaced-mid-frame"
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
            state.qualityCollector?.let { collector ->
                measuredHighPageComplete = rasterRegionsCover(RectF(visibleLocal.left, visibleLocal.top,
                    visibleLocal.right, visibleLocal.bottom).toQualityRect(), successfulDraws.filter { draw ->
                    coverage.firstOrNull { it.key == draw.key }?.renderScale?.let {
                        it + 1e-6 >= state.viewportTransform.safeScale
                    } == true
                }.flatMap { it.regions })
                // Attribution for a page short of HIGH (Phase 7 §17.51): planned targets not drawn
                // at target density, and where each one stands.
                if (!measuredHighPageComplete) {
                    val drawnAtTarget = successfulDraws.mapNotNullTo(hashSetOf()) { draw ->
                        draw.key.takeIf { coverage.firstOrNull { it.key == draw.key }?.renderScale?.let { scale ->
                            scale + 1e-6 >= state.viewportTransform.safeScale } == true }
                    }
                    val missing = plan.targetVisibleTileKeys.filter { it !in drawnAtTarget }
                    collector.missingTargets(com.lavacrafter.notes.performance.MeasurementTrace.section("p9b:m-missing-targets") {
                        coordinator.measurementKeyStates(missing) }.map { it + ("pageIndex" to pageIndex) },
                        missing.size)
                }
            }
        } finally {
            if (pageContent?.type == PageContentType.PDF) state.qualityCollector?.let {
                it.allHighTilesComplete = it.allHighTilesComplete && measuredHighPageComplete
                it.pageOutcome(pageIndex, drawOutcome, highDrawCount, planMatchesViewport)
            }
            drawPass?.close()
            if (recordDrawTiming && pageContent?.type == PageContentType.PDF) {
                val drawDurationMs = (SystemClock.elapsedRealtimeNanos() - drawStartedNanos) / 1_000_000.0
                Log.d(
                    TAG,
                    "pdfDrawResult highTileDrawCount=$highDrawCount " +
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

    /** Debug diagnostics only: outcome of the last [drawPdfBitmap] call on the UI thread (9B record §23). */
    private var lastPdfBitmapDrawReason: String? = null

    private fun pdfDiagnosticKey(key: PdfHighTileKey): String =
        "p${key.identity.pageIndex}b${key.scaleBucketId.scalePermille}x${key.tileX}y${key.tileY}"

    private fun logPdfDrawShortfall(
        canvas: Canvas,
        noteId: Long,
        pageIndex: Int,
        plan: PdfDrawPlan,
        highDrawCount: Int,
        drawTrace: List<String>,
        pageRect: RectF,
        visibleRect: RectF,
        outerClip: QualityRect?,
        coverageSize: Int,
    ) {
        val deviceClip = android.graphics.Rect()
        val hasClip = canvas.getClipBounds(deviceClip)
        Log.w(
            TAG,
            "pdfDrawShortfall noteId=$noteId page=$pageIndex gen=${plan.viewportGeneration} rev=${plan.demandRevision} " +
                "uptimeNanos=${if (android.os.Build.VERSION.SDK_INT >= 35) SystemClock.uptimeNanos() else SystemClock.uptimeMillis() * 1_000_000L} canvas=${System.identityHashCode(canvas)} " +
                "hw=${canvas.isHardwareAccelerated} drawnExact=$highDrawCount/${plan.targetTiles.size} " +
                "targets=${plan.targetTiles.map { pdfDiagnosticKey(it.key) }} coverage=$coverageSize " +
                "tiles=$drawTrace pageRect=$pageRect visibleRect=$visibleRect outerClip=$outerClip " +
                "localClip=${if (hasClip) deviceClip.toShortString() else "none"}",
        )
    }

    private fun drawHighTileBitmap(
        canvas: Canvas,
        snapshot: PdfBitmapSnapshot<PdfHighTileKey>,
        pageRect: RectF,
        visibleRect: RectF,
        tile: PdfPageTileRect,
        state: InkHistoryRenderState,
        documentPageRect: RectF,
        outerClip: QualityRect?,
        excluded: List<PdfPageTileRect> = emptyList(),
    ): List<QualityRect> {
        if (snapshot.bitmap.isRecycled) return emptyList()
        val destination = RectF(
            pageRect.left + tile.left,
            pageRect.top + tile.top,
            pageRect.left + tile.right,
            pageRect.top + tile.bottom,
        )
        val scale = snapshot.key.scaleBucketId.rasterScale
        val tileLeft = snapshot.key.tileX * snapshot.key.fixedTileEdgePx
        val tileTop = snapshot.key.tileY * snapshot.key.fixedTileEdgePx
        val bitmapRect = RectF(pageRect.left + tileLeft / scale, pageRect.top + tileTop / scale,
            pageRect.left + (tileLeft + snapshot.bitmap.width) / scale,
            pageRect.top + (tileTop + snapshot.bitmap.height) / scale)
        return drawPdfBitmap(canvas, snapshot, bitmapRect, destination, pageRect, visibleRect,
            state, documentPageRect, outerClip, excluded)
    }

    /** Clip the original bitmap transform, never round and stretch a per-region source crop. */
    private fun drawPdfBitmap(canvas: Canvas, snapshot: PdfBitmapSnapshot<*>, bitmapRect: RectF,
                              coreRect: RectF, pageRect: RectF, visibleRect: RectF,
                               state: InkHistoryRenderState, documentPageRect: RectF,
                               outerClip: QualityRect?,
                                excluded: List<PdfPageTileRect>): List<QualityRect> {
        val destination = RectF(coreRect)
        if (!destination.intersect(visibleRect)) {
            if (pdfDiagnosticsEnabled) lastPdfBitmapDrawReason = "outside-visible"
            return emptyList()
        }
        if (!destination.intersect(bitmapRect)) {
            if (pdfDiagnosticsEnabled) lastPdfBitmapDrawReason = "outside-bitmap"
            return emptyList()
        }
        val regions = pdfClippedDrawRegions(outerClip, destination, pageRect, excluded)
        val save = canvas.save()
        try {
            canvas.clipRect(destination)
            excluded.forEach { canvas.clipOutRectCompat(RectF(pageRect.left + it.left, pageRect.top + it.top,
                pageRect.left + it.right, pageRect.top + it.bottom)) }
            if (canvas.quickRejectCompat(destination)) {
                if (pdfDiagnosticsEnabled) lastPdfBitmapDrawReason = "quick-reject"
                return emptyList()
            }
            if (pdfDiagnosticsEnabled) lastPdfBitmapDrawReason = if (regions.isEmpty()) "drawn-no-region" else "drawn"
            canvas.drawBitmap(snapshot.bitmap, null, bitmapRect, bitmapPaint)
            regions.forEach { region ->
                state.qualityCollector?.draw(QualityRect(region.left + documentPageRect.left,
                    region.top + documentPageRect.top, region.right + documentPageRect.left,
                    region.bottom + documentPageRect.top), snapshot.renderScale.toDouble(), resource = snapshot.bitmap)
            }
            return regions
        } finally { canvas.restoreToCount(save) }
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
