package com.lavacrafter.notes

import com.lavacrafter.notes.performance.CanvasPerformanceMetrics
import com.lavacrafter.notes.performance.LayerQuality
import com.lavacrafter.notes.performance.QualityRect
import com.lavacrafter.notes.performance.toQualityRect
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
import android.content.ComponentCallbacks2
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.os.Looper
import android.os.Handler
import android.graphics.RectF
import android.util.Log
import android.util.AttributeSet
import android.util.Size
import android.view.View
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageContentType
import com.lavacrafter.notes.ink.InkBackendFactory
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.ink.InkHistoryRenderState
import com.lavacrafter.notes.ink.InkHistoryRenderer
import com.lavacrafter.notes.ink.HistoryTileFrameDiagnostics
import com.lavacrafter.notes.ink.HistoryViewportInteraction
import com.lavacrafter.notes.ink.HistoryTileQualityContract
import com.lavacrafter.notes.ink.HistoryPrefetchEnvironment
import com.lavacrafter.notes.ink.HistoryPrefetchInteractionHint
import com.lavacrafter.notes.ink.HistoryPrefetchThermalLevel
import com.lavacrafter.notes.ink.HistoryCoverageAnchor
import com.lavacrafter.notes.ink.HistoryCoverageTriggerPolicy
import com.lavacrafter.notes.ink.HistorySnapshotUiUpdate
import com.lavacrafter.notes.ink.HistorySnapshotUiUpdateContext
import com.lavacrafter.notes.ink.HistorySnapshotUiUpdatePolicy
import com.lavacrafter.notes.ink.HistoryTileCachedEvent
import com.lavacrafter.notes.ink.HistoryViewportMotion
import com.lavacrafter.notes.ink.PageBackgroundRenderer
import com.lavacrafter.notes.ink.RenderedStrokeConfirmation
import com.lavacrafter.notes.ink.ScrollDirection
import com.lavacrafter.notes.ink.pdf.PdfSnapshotUiUpdate
import com.lavacrafter.notes.ink.pdf.PdfSnapshotUiUpdatePolicy
import com.lavacrafter.notes.ink.pdf.PdfViewportMotionTracker
import com.lavacrafter.notes.ink.pdf.PdfViewportMotionSnapshot
import com.lavacrafter.notes.ink.history.HistoryContentIdentity
import com.lavacrafter.notes.ink.history.HistoryMovingQualityPolicy
import com.lavacrafter.notes.ink.history.HistorySceneSnapshotFactory
import com.lavacrafter.notes.canvas.render.CanvasMotionQuality
import com.lavacrafter.notes.canvas.render.CanvasRenderContext
import com.lavacrafter.notes.canvas.render.CanvasRenderEvent
import com.lavacrafter.notes.canvas.render.CanvasRenderResourceKind
import com.lavacrafter.notes.canvas.render.CanvasRenderUiUpdate
import com.lavacrafter.notes.canvas.render.CanvasViewportMotionSnapshot
import com.lavacrafter.notes.canvas.render.CanvasViewportMotionState
import com.lavacrafter.notes.canvas.render.PdfRenderParticipant
import com.lavacrafter.notes.ink.maySkipCacheMissHistoryTiles
import com.lavacrafter.notes.ink.resolveVisibleHistoryContentRects
import com.lavacrafter.notes.canvas.FORCE_HISTORY_CANVAS_SOFTWARE_LAYER_FOR_DEBUG
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

data class HistoryCanvasRenderInputs(
    val drawingData: DrawingData,
    val activeBranchId: String,
    val allowInteractiveTileMissRenders: Boolean,
    val cacheOnlyComposition: Boolean = false,
    val viewportInteraction: HistoryViewportInteraction = HistoryViewportInteraction.Settled,
    val canvasConfig: CanvasConfig,
    val canvasDimensions: Size?,
    val viewportTransform: CanvasViewportTransform,
    val renderScaleBucket: Float,
    val minimumReachableViewportScale: Float,
    val renderPageBackgrounds: Boolean,
    val viewportRect: RectF?,
    val pageLayout: PageLayout?,
    val pageGapPx: Float,
    val noteId: Long?,
    val pageContents: List<PageContentData>,
    val noteContentFileStore: NoteContentFileStore?,
    val sceneGeneration: Long = 0L,
)

class HistoryCanvasView : View {
    private val historyRenderer: InkHistoryRenderer
    private val pageBackgroundRenderer: PageBackgroundRenderer

    @JvmOverloads
    constructor(
        context: Context,
        attrs: AttributeSet? = null,
        defStyleAttr: Int = 0,
    ) : this(
        context = context,
        attrs = attrs,
        defStyleAttr = defStyleAttr,
        historyRenderer = InkBackendFactory.createHistoryRenderer(context),
        pageBackgroundRenderer = PageBackgroundRenderer(context),
    )

    internal constructor(
        context: Context,
        attrs: AttributeSet? = null,
        defStyleAttr: Int = 0,
        historyRenderer: InkHistoryRenderer,
        pageBackgroundRenderer: PageBackgroundRenderer = PageBackgroundRenderer(context),
    ) : super(context, attrs, defStyleAttr) {
        this.historyRenderer = historyRenderer
        this.pageBackgroundRenderer = pageBackgroundRenderer
        configurePdfResourceReadyBridge()
    }

    companion object {
        private const val TRANSFORM_ACTIVE_WINDOW_MS: Long = 120L
        private const val STABLE_RENDER_SCALE_DELAY_MS: Long = 160L
        private const val SETTLE_INVALIDATE_MARGIN_MS: Long = 8L
        private const val SNAPSHOT_INVALIDATE_MIN_INTERVAL_MS: Long = 32L
        private const val FAST_SCROLL_VELOCITY_DOC_UNITS_PER_SEC: Float = 2200f
        private const val PDF_ZOOM_SCALE_EPSILON: Float = 0.001f
        private const val VIEWPORT_SCALE_UNSETTLED_EPSILON: Float = 0.05f
        private const val REALTIME_INPUT_HISTORY_DEFER_WINDOW_MS: Long = 120L
        private const val IDLE_HISTORY_PREFETCH_BATCH_DELAY_MS: Long = 16L
        private const val VIEWPORT_MOTION_MIN_SAMPLE_MS: Long = 4L
        private const val VIEWPORT_MOTION_MAX_JUMP_MULTIPLIER: Float = 4f
        private const val FAST_SCROLL_IDLE_SETTLE_MS: Long = 96L
        private const val HISTORY_HOLD_IDLE_MS: Long = 180L
        private val NEXT_PDF_VIEWPORT_ID = AtomicLong(1L)
        private val historyCallbackHandler by lazy { Handler(Looper.getMainLooper()) }
    }

    private var drawingData: DrawingData? = null
    private var activeBranchId: String? = null
    private var sceneGeneration: Long = 0L
    private var viewportTransform: CanvasViewportTransform = CanvasViewportTransform(1f, 0f, 0f)
    private var presentedViewportTransformBase: CanvasViewportTransform? = null
    private var renderScaleBucket: Float = 1f
    private var minimumReachableViewportScale: Float = 1f
    private var requestedRenderScaleBucket: Float = 1f
    private var lastLoggedContentRevision: Long = Long.MIN_VALUE
    @Volatile
    private var isInteracting: Boolean = false
    /** Accepted scrollbar contact; generic Surface transform updates must not end this stream. */
    private var historyFastScrollContactActive: Boolean = false
    @Volatile
    private var forceViewportCatchUpAfterInteraction: Boolean = false
    @Volatile
    private var lastViewportTransformUpdateUptimeMs: Long = 0L
    @Volatile
    private var lastViewportSettledUptimeMs: Long = 0L
    @Volatile
    private var lastSnapshotInvalidateUptimeMs: Long = 0L
    @Volatile
    private var pendingSnapshotInvalidate: Boolean = false
    @Volatile
    private var pendingSettleInvalidate: Boolean = false
    @Volatile
    private var pendingStableRenderScaleApply: Boolean = false
    @Volatile
    private var realtimeInputActiveUntilUptimeMs: Long = 0L
    @Volatile
    private var deferredHistoryCatchUpWanted: Boolean = false
    @Volatile
    private var pendingDeferredHistoryCatchUp: Boolean = false
    @Volatile
    private var pendingRealtimeInputSettle: Boolean = false
    @Volatile
    private var pendingIdleHistoryPrefetch: Boolean = false
    @Volatile
    private var viewportGeneration: Long = 0L
    @Volatile
    private var scrollVelocityY: Float = 0f
    @Volatile
    private var scrollDirection: ScrollDirection = ScrollDirection.None
    @Volatile
    private var isFastScrolling: Boolean = false
    @Volatile
    private var pendingFastScrollSettle: Boolean = false
    private var detachedFromWindow: Boolean = false
    private val historyCallbackGate = Any()
    private val historyCallbackToken = Any()
    @Volatile private var historyCallbacksClosed = false
    private var lastViewportRectSample: RectF? = null
    private var lastViewportRectSampleUptimeMs: Long = 0L
    private var lastViewportMotionRectSample: RectF? = null
    private var lastViewportMotionSampleUptimeMs: Long = 0L
    private var lastReliableViewportMotionUptimeMs: Long = 0L
    private var smoothedViewportVelocityX: Float = 0f
    private var smoothedViewportVelocityY: Float = 0f
    private var settledPrefetchMotionHint: HistoryViewportMotion = HistoryViewportMotion.Unreliable
    private var settledPrefetchMotionGeneration: Long = Long.MIN_VALUE
    private var lastLoggedPdfRenderStateSignature: String? = null
    private var historyFrameId: Long = 0L
    private var latestHistoryTileDiagnostics: HistoryTileFrameDiagnostics? = null
    /** Profile only: computed off the UI thread (9B record §16); read through [measuredDisplayQuality]. */
    private var measuredLayerQuality: com.lavacrafter.notes.performance.DeferredLayerQuality? = null
    private var measuredLayerStamp: List<Any?>? = null
    private var measuredLayerFrameToken = 0L
    internal var onMeasurementDemandPublished: ((String, Long, Long) -> Unit)? = null
    private var lastMeasuredInkPublicationAtNanos: Long? = null
    /** (traversal token, elapsed-realtime nanos at which this view finished recording its draw, before measurement bookkeeping). */
    internal var onMeasurementDrawn: ((Long, Long) -> Unit)? = null
    internal val measurementDemandRevision: Long
        get() = if (renderPageBackgrounds) pageBackgroundRenderer.measurementDemandRevision else historyRenderer.measurementDemandRevision()
    internal val measurementPdfRevision: Long get() = pageBackgroundRenderer.measurementSourceRevision
    internal fun setMeasurementOwner(ownerId: String) {
        pageBackgroundRenderer.setMeasurementOwner(ownerId)
        historyRenderer.setMeasurementOwner(ownerId)
    }
    private fun measurementViewStamp(): List<Any?> = listOf(noteId, activeBranchId,
        drawingData?.contentRevision, hiddenStrokeIdentityGeneration, pageLayout?.renderSignature,
        viewportTransform, viewportRect?.toQualityRect(), if (renderPageBackgrounds) measurementPdfRevision else 0L)
    internal fun measuredDisplayQuality(frameToken: Long = Long.MAX_VALUE): com.lavacrafter.notes.performance.DeferredLayerQuality? =
        measuredLayerQuality?.takeIf { measuredLayerFrameToken <= frameToken && measuredLayerStamp == measurementViewStamp() }
    internal fun measurementDisplayFailure(frameToken: Long): String? {
        if (measuredLayerQuality == null) return "no-measured-display-list"
        if (measuredLayerFrameToken > frameToken) return "future-traversal"
        val current = measurementViewStamp()
        val fields = listOf("note", "branch", "content", "hidden-strokes", "layout", "transform", "viewport", "pdf-source")
        val changed = current.indices.firstOrNull { measuredLayerStamp?.getOrNull(it) != current[it] }
        return changed?.let { "display-stamp-${fields[it]}-changed" }
    }
    /** Profile measurement: tells a redraw this traversal skipped from content drawn for another view. */
    internal fun measurementStampDetail(frameToken: Long): Map<String, Any?> = mapOf(
        "drewThisTraversal" to (measuredLayerFrameToken == frameToken),
        "lastDrawFrameToken" to measuredLayerFrameToken,
        "stampViewport" to (measuredLayerStamp?.getOrNull(6) as? com.lavacrafter.notes.performance.QualityRect)?.asList(),
        "previousDrawComplete" to measuredLayerQuality?.get()?.complete,
    )
    internal fun measurementDisplayState(): Map<String, Any?> = mapOf(
        "viewport" to measurementViewport().asList(), "liveScale" to measurementLiveScale,
        "failureReason" to measurementDisplayFailure(Long.MAX_VALUE), "lastDrawFrameToken" to measuredLayerFrameToken,
        "lastDrawQuality" to measuredLayerQuality?.get()?.asMap(),
        "lastDrawViewport" to (measuredLayerStamp?.getOrNull(6) as? QualityRect)?.asList())
    internal val measurementContentRevision: Long get() = drawingData?.contentRevision ?: 0L
    internal fun measurementViewport(): com.lavacrafter.notes.performance.QualityRect {
        val transform = viewportTransform
        val left = transform.screenOriginDocumentX
        val originY = transform.screenOriginDocumentY
        val endY = originY + (if (transform.invertYAxis) -1 else 1) * height / transform.safeScale.toDouble()
        return com.lavacrafter.notes.performance.QualityRect(left, minOf(originY, endY),
            left + width / transform.safeScale.toDouble(), maxOf(originY, endY))
    }
    internal val measurementLiveScale: Double get() = viewportTransform.safeScale.toDouble()

    /** Read-only terminal facts, independent of cache readiness or whether a HIGH frame exists. */
    internal fun measurementMotionState(): Map<String, Any?> = mapOf(
        "viewport" to measurementViewport().asList(), "liveScale" to measurementLiveScale,
        "requestedScale" to requestedRenderScaleBucket.toDouble(), "appliedScale" to renderScaleBucket.toDouble(),
        "stableScale" to sharedViewportMotion?.stableScale?.toDouble(),
        "rasterTargetScale" to sharedViewportMotion?.rasterTargetScale?.toDouble(),
        "state" to sharedViewportMotion?.state?.name, "source" to sharedViewportMotion?.source?.name,
        "phase" to sharedViewportMotion?.phase?.name,
        "operationGeneration" to sharedViewportMotion?.operationGeneration,
    )
    internal fun clearRasterCachesForMeasurement(): Map<String, Any?> {
        check(com.lavacrafter.notes.BuildConfig.ENABLE_CANVAS_MEASUREMENT_DETAILS)
        val pdf = pageBackgroundRenderer.clearRasterCachesForMeasurement()
        historyRenderer.clearCache()
        measuredLayerQuality = null
        measuredLayerStamp = null
        // A production cold start is a return to the foreground (ON_START -> setRenderingActive(true)),
        // which replans PDF demand and redraws at once. Do the same, so the refill does not wait for
        // the first MOVE (Phase 7 §17.57).
        val replanned = renderingActive
        if (replanned) {
            schedulePdfViewportPlan()
            rebuildHistory(HistoryInvalidationScope.Full)
        }
        return pdf + mapOf("inkRasterBytes" to historyRenderer.residentBitmapBytes(),
            "coldReactivation" to if (replanned) "foreground-return-replan" else "inactive-no-replan")
    }
    private var pendingHistoryInvalidationScope: HistoryInvalidationScope = HistoryInvalidationScope.Full
    private var hiddenStrokeIdentityGeneration: Long = 0L
    private var cachedHiddenStrokeIdentityGeneration: Long = Long.MIN_VALUE
    private var sortedHiddenStrokeIds: List<Int> = emptyList()
    private var cachedHistoryContentIdentity: HistoryContentIdentity? = null
    private var historyCoverageAnchor: HistoryCoverageAnchor? = null
    private var nextHistoryCoverageAnchorGeneration: Long = 0L
    private var lastHistoryCoveragePrefetchSignature: String? = null
    private val idleHistoryPrefetchScaleQueue = ArrayDeque<Float>()
    private var idleHistoryPrefetchBaseState: InkHistoryRenderState? = null
    private var applyingRenderInputs: Boolean = false
    private var allowInteractiveTileMissRenders: Boolean = false
    private var cacheOnlyComposition: Boolean = false
    private var requestedViewportInteraction: HistoryViewportInteraction = HistoryViewportInteraction.Settled
    private var historyPrefetchInteractionHint: HistoryPrefetchInteractionHint = HistoryPrefetchInteractionHint.Idle
    private var renderingActive: Boolean = true
    private val pdfViewportId: Long = NEXT_PDF_VIEWPORT_ID.getAndIncrement()
    private val pdfViewportMotionTracker = PdfViewportMotionTracker()
    /** Installed by the per-session coordinator. Standalone views retain the legacy fallback. */
    private var sharedViewportMotion: CanvasViewportMotionSnapshot? = null
    private var sharedViewportMotionRequired: Boolean = false
    private var pendingHistoryHoldContext: CanvasRenderContext? = null
    private var pendingHistoryHoldIdentity: HistoryContentIdentity? = null
    private var historyHoldArmedViewportGeneration: Long = Long.MIN_VALUE
    private val historyHoldRunnable = Runnable {
        val context = pendingHistoryHoldContext ?: return@Runnable
        pendingHistoryHoldContext = null
        val identity = pendingHistoryHoldIdentity
        pendingHistoryHoldIdentity = null
        val state = snapshotRenderState() ?: return@Runnable
        if (!renderingActive || !isAttachedToWindow || !state.rawInteracting ||
            state.pdfZoomingOutActive || state.viewportScaleUnsettled || isRealtimeInputActive() ||
            state.viewportInteraction == HistoryViewportInteraction.Zoom ||
            state.viewportGeneration != historyHoldArmedViewportGeneration ||
            state.sceneGeneration != context.sceneSnapshot.generation.value ||
            state.noteId != context.sceneSnapshot.noteId || state.activeBranchId != context.sceneSnapshot.branchId ||
            state.preparedHistoryContentIdentity != identity ||
            state.viewportRect != context.motion.currentViewportRect
        ) return@Runnable
        // History-only: do not dispatch to the shared tracker (PDF/Image) or advance its anchor.
        val update = requestHistoryCoveragePlanFromCoordinator(
            context, CanvasRenderEvent.ViewportChanged(context.sceneSnapshot), heldWithoutMove = true,
        )
        if (CanvasRenderResourceKind.InkHistory in update.invalidateResources) postInvalidateOnAnimation()
    }
    @Volatile
    private var pendingPdfViewportSchedule: Boolean = false
    private val pdfSnapshotBatchLock = Any()
    private var pdfCallbacksAccepted: Boolean = false
    private var pendingPdfSnapshotBatch: Boolean = false
    private var pendingPdfSnapshotPlan: Boolean = false
    private var pendingPdfSnapshotInvalidate: Boolean = false
    private val settleInvalidateRunnable = Runnable {
        pendingSettleInvalidate = false
        if (!isInteracting) {
            logDebug("pdfSettleRefresh: fired reason=settled")
            cancelSnapshotInvalidate()
            schedulePdfViewportPlan()
            postInvalidateOnAnimation()
        } else {
            logDebug("pdfSettleRefresh: skipped reason=interacting")
        }
    }
    private val snapshotInvalidateRunnable = Runnable {
        pendingSnapshotInvalidate = false
        if (shouldDeferSnapshotInvalidate()) {
            scheduleSettleInvalidateIfNeeded()
            return@Runnable
        }
        lastSnapshotInvalidateUptimeMs = SystemClock.uptimeMillis()
        postInvalidateOnAnimation()
    }
    private val stableRenderScaleApplyRunnable = Runnable {
        if (!pendingStableRenderScaleApply) return@Runnable
        pendingStableRenderScaleApply = false
        if (shouldHoldStableRenderScale()) {
            // The interaction-end path schedules the one required settle application. Polling
            // throughout a long gesture only wakes the UI thread without making progress.
            logDebug("pdfSettleRefresh: deferred reason=stable_scale_hold")
            return@Runnable
        }
        if (applyRequestedRenderScaleBucket()) {
            logDebug("pdfSettleRefresh: fired reason=stable_scale_applied")
            schedulePdfViewportPlan()
        }
    }
    private val deferredHistoryCatchUpRunnable = Runnable {
        pendingDeferredHistoryCatchUp = false
        if (isRealtimeInputActive()) {
            logDebug("historyCatchUp: reschedule activeUntil=$realtimeInputActiveUntilUptimeMs")
            scheduleDeferredHistoryCatchUp()
        } else if (isInteracting || isEffectivelyInteracting() || isFastScrolling || isPdfZoomingOutActive() || isViewportScaleUnsettled()) {
            logDebug("historyCatchUp: reschedule reason=viewport_unstable fastScroll=$isFastScrolling")
            scheduleSettleInvalidateIfNeeded()
            scheduleStableRenderScaleApplyIfNeeded()
        } else if (deferredHistoryCatchUpWanted) {
            deferredHistoryCatchUpWanted = false
            logDebug("historyCatchUp: run postInvalidate")
            postInvalidateOnAnimation()
        }
    }
    private val realtimeInputSettleRunnable = Runnable {
        pendingRealtimeInputSettle = false
        if (isRealtimeInputActive()) {
            scheduleRealtimeInputSettle()
        } else {
            logDebug("historyRealtime: settled")
            val settledCallback = onRealtimeInputSettled
            if (settledCallback != null) {
                settledCallback.invoke()
            } else {
                schedulePdfViewportPlan()
                postInvalidateOnAnimation()
            }
        }
    }
    private val fastScrollSettleRunnable = Runnable {
        pendingFastScrollSettle = false
        if (detachedFromWindow || !renderingActive) return@Runnable
        val elapsedMs = SystemClock.uptimeMillis() - lastViewportRectSampleUptimeMs
        if (!isFastScrolling || elapsedMs < FAST_SCROLL_IDLE_SETTLE_MS) {
            if (isFastScrolling) {
                scheduleFastScrollSettleIfNeeded()
            }
            return@Runnable
        }
        isFastScrolling = false
        lastViewportSettledUptimeMs = SystemClock.uptimeMillis()
        scrollVelocityY = 0f
        scrollDirection = ScrollDirection.None
        logDebug("historyScrollState: fastScrollSettled frame=$historyFrameId elapsedMs=$elapsedMs")
        schedulePdfViewportPlan()
        postInvalidateOnAnimation()
    }
    private val idleHistoryPrefetchRunnable = Runnable {
        runIdleHistoryPrefetchBatch()
    }
    private val pdfSnapshotBatchRunnable = Runnable {
        val update = synchronized(pdfSnapshotBatchLock) {
            if (!pendingPdfSnapshotBatch) {
                PdfSnapshotUiUpdatePolicy.NONE
            } else {
                val captured = PdfSnapshotUiUpdate(
                    scheduleViewportPlan = pendingPdfSnapshotPlan,
                    invalidateCanvas = pendingPdfSnapshotInvalidate,
                )
                pendingPdfSnapshotBatch = false
                pendingPdfSnapshotPlan = false
                pendingPdfSnapshotInvalidate = false
                captured
            }
        }
        if (!update.hasWork || !renderingActive || !renderPageBackgrounds) {
            return@Runnable
        }
        if (update.scheduleViewportPlan) {
            schedulePdfViewportPlan()
        }
        if (update.invalidateCanvas) {
            scheduleSnapshotInvalidate()
        }
    }
    private val pdfViewportScheduleRunnable = Runnable {
        pendingPdfViewportSchedule = false
        if (!renderingActive || !renderPageBackgrounds) return@Runnable
        snapshotRenderState()?.let(pageBackgroundRenderer::scheduleViewport)
    }
    var externalInvalidationDisabled: Boolean = false

    var noteId: Long? = null
    var pageContents: List<PageContentData> = emptyList()
    var noteContentFileStore: NoteContentFileStore? = null
    var renderPageBackgrounds: Boolean = true
    /** Host bridge for coalescing PDF completion effects through CanvasRenderCoordinator. */
    internal var onPdfSnapshotUiUpdate: ((PdfSnapshotUiUpdate) -> Unit)? = null
    /** Host bridge for coalescing history cache completions through CanvasRenderCoordinator. */
    internal var onHistorySnapshotUiUpdate: ((HistorySnapshotUiUpdate) -> Unit)? = null
    // Measurement only: a presentation-changing completion the UI update policy ignored, with the mismatching field.
    internal var onMeasurementHistoryUiRejected: ((String) -> Unit)? = null

    var hiddenStrokeIds: Set<Int> = emptySet()
        set(value) {
            if (field == value) {
                return
            }
            field = value.toSet()
            val before = sortedHiddenStrokeIds
            sortedHiddenStrokeIds = field.sorted()
            hiddenStrokeIdentityGeneration += 1L
            // Declare the change so history repairs only the hidden/shown strokes' region instead of treating an
            // unexplained identity change as destructive (#164).
            recordHistoryInvalidation(HistoryInvalidationScope.hiddenStrokesChanged(before, sortedHiddenStrokeIds))
            requestLegacyInvalidate("hidden-stroke-ids")
        }

    var canvasConfig: CanvasConfig = CanvasConfig()
        set(value) {
            if (field == value) {
                return
            }
            field = value
            requestLegacyInvalidate("canvas-config")
        }

    var canvasDimensions: Size? = null
        set(value) {
            if (field == value) {
                return
            }
            field = value
            requestLegacyInvalidate("canvas-dimensions")
        }

    var pageLayout: PageLayout? = null
        set(value) {
            if (samePageLayout(field, value)) {
                return
            }
            field = value
            requestLegacyInvalidate("page-layout")
        }

    var pageGapPx: Float = 0f
        set(value) {
            if (field == value) {
                return
            }
            field = value
            requestLegacyInvalidate("page-gap")
        }

    var viewportRect: RectF? = null
        set(value) {
            if (field == value) {
                return
            }
            cancelHistoryHold()
            val copiedValue = value?.let { RectF(it) }
            field = copiedValue
            lastViewportTransformUpdateUptimeMs = SystemClock.uptimeMillis()
            updateViewportMotion(copiedValue)
            updateScrollState(copiedValue)
            viewportGeneration += 1L
            requestLegacyInvalidate("viewport-rect")
            if (!applyingRenderInputs) schedulePdfViewportPlan()
        }

    var onRenderedStrokeIds: ((RenderedStrokeConfirmation) -> Unit)? = null

    /** Replaces legacy PDF plan wake-ups when this view is owned by the canvas coordinator. */
    internal var onCoordinatedPdfViewportTrigger: (() -> Unit)? = null

    /** Lets the owning canvas session publish realtime-ink motion through the shared tracker. */
    internal var onRealtimeInputActivity: (() -> Unit)? = null

    /** Publishes the terminal non-realtime sample instead of waiting for unrelated UI activity. */
    internal var onRealtimeInputSettled: (() -> Unit)? = null

    private val historyDebugTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 28f
    }
    private val historyDebugBackgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(180, 0, 0, 0)
        style = Paint.Style.FILL
    }
    private val outsideCanvasBackgroundPaint = Paint().apply {
        color = Color.rgb(232, 232, 234)
        style = Paint.Style.FILL
    }
    private fun enqueuePdfUiUpdate(update: PdfSnapshotUiUpdate) {
        if (!update.hasWork) {
            return
        }
        synchronized(pdfSnapshotBatchLock) {
            if (!pdfCallbacksAccepted || !renderingActive || !renderPageBackgrounds) {
                return
            }
            pendingPdfSnapshotPlan =
                pendingPdfSnapshotPlan || update.scheduleViewportPlan
            pendingPdfSnapshotInvalidate =
                pendingPdfSnapshotInvalidate || update.invalidateCanvas
            if (!pendingPdfSnapshotBatch) {
                pendingPdfSnapshotBatch = true
                postOnAnimation(pdfSnapshotBatchRunnable)
            }
        }
    }

    private fun publishPdfUiUpdate(update: PdfSnapshotUiUpdate) {
        val bridge = onPdfSnapshotUiUpdate
        if (bridge != null) {
            bridge(update)
        } else {
            enqueuePdfUiUpdate(update)
        }
    }

    private fun publishHistoryUiUpdate(update: HistorySnapshotUiUpdate) {
        if (!update.hasWork || !renderingActive) return
        val bridge = onHistorySnapshotUiUpdate
        if (bridge != null) {
            bridge(update)
        } else if (update.invalidateCanvas) {
            // Standalone views have no per-session coordinator; retain the legacy refresh path.
            postInvalidateOnAnimation()
        }
    }

    private fun historySnapshotUiUpdateContext(): HistorySnapshotUiUpdateContext =
        HistorySnapshotUiUpdateContext(
            renderingActive = renderingActive,
            anchorGeneration = historyCoverageAnchor?.generation ?: viewportGeneration,
            sceneGeneration = sceneGeneration,
            contentRevision = drawingData?.contentRevision ?: Long.MIN_VALUE,
            noteId = noteId,
            branchId = activeBranchId,
            reuseContextSignature = historyCoverageReuseContextSignature(),
        )

    private fun handleHistoryTileCached(event: HistoryTileCachedEvent) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            val token = com.lavacrafter.notes.performance.RenderNotificationProbe.current()
            synchronized(historyCallbackGate) {
                if (historyCallbacksClosed) return
                historyCallbackHandler.postAtTime(Runnable {
                    com.lavacrafter.notes.performance.RenderNotificationProbe.trace(token) { handleHistoryTileCached(event) }
                }, historyCallbackToken, SystemClock.uptimeMillis())
            }
            return
        }
        // Check before reading scene/anchor state or looking up the host bridge.
        if (historyCallbacksClosed) return
        val context = historySnapshotUiUpdateContext()
        onMeasurementHistoryUiRejected?.let { report ->
            if (event.affectsCurrentPresentation) HistorySnapshotUiUpdatePolicy.mismatch(event, context)?.let(report)
        }
        publishHistoryUiUpdate(HistorySnapshotUiUpdatePolicy.resolve(event, context))
    }

    private fun cancelPdfSnapshotBatch() {
        synchronized(pdfSnapshotBatchLock) {
            pendingPdfSnapshotBatch = false
            pendingPdfSnapshotPlan = false
            pendingPdfSnapshotInvalidate = false
        }
        removeCallbacks(pdfSnapshotBatchRunnable)
    }

    init {
        setWillNotDraw(false)
        setBackgroundColor(Color.TRANSPARENT)
        if (BuildConfig.DEBUG && FORCE_HISTORY_CANVAS_SOFTWARE_LAYER_FOR_DEBUG) {
            setLayerType(LAYER_TYPE_SOFTWARE, null)
            if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
                Log.d(LONG_NOTE_INK_EXPERIMENT_TAG, "HistoryCanvasView forcing software layer")
            }
        }
        registerSnapshotListeners()
    }

    private fun configurePdfResourceReadyBridge() {
        pageBackgroundRenderer.onPdfResourceReady = {
            publishPdfUiUpdate(
                PdfSnapshotUiUpdate(
                    scheduleViewportPlan = false,
                    invalidateCanvas = true,
                ),
            )
        }
        pageBackgroundRenderer.onPdfDemandPublished = {
            onMeasurementDemandPublished?.invoke("pdf", pageBackgroundRenderer.measurementDemandRevision,
                android.os.SystemClock.elapsedRealtimeNanos())
            publishPdfUiUpdate(
                PdfSnapshotUiUpdate(
                    scheduleViewportPlan = false,
                    invalidateCanvas = true,
                ),
            )
        }
        pageBackgroundRenderer.onPdfPressureReplan = {
            publishPdfUiUpdate(
                PdfSnapshotUiUpdate(
                    scheduleViewportPlan = true,
                    invalidateCanvas = true,
                ),
            )
        }
    }

    /**
     * Suspends this view's render runtime while its workspace tab is not visible.
     * Logical document and viewport state stay intact, but shared cache callbacks
     * must not wake an inactive PDF canvas.
     */
    fun setRenderingActive(active: Boolean) {
        if (renderingActive == active) return
        renderingActive = active
        pageBackgroundRenderer.setRenderingActive(active)
        if (active) {
            registerSnapshotListeners()
            schedulePdfViewportPlan()
            rebuildHistory(HistoryInvalidationScope.Full)
        } else {
            historyFastScrollContactActive = false
            cancelHistoryHold()
            unregisterSnapshotListeners()
            cancelSnapshotInvalidate()
            cancelSettleInvalidate()
            cancelStableRenderScaleApply()
            cancelDeferredHistoryCatchUp()
            cancelFastScrollSettle()
            cancelIdleHistoryPrefetch("runtime-inactive")
            historyRenderer.clearDemand()
            cancelPdfViewportPlan()
        }
    }

    /** PDF participant hook: invalidate demand without evicting reusable resident tiles. */
    internal fun clearPdfDemandForInactive() {
        cancelPdfViewportPlan()
        cancelPdfSnapshotBatch()
        pageBackgroundRenderer.clearDemandForInactive()
    }

    private fun registerSnapshotListeners() {
        if (!renderingActive) return
        synchronized(pdfSnapshotBatchLock) {
            pdfCallbacksAccepted = renderPageBackgrounds
        }
    }

    private fun schedulePdfViewportPlan(forceStandalone: Boolean = false) {
        if (!renderingActive || !renderPageBackgrounds || pendingPdfViewportSchedule) return
        if (sharedViewportMotionRequired && !forceStandalone) {
            onCoordinatedPdfViewportTrigger?.invoke()
            if (onCoordinatedPdfViewportTrigger != null || sharedViewportMotion == null) return
        }
        pendingPdfViewportSchedule = true
        post(pdfViewportScheduleRunnable)
    }

    private fun cancelPdfViewportPlan() {
        if (!pendingPdfViewportSchedule) return
        removeCallbacks(pdfViewportScheduleRunnable)
        pendingPdfViewportSchedule = false
    }

    private fun unregisterSnapshotListeners() {
        synchronized(pdfSnapshotBatchLock) {
            pdfCallbacksAccepted = false
        }
        cancelPdfSnapshotBatch()
    }

    fun initData(data: DrawingData) {
        drawingData = data
        requestLegacyInvalidate("init-data")
    }

    fun applyRenderInputs(inputs: HistoryCanvasRenderInputs): Boolean {
        var changed = false
        // The host installs the matching common snapshot after it has applied this complete input
        // set. Do not let a queued PDF schedule consume the preceding scene's motion meanwhile.
        if (sharedViewportMotionRequired) {
            sharedViewportMotion = null
        }
        applyingRenderInputs = true
        try {
            if (activeBranchId != inputs.activeBranchId) {
                cancelHistoryHold()
                if (activeBranchId != null) {
                    clearBranchRenderCache()
                }
                activeBranchId = inputs.activeBranchId
                changed = true
            }
            if (sceneGeneration != inputs.sceneGeneration) {
                cancelHistoryHold()
                sceneGeneration = inputs.sceneGeneration
                changed = true
            }
            if (drawingData !== inputs.drawingData) {
                cancelHistoryHold()
                drawingData = inputs.drawingData
                changed = true
            }
            if (allowInteractiveTileMissRenders != inputs.allowInteractiveTileMissRenders) {
                allowInteractiveTileMissRenders = inputs.allowInteractiveTileMissRenders
                changed = true
            }
            if (cacheOnlyComposition != inputs.cacheOnlyComposition) {
                cacheOnlyComposition = inputs.cacheOnlyComposition
                changed = true
            }
            if (requestedViewportInteraction != inputs.viewportInteraction) {
                updateRequestedViewportInteraction(inputs.viewportInteraction)
                changed = true
            }
            if (viewportTransform != inputs.viewportTransform) {
                setViewportTransform(inputs.viewportTransform)
                changed = true
            }
            if (applyRenderScaleBucket(inputs.renderScaleBucket, requestInvalidate = false)) {
                changed = true
            }
            val normalizedMinimumReachableViewportScale = inputs.minimumReachableViewportScale
                .takeIf { it.isFinite() && it > 0f }
                ?: viewportTransform.safeScale
            if (minimumReachableViewportScale != normalizedMinimumReachableViewportScale) {
                minimumReachableViewportScale = normalizedMinimumReachableViewportScale
                changed = true
            }
            if (renderPageBackgrounds != inputs.renderPageBackgrounds) {
                renderPageBackgrounds = inputs.renderPageBackgrounds
                changed = true
            }
            if (canvasConfig != inputs.canvasConfig) {
                canvasConfig = inputs.canvasConfig
                changed = true
            }
            if (canvasDimensions != inputs.canvasDimensions) {
                canvasDimensions = inputs.canvasDimensions
                changed = true
            }
            if (!sameRectF(viewportRect, inputs.viewportRect)) {
                viewportRect = inputs.viewportRect
                changed = true
            }
            if (!samePageLayout(pageLayout, inputs.pageLayout)) {
                pageLayout = inputs.pageLayout
                changed = true
            }
            if (pageGapPx != inputs.pageGapPx) {
                pageGapPx = inputs.pageGapPx
                changed = true
            }
            if (noteId != inputs.noteId) {
                historyFastScrollContactActive = false
                noteId = inputs.noteId
                changed = true
            }
            if (pageContents != inputs.pageContents) {
                pageContents = inputs.pageContents
                changed = true
            }
            if (noteContentFileStore != inputs.noteContentFileStore) {
                noteContentFileStore = inputs.noteContentFileStore
                changed = true
            }
        } finally {
            applyingRenderInputs = false
        }
        registerSnapshotListeners()
        if (changed && onCoordinatedPdfViewportTrigger == null) schedulePdfViewportPlan()
        return changed
    }

    private fun clearBranchRenderCache() {
        historyRenderer.clearCache()
        pageBackgroundRenderer.clearPrefetchState()
        pdfViewportMotionTracker.reset()
        viewportGeneration += 1L
        cancelIdleHistoryPrefetch("branch-change")
    }

    fun setViewportTransform(viewportTransform: CanvasViewportTransform) {
        if (this.viewportTransform != viewportTransform) {
            if (this.viewportTransform.safeScale != viewportTransform.safeScale) cancelHistoryHold()
            cancelSettleInvalidate()
            settledPrefetchMotionHint = HistoryViewportMotion.Unreliable
            settledPrefetchMotionGeneration = Long.MIN_VALUE
            lastViewportTransformUpdateUptimeMs = SystemClock.uptimeMillis()
        }
        this.viewportTransform = viewportTransform
    }

    fun setViewportTransformPresentation(presentedViewportTransform: CanvasViewportTransform?) {
        if (presentedViewportTransform == null) {
            presentedViewportTransformBase = null
            pivotX = 0f
            pivotY = 0f
            scaleX = 1f
            scaleY = 1f
            translationX = 0f
            translationY = 0f
            return
        }

        val baseTransform = presentedViewportTransformBase ?: viewportTransform.also {
            presentedViewportTransformBase = it
        }
        val scaleRatio = presentedViewportTransform.safeScale / baseTransform.safeScale
        pivotX = 0f
        pivotY = 0f
        scaleX = scaleRatio
        scaleY = scaleRatio
        translationX = (
            (baseTransform.screenOriginDocumentX - presentedViewportTransform.screenOriginDocumentX) *
                presentedViewportTransform.safeScale.toDouble()
            ).toFloat()
        translationY = if (presentedViewportTransform.invertYAxis) {
            (
                (presentedViewportTransform.screenOriginDocumentY - baseTransform.screenOriginDocumentY) *
                    presentedViewportTransform.safeScale.toDouble()
                ).toFloat()
        } else {
            (
                (baseTransform.screenOriginDocumentY - presentedViewportTransform.screenOriginDocumentY) *
                    presentedViewportTransform.safeScale.toDouble()
                ).toFloat()
        }
    }

    /** True while this view is displaying its retained content through a presentation transform. */
    internal fun isViewportTransformPresentationActive(): Boolean {
        return presentedViewportTransformBase != null
    }

    internal fun isCacheOnlyCompositionActive(): Boolean = cacheOnlyComposition

    internal fun setViewportInteraction(interaction: HistoryViewportInteraction) {
        updateRequestedViewportInteraction(interaction)
    }

    private fun updateRequestedViewportInteraction(interaction: HistoryViewportInteraction) {
        requestedViewportInteraction = interaction
        if (interaction == HistoryViewportInteraction.Zoom || interaction == HistoryViewportInteraction.Settled) {
            cancelHistoryHold()
        }
        historyPrefetchInteractionHint = when (interaction) {
            HistoryViewportInteraction.Pan,
            HistoryViewportInteraction.FastPanOrFling -> HistoryPrefetchInteractionHint.PostPanOrFling
            HistoryViewportInteraction.Zoom -> HistoryPrefetchInteractionHint.PostZoom
            HistoryViewportInteraction.Settled -> historyPrefetchInteractionHint
        }
    }

    fun setRenderScaleBucket(scaleBucket: Float) {
        applyRenderScaleBucket(scaleBucket, requestInvalidate = !externalInvalidationDisabled && !applyingRenderInputs)
    }

    private fun applyRenderScaleBucket(scaleBucket: Float, requestInvalidate: Boolean): Boolean {
        val normalizedScale = scaleBucket.coerceAtLeast(0.001f)
        val requestedChanged = requestedRenderScaleBucket != normalizedScale
        requestedRenderScaleBucket = normalizedScale
        if (shouldHoldStableRenderScale()) {
            scheduleStableRenderScaleApplyIfNeeded()
            return requestedChanged
        }
        return applyRequestedRenderScaleBucket(requestInvalidate) || requestedChanged
    }

    fun trimMemory(level: Int) {
        cancelIdleHistoryPrefetch("trimMemory")
        historyRenderer.trimMemory(level)
        pageBackgroundRenderer.trimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            pageBackgroundRenderer.clearPrefetchState()
        }
    }

    private fun applyRequestedRenderScaleBucket(requestInvalidate: Boolean = true): Boolean {
        val normalizedScale = requestedRenderScaleBucket.coerceAtLeast(0.001f)
        if (renderScaleBucket == normalizedScale) {
            return false
        }
        renderScaleBucket = normalizedScale
        viewportGeneration += 1L
        if (onCoordinatedPdfViewportTrigger == null) schedulePdfViewportPlan()
        if (requestInvalidate) {
            postInvalidateOnAnimation()
        }
        return true
    }

    fun setInteracting(interacting: Boolean) {
        // The generic Surface receives isTransforming=false during a thumb drag. That stale
        // signal must not terminate History's accepted fast-scroll contact before its real UP.
        if (!interacting && historyFastScrollContactActive) return
        if (this.isInteracting == interacting) return
        cancelHistoryHold()
        this.isInteracting = interacting
        if (interacting) {
            forceViewportCatchUpAfterInteraction = false
            lastHistoryCoveragePrefetchSignature = null
            settledPrefetchMotionHint = HistoryViewportMotion.Unreliable
            settledPrefetchMotionGeneration = Long.MIN_VALUE
            lastViewportTransformUpdateUptimeMs = SystemClock.uptimeMillis()
            suspendIdleHistoryPrefetchScheduling("interacting")
            cancelFastScrollSettle()
            cancelSettleInvalidate()
            cancelStableRenderScaleApply()
        } else {
            lastViewportSettledUptimeMs = SystemClock.uptimeMillis()
            latchSettledPrefetchMotion()
            scheduleSettleInvalidateIfNeeded()
            scheduleStableRenderScaleApplyIfNeeded()
            // Surface-managed history views disable legacy invalidation. Ensure a completed
            // pinch still receives a frame that can observe the settled scale and request tile
            // catch-up without requiring a later pan to wake the renderer.
            postInvalidateOnAnimation()
        }
        requestLegacyInvalidate("interacting")
        if (onCoordinatedPdfViewportTrigger == null) schedulePdfViewportPlan()
    }

    /** History-only ownership from the fast-scroll route, cleared on actual UP/cancel. */
    internal fun setHistoryFastScrollContactActive(active: Boolean) {
        if (historyFastScrollContactActive == active) return
        historyFastScrollContactActive = active
        if (active) setInteracting(true) else cancelHistoryHold()
    }

    /** Starts bounded visible-tile high-quality catch-up after a pan ends. */
    fun requestImmediateViewportCatchUp() {
        if (isInteracting || !renderingActive) return
        forceViewportCatchUpAfterInteraction = true
        cancelSettleInvalidate()
        postInvalidateOnAnimation()
    }

    /** Clears the view-local fling tail before the shared coordinator receives a stopped sample. */
    internal fun markViewportMotionStopped() {
        historyFastScrollContactActive = false
        cancelHistoryHold()
        cancelFastScrollSettle()
        isFastScrolling = false
        scrollVelocityY = 0f
        scrollDirection = ScrollDirection.None
        smoothedViewportVelocityX = 0f
        smoothedViewportVelocityY = 0f
        setInteracting(false)
        // A true lifecycle stop is authoritative, unlike the legacy quiet-window heuristic.
        forceViewportCatchUpAfterInteraction = true
        lastViewportTransformUpdateUptimeMs = SystemClock.uptimeMillis() - TRANSFORM_ACTIVE_WINDOW_MS - 1L
        cancelSettleInvalidate()
        cancelStableRenderScaleApply()
        requestedViewportInteraction = HistoryViewportInteraction.Settled
        lastViewportSettledUptimeMs = SystemClock.uptimeMillis()
    }

    /** Applies the final physical viewport without waking the coordinator with the old motion. */
    internal fun applyStoppedViewport(transform: CanvasViewportTransform, rect: RectF) {
        applyingRenderInputs = true
        try {
            setViewportTransform(transform)
            viewportRect = rect
            requestedRenderScaleBucket = transform.safeScale
            cancelStableRenderScaleApply()
            applyRequestedRenderScaleBucket(requestInvalidate = false)
        } finally {
            applyingRenderInputs = false
        }
    }

    fun markRealtimeInputActive() {
        cancelHistoryHold()
        realtimeInputActiveUntilUptimeMs = SystemClock.uptimeMillis() + REALTIME_INPUT_HISTORY_DEFER_WINDOW_MS
        scheduleRealtimeInputSettle()
        cancelIdleHistoryPrefetch("realtime-input")
        if (onRealtimeInputActivity == null) {
            schedulePdfViewportPlan()
        } else {
            onRealtimeInputActivity?.invoke()
        }
    }

    internal fun isRealtimeInputActiveForCanvasRender(): Boolean = isRealtimeInputActive()

    fun clearCache() {
        cancelIdleHistoryPrefetch("clear-cache")
        historyRenderer.clearCache()
        requestLegacyInvalidate("clear-cache")
    }

    fun snapshotRenderState(renderScaleBucket: Float? = null): InkHistoryRenderState? {
        val currentDrawingData = drawingData ?: return null
        val effectiveInteracting = isEffectivelyInteracting()
        val pdfZoomingOutActive = isPdfZoomingOutActive()
        val viewportScaleUnsettled = isViewportScaleUnsettled()
        val viewportInteraction = resolveHistoryViewportInteraction(
            effectiveInteracting = effectiveInteracting,
            pdfZoomingOutActive = pdfZoomingOutActive,
            viewportScaleUnsettled = viewportScaleUnsettled,
        )
        val renderStateScaleBucket = renderScaleBucket ?: this.renderScaleBucket
        val effectiveRenderScaleBucket = renderScaleBucket ?: if (viewportInteraction == HistoryViewportInteraction.Zoom) {
            this.renderScaleBucket
        } else {
            resolveHistoryRenderScaleBucket(
                viewportInteraction = viewportInteraction,
                effectiveInteracting = effectiveInteracting,
                pdfZoomingOutActive = pdfZoomingOutActive,
                viewportScaleUnsettled = viewportScaleUnsettled,
            )
        }
        val pdfMotion = resolvePdfViewportMotion(
            effectiveInteracting = effectiveInteracting,
            pdfZoomingOutActive = pdfZoomingOutActive,
            viewportScaleUnsettled = viewportScaleUnsettled,
        )
        val coverageAnchor = resolveHistoryCoverageAnchor(viewportInteraction)
        return InkHistoryRenderState(
            drawingData = currentDrawingData,
            hiddenStrokeIds = hiddenStrokeIds,
            allowInteractiveTileMissRenders = allowInteractiveTileMissRenders,
            cacheOnlyComposition = cacheOnlyComposition,
            canvasConfig = canvasConfig,
            canvasDimensions = canvasDimensions,
            pageLayout = pageLayout,
            pageGapPx = pageGapPx,
            viewportTransform = viewportTransform,
            renderScaleBucket = renderStateScaleBucket,
            historyRenderScaleBucket = effectiveRenderScaleBucket,
            viewportRect = (sharedViewportMotion?.currentViewportRect ?: viewportRect)?.let { RectF(it) },
            isInteracting = effectiveInteracting,
            rawInteracting = isInteracting || historyFastScrollContactActive,
            viewportInteraction = viewportInteraction,
            scrollVelocityY = scrollVelocityY,
            scrollDirection = scrollDirection,
            viewportMotion = resolveHistoryViewportMotion(),
            prefetchInteractionHint = historyPrefetchInteractionHint,
            isFastScrolling = isFastScrolling,
            stableRenderScale = this.renderScaleBucket,
            rasterTargetScale = sharedViewportMotion?.rasterTargetScale,
            minimumReachableViewportScale = minimumReachableViewportScale,
            historyCoverageAnchorGeneration = coverageAnchor?.generation ?: viewportGeneration,
            historyCoverageAnchorViewportRect = coverageAnchor?.viewportRect?.let(::RectF) ?: viewportRect?.let(::RectF),
            historyCoverageAnchorScale = coverageAnchor?.scale ?: this.renderScaleBucket,
            viewportGeneration = viewportGeneration,
            sceneGeneration = sceneGeneration,
            contentRevision = currentDrawingData.contentRevision,
            preparedHistoryContentIdentity = resolveHistoryContentIdentity(currentDrawingData),
            historyInvalidationScope = pendingHistoryInvalidationScope,
            onHistoryInvalidationConsumed = ::consumeHistoryInvalidation,
            noteId = noteId,
            activeBranchId = activeBranchId,
            pageContents = pageContents,
            noteContentFileStore = noteContentFileStore,
            pageBackgroundRenderer = pageBackgroundRenderer,
            renderPageBackgrounds = renderPageBackgrounds,
            pdfZoomingOutActive = pdfZoomingOutActive,
            viewportScaleUnsettled = viewportScaleUnsettled,
            pdfViewportId = pdfViewportId,
            pdfMotion = pdfMotion,
            highRequiredWhileMoving = pdfMotion.highRequiredWhileMoving,
            deferCacheMisses = isRealtimeInputActive(),
            onCacheMissDeferred = ::scheduleDeferredHistoryCatchUp,
            onRenderedStrokeIds = onRenderedStrokeIds,
            onHistoryTileCached = ::handleHistoryTileCached,
            onHistoryGapRecoveryProgress = ::scheduleHistoryGapRecoveryProgress,
            onHistoryCoverageCoreActivated = {
                publishHistoryUiUpdate(HistorySnapshotUiUpdatePolicy.coverageCoreActivated(historySnapshotUiUpdateContext()))
            },
            historyCoverageReuseContextSignature = historyCoverageReuseContextSignature(),
            immediateViewportCatchUp = forceViewportCatchUpAfterInteraction,
            settledIdleDurationMs = settledIdleDurationMs(),
            prefetchEnvironment = resolveHistoryPrefetchEnvironment(),
        )
    }

    internal fun currentViewportGeneration(): Long = viewportGeneration

    fun prefetchHistoryCache(renderScaleBuckets: Collection<Float>) {
        val state = snapshotRenderState()
        if (state == null) {
            logDebug("historyPrefetch: skip reason=no_snapshot_state requestedScales=$renderScaleBuckets")
            return
        }
        logDebug(
            "historyPrefetch: snapshot requestedScales=$renderScaleBuckets viewportScale=${state.viewportTransform.safeScale} renderScaleBucket=${state.renderScaleBucket} historyRenderScaleBucket=${state.historyRenderScaleBucket} viewportRect=${state.viewportRect} interacting=${state.isInteracting} zoomOut=${state.pdfZoomingOutActive} scaleUnsettled=${state.viewportScaleUnsettled} viewportGeneration=${state.viewportGeneration}"
        )
        prefetchHistoryCache(state, renderScaleBuckets)
    }

    fun prefetchHistoryCache(state: InkHistoryRenderState, renderScaleBuckets: Collection<Float>) {
        if (historyRenderer.usesEventDrivenDemand()) {
            if (onCoordinatedPdfViewportTrigger == null) historyRenderer.prepare(state)
            return
        }
        if (state.drawingData?.strokes?.isEmpty() == true) {
            cancelIdleHistoryPrefetch("empty-strokes")
            return
        }
        if (!isStableForIdleHistoryPrefetch(state)) {
            logDebug(
                "historyPrefetch: skip reason=unstable viewportScale=${state.viewportTransform.safeScale} renderScaleBucket=${state.renderScaleBucket} historyRenderScaleBucket=${state.historyRenderScaleBucket} interacting=${state.isInteracting} fastScroll=${state.isFastScrolling} zoomOut=${state.pdfZoomingOutActive} scaleUnsettled=${state.viewportScaleUnsettled} viewportGeneration=${state.viewportGeneration}"
            )
            return
        }
        val normalizedBuckets = expandIdleHistoryPrefetchScaleBuckets(renderScaleBuckets)
        if (normalizedBuckets.isEmpty()) {
            logDebug("historyPrefetch: skip reason=no_normalized_scales requestedScales=$renderScaleBuckets")
            return
        }
        logDebug(
            "historyPrefetch: dispatchProgressive requestedScales=$renderScaleBuckets expandedScales=$normalizedBuckets viewportScale=${state.viewportTransform.safeScale} renderScaleBucket=${state.renderScaleBucket} historyRenderScaleBucket=${state.historyRenderScaleBucket} viewportRect=${state.viewportRect} interacting=${state.isInteracting} zoomOut=${state.pdfZoomingOutActive} scaleUnsettled=${state.viewportScaleUnsettled} viewportGeneration=${state.viewportGeneration}"
        )
        // The renderer discards stale session keys itself. Do not unconditionally cancel here:
        // when visible exact coverage completes, this call starts the coverage pass and must be
        // able to continue the matching Near/Primary session instead of resetting its cursor.
        synchronized(idleHistoryPrefetchScaleQueue) {
            idleHistoryPrefetchScaleQueue.clear()
            normalizedBuckets.forEach { idleHistoryPrefetchScaleQueue.addLast(it) }
            idleHistoryPrefetchBaseState = state
        }
        scheduleIdleHistoryPrefetchBatch()
    }

    private fun isStableForIdleHistoryPrefetch(state: InkHistoryRenderState): Boolean {
        return !state.isInteracting &&
            !state.isFastScrolling &&
            !state.pdfZoomingOutActive &&
            !state.viewportScaleUnsettled
    }

    private fun expandIdleHistoryPrefetchScaleBuckets(renderScaleBuckets: Collection<Float>): List<Float> {
        return renderScaleBuckets
            .asSequence()
            .map { it.coerceAtLeast(0.001f) }
            .distinct()
            .toList()
    }

    private fun scheduleIdleHistoryPrefetchBatch() {
        if (pendingIdleHistoryPrefetch) {
            return
        }
        pendingIdleHistoryPrefetch = true
        post(idleHistoryPrefetchRunnable)
    }

    private fun runIdleHistoryPrefetchBatch() {
        pendingIdleHistoryPrefetch = false
        val scaleBucket = synchronized(idleHistoryPrefetchScaleQueue) {
            if (idleHistoryPrefetchScaleQueue.isEmpty()) {
                null
            } else {
                idleHistoryPrefetchScaleQueue.removeFirst()
            }
        } ?: return
        val baseState = synchronized(idleHistoryPrefetchScaleQueue) { idleHistoryPrefetchBaseState }
        val currentState = snapshotRenderState()
        if (baseState != null && currentState != null &&
            (currentState.historyCoverageAnchorGeneration != baseState.historyCoverageAnchorGeneration ||
                currentState.contentRevision != baseState.contentRevision)
        ) {
            logDebug(
                "historyPrefetch: suspendProgressive reason=stale_anchor requestedAnchor=${baseState.historyCoverageAnchorGeneration} currentAnchor=${currentState.historyCoverageAnchorGeneration} requestedRevision=${baseState.contentRevision} currentRevision=${currentState.contentRevision}"
            )
            // Live viewport generations advance throughout a zoom. They do not invalidate the
            // settled coverage session or its active core.
            suspendIdleHistoryPrefetchScheduling("stale-anchor")
            return
        }
        val state = currentState ?: baseState
        if (state == null) {
            cancelIdleHistoryPrefetch("no_snapshot_state")
            return
        }
        if (state.drawingData?.strokes?.isEmpty() == true) {
            cancelIdleHistoryPrefetch("empty-strokes")
            return
        }
        if (!isStableForIdleHistoryPrefetch(state)) {
            logDebug(
                "historyPrefetch: cancelProgressive reason=unstable scaleBucket=$scaleBucket viewportScale=${state.viewportTransform.safeScale} renderScaleBucket=${state.renderScaleBucket} historyRenderScaleBucket=${state.historyRenderScaleBucket} interacting=${state.isInteracting} fastScroll=${state.isFastScrolling} zoomOut=${state.pdfZoomingOutActive} scaleUnsettled=${state.viewportScaleUnsettled} viewportGeneration=${state.viewportGeneration}"
            )
            // Gesture transitions only suspend View callbacks; renderer-owned active coverage
            // remains available for cache-only zoom composition.
            suspendIdleHistoryPrefetchScheduling("unstable")
            return
        }
        val remaining = synchronized(idleHistoryPrefetchScaleQueue) { idleHistoryPrefetchScaleQueue.size }
        logDebug(
            "historyPrefetch: invokeProgressive scaleBucket=$scaleBucket remaining=$remaining viewportRect=${state.viewportRect} baseRenderScaleBucket=${state.renderScaleBucket} baseHistoryRenderScaleBucket=${state.historyRenderScaleBucket}"
        )
        historyRenderer.prefetch(
            state.copy(
                renderScaleBucket = scaleBucket,
                historyRenderScaleBucket = scaleBucket,
                viewportMotion = resolveHistoryPrefetchMotion(),
                settledIdleDurationMs = settledIdleDurationMs(),
                prefetchEnvironment = resolveHistoryPrefetchEnvironment(),
            )
        )
        val rendererHasMoreForScale = historyRenderer.hasPendingPrefetchWork()
        if (rendererHasMoreForScale) {
            synchronized(idleHistoryPrefetchScaleQueue) {
                idleHistoryPrefetchScaleQueue.addLast(scaleBucket)
            }
        }
        val hasMore = synchronized(idleHistoryPrefetchScaleQueue) { idleHistoryPrefetchScaleQueue.isNotEmpty() }
        if (hasMore) {
            pendingIdleHistoryPrefetch = true
            postDelayed(
                idleHistoryPrefetchRunnable,
                historyRenderer.nextPrefetchDelayMs().coerceAtLeast(IDLE_HISTORY_PREFETCH_BATCH_DELAY_MS),
            )
        }
    }

    private fun cancelIdleHistoryPrefetch(reason: String) {
        suspendIdleHistoryPrefetchScheduling(reason)
        historyRenderer.cancelPrefetch(reason)
    }

    /** Stops View callbacks without discarding renderer coverage that can be reused during a gesture. */
    private fun suspendIdleHistoryPrefetchScheduling(reason: String) {
        val hadPending = pendingIdleHistoryPrefetch
        if (hadPending) {
            removeCallbacks(idleHistoryPrefetchRunnable)
            pendingIdleHistoryPrefetch = false
        }
        val clearedCount = synchronized(idleHistoryPrefetchScaleQueue) {
            val count = idleHistoryPrefetchScaleQueue.size
            idleHistoryPrefetchScaleQueue.clear()
            idleHistoryPrefetchBaseState = null
            count
        }
        if (hadPending || clearedCount > 0) {
            logDebug("historyPrefetch: suspendProgressive reason=$reason cleared=$clearedCount hadPending=$hadPending")
        }
    }

    fun addStroke(stroke: com.lavacrafter.notes.manager.Stroke) {
        rebuildHistory(HistoryInvalidationScope.strokeAdded(stroke))
    }

    fun removeStrokes(toRemove: List<com.lavacrafter.notes.manager.Stroke>) {
        rebuildHistory(HistoryInvalidationScope.strokesRemoved(toRemove))
    }

    fun rebuildHistory(invalidationScope: HistoryInvalidationScope = HistoryInvalidationScope.Full) {
        recordHistoryInvalidation(invalidationScope)
        if (!renderingActive) return
        logDebug("rebuildHistory: invalidate")
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            invalidate()
        } else {
            postInvalidate()
        }
    }

    /** Systrace role of this layer view ("pdf" or "ink"), set by the host; only used for Profile trace slices. */
    internal var traceRole: String = "view"
        set(value) {
            field = value
            onDrawTraceSection = "p8b:$value-onDraw"
        }

    /** Built when the role is set, so release onDraw does not build the name every frame (the string is an argument). */
    private var onDrawTraceSection: String = "p8b:view-onDraw"

    override fun onDraw(canvas: android.graphics.Canvas) {
        com.lavacrafter.notes.performance.MeasurementTrace.section(onDrawTraceSection) { drawLayer(canvas) }
    }

    private fun drawLayer(canvas: android.graphics.Canvas) {
        super.onDraw(canvas)
        if (!renderingActive) return
        historyFrameId += 1L
        val currentDrawingData = drawingData
        val currentRevision = currentDrawingData?.contentRevision ?: 0L
        if (currentRevision != lastLoggedContentRevision) {
            logDebug(
                "onDraw: revision=$currentRevision strokes=${currentDrawingData?.strokes?.size ?: 0} layerType=$layerType canvasHw=${canvas.isHardwareAccelerated} viewportRect=$viewportRect pageLayoutPages=${pageLayout?.pageCount}"
            )
            lastLoggedContentRevision = currentRevision
        }
        val effectiveInteracting = isEffectivelyInteracting()
        val pdfZoomingOutActive = isPdfZoomingOutActive()
        val viewportScaleUnsettled = isViewportScaleUnsettled()
        val effectiveCacheOnlyComposition = cacheOnlyComposition
        val viewportInteraction = resolveHistoryViewportInteraction(
            effectiveInteracting = effectiveInteracting,
            pdfZoomingOutActive = pdfZoomingOutActive,
            viewportScaleUnsettled = viewportScaleUnsettled,
        )
        val pdfMotion = resolvePdfViewportMotion(
            effectiveInteracting = effectiveInteracting,
            pdfZoomingOutActive = pdfZoomingOutActive,
            viewportScaleUnsettled = viewportScaleUnsettled,
        )
        val coverageAnchor = resolveHistoryCoverageAnchor(viewportInteraction)
        val effectiveHistoryRenderScaleBucket = if (viewportInteraction == HistoryViewportInteraction.Zoom) {
            // Pinch zoom only reprojects snapshots from the last settled bucket. Pan may use its
            // independently bounded raster budget to fill newly visible tiles.
            renderScaleBucket
        } else {
            resolveHistoryRenderScaleBucket(
                viewportInteraction = viewportInteraction,
                effectiveInteracting = effectiveInteracting,
                pdfZoomingOutActive = pdfZoomingOutActive,
                viewportScaleUnsettled = viewportScaleUnsettled,
            )
        }
        logPdfRenderStateIfNeeded(
            liveViewportScale = viewportTransform.safeScale,
            renderScaleBucket = renderScaleBucket,
            stableRenderScale = this.renderScaleBucket,
            viewportGeneration = viewportGeneration,
            isInteracting = effectiveInteracting,
            isFastScrolling = isFastScrolling,
            preferLowQualityPdf = false,
            pdfZoomingOutActive = pdfZoomingOutActive,
            viewportScaleUnsettled = viewportScaleUnsettled,
        )
        latestHistoryTileDiagnostics = null
        val historyRenderState = InkHistoryRenderState(
            drawingData = currentDrawingData,
            hiddenStrokeIds = hiddenStrokeIds,
            allowInteractiveTileMissRenders = allowInteractiveTileMissRenders,
            cacheOnlyComposition = effectiveCacheOnlyComposition,
            canvasConfig = canvasConfig,
            canvasDimensions = canvasDimensions,
            pageLayout = pageLayout,
            pageGapPx = pageGapPx,
            viewportTransform = viewportTransform,
            renderScaleBucket = renderScaleBucket,
            historyRenderScaleBucket = effectiveHistoryRenderScaleBucket,
            viewportRect = this.viewportRect,
            isInteracting = effectiveInteracting,
            rawInteracting = isInteracting || historyFastScrollContactActive,
            viewportInteraction = viewportInteraction,
            scrollVelocityY = scrollVelocityY,
            scrollDirection = scrollDirection,
            isFastScrolling = isFastScrolling,
            stableRenderScale = renderScaleBucket,
            minimumReachableViewportScale = minimumReachableViewportScale,
            historyCoverageAnchorGeneration = coverageAnchor?.generation ?: viewportGeneration,
            historyCoverageAnchorViewportRect = coverageAnchor?.viewportRect?.let(::RectF) ?: viewportRect?.let(::RectF),
            historyCoverageAnchorScale = coverageAnchor?.scale ?: renderScaleBucket,
            viewportGeneration = viewportGeneration,
            sceneGeneration = sceneGeneration,
            contentRevision = currentRevision,
            preparedHistoryContentIdentity = currentDrawingData?.let(::resolveHistoryContentIdentity),
            historyInvalidationScope = pendingHistoryInvalidationScope,
            onHistoryInvalidationConsumed = ::consumeHistoryInvalidation,
            noteId = noteId,
            activeBranchId = activeBranchId,
            pageContents = pageContents,
            noteContentFileStore = noteContentFileStore,
            pageBackgroundRenderer = pageBackgroundRenderer,
            renderPageBackgrounds = renderPageBackgrounds,
            pdfZoomingOutActive = pdfZoomingOutActive,
            viewportScaleUnsettled = viewportScaleUnsettled,
            pdfViewportId = pdfViewportId,
            pdfMotion = pdfMotion,
            highRequiredWhileMoving = pdfMotion.highRequiredWhileMoving,
            deferCacheMisses = isRealtimeInputActive(),
            onCacheMissDeferred = ::scheduleDeferredHistoryCatchUp,
            onHistoryGapRecoveryProgress = ::scheduleHistoryGapRecoveryProgress,
            onRenderedStrokeIds = onRenderedStrokeIds,
            historyFrameId = historyFrameId,
            onHistoryTileFrameDiagnostics = { latestHistoryTileDiagnostics = it },
            onHistoryTileCached = ::handleHistoryTileCached,
            historyCoverageReuseContextSignature = historyCoverageReuseContextSignature(),
            immediateViewportCatchUp = forceViewportCatchUpAfterInteraction,
            prefetchInteractionHint = historyPrefetchInteractionHint,
            settledIdleDurationMs = settledIdleDurationMs(),
            prefetchEnvironment = resolveHistoryPrefetchEnvironment(),
        )
        // Profile only (Phase 9B record §14): splits draw-measurement into setup, in-draw and finish in the trace.
        val measurementTraced = CanvasPerformanceMetrics.measurement != null
        if (measurementTraced) com.lavacrafter.notes.performance.MeasurementTrace.begin("p9b:m-setup")
        val measurementStarted = if (CanvasPerformanceMetrics.measurement != null) android.os.SystemClock.elapsedRealtimeNanos() else 0L
        val collector = if (CanvasPerformanceMetrics.measurement != null) this.viewportRect?.let { rect ->
            com.lavacrafter.notes.performance.LayerQualityCollector(
                if (renderPageBackgrounds) "pdf" else "ink", rect.toQualityRect(), viewportTransform.safeScale.toDouble(),
            )
        } else null
        if (renderPageBackgrounds) {
            collector?.required(pageLayout?.visiblePageSpecs(this.viewportRect ?: RectF())?.filter {
                it.content.type == com.lavacrafter.notes.data.PageContentType.PDF
            }?.map { pageLayout!!.pageRect(it).toQualityRect() })
        }
        historyRenderState.qualityCollector = collector
        if (renderPageBackgrounds && collector != null) pageBackgroundRenderer.populateMeasurementCapacity(collector, historyRenderState)
        val measurementSetupNanos = if (collector != null) android.os.SystemClock.elapsedRealtimeNanos() - measurementStarted - collector.measurementNanos else 0L
        if (measurementTraced) com.lavacrafter.notes.performance.MeasurementTrace.end()
        clearBeforeHistoryRender(canvas, historyRenderState)
        logHistoryFrame(
            "historyFrameStart: frame=$historyFrameId revision=$currentRevision interacting=$effectiveInteracting interaction=$viewportInteraction cacheOnly=$effectiveCacheOnlyComposition fastScroll=$isFastScrolling zoomOut=$pdfZoomingOutActive scaleUnsettled=$viewportScaleUnsettled renderScaleBucket=$renderScaleBucket historyRenderScaleBucket=$effectiveHistoryRenderScaleBucket viewportRect=$viewportRect"
        )
        val editFrames = CanvasPerformanceMetrics.editFrames?.takeIf {
            !renderPageBackgrounds && noteId != null && it.targetNoteId == noteId && it.targetStrokeId != null
        }
        val editDrawStarted = if (editFrames != null) System.nanoTime() else 0L
        val editCapturesBefore = if (editFrames != null) CanvasPerformanceMetrics.historyCaptureCounts() else null
        var editPrepareNanos = 0L
        if (historyRenderer.usesEventDrivenDemand() &&
            (onCoordinatedPdfViewportTrigger == null ||
                historyRenderer.needsSynchronousContentPreparation(historyRenderState))
        ) {
            // Content can change after the View was invalidated but before the posted coordinator
            // plan runs. Do not present a frame against an older scene: non-append changes have no
            // safe retained-scene fallback and would otherwise make the entire ink layer vanish.
            historyRenderer.prepare(historyRenderState)
            if (editFrames != null) editPrepareNanos = System.nanoTime() - editDrawStarted
            notifyMeasuredInkDemandPublished()
        }
        val editRenderStarted = if (editFrames != null) System.nanoTime() else 0L
        historyRenderer.render(canvas, historyRenderState)
        // The frame's draw stamp is the end of recording; the quality bookkeeping below is Profile-only and
        // must not be part of what a response measures (Phase 8B §12).
        val renderEndedAtNanos = if (collector != null) android.os.SystemClock.elapsedRealtimeNanos() else 0L
        if (editFrames != null) {
            val ended = System.nanoTime()
            val capturesAfter = CanvasPerformanceMetrics.historyCaptureCounts()
            val target = editFrames.targetStrokeId?.takeIf { editFrames.targetNoteId == noteId }
            val targetPresent = target?.let { id -> currentDrawingData?.let { data ->
                val lock = data.lock.readLock(); lock.lock()
                try { if (data.contentRevision == currentRevision) data.strokes.containsHistoryStrokeId(id) else null }
                finally { lock.unlock() }
            } }
            editFrames.draw(com.lavacrafter.notes.performance.HistoryEditFrameRecorder.Draw(
                checkNotNull(noteId), activeBranchId, currentRevision,
                com.lavacrafter.notes.performance.CanvasMeasurementTraversal.current(rootView),
                editFrames.callbackFrameTimeNanos, editFrames.preferredTimelineId,
                editDrawStarted, ended, editPrepareNanos, ended - editRenderStarted, canvas.isHardwareAccelerated,
                target, targetPresent,
                capturesAfter.first - checkNotNull(editCapturesBefore).first,
                capturesAfter.second - editCapturesBefore.second, hiddenStrokeIds.size))
        }
        if (collector != null) com.lavacrafter.notes.performance.MeasurementTrace.section("p9b:m-finish") {
            measuredLayerFrameToken = com.lavacrafter.notes.performance.CanvasMeasurementTraversal.current(rootView)
            measuredLayerQuality = collector.finishDeferred()
            measuredLayerStamp = measurementViewStamp()
            CanvasPerformanceMetrics.measurement?.cost(measurementSetupNanos + collector.measurementNanos, measuredLayerFrameToken, "draw-measurement")
            onMeasurementDrawn?.invoke(measuredLayerFrameToken, renderEndedAtNanos)
        }
        // After the draw stamp and the edit-frame end: Profile-only transition diagnostics deferred from render().
        historyRenderer.flushMeasurementDiagnostics()
        val diagnostics = latestHistoryTileDiagnostics
        val movingCoverageIncomplete =
            viewportInteraction != HistoryViewportInteraction.Settled &&
            viewportInteraction != HistoryViewportInteraction.Zoom &&
            !isRealtimeInputActive() &&
            diagnostics?.visibleUncoveredTileCount?.let { it > 0 } == true
        val settledHighQualityIncomplete = !effectiveInteracting &&
            !isFastScrolling &&
            !viewportScaleUnsettled &&
            !pdfZoomingOutActive &&
            diagnostics?.visibleExactMissTileCount?.let { it > 0 } == true
        if (!historyRenderer.usesEventDrivenDemand() &&
            (movingCoverageIncomplete || settledHighQualityIncomplete)
        ) {
            postInvalidateOnAnimation()
        } else if (!isInteracting && forceViewportCatchUpAfterInteraction &&
            !isFastScrolling && !viewportScaleUnsettled && !pdfZoomingOutActive &&
            diagnostics != null && diagnostics.visibleExactMissTileCount == 0
        ) {
            forceViewportCatchUpAfterInteraction = false
        }
        drawHistoryDebugOverlay(
            canvas = canvas,
            interacting = effectiveInteracting,
            viewportScaleUnsettled = viewportScaleUnsettled,
            historyRenderScaleBucket = effectiveHistoryRenderScaleBucket,
        )
        if (!isInteracting && effectiveInteracting) {
            scheduleSettleInvalidateIfNeeded()
        } else {
            cancelSettleInvalidate()
        }
    }

    private fun notifyMeasuredInkDemandPublished() {
        val publishedAt = historyRenderer.measurementDemandPublishedAtNanos() ?: return
        if (publishedAt == lastMeasuredInkPublicationAtNanos) return
        lastMeasuredInkPublicationAtNanos = publishedAt
        onMeasurementDemandPublished?.invoke("ink", historyRenderer.measurementDemandRevision(), publishedAt)
    }

    private fun clearViewBounds(canvas: android.graphics.Canvas) {
        clearRect(canvas, 0f, 0f, width.toFloat(), height.toFloat())
    }

    /**
     * Called by [HistoryRenderParticipant] after a coordinator plan cycle. This deliberately
     * creates coverage from settled input without waiting for onDraw diagnostics; renderer task
     * priority still keeps visible exact work ahead of coverage work.
     */
    internal fun requestHistoryCoveragePlanFromCoordinator(
        context: CanvasRenderContext,
        event: CanvasRenderEvent,
        heldWithoutMove: Boolean = false,
    ): CanvasRenderUiUpdate {
        if (!context.renderingActive || !renderingActive) return CanvasRenderUiUpdate()
        val state = snapshotRenderState() ?: return CanvasRenderUiUpdate()
        if (historyRenderer.usesEventDrivenDemand()) {
            val previousPresentation = historyRenderer.cacheRevision()
            val historyMotion = context.motion
            val effectiveMotionState = when {
                state.viewportScaleUnsettled || state.pdfZoomingOutActive ||
                    state.viewportInteraction == HistoryViewportInteraction.Zoom -> CanvasViewportMotionState.ZoomUnsettled
                isRealtimeInputActive() -> CanvasViewportMotionState.RealtimeInk
                else -> historyMotion.state
            }
            val safeMotion = if (effectiveMotionState == historyMotion.state) historyMotion else {
                historyMotion.copy(state = effectiveMotionState)
            }
            val quality = HistoryMovingQualityPolicy.resolve(
                shared = safeMotion,
                latestMotion = state.viewportMotion,
                rawFastScrolling = state.isFastScrolling,
                heldWithoutMove = heldWithoutMove,
            )
            if (!heldWithoutMove && quality.interaction == HistoryViewportInteraction.FastPanOrFling &&
                (safeMotion.state == CanvasViewportMotionState.SmallMove ||
                    safeMotion.state == CanvasViewportMotionState.MediumMove ||
                    safeMotion.state == CanvasViewportMotionState.FarOrFastMove) &&
                state.rawInteracting && !state.pdfZoomingOutActive && !state.viewportScaleUnsettled &&
                !isRealtimeInputActive()
            ) {
                armHistoryHold(context.copy(motion = safeMotion), state.viewportGeneration, state.preparedHistoryContentIdentity)
            } else if (!heldWithoutMove) {
                cancelHistoryHold()
            }
            val finalState = state.copy(
                viewportRect = safeMotion.currentViewportRect?.let(::RectF) ?: state.viewportRect,
                // Demand uses the live physical scale even when the View retains an older
                // presentation transform. Do not change the draw transform (which is already
                // composed by the host), or weaken removal repair's full-density requirement.
                viewportTransform = state.viewportTransform.copy(scale = context.motion.liveScale),
                viewportInteraction = quality.interaction,
                historySmallPan = quality.smallPan,
                isInteracting = safeMotion.state != CanvasViewportMotionState.Settled,
                isFastScrolling = quality.interaction == HistoryViewportInteraction.FastPanOrFling,
                stableRenderScale = context.motion.stableScale,
                rasterTargetScale = context.motion.rasterTargetScale,
                historyRenderScaleBucket = context.motion.rasterTargetScale,
                deferCacheMisses = safeMotion.state == CanvasViewportMotionState.RealtimeInk,
                highRequiredWhileMoving = context.motion.quality != CanvasMotionQuality.LatestScrollbarViewport,
            )
            val terminal = context.motion.state == CanvasViewportMotionState.Settled &&
                ((event as? CanvasRenderEvent.Batch)?.events ?: listOf(event)).any { it is CanvasRenderEvent.InteractionEnded }
            val complete = if (terminal) historyRenderer.prepareDemand(finalState) else {
                historyRenderer.prepare(finalState)
                null
            }
            notifyMeasuredInkDemandPublished()
            fun presentationUpdate() = CanvasRenderUiUpdate(
                invalidateResources = if (historyRenderer.cacheRevision() != previousPresentation) {
                    setOf(CanvasRenderResourceKind.InkHistory)
                } else emptySet(),
            )
            if (complete != null) return CanvasRenderUiUpdate(afterDemandPublication = listOf({
                complete()
                presentationUpdate()
            }))
            return presentationUpdate()
        }
        val prefetchEnvironment = resolveHistoryPrefetchEnvironment()
        val triggerPlan = HistoryCoverageTriggerPolicy.resolve(
            motion = context.motion,
            renderingActive = context.renderingActive,
            environment = prefetchEnvironment,
            deferCacheMisses = isRealtimeInputActive(),
        )
        if (triggerPlan.suspendParticipantCallbacks) {
            // Gesture/runtime pauses stop pending View callbacks but retain renderer coverage.
            suspendIdleHistoryPrefetchScheduling("coordinator-motion-${context.motion.state}")
            return CanvasRenderUiUpdate()
        }
        if (!triggerPlan.scheduleCoreCoverage) return CanvasRenderUiUpdate()
        val signature = "${state.historyCoverageAnchorGeneration}:${state.contentRevision}:" +
            "${state.historyCoverageAnchorScale.toBits()}:${state.minimumReachableViewportScale.toBits()}:" +
            "${state.historyCoverageAnchorViewportRect}:$prefetchEnvironment"
        if (lastHistoryCoveragePrefetchSignature == signature) return CanvasRenderUiUpdate()
        lastHistoryCoveragePrefetchSignature = signature
        logDebug("historyPrefetch: schedule coordinator-coverage signature=$signature")
        prefetchHistoryCache(
            state = state.copy(
                viewportMotion = resolveHistoryPrefetchMotion(),
                settledIdleDurationMs = settledIdleDurationMs(),
                prefetchEnvironment = prefetchEnvironment,
            ),
            renderScaleBuckets = listOf(state.renderScaleBucket ?: viewportTransform.safeScale),
        )
        return CanvasRenderUiUpdate()
    }

    private fun armHistoryHold(context: CanvasRenderContext, generation: Long, identity: HistoryContentIdentity?) {
        if (historyHoldArmedViewportGeneration == generation) return
        cancelHistoryHold()
        historyHoldArmedViewportGeneration = generation
        pendingHistoryHoldContext = context
        pendingHistoryHoldIdentity = identity
        postDelayed(historyHoldRunnable, HISTORY_HOLD_IDLE_MS)
    }

    private fun cancelHistoryHold() {
        // Settled scene/ink publications hit this path frequently; touch the UI message queue
        // only while the one-shot hold is actually posted.
        if (pendingHistoryHoldContext != null) removeCallbacks(historyHoldRunnable)
        pendingHistoryHoldContext = null
        pendingHistoryHoldIdentity = null
        historyHoldArmedViewportGeneration = Long.MIN_VALUE
    }

    private fun clearBeforeHistoryRender(canvas: android.graphics.Canvas, state: InkHistoryRenderState) {
        if (!state.renderPageBackgrounds) {
            return
        }
        if (!state.maySkipCacheMissHistoryTiles()) {
            clearViewBounds(canvas)
            return
        }
        clearCacheOnlyHistoryMargins(canvas, state)
    }

    private fun clearCacheOnlyHistoryMargins(canvas: android.graphics.Canvas, state: InkHistoryRenderState) {
        val viewBounds = RectF(0f, 0f, width.toFloat(), height.toFloat())
        val visibleContentRects = state.resolveVisibleHistoryContentRects()
            .map { rect -> documentRectToViewRect(state, rect) }
            .mapNotNull { rect ->
                RectF(rect).takeIf { it.intersect(viewBounds) }
            }
            .sortedBy { it.top }
        if (visibleContentRects.isEmpty()) {
            clearViewBounds(canvas)
            return
        }

        var clearedThroughBottom = viewBounds.top
        visibleContentRects.forEach { rect ->
            clearRect(canvas, viewBounds.left, clearedThroughBottom, viewBounds.right, rect.top)
            clearRect(canvas, viewBounds.left, rect.top, rect.left, rect.bottom)
            clearRect(canvas, rect.right, rect.top, viewBounds.right, rect.bottom)
            clearedThroughBottom = maxOf(clearedThroughBottom, rect.bottom)
        }
        clearRect(canvas, viewBounds.left, clearedThroughBottom, viewBounds.right, viewBounds.bottom)
    }

    private fun documentRectToViewRect(state: InkHistoryRenderState, documentRect: RectF): RectF {
        val topLeft = state.viewportTransform.documentToScreen(Offset(documentRect.left, documentRect.top))
        val bottomRight = state.viewportTransform.documentToScreen(Offset(documentRect.right, documentRect.bottom))
        return RectF(
            minOf(topLeft.x, bottomRight.x),
            minOf(topLeft.y, bottomRight.y),
            maxOf(topLeft.x, bottomRight.x),
            maxOf(topLeft.y, bottomRight.y),
        )
    }

    private fun drawHistoryDebugOverlay(
        canvas: android.graphics.Canvas,
        interacting: Boolean,
        viewportScaleUnsettled: Boolean,
        historyRenderScaleBucket: Float,
    ) {
        if (!LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
            return
        }
        val diagnostics = latestHistoryTileDiagnostics
        val line1 = buildString {
            append("HF#")
            append(historyFrameId)
            append(" I=")
            append(if (interacting) 1 else 0)
            append(" U=")
            append(if (viewportScaleUnsettled) 1 else 0)
            append(" RB=")
            append(historyRenderScaleBucket)
            if (historyRenderScaleBucket != renderScaleBucket) {
                append(" SRB=")
                append(renderScaleBucket)
            }
        }
        val line2 = if (diagnostics != null) {
            "tiles ${diagnostics.visibleTileRange} ink=${diagnostics.visibleInkTileCount} empty=${diagnostics.visibleEmptyTileCount} hi=${diagnostics.renderedCurrentCount + diagnostics.exactHitCount} fb=${diagnostics.visibleFallbackTileCount} exactMiss=${diagnostics.visibleExactMissTileCount} qualityMiss=${diagnostics.visibleQualityMissTileCount} qualityFloor=${diagnostics.qualityFloor} densityMin=${diagnostics.minimumVisibleEffectiveDensity ?: "-"} belowQualityFloorVisible=${diagnostics.belowVisibleDensityFloorCount} rejectedBelow=${diagnostics.visibleBelowDensityTileCount} staleRejected=${diagnostics.visibleStaleRejectedTileCount} transparent=${diagnostics.visibleTransparentForCorrectnessTileCount} presentation=${diagnostics.presentationMode}#${diagnostics.presentationGeneration} barrier=${diagnostics.presentationBarrierActive} protected=${diagnostics.protectedVisibleTileCount}/${diagnostics.protectedVisibleBytesKb}KB zoomCore=${diagnostics.protectedZoomOutCoreTileCount}/${diagnostics.protectedZoomOutCoreBytesKb}KB zoom=${diagnostics.continuousGuaranteedMinimumLiveScaleRatio} overview=${diagnostics.minimumOverviewReady} blocked=${diagnostics.zoomOutCoverageBlockedByCacheAdmission} suppressed=${diagnostics.zoomOutCoverageSuppressedByEnvironment} overflow=${diagnostics.cacheOverBudgetKb}KB trimBlocked=${diagnostics.cacheTrimBlockedByProtection} prefetchBlocked=${diagnostics.nonVisiblePrefetchSuppressedByOverflow} block=${diagnostics.newTileRendersSuppressed}"
        } else {
            "tiles pending"
        }
        val padding = 12f
        val lineHeight = historyDebugTextPaint.fontSpacing
        val widthPx = maxOf(historyDebugTextPaint.measureText(line1), historyDebugTextPaint.measureText(line2)) + padding * 2f
        val heightPx = lineHeight * 2f + padding * 2f
        canvas.drawRect(0f, 0f, widthPx, heightPx, historyDebugBackgroundPaint)
        canvas.drawText(line1, padding, padding - historyDebugTextPaint.fontMetrics.ascent, historyDebugTextPaint)
        canvas.drawText(line2, padding, padding - historyDebugTextPaint.fontMetrics.ascent + lineHeight, historyDebugTextPaint)
    }

    private fun clearRect(canvas: android.graphics.Canvas, rect: RectF) {
        clearRect(canvas, rect.left, rect.top, rect.right, rect.bottom)
    }

    private fun clearRect(canvas: android.graphics.Canvas, left: Float, top: Float, right: Float, bottom: Float) {
        if (left >= right || top >= bottom) {
            return
        }
        canvas.drawRect(left, top, right, bottom, outsideCanvasBackgroundPaint)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        detachedFromWindow = false
        if (renderingActive) {
            registerSnapshotListeners()
            schedulePdfViewportPlan()
        }
    }

    override fun onDetachedFromWindow() {
        detachedFromWindow = true
        synchronized(historyCallbackGate) {
            // Renderer close is terminal for this View. Do not reopen this gate on
            // attach: a copied callback from the retired renderer is still stale.
            historyCallbacksClosed = true
            historyCallbackHandler.removeCallbacksAndMessages(historyCallbackToken)
        }
        onHistorySnapshotUiUpdate = null
        historyFastScrollContactActive = false
        cancelHistoryHold()
        unregisterSnapshotListeners()
        cancelSnapshotInvalidate()
        cancelSettleInvalidate()
        cancelStableRenderScaleApply()
        cancelDeferredHistoryCatchUp()
        cancelRealtimeInputSettle()
        cancelFastScrollSettle()
        cancelIdleHistoryPrefetch("detached")
        cancelPdfViewportPlan()
        pdfViewportMotionTracker.reset()
        pageBackgroundRenderer.close()
        historyRenderer.close()
        setViewportTransformPresentation(null)
        super.onDetachedFromWindow()
    }

    private fun isRealtimeInputActive(): Boolean {
        return SystemClock.uptimeMillis() <= realtimeInputActiveUntilUptimeMs
    }

    private fun scheduleDeferredHistoryCatchUp() {
        if (!renderingActive) return
        deferredHistoryCatchUpWanted = true
        if (pendingDeferredHistoryCatchUp) {
            return
        }
        val delayMs = (realtimeInputActiveUntilUptimeMs - SystemClock.uptimeMillis()).coerceAtLeast(0L) + SETTLE_INVALIDATE_MARGIN_MS
        pendingDeferredHistoryCatchUp = true
        logDebug("historyCatchUp: cacheMissDeferred active=${isRealtimeInputActive()} delay=$delayMs")
        postDelayed(deferredHistoryCatchUpRunnable, delayMs)
    }

    private fun scheduleRealtimeInputSettle() {
        removeCallbacks(realtimeInputSettleRunnable)
        val delayMs = (realtimeInputActiveUntilUptimeMs - SystemClock.uptimeMillis()).coerceAtLeast(0L) +
            SETTLE_INVALIDATE_MARGIN_MS
        pendingRealtimeInputSettle = true
        postDelayed(realtimeInputSettleRunnable, delayMs)
    }

    private fun cancelRealtimeInputSettle() {
        removeCallbacks(realtimeInputSettleRunnable)
        pendingRealtimeInputSettle = false
    }

    private fun scheduleHistoryGapRecoveryProgress() {
        if (!renderingActive) return
        postInvalidateOnAnimation()
    }

    private fun cancelDeferredHistoryCatchUp() {
        if (!pendingDeferredHistoryCatchUp) {
            return
        }
        removeCallbacks(deferredHistoryCatchUpRunnable)
        pendingDeferredHistoryCatchUp = false
        deferredHistoryCatchUpWanted = false
    }

    private fun logDebug(message: String) {
        if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
            Log.d("HistoryCanvasView", message)
        }
    }

    private fun logHistoryFrame(message: String) {
        if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
            Log.d("LongNoteInk", message)
        }
    }

    private fun requestLegacyInvalidate(reason: String) {
        if (!renderingActive || externalInvalidationDisabled || applyingRenderInputs) {
            return
        }
        postInvalidate()
    }

    internal fun recordHistoryInvalidation(invalidationScope: HistoryInvalidationScope) {
        pendingHistoryInvalidationScope = pendingHistoryInvalidationScope.merge(invalidationScope)
    }

    /** Sorts hidden IDs only when their owner mutates them, never on viewport-only render frames. */
    private fun resolveHistoryContentIdentity(currentDrawingData: DrawingData): HistoryContentIdentity {
        val baseGeometrySignature = pageLayout?.renderSignature
            ?: HistorySceneSnapshotFactory.baseGeometrySignature(canvasDimensions ?: canvasConfig.dimensions)
        val geometrySignature = HistorySceneSnapshotFactory.geometrySignature(
            baseGeometrySignature,
            viewportTransform.invertYAxis,
        )
        cachedHistoryContentIdentity?.let { cached ->
            if (cachedHiddenStrokeIdentityGeneration == hiddenStrokeIdentityGeneration &&
                cached.noteId == noteId &&
                cached.branchId == activeBranchId &&
                cached.sourceInstanceId == System.identityHashCode(currentDrawingData) &&
                cached.contentRevision == currentDrawingData.contentRevision &&
                cached.geometrySignature == geometrySignature
            ) return cached
        }
        return HistorySceneSnapshotFactory.createIdentity(
            drawingData = currentDrawingData,
            contentRevision = currentDrawingData.contentRevision,
            noteId = noteId,
            branchId = activeBranchId,
            sortedHiddenStrokeIds = sortedHiddenStrokeIds,
            baseGeometrySignature = baseGeometrySignature,
            invertYAxis = viewportTransform.invertYAxis,
        ).also { identity ->
            cachedHistoryContentIdentity = identity
            cachedHiddenStrokeIdentityGeneration = hiddenStrokeIdentityGeneration
        }
    }

    private fun consumeHistoryInvalidation(contentRevision: Long) {
        if (drawingData?.contentRevision == contentRevision) {
            pendingHistoryInvalidationScope = HistoryInvalidationScope.None
        }
    }

    private fun isEffectivelyInteracting(): Boolean {
        if (isInteracting || historyFastScrollContactActive) {
            return true
        }
        if (forceViewportCatchUpAfterInteraction) {
            return false
        }
        val elapsedMs = SystemClock.uptimeMillis() - lastViewportTransformUpdateUptimeMs
        return elapsedMs in 0..TRANSFORM_ACTIVE_WINDOW_MS
    }

    private fun scheduleSettleInvalidateIfNeeded() {
        if (!renderingActive || isInteracting || pendingSettleInvalidate) {
            return
        }
        val elapsedMs = SystemClock.uptimeMillis() - lastViewportTransformUpdateUptimeMs
        val remainingMs = (TRANSFORM_ACTIVE_WINDOW_MS - elapsedMs).coerceAtLeast(0L)
        pendingSettleInvalidate = true
        logDebug("pdfSettleRefresh: scheduled reason=settle delay=${remainingMs + SETTLE_INVALIDATE_MARGIN_MS}")
        postDelayed(settleInvalidateRunnable, remainingMs + SETTLE_INVALIDATE_MARGIN_MS)
    }

    private fun scheduleStableRenderScaleApplyIfNeeded() {
        if (!renderingActive || pendingStableRenderScaleApply || renderScaleBucket == requestedRenderScaleBucket) {
            return
        }
        val elapsedMs = SystemClock.uptimeMillis() - lastViewportTransformUpdateUptimeMs
        val remainingTransformMs = (TRANSFORM_ACTIVE_WINDOW_MS - elapsedMs).coerceAtLeast(0L)
        val delayMs = maxOf(STABLE_RENDER_SCALE_DELAY_MS, remainingTransformMs + SETTLE_INVALIDATE_MARGIN_MS)
        pendingStableRenderScaleApply = true
        postDelayed(stableRenderScaleApplyRunnable, delayMs)
    }

    private fun cancelSettleInvalidate() {
        if (!pendingSettleInvalidate) {
            return
        }
        removeCallbacks(settleInvalidateRunnable)
        pendingSettleInvalidate = false
    }

    private fun scheduleSnapshotInvalidate() {
        if (!renderingActive) return
        if (shouldDeferSnapshotInvalidate()) {
            scheduleSettleInvalidateIfNeeded()
            return
        }
        val now = SystemClock.uptimeMillis()
        val elapsedMs = now - lastSnapshotInvalidateUptimeMs
        if (elapsedMs >= SNAPSHOT_INVALIDATE_MIN_INTERVAL_MS) {
            cancelSnapshotInvalidate()
            lastSnapshotInvalidateUptimeMs = now
            postInvalidateOnAnimation()
            return
        }
        if (pendingSnapshotInvalidate) {
            return
        }
        pendingSnapshotInvalidate = true
        postDelayed(snapshotInvalidateRunnable, SNAPSHOT_INVALIDATE_MIN_INTERVAL_MS - elapsedMs)
    }

    private fun cancelSnapshotInvalidate() {
        if (!pendingSnapshotInvalidate) {
            return
        }
        removeCallbacks(snapshotInvalidateRunnable)
        pendingSnapshotInvalidate = false
    }

    private fun cancelStableRenderScaleApply() {
        if (!pendingStableRenderScaleApply) {
            return
        }
        removeCallbacks(stableRenderScaleApplyRunnable)
        pendingStableRenderScaleApply = false
    }

    private fun shouldHoldStableRenderScale(): Boolean {
        return isInteracting || isEffectivelyInteracting()
    }

    private fun isPdfZoomingOutActive(): Boolean {
        if (!isEffectivelyInteracting()) {
            return false
        }
        val currentScale = viewportTransform.safeScale.coerceAtLeast(0.001f)
        return currentScale + PDF_ZOOM_SCALE_EPSILON < renderScaleBucket
    }

    private fun resolveHistoryViewportInteraction(
        effectiveInteracting: Boolean,
        pdfZoomingOutActive: Boolean,
        viewportScaleUnsettled: Boolean,
    ): HistoryViewportInteraction {
        if (pdfZoomingOutActive || viewportScaleUnsettled) {
            return HistoryViewportInteraction.Zoom
        }
        if (effectiveInteracting && requestedViewportInteraction == HistoryViewportInteraction.Zoom) {
            return HistoryViewportInteraction.Zoom
        }
        if (isFastScrolling) {
            return HistoryViewportInteraction.FastPanOrFling
        }
        return if (effectiveInteracting) {
            HistoryViewportInteraction.Pan
        } else {
            HistoryViewportInteraction.Settled
        }
    }

    private fun resolveHistoryRenderScaleBucket(
        viewportInteraction: HistoryViewportInteraction,
        effectiveInteracting: Boolean,
        pdfZoomingOutActive: Boolean,
        viewportScaleUnsettled: Boolean,
    ): Float {
        val stableScale = renderScaleBucket.coerceAtLeast(0.001f)
        val liveScale = viewportTransform.safeScale.coerceAtLeast(0.001f)
        val shouldUseLiveZoomOutScale =
            (effectiveInteracting || pdfZoomingOutActive || viewportScaleUnsettled) &&
                liveScale + PDF_ZOOM_SCALE_EPSILON < stableScale
        if (shouldUseLiveZoomOutScale) {
            return liveScale
        }
        val canRenderInteractiveMediumTiles =
            (viewportInteraction == HistoryViewportInteraction.Pan ||
                viewportInteraction == HistoryViewportInteraction.FastPanOrFling) &&
            allowInteractiveTileMissRenders &&
            !pdfZoomingOutActive &&
            !viewportScaleUnsettled
        return if (canRenderInteractiveMediumTiles) {
            (stableScale * HistoryTileQualityContract.MIN_VISIBLE_EFFECTIVE_DENSITY).coerceAtLeast(0.001f)
        } else {
            (stableScale * HistoryTileQualityContract.EXACT_EFFECTIVE_DENSITY).coerceAtLeast(0.001f)
        }
    }

    /**
     * Publishes history's coverage geometry only from a settled common-motion snapshot. During a
     * zoom, the prior anchor remains intact even as the live viewport generation advances.
     */
    private fun resolveHistoryCoverageAnchor(
        viewportInteraction: HistoryViewportInteraction,
    ): HistoryCoverageAnchor? {
        val motion = resolveHistoryCoverageMotion(viewportInteraction)
        val triggerPlan = HistoryCoverageTriggerPolicy.resolve(
            motion = motion,
            renderingActive = renderingActive,
            environment = resolveHistoryPrefetchEnvironment(),
            deferCacheMisses = isRealtimeInputActive(),
        )
        if (!triggerPlan.updateStableAnchor) {
            return historyCoverageAnchor
        }
        val anchorRect = motion.stableViewportRect ?: viewportRect ?: return historyCoverageAnchor
        if (!anchorRect.isUsableCoverageRect()) {
            return historyCoverageAnchor
        }
        val anchorScale = motion.stableScale.takeIf { it.isFinite() && it > 0f } ?: renderScaleBucket
        val minimumScale = minimumReachableViewportScale.takeIf { it.isFinite() && it > 0f } ?: anchorScale
        val reuseContextSignature = historyCoverageReuseContextSignature()
        val existing = historyCoverageAnchor
        if (existing != null &&
            sameRectF(existing.viewportRect, anchorRect) &&
            existing.scale == anchorScale &&
            existing.minimumReachableScale == minimumScale &&
            existing.reuseContextSignature == reuseContextSignature
        ) {
            return existing
        }
        return HistoryCoverageAnchor(
            generation = ++nextHistoryCoverageAnchorGeneration,
            viewportRect = RectF(anchorRect),
            scale = anchorScale,
            minimumReachableScale = minimumScale,
            reuseContextSignature = reuseContextSignature,
        ).also { historyCoverageAnchor = it }
    }

    /** Uses the phase-1 snapshot when hosted; standalone views only map existing local state. */
    private fun resolveHistoryCoverageMotion(
        viewportInteraction: HistoryViewportInteraction,
    ): CanvasViewportMotionSnapshot {
        sharedViewportMotion?.let { return it }
        val existingAnchor = historyCoverageAnchor
        val state = when {
            isRealtimeInputActive() -> CanvasViewportMotionState.RealtimeInk
            viewportInteraction == HistoryViewportInteraction.Zoom -> CanvasViewportMotionState.ZoomUnsettled
            viewportInteraction == HistoryViewportInteraction.FastPanOrFling -> CanvasViewportMotionState.FarOrFastMove
            viewportInteraction == HistoryViewportInteraction.Pan -> CanvasViewportMotionState.SmallMove
            else -> CanvasViewportMotionState.Settled
        }
        return CanvasViewportMotionSnapshot(
            state = state,
            stableViewportRect = if (state == CanvasViewportMotionState.Settled) {
                viewportRect?.let(::RectF)
            } else {
                existingAnchor?.viewportRect?.let(::RectF) ?: viewportRect?.let(::RectF)
            },
            currentViewportRect = viewportRect?.let(::RectF),
            stableScale = if (state == CanvasViewportMotionState.Settled) {
                renderScaleBucket
            } else {
                existingAnchor?.scale ?: renderScaleBucket
            },
            liveScale = viewportTransform.safeScale,
            screenfulDistance = 0f,
            documentVelocityX = smoothedViewportVelocityX,
            documentVelocityY = smoothedViewportVelocityY,
            anchorGeneration = existingAnchor?.generation ?: 0L,
        )
    }

    private fun historyCoverageReuseContextSignature(): String {
        // CanvasScene generation also advances for an ink append. Geometry-affecting layout and
        // reuse inputs are represented directly so a content-only publication retains coverage.
        return "$noteId:$activeBranchId:${pageLayout?.renderSignature}:$canvasDimensions"
    }

    private fun RectF.isUsableCoverageRect(): Boolean {
        return left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite() &&
            width() > 0f && height() > 0f
    }

    /** PDF pages the applied viewport shows, in layout order; empty when this view draws no backgrounds. */
    internal fun visiblePdfPageIndices(): List<Int> {
        if (!renderPageBackgrounds) return emptyList()
        val rect = viewportRect ?: return emptyList()
        return pageLayout?.visiblePageSpecs(rect).orEmpty()
            .filter { it.content.type == com.lavacrafter.notes.data.PageContentType.PDF }
            .map { it.index }
    }

    /** Receives the session-wide motion value; it deliberately does not resample viewport movement. */
    internal fun applyCanvasRenderContext(context: CanvasRenderContext) {
        applyCanvasRenderMotion(context.motion)
    }

    internal fun applyCanvasRenderMotion(motion: CanvasViewportMotionSnapshot) {
        sharedViewportMotion = motion
    }

    /** Persistent-layer hosts enable this before scheduling PDF work through the public coordinator. */
    internal fun requireCanvasRenderMotion() {
        sharedViewportMotionRequired = true
    }

    /** Called only by the PDF participant after the public coordinator has coalesced a plan cycle. */
    internal fun requestPdfViewportPlanFromCoordinator(immediate: Boolean = false) {
        if (!immediate) {
            schedulePdfViewportPlan(forceStandalone = true)
            return
        }
        // A true stop has already been sampled by the host. The normal PDF coalescing post
        // would let another traversal/content binding overtake that terminal sample, even
        // though the public coordinator itself was flushed synchronously.
        cancelPdfViewportPlan()
        if (!renderingActive || !renderPageBackgrounds) return
        snapshotRenderState()?.let(pageBackgroundRenderer::scheduleViewport)
    }

    private fun resolvePdfViewportMotion(
        effectiveInteracting: Boolean,
        pdfZoomingOutActive: Boolean,
        viewportScaleUnsettled: Boolean,
    ): PdfViewportMotionSnapshot {
        val shared = sharedViewportMotion
        if (shared == null) {
            return pdfViewportMotionTracker.resolve(
                viewportRect = viewportRect,
                pageLayout = pageLayout,
                isMoving = effectiveInteracting || isFastScrolling,
                isFastScrolling = isFastScrolling,
                zoomUnsettled = pdfZoomingOutActive || viewportScaleUnsettled,
                realtimeInk = isRealtimeInputActive(),
                velocityDocumentUnitsPerSecond = scrollVelocityY,
            )
        }
        val currentViewport = shared.currentViewportRect ?: viewportRect
        val stableViewport = shared.stableViewportRect ?: currentViewport
        val currentPage = currentViewport?.let { pageLayout?.nearestPageSpecForCanvasY(it.centerY())?.index }
        val anchorPage = stableViewport?.let { pageLayout?.nearestPageSpecForCanvasY(it.centerY())?.index }
        val localPageHeight = currentPage?.let { pageIndex -> pageLayout?.pageSpec(pageIndex) }?.heightPx?.coerceAtLeast(1f)
            ?: currentViewport?.height()?.coerceAtLeast(1f)
            ?: 1f
        return PdfViewportMotionSnapshot(
            state = PdfRenderParticipant.mapMotionState(shared.state),
            anchorPageIndex = anchorPage,
            currentPageIndex = currentPage,
            pageDistance = if (anchorPage != null && currentPage != null) {
                kotlin.math.abs(currentPage - anchorPage)
            } else {
                0
            },
            screenfulDistance = shared.screenfulDistance,
            pagesPerSecond = kotlin.math.abs(shared.documentVelocityY) / localPageHeight,
            highRequiredWhileMoving = shared.quality != CanvasMotionQuality.LatestScrollbarViewport,
        )
    }

    private fun logPdfRenderStateIfNeeded(
        liveViewportScale: Float,
        renderScaleBucket: Float,
        stableRenderScale: Float,
        viewportGeneration: Long,
        isInteracting: Boolean,
        isFastScrolling: Boolean,
        preferLowQualityPdf: Boolean,
        pdfZoomingOutActive: Boolean,
        viewportScaleUnsettled: Boolean,
    ) {
        if (!LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
            return
        }
        val signature = listOf(
            liveViewportScale,
            renderScaleBucket,
            stableRenderScale,
            viewportGeneration,
            isInteracting,
            isFastScrolling,
            preferLowQualityPdf,
            pdfZoomingOutActive,
            viewportScaleUnsettled,
            viewportRect?.toDebugRectString().orEmpty(),
        ).joinToString("|")
        if (lastLoggedPdfRenderStateSignature == signature) {
            return
        }
        lastLoggedPdfRenderStateSignature = signature
        Log.d(
            "HistoryCanvasView",
            "pdfState liveViewportScale=$liveViewportScale renderScaleBucket=$renderScaleBucket stableRenderScale=$stableRenderScale viewportGeneration=$viewportGeneration isInteracting=$isInteracting isFastScrolling=$isFastScrolling preferLowQualityPdf=$preferLowQualityPdf pdfZoomingOutActive=$pdfZoomingOutActive viewportScaleUnsettled=$viewportScaleUnsettled viewportRect=${viewportRect?.toDebugRectString()}"
        )
    }

    private fun RectF.toDebugRectString(): String {
        return "[${left.roundToInt()},${top.roundToInt()},${right.roundToInt()},${bottom.roundToInt()}]"
    }

    private fun shouldDeferSnapshotInvalidate(): Boolean {
        return isInteracting || isEffectivelyInteracting()
    }

    private fun isViewportScaleUnsettled(): Boolean {
        return kotlin.math.abs(viewportTransform.safeScale - renderScaleBucket) > VIEWPORT_SCALE_UNSETTLED_EPSILON
    }

    private fun updateViewportMotion(nextViewportRect: RectF?) {
        val now = SystemClock.uptimeMillis()
        val previousRect = lastViewportMotionRectSample
        val previousUptimeMs = lastViewportMotionSampleUptimeMs
        lastViewportMotionRectSample = nextViewportRect?.let(::RectF)
        lastViewportMotionSampleUptimeMs = now
        if (nextViewportRect == null || previousRect == null || previousUptimeMs <= 0L ||
            requestedViewportInteraction == HistoryViewportInteraction.Zoom || isViewportScaleUnsettled()
        ) {
            lastReliableViewportMotionUptimeMs = 0L
            smoothedViewportVelocityX = 0f
            smoothedViewportVelocityY = 0f
            return
        }
        val deltaMs = now - previousUptimeMs
        val deltaX = nextViewportRect.centerX() - previousRect.centerX()
        val deltaY = nextViewportRect.centerY() - previousRect.centerY()
        val abnormalJump = kotlin.math.abs(deltaX) > nextViewportRect.width() * VIEWPORT_MOTION_MAX_JUMP_MULTIPLIER ||
            kotlin.math.abs(deltaY) > nextViewportRect.height() * VIEWPORT_MOTION_MAX_JUMP_MULTIPLIER
        if (deltaMs < VIEWPORT_MOTION_MIN_SAMPLE_MS || abnormalJump) {
            lastReliableViewportMotionUptimeMs = 0L
            smoothedViewportVelocityX = 0f
            smoothedViewportVelocityY = 0f
            return
        }
        val rawVelocityX = deltaX * 1000f / deltaMs.toFloat()
        val rawVelocityY = deltaY * 1000f / deltaMs.toFloat()
        smoothedViewportVelocityX = smoothedViewportVelocityX * 0.65f + rawVelocityX * 0.35f
        smoothedViewportVelocityY = smoothedViewportVelocityY * 0.65f + rawVelocityY * 0.35f
        if (deltaX != 0f || deltaY != 0f) lastReliableViewportMotionUptimeMs = now
    }

    private fun resolveHistoryViewportMotion(): HistoryViewportMotion {
        val now = SystemClock.uptimeMillis()
        val sampleAgeMs = if (lastReliableViewportMotionUptimeMs <= 0L) {
            Long.MAX_VALUE
        } else {
            (now - lastReliableViewportMotionUptimeMs).coerceAtLeast(0L)
        }
        if (requestedViewportInteraction == HistoryViewportInteraction.Zoom || isViewportScaleUnsettled()) {
            return HistoryViewportMotion.Unreliable
        }
        val velocityY = if (isFastScrolling && kotlin.math.abs(scrollVelocityY) > kotlin.math.abs(smoothedViewportVelocityY)) {
            scrollVelocityY
        } else {
            smoothedViewportVelocityY
        }
        return HistoryViewportMotion(
            velocityX = smoothedViewportVelocityX,
            velocityY = velocityY,
            sampleAgeMs = sampleAgeMs,
        )
    }

    private fun latchSettledPrefetchMotion() {
        val motion = resolveHistoryViewportMotion()
        if (motion.isReliable) {
            // A post-settle prefetch session can start after the raw 250 ms sample window. Keep
            // the final reliable direction tied to this viewport generation until interaction or
            // a viewport change invalidates it, instead of degrading to symmetric prefetch before
            // DirectionalHigh gets a chance to run.
            settledPrefetchMotionHint = motion.copy(sampleAgeMs = 0L)
            settledPrefetchMotionGeneration = viewportGeneration
        } else {
            settledPrefetchMotionHint = HistoryViewportMotion.Unreliable
            settledPrefetchMotionGeneration = Long.MIN_VALUE
        }
    }

    private fun resolveHistoryPrefetchMotion(): HistoryViewportMotion {
        return settledPrefetchMotionHint.takeIf {
            settledPrefetchMotionGeneration == viewportGeneration && it.isReliable
        } ?: resolveHistoryViewportMotion()
    }

    private fun settledIdleDurationMs(): Long {
        if (isInteracting || isEffectivelyInteracting() || isFastScrolling || isViewportScaleUnsettled()) return 0L
        val stableSince = maxOf(lastViewportTransformUpdateUptimeMs, lastViewportSettledUptimeMs)
        return (SystemClock.uptimeMillis() - stableSince).coerceAtLeast(0L)
    }

    private fun resolveHistoryPrefetchEnvironment(): HistoryPrefetchEnvironment {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val thermalLevel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            when {
                (powerManager?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE) >= PowerManager.THERMAL_STATUS_SEVERE ->
                    HistoryPrefetchThermalLevel.Severe
                (powerManager?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE) >= PowerManager.THERMAL_STATUS_MODERATE ->
                    HistoryPrefetchThermalLevel.Moderate
                else -> HistoryPrefetchThermalLevel.Normal
            }
        } else {
            HistoryPrefetchThermalLevel.Normal
        }
        return HistoryPrefetchEnvironment(
            runtimeActive = renderingActive,
            powerSaveMode = powerManager?.isPowerSaveMode == true,
            thermalLevel = thermalLevel,
        )
    }

    private fun updateScrollState(nextViewportRect: RectF?) {
        val now = SystemClock.uptimeMillis()
        val previousRect = lastViewportRectSample
        val previousSampleTime = lastViewportRectSampleUptimeMs
        val wasFastScrolling = isFastScrolling
        lastViewportRectSample = nextViewportRect?.let { RectF(it) }
        lastViewportRectSampleUptimeMs = now

        if (nextViewportRect == null || previousRect == null || previousSampleTime <= 0L) {
            scrollVelocityY = 0f
            scrollDirection = ScrollDirection.None
            isFastScrolling = false
            cancelFastScrollSettle()
            logDebug(
                "historyScrollState: frame=$historyFrameId rect=${nextViewportRect?.toDebugRectString()} prevRect=${previousRect?.toDebugRectString()} deltaMs=init velocityY=$scrollVelocityY direction=$scrollDirection fastScroll=$isFastScrolling"
            )
            return
        }

        val deltaMs = (now - previousSampleTime).coerceAtLeast(1L)
        val deltaCenterY = nextViewportRect.centerY() - previousRect.centerY()
        val velocity = (deltaCenterY / deltaMs.toFloat()) * 1000f
        scrollVelocityY = velocity
        scrollDirection = when {
            kotlin.math.abs(deltaCenterY) < 0.5f -> ScrollDirection.None
            deltaCenterY > 0f -> ScrollDirection.Down
            else -> ScrollDirection.Up
        }
        isFastScrolling = kotlin.math.abs(velocity) >= FAST_SCROLL_VELOCITY_DOC_UNITS_PER_SEC
        if (isFastScrolling) {
            scheduleFastScrollSettleIfNeeded()
        } else {
            cancelFastScrollSettle()
            if (wasFastScrolling) {
                schedulePdfViewportPlan()
                postInvalidateOnAnimation()
            }
        }
        logDebug(
            "historyScrollState: frame=$historyFrameId rect=${nextViewportRect.toDebugRectString()} prevRect=${previousRect.toDebugRectString()} deltaMs=$deltaMs velocityY=$scrollVelocityY direction=$scrollDirection fastScroll=$isFastScrolling"
        )
    }

    private fun scheduleFastScrollSettleIfNeeded() {
        if (detachedFromWindow || !renderingActive) return
        if (pendingFastScrollSettle) {
            return
        }
        pendingFastScrollSettle = true
        postDelayed(fastScrollSettleRunnable, FAST_SCROLL_IDLE_SETTLE_MS)
    }

    private fun cancelFastScrollSettle() {
        if (!pendingFastScrollSettle) {
            return
        }
        removeCallbacks(fastScrollSettleRunnable)
        pendingFastScrollSettle = false
    }

    private fun samePageLayout(left: PageLayout?, right: PageLayout?): Boolean {
        if (left === right) {
            return true
        }
        if (left == null || right == null) {
            return false
        }
        return left.renderSignature == right.renderSignature &&
            left.pageCount == right.pageCount &&
            left.documentWidthPx == right.documentWidthPx &&
            left.documentHeightPx == right.documentHeightPx
    }

    private fun sameRectF(left: RectF?, right: RectF?): Boolean {
        if (left === right) {
            return true
        }
        if (left == null || right == null) {
            return false
        }
        return left.left == right.left &&
            left.top == right.top &&
            left.right == right.right &&
            left.bottom == right.bottom
    }
}
