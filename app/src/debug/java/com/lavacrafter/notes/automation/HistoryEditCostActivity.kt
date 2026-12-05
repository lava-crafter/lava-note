// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Choreographer
import android.view.FrameMetrics
import android.view.Gravity
import android.widget.FrameLayout
import com.lavacrafter.notes.HistoryCanvasRenderInputs
import com.lavacrafter.notes.HistoryCanvasView
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.ink.InkHistoryRenderer
import com.lavacrafter.notes.ink.InkHistoryRenderState
import com.lavacrafter.notes.ink.PageBackgroundRenderer
import com.lavacrafter.notes.ink.history.*
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.ToolType
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/** RAM-only, debug-only production View diagnostic; not a touch/PDF/multi-pane acceptance. */
class HistoryEditCostActivity : Activity() {
    companion object {
        // Fixture preparation is outside measurement. Reuse immutable SDK geometry to avoid
        // repeatedly generating 5k native shapes and heating the device before each edit.
        private val fixtures = linkedMapOf<Int, List<Stroke>>()
        internal fun clearFixtures() { fixtures.clear() }
    }
    internal data class DrawEvent(val request: Long, val vsync: Long, val timelineId: Long, val start: Long, val end: Long,
        val revision: Long, val sample: HistoryEditCostProbe.Sample?)
    internal data class FrameEvent(val vsync: Long, val timelineId: Long, val actualVsync: Long, val total: Long, val draw: Long, val sync: Long,
        val command: Long, val gpu: Long, val dropped: Int)
    internal val probe = HistoryEditCostProbe(256)
    internal lateinit var renderer: BaseHighInkHistoryRenderer
    internal lateinit var history: HistoryCanvasView
    internal val data = DrawingData()
    internal lateinit var erased: Stroke
    internal val highBlocked = CountDownLatch(1)
    internal val currentBaseReady = CountDownLatch(1)
    private val releaseHigh = CountDownLatch(1)
    private var initialRevision = 0L
    private var initialReady = false
    internal var initialRendered = false; private set
    private var requestSequence = 0L
    private var requestedVsync = 0L
    private var requestedTimelineId = -1L
    private val metricsThread = HandlerThread("history-frame-metrics", android.os.Process.THREAD_PRIORITY_DISPLAY)
    private var requestedId = 0L
    private var sampleReady: CountDownLatch? = null
    internal var gateTimedOut = false; private set
    private val draws = ArrayList<DrawEvent>(256)
    private val frames = ArrayList<FrameEvent>(512)
    internal var frameOverflow = 0; private set
    internal val count get() = intent.getIntExtra("count", 1000)
    internal val blocked get() = intent.getBooleanExtra("blocked", true)
    internal val instrumented get() = intent.getBooleanExtra("instrumented", true)
    internal val episodeId get() = intent.getIntExtra("episode", 0)
    internal val pairId get() = intent.getIntExtra("pair", 0)
    private var editStartedNanos = 0L
    private var runtimeBefore: Map<String, String>? = null
    private var frameCaptureStartedNanos = 0L
    private var frameCaptureStoppedNanos = 0L
    private var frameListenerRegistered = false
    internal val refreshRateHz get() = history.display?.refreshRate?.toDouble()
    // FRAME_TIMELINE_VSYNC_ID (API 36) is missing from the platform's list of allowed getMetric constants;
    // the call is guarded by the SDK check.
    @SuppressLint("WrongConstant")
    private val listener = android.view.Window.OnFrameMetricsAvailableListener { _, metrics, drops ->
        val record = FrameEvent(metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP),
            if (android.os.Build.VERSION.SDK_INT >= 36) metrics.getMetric(FrameMetrics.FRAME_TIMELINE_VSYNC_ID) else -1L,
            metrics.getMetric(FrameMetrics.VSYNC_TIMESTAMP),
            metrics.getMetric(FrameMetrics.TOTAL_DURATION), metrics.getMetric(FrameMetrics.DRAW_DURATION),
            metrics.getMetric(FrameMetrics.SYNC_DURATION), metrics.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION),
            if (android.os.Build.VERSION.SDK_INT >= 31) metrics.getMetric(FrameMetrics.GPU_DURATION) else -1L, drops)
        synchronized(frames) {
            if (frames.size < 512) frames += record else frameOverflow++
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        require(count == 1000 || count == 5000)
        val strokes = fixtures.getOrPut(count) {
            val manager = StrokeManager()
            val brush = Brush(ToolType.PEN, Color.argb(128, 0, 80, 220), .7f)
            val survivors = (0 until count).map { id ->
                val x = 30f + (id % 270) * 2f; val y = 35f + (id / 270) * 7f
                checkNotNull(manager.buildStrokeFromPoints(id, brush,
                    listOf(StrokePoint(x, y, 1f, 0), StrokePoint(x + .8f, y + 4f, 1f, 8)), 0))
            }
            val overlap = checkNotNull(manager.buildStrokeFromPoints(count, brush.copy(color = Color.argb(128, 220, 0, 80)),
                listOf(StrokePoint(300f, 60f, 1f, 0), StrokePoint(540f, 160f, 1f, 20)), 0))
            val deleted = checkNotNull(manager.buildStrokeFromPoints(count + 1, brush.copy(color = Color.RED, size = 1f),
                listOf(StrokePoint(20f, 20f, 1f, 0), StrokePoint(580f, 200f, 1f, 20)), 0))
            survivors + overlap + deleted
        }
        erased = strokes.last()
        data.strokes.addAll(strokes)
        initialRevision = data.contentRevision
        val background = PageBackgroundRenderer(this)
        val rasterizer = AndroidHistoryRasterizer()
        renderer = BaseHighInkHistoryRenderer(8_000_000, 8_000_000,
            costProbe = if (instrumented) probe else null,
            rasterizer = HistoryRasterizer { request, canceled ->
                if (blocked && request.key is HistoryHighKey && request.page.identity.content.contentRevision > initialRevision) {
                    highBlocked.countDown()
                    if (!releaseHigh.await(90, TimeUnit.SECONDS)) { gateTimedOut = true; error("bounded gate timed out") }
                }
                rasterizer.rasterize(request, canceled).also { result ->
                    if (request.key is HistoryBaseKey && request.page.identity.content.contentRevision > initialRevision &&
                        result is HistoryRasterResult.Success) currentBaseReady.countDown()
                }
            })
        val adapter = object : InkHistoryRenderer by renderer {
            override fun prepare(state: InkHistoryRenderState) = renderer.prepare(state)
            override fun render(canvas: Canvas, state: InkHistoryRenderState, strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?) {
                val start = System.nanoTime()
                renderer.render(canvas, state, strokeDrawer)
                initialRendered = true
                val end = System.nanoTime()
                val latch = sampleReady
                if (latch != null && initialReady) {
                    check(canvas.isHardwareAccelerated) { "Production View must use hardware Canvas" }
                    check(state.contentRevision == data.contentRevision)
                    check(draws.size < 256)
                    draws += DrawEvent(requestedId, requestedVsync, requestedTimelineId, start, end, state.contentRevision,
                        if (instrumented) probe.latest() else null)
                    sampleReady = null
                    latch.countDown()
                }
            }
        }
        history = HistoryCanvasView(this, historyRenderer = adapter, pageBackgroundRenderer = background)
        history.applyRenderInputs(HistoryCanvasRenderInputs(data, "isolated-phase2-hardware", false,
            canvasConfig = CanvasConfig(), canvasDimensions = Size(600, 240),
            viewportTransform = CanvasViewportTransform(1f, 0f, 0f), renderScaleBucket = 1f,
            minimumReachableViewportScale = 1f, renderPageBackgrounds = false,
            viewportRect = RectF(0f, 0f, 600f, 240f), pageLayout = null, pageGapPx = 0f,
            noteId = -113, pageContents = emptyList(), noteContentFileStore = null, sceneGeneration = 1))
        val root = FrameLayout(this)
        root.addView(history, FrameLayout.LayoutParams(600, 240, Gravity.CENTER))
        setContentView(root)
        // Do not enqueue metrics behind long UI draws: the observer's reusable native buffer
        // can otherwise produce repeated/latest records instead of the original event.
        metricsThread.start()
    }

    /** Called on UI, mutation performed at the requested vsync before this frame's traversal. */
    internal fun requestDraw(erase: Boolean): CountDownLatch {
        check(sampleReady == null)
        if (erase) {
            check(frameCaptureStartedNanos == 0L)
            // Observe edits, not unrelated Activity/fixture construction. A new native observer
            // cannot carry setup's dropped-report counter into the edit measurement window.
            frameCaptureStartedNanos = System.nanoTime()
            window.addOnFrameMetricsAvailableListener(listener, Handler(metricsThread.looper))
            frameListenerRegistered = true
        }
        val latch = CountDownLatch(1)
        fun request(vsync: Long, timelineId: Long) {
            requestedVsync = vsync; requestedId = ++requestSequence
            requestedTimelineId = timelineId
            sampleReady = latch
            initialReady = true
            if (erase) {
                probe.clear()
                runtimeBefore = android.os.Debug.getRuntimeStats()
                editStartedNanos = System.nanoTime()
                val lock = data.lock.writeLock(); lock.lock()
                try { data.strokes.remove(erased) } finally { lock.unlock() }
                history.removeStrokes(listOf(erased))
            }
            history.invalidate()
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            Choreographer.getInstance().postVsyncCallback { frame ->
                request(frame.frameTimeNanos, frame.preferredFrameTimeline.vsyncId)
            }
        } else Choreographer.getInstance().postFrameCallback { request(it, -1L) }
        return latch
    }

    internal fun records(): List<DrawEvent> = draws.toList()
    internal fun frameRecords(): List<FrameEvent> = synchronized(frames) { frames.toList() }
    internal fun releaseGate() { releaseHigh.countDown() }
    internal fun stopFrameCapture() {
        check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
        if (frameCaptureStartedNanos != 0L && frameCaptureStoppedNanos == 0L) {
            frameCaptureStoppedNanos = System.nanoTime()
            removeFrameListener()
            metricsThread.quitSafely()
        }
    }
    private fun removeFrameListener() {
        if (frameListenerRegistered) {
            window.removeOnFrameMetricsAvailableListener(listener)
            frameListenerRegistered = false
        }
    }
    internal fun awaitMetricsClosed() {
        metricsThread.join(2_000L)
        check(!metricsThread.isAlive) { "Frame metrics thread did not drain after activity close" }
    }

    internal fun report(): JSONObject = JSONObject().apply {
        put("schemaVersion", 1); put("fixtureVersion", "dense-large-dirty-v1")
        put("trajectoryVersion", "independent-edit-episode-v2")
        put("measurementVersion", "paired-sdk-edit-window-actual-vsync-v9")
        put("frameCaptureScope", "before-first-request-through-third-request-callback-delivery")
        put("frameCaptureStartedNanos", frameCaptureStartedNanos)
        put("frameCaptureStoppedNanos", frameCaptureStoppedNanos)
        put("scope", "hardware-history-view-no-pdf-no-touch-not-joint-acceptance")
        put("density", count); put("blocked", blocked); put("instrumented", instrumented)
        put("episodeId", episodeId); put("pairId", pairId)
        put("noteId", -113); put("branchId", "isolated-phase2-hardware")
        put("sourceInstanceId", System.identityHashCode(data))
        put("viewport", org.json.JSONArray(listOf(0, 0, 600, 240))); put("liveScale", 1)
        put("initialState", "new-activity-warm-raster-shared-immutable-sdk-fixture")
        put("metricsThreadPriority", android.os.Process.THREAD_PRIORITY_DISPLAY)
        put("setupStableThermalMillis", 2000)
        put("editStartedNanos", editStartedNanos)
        put("runtimeBefore", JSONObject(runtimeBefore.orEmpty()))
        put("runtimeAfter", JSONObject(android.os.Debug.getRuntimeStats()))
        put("nativeHeapAllocatedBytes", android.os.Debug.getNativeHeapAllocatedSize())
        put("javaHeapUsedBytes", Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory())
        put("refreshRateHz", refreshRateHz ?: JSONObject.NULL)
        put("deviceModel", android.os.Build.MODEL); put("systemFingerprint", android.os.Build.FINGERPRINT)
        put("variant", "debug"); put("orientation", resources.configuration.orientation)
        put("thermalStatus", if (android.os.Build.VERSION.SDK_INT >= 29)
            getSystemService(android.os.PowerManager::class.java).currentThermalStatus else JSONObject.NULL)
        put("probeOverflow", probe.overflowCount); put("frameOverflow", frameOverflow)
        put("gateTimedOut", gateTimedOut)
        put("draws", org.json.JSONArray(draws.map { d -> JSONObject().apply {
            put("request", d.request); put("callbackFrameTimeNanos", d.vsync); put("startNanos", d.start); put("endNanos", d.end)
            put("preferredTimelineId", d.timelineId)
            put("contentRevision", d.revision); put("firstEdit", d.request == 1L)
            put("drawRole", when {
                d.request == 1L -> "first-edit"
                blocked -> "blocked-repeat"
                d.request == 2L -> "early-repeat"
                else -> "settled-high"
            })
            val s = d.sample
            put("hardware", true)
            if (s != null) {
                put("token", s.token); put("prepareNanos", s.prepareNanos); put("renderNanos", s.renderNanos)
                put("vectorNanos", s.vectorNanos); put("sampledSdkNanos", s.sampledSdkNanos)
                put("sdkTimedStrokeCount", s.sdkTimedStrokeCount); put("confirmationNanos", s.confirmationNanos)
                put("diagnosticsNanos", s.diagnosticsNanos); put("candidateCount", s.candidateCount)
                put("drawnStrokeCount", s.drawnStrokeCount); put("confirmationCandidateCount", s.confirmationCandidateCount)
                put("matrixBuildCount", s.matrixBuildCount); put("dirtyRegionCount", s.dirtyRegionCount)
                put("remainingRepairArea", s.remainingRepairArea); put("planRebuildCount", s.planRebuildCount)
                put("candidatePlanNanos", s.candidatePlanNanos); put("clipNanos", s.clipNanos); put("matrixNanos", s.matrixNanos)
                put("sampledIterationNanos", s.sampledIterationNanos); put("sampledCandidateCount", s.sampledCandidateCount)
                put("sdkFailedStrokeCount", s.sdkFailedStrokeCount); put("prepareCallCount", s.prepareCallCount)
                put("prepareFirstSequence", s.prepareFirstSequence); put("prepareLastSequence", s.prepareLastSequence)
                put("prepareFirstRevision", s.prepareFirstRevision); put("prepareLastRevision", s.prepareLastRevision)
                put("prepareRevisionChangeCount", s.prepareRevisionChangeCount)
                put("confirmationPlanDrawMissCount", s.confirmationPlanDrawMissCount)
            }
        } }))
        put("frames", org.json.JSONArray(frameRecords().map { f -> JSONObject().apply {
            put("vsyncNanos", f.vsync); put("totalNanos", f.total); put("drawNanos", f.draw)
            put("timelineId", f.timelineId); put("actualVsyncNanos", f.actualVsync)
            put("syncNanos", f.sync); put("commandNanos", f.command); put("gpuNanos", f.gpu); put("dropped", f.dropped)
        } }))
    }

    override fun onDestroy() {
        releaseGate()
        stopFrameCapture()
        removeFrameListener()
        metricsThread.quitSafely()
        if (::renderer.isInitialized) renderer.close()
        super.onDestroy()
    }
}
