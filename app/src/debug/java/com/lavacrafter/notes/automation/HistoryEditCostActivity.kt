package com.lavacrafter.notes.automation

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
    private val metricsThread = HandlerThread("history-frame-metrics")
    private var requestedId = 0L
    private var sampleReady: CountDownLatch? = null
    internal var gateTimedOut = false; private set
    private val draws = ArrayList<DrawEvent>(256)
    private val frames = ArrayList<FrameEvent>(512)
    internal var frameOverflow = 0; private set
    internal val count get() = intent.getIntExtra("count", 1000)
    internal val blocked get() = intent.getBooleanExtra("blocked", true)
    internal val instrumented get() = intent.getBooleanExtra("instrumented", true)
    internal val refreshRateHz get() = history.display?.refreshRate?.toDouble()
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
        val manager = StrokeManager()
        val brush = Brush(ToolType.PEN, Color.argb(128, 0, 80, 220), .7f)
        val survivors = (0 until count).map { id ->
            val x = 30f + (id % 270) * 2f; val y = 35f + (id / 270) * 7f
            checkNotNull(manager.buildStrokeFromPoints(id, brush,
                listOf(StrokePoint(x, y, 1f, 0), StrokePoint(x + .8f, y + 4f, 1f, 8)), 0))
        }
        val overlap = checkNotNull(manager.buildStrokeFromPoints(count, brush.copy(color = Color.argb(128, 220, 0, 80)),
            listOf(StrokePoint(300f, 60f, 1f, 0), StrokePoint(540f, 160f, 1f, 20)), 0))
        erased = checkNotNull(manager.buildStrokeFromPoints(count + 1, brush.copy(color = Color.RED, size = 1f),
            listOf(StrokePoint(20f, 20f, 1f, 0), StrokePoint(580f, 200f, 1f, 20)), 0))
        data.strokes.addAll(survivors + overlap + erased)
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
        window.addOnFrameMetricsAvailableListener(listener, Handler(metricsThread.looper))
    }

    /** Called on UI, mutation performed at the requested vsync before this frame's traversal. */
    internal fun requestDraw(erase: Boolean): CountDownLatch {
        check(sampleReady == null)
        val latch = CountDownLatch(1)
        fun request(vsync: Long, timelineId: Long) {
            requestedVsync = vsync; requestedId = ++requestSequence
            requestedTimelineId = timelineId
            sampleReady = latch
            initialReady = true
            if (erase) {
                probe.clear()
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

    internal fun report(): JSONObject = JSONObject().apply {
        put("schemaVersion", 1); put("fixtureVersion", "dense-large-dirty-v1")
        put("trajectoryVersion", "isolated-history-view-vsync-v1")
        put("measurementVersion", "sampled-sdk-timeline-exact-repeat-v3")
        put("scope", "hardware-history-view-no-pdf-no-touch-not-joint-acceptance")
        put("density", count); put("blocked", blocked); put("instrumented", instrumented)
        put("refreshRateHz", refreshRateHz ?: JSONObject.NULL)
        put("deviceModel", android.os.Build.MODEL); put("systemFingerprint", android.os.Build.FINGERPRINT)
        put("variant", "debug"); put("orientation", resources.configuration.orientation)
        put("thermalStatus", if (android.os.Build.VERSION.SDK_INT >= 29)
            getSystemService(android.os.PowerManager::class.java).currentThermalStatus else JSONObject.NULL)
        put("probeOverflow", probe.overflowCount); put("frameOverflow", frameOverflow)
        put("gateTimedOut", gateTimedOut)
        put("draws", org.json.JSONArray(draws.map { d -> JSONObject().apply {
            put("request", d.request); put("vsyncNanos", d.vsync); put("startNanos", d.start); put("endNanos", d.end)
            put("timelineId", d.timelineId)
            put("contentRevision", d.revision); put("firstEdit", d.request == 1L)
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
        window.removeOnFrameMetricsAvailableListener(listener)
        metricsThread.quitSafely()
        if (::renderer.isInitialized) renderer.close()
        super.onDestroy()
    }
}
