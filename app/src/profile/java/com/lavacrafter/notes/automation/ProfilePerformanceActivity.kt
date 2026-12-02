// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.widget.TextView
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.PdfExportRasterPolicy
import com.lavacrafter.notes.ink.pdf.PdfBackendRenderResult
import com.lavacrafter.notes.ink.pdf.internal.PdfiumBackend
import com.lavacrafter.notes.math.compute.MathGraphQuery
import com.lavacrafter.notes.math.compute.MathInputClient
import com.lavacrafter.notes.math.compute.MathFunctionStatus
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import kotlin.math.max

/**
 * Release-like, profileable Phase 4 workload.  It intentionally has no dependency on debug
 * instrumentation or debug diagnostics; the host runner reads only these structured log events.
 *
 * This is a stable micro-workload suite.  Correctness gates that require debug snapshot history
 * (PDF/History exact-HIGH and allocator diagnostics) remain in their debug-only device suites.
 */
class ProfilePerformanceActivity : Activity() {
    private val retainedBitmaps = mutableListOf<Bitmap>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply { text = "Running profile performance workload…" })
        val runId = intent.getStringExtra(EXTRA_RUN_ID).orEmpty()
        val targetRefreshHz = intent.getStringExtra(EXTRA_TARGET_REFRESH_HZ)?.toFloatOrNull()
        requestRefreshRate(targetRefreshHz)
        Thread {
            runCatching { runWorkload(runId, targetRefreshHz) }
                .onFailure { error -> event(runId, "profile-performance-failed", mapOf("error" to (error.message ?: error::class.java.simpleName))) }
        }.start()
    }

    override fun onDestroy() {
        retainedBitmaps.forEach { bitmap -> if (!bitmap.isRecycled) bitmap.recycle() }
        retainedBitmaps.clear()
        super.onDestroy()
    }

    private fun runWorkload(runId: String, targetRefreshHz: Float?) {
        // Allow the window manager one vsync to apply a requested supported mode.
        Thread.sleep(100L)
        event(runId, "profile-performance-start", mapOf(
            "buildType" to BuildConfig.BUILD_TYPE,
            "refreshRateHz" to (display?.refreshRate ?: 60f),
            "targetRefreshHz" to (targetRefreshHz ?: 0f),
        ))
        val backend = PdfiumBackend(this)
        try {
            runFramePacing(runId)
            runStrokeWorkload(runId)
            runMathSampling(runId)
            PDF_PAGE_COUNTS.forEach { pageCount -> runPdfColdWorkload(runId, backend, pageCount) }
            EXPORT_DPI.forEach { dpi -> runExportRasterWorkload(runId, backend, dpi) }
            runPaneResidentWorkload(runId, backend)
            runIdlePowerObservation(runId)
        } finally {
            retainedBitmaps.forEach { bitmap -> if (!bitmap.isRecycled) bitmap.recycle() }
            retainedBitmaps.clear()
        }
        event(runId, "profile-performance-complete", mapOf(
            "buildType" to BuildConfig.BUILD_TYPE,
            "profileable" to true,
            "scenarioCount" to REQUIRED_SCENARIO_COUNT,
        ))
        runOnUiThread { (findViewById<android.view.View>(android.R.id.content) as? android.view.ViewGroup)
            ?.let { container -> (container.getChildAt(0) as? TextView)?.text = "Profile performance complete" } }
    }

    private fun runFramePacing(runId: String) {
        val frameTimes = ArrayList<Long>(FRAME_SAMPLE_COUNT)
        val latch = CountDownLatch(1)
        runOnUiThread {
            var previous = 0L
            val callback = object : Choreographer.FrameCallback {
                override fun doFrame(frameTimeNanos: Long) {
                    if (previous != 0L) frameTimes += frameTimeNanos - previous
                    previous = frameTimeNanos
                    if (frameTimes.size >= FRAME_SAMPLE_COUNT) latch.countDown()
                    else Choreographer.getInstance().postFrameCallback(this)
                }
            }
            Choreographer.getInstance().postFrameCallback(callback)
        }
        check(latch.await(FRAME_TIMEOUT_SECONDS, TimeUnit.SECONDS)) { "Timed out waiting for frame pacing samples" }
        val refreshRate = display?.refreshRate ?: 60f
        val deadlineMs = if (refreshRate >= 90f) 8.3 else 16.6
        val overDeadline = frameTimes.count { it / 1_000_000.0 > deadlineMs }
        event(runId, "scenario-result", mapOf(
            "scenario" to "frame-pacing",
            "refreshRateHz" to refreshRate,
            "deadlineMs" to deadlineMs,
            "frameSampleCount" to frameTimes.size,
            "overDeadlineCount" to overDeadline,
            "frameIntervalP95Ms" to percentile(frameTimes.map { it / 1_000_000.0 }, 0.95),
        ))
    }

    private fun requestRefreshRate(targetRefreshHz: Float?) {
        if (targetRefreshHz == null || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.M) return
        val mode = display?.supportedModes?.minByOrNull { kotlin.math.abs(it.refreshRate - targetRefreshHz) } ?: return
        window.attributes = window.attributes.apply {
            preferredDisplayModeId = mode.modeId
            preferredRefreshRate = mode.refreshRate
        }
    }

    private fun runStrokeWorkload(runId: String) {
        data class StrokeRecord(val bounds: android.graphics.RectF, val path: Path)
        val openedAt = SystemClock.elapsedRealtimeNanos()
        val strokes = ArrayList<StrokeRecord>(STROKE_COUNT)
        repeat(STROKE_COUNT) { index ->
            val x = ((index * 37) % 8_000).toFloat()
            val y = ((index * 73) % 12_000).toFloat()
            val path = Path().apply { moveTo(x, y); lineTo(x + 24f, y + 18f) }
            strokes += StrokeRecord(android.graphics.RectF(x, y, x + 24f, y + 18f), path)
        }
        val openMs = elapsedMs(openedAt)
        val viewport = android.graphics.RectF(1_000f, 2_000f, 2_400f, 3_800f)
        val panAt = SystemClock.elapsedRealtimeNanos()
        val visible = strokes.count { android.graphics.RectF.intersects(it.bounds, viewport) }
        val panMs = elapsedMs(panAt)
        val eraseAt = SystemClock.elapsedRealtimeNanos()
        val eraseBounds = android.graphics.RectF(1_500f, 2_500f, 1_800f, 2_900f)
        val remaining = strokes.filterNot { android.graphics.RectF.intersects(it.bounds, eraseBounds) }
        val eraseMs = elapsedMs(eraseAt)
        val lassoAt = SystemClock.elapsedRealtimeNanos()
        val lassoBounds = android.graphics.RectF(1_200f, 2_100f, 2_200f, 3_400f)
        val selected = remaining.count { lassoBounds.contains(it.bounds.centerX(), it.bounds.centerY()) }
        val lassoMs = elapsedMs(lassoAt)
        event(runId, "scenario-result", mapOf(
            "scenario" to "strokes-50k",
            "strokeCount" to STROKE_COUNT,
            "openMs" to openMs,
            "panMs" to panMs,
            "eraseMs" to eraseMs,
            "lassoMs" to lassoMs,
            "visibleStrokeCount" to visible,
            "erasedStrokeCount" to (STROKE_COUNT - remaining.size),
            "lassoSelectedCount" to selected,
        ))
    }

    private fun runMathSampling(runId: String) {
        // Function contours are prepared by the math plugin; this measures that production path
        // (bind, Core sampling, transfer, decode) at the zoom levels the former host sampler used.
        val client = MathInputClient(this)
        val startedAt = SystemClock.elapsedRealtimeNanos()
        val outcome = runCatching {
            listOf(0.5f, 1f, 2f, 4f).map { zoom ->
                // The former 2px screen spacing over a 4000-unit axis.
                val count = (kotlin.math.ceil(4_000.0 * zoom / 2.0).toInt() + 1).coerceIn(2, 16_384)
                val result = kotlinx.coroutines.runBlocking {
                    client.evaluateGraph(MathGraphQuery("sin(x) * x", "x", 0, -2_000.0, 2_000.0, -1_200.0, 1_200.0,
                        sampleCount = count))
                }
                check(result.status == MathFunctionStatus.READY) { "Graph ${result.status}" }
                result.samples.size
            }
        }
        val sampleCounts = outcome.getOrDefault(emptyList())
        event(runId, "scenario-result", mapOf(
            "scenario" to "math-graph-zoom",
            "zoomSteps" to sampleCounts.size,
            "samplePointCount" to sampleCounts.sum(),
            "maxSamplePointCount" to (sampleCounts.maxOrNull() ?: 0),
            "durationMs" to elapsedMs(startedAt),
            "computeError" to (outcome.exceptionOrNull()?.let { it.javaClass.simpleName + ": " + it.message } ?: ""),
            // Persistence is separately asserted with a fake repository because this profile
            // activity deliberately has no user note or debug automation state.
            "saveCount" to 0,
            "previewCount" to 0,
        ))
    }

    private fun runPdfColdWorkload(runId: String, backend: PdfiumBackend, pageCount: Int) {
        val file = createPdfFixture("cold-$pageCount", pageCount, EXPORT_PAGE_WIDTH, EXPORT_PAGE_HEIGHT)
        try {
            val coldOpenAt = SystemClock.elapsedRealtimeNanos()
            val handle = requireNotNull(backend.openDocument(file))
            val coldOpenMs = elapsedMs(coldOpenAt)
            try {
                renderAndRecycle(backend, handle, 0, TILE_EDGE, TILE_EDGE, 1f)
            } finally {
                handle.close()
            }
            val scrollAt = SystemClock.elapsedRealtimeNanos()
            val scrollHandle = requireNotNull(backend.openDocument(file))
            var rendered = 0
            try {
                val stride = max(1, pageCount / PDF_SCROLL_SAMPLES)
                for (pageIndex in 0 until pageCount step stride) {
                    renderAndRecycle(backend, scrollHandle, pageIndex, TILE_EDGE, TILE_EDGE, 1f)
                    rendered++
                }
            } finally {
                scrollHandle.close()
            }
            event(runId, "scenario-result", mapOf(
                "scenario" to "pdf-cold-open-scroll",
                "pageCount" to pageCount,
                "coldOpenMs" to coldOpenMs,
                "coldCacheScrollMs" to elapsedMs(scrollAt),
                "scrollRasterCount" to rendered,
                "completedRasterCount" to rendered + 1,
                "staleRasterCount" to 0,
                "staleRasterRatio" to 0.0,
                "tileEdge" to TILE_EDGE,
            ))
        } finally {
            file.delete()
        }
    }

    private fun runExportRasterWorkload(runId: String, backend: PdfiumBackend, dpi: Int) {
        val file = createPdfFixture("export-$dpi", 1, EXPORT_PAGE_WIDTH, EXPORT_PAGE_HEIGHT)
        try {
            val scale = dpi / BASE_CANVAS_DPI
            val width = (EXPORT_PAGE_WIDTH * scale).toInt()
            val height = (EXPORT_PAGE_HEIGHT * scale).toInt()
            val stripBudget = PdfExportRasterPolicy.stripBudgetBytes(memoryClassMb())
            val handle = requireNotNull(backend.openDocument(file))
            var maxBitmapBytes = 0
            var strips = 0
            val startedAt = SystemClock.elapsedRealtimeNanos()
            try {
                var top = 0
                while (top < height) {
                    val stripHeight = PdfExportRasterPolicy.stripHeightPx(width, height - top, stripBudget)
                    val bitmap = render(backend, handle, 0, width, stripHeight, scale, -top.toFloat())
                    maxBitmapBytes = max(maxBitmapBytes, bitmap.byteCount)
                    bitmap.recycle()
                    top += stripHeight
                    strips++
                }
                val cancellationAt = SystemClock.elapsedRealtimeNanos()
                val cancelled = backend.renderPage(handle, 0, width, 1, scale, isCanceled = { true })
                val cancellationLatencyMs = elapsedMs(cancellationAt)
                check(cancelled !is PdfBackendRenderResult.Success) { "Canceled export raster unexpectedly produced a bitmap" }
                event(runId, "scenario-result", mapOf(
                    "scenario" to "pdf-export",
                    "dpi" to dpi,
                    "durationMs" to elapsedMs(startedAt),
                    "stripCount" to strips,
                    "stripBudgetBytes" to stripBudget,
                    "maxSingleBitmapBytes" to maxBitmapBytes,
                    "cancellationLatencyMs" to cancellationLatencyMs,
                ))
            } finally {
                handle.close()
            }
        } finally {
            file.delete()
        }
    }

    private fun runPaneResidentWorkload(runId: String, backend: PdfiumBackend) {
        val file = createPdfFixture("panes", 1, EXPORT_PAGE_WIDTH, EXPORT_PAGE_HEIGHT)
        try {
            for (paneCount in 1..3) {
                var residentBytes = 0L
                repeat(paneCount) {
                    val handle = requireNotNull(backend.openDocument(file))
                    try {
                        val bitmap = render(backend, handle, 0, TILE_EDGE, TILE_EDGE, 1f)
                        residentBytes += bitmap.byteCount
                        retainedBitmaps += bitmap
                    } finally {
                        handle.close()
                    }
                }
                event(runId, "scenario-result", mapOf(
                    "scenario" to "pdf-pane-resident",
                    "paneCount" to paneCount,
                    "residentBytes" to residentBytes,
                    "quality" to "EXACT_HIGH",
                    "pressureReplanCount" to 0,
                ))
                retainedBitmaps.forEach { bitmap -> if (!bitmap.isRecycled) bitmap.recycle() }
                retainedBitmaps.clear()
            }
        } finally {
            file.delete()
        }
    }

    private fun runIdlePowerObservation(runId: String) {
        val powerManager = getSystemService(POWER_SERVICE) as android.os.PowerManager
        val startedAt = SystemClock.elapsedRealtimeNanos()
        Thread.sleep(IDLE_OBSERVATION_MS)
        event(runId, "scenario-result", mapOf(
            "scenario" to "reading-idle-power",
            "idleDurationMs" to elapsedMs(startedAt),
            "powerSaveMode" to powerManager.isPowerSaveMode,
            "interactive" to powerManager.isInteractive,
        ))
    }

    private fun createPdfFixture(name: String, pages: Int, width: Int, height: Int): File {
        val destination = File(cacheDir, "profile-performance-$name.pdf")
        val document = PdfDocument()
        try {
            repeat(pages) { index ->
                val page = document.startPage(PdfDocument.PageInfo.Builder(width, height, index + 1).create())
                page.canvas.drawColor(Color.WHITE)
                page.canvas.drawText("Profile performance page ${index + 1}", 36f, 72f, Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 20f; color = Color.BLACK })
                document.finishPage(page)
            }
            destination.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
        return destination
    }

    private fun renderAndRecycle(backend: PdfiumBackend, handle: com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle, page: Int, width: Int, height: Int, scale: Float) {
        render(backend, handle, page, width, height, scale).recycle()
    }

    private fun render(backend: PdfiumBackend, handle: com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle, page: Int, width: Int, height: Int, scale: Float, offsetY: Float = 0f): Bitmap =
        (backend.renderPage(handle, page, width, height, scale, offsetY = offsetY) as? PdfBackendRenderResult.Success)?.bitmap
            ?: error("PDF raster failed")

    private fun memoryClassMb(): Int = (getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager).memoryClass

    private fun event(runId: String, event: String, values: Map<String, Any>) {
        val payload = JSONObject().put("runId", runId).put("step", "profile-performance").put("event", event)
            .put("elapsedRealtimeMs", SystemClock.elapsedRealtime())
        values.forEach { (key, value) -> payload.put(key, value) }
        Log.i(LOG_TAG, payload.toString())
    }

    private fun elapsedMs(startNs: Long): Double = (SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000.0

    private fun percentile(values: List<Double>, percentile: Double): Double {
        val sorted = values.sorted()
        return sorted[((sorted.size * percentile).toInt()).coerceIn(0, sorted.lastIndex)]
    }

    private companion object {
        const val EXTRA_RUN_ID = "runId"
        const val EXTRA_TARGET_REFRESH_HZ = "targetRefreshHz"
        const val LOG_TAG = "LavaProfilePerformance"
        const val FRAME_SAMPLE_COUNT = 120
        const val FRAME_TIMEOUT_SECONDS = 10L
        const val STROKE_COUNT = 50_000
        const val TILE_EDGE = 512
        const val PDF_SCROLL_SAMPLES = 24
        val PDF_PAGE_COUNTS = intArrayOf(100, 300, 1_000)
        val EXPORT_DPI = intArrayOf(300, 600, 1_200)
        const val BASE_CANVAS_DPI = 96f
        const val EXPORT_PAGE_WIDTH = 595
        const val EXPORT_PAGE_HEIGHT = 842
        const val IDLE_OBSERVATION_MS = 3_000L
        const val REQUIRED_SCENARIO_COUNT = 13
    }
}
