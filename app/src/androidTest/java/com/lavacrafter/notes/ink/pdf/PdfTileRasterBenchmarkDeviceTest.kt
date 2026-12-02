// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.pdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.automation.DebugTestDiagnostics
import com.lavacrafter.notes.automation.TestRun
import com.lavacrafter.notes.ink.pdf.internal.PdfiumBackend
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in native benchmark for the Phase 3 fixed HIGH edge and BASE policy decision. */
@LargeTest
@RunWith(AndroidJUnit4::class)
class PdfTileRasterBenchmarkDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtureFiles = mutableListOf<File>()

    @After
    fun tearDown() {
        fixtureFiles.forEach(File::delete)
        fixtureFiles.clear()
    }

    @Test
    fun candidateHighTileEdgesAcrossFixturesAndScales() {
        assumePerformanceEnabled()
        val fixtures = createFixtures()
        val backend = PdfiumBackend(context)
        fixtures.forEach { (kind, file) ->
            val handle = requireNotNull(backend.openDocument(file))
            try {
                CANDIDATE_TILE_EDGES.forEach { edge ->
                    CANDIDATE_SCALES.forEach { scale ->
                        val sample = benchmarkTiles(backend, handle, kind, edge, scale, coverageScope = "FULL_PAGE")
                        record("tile-sample", sample)
                    }
                }
                val viewport = deviceViewport()
                CANDIDATE_TILE_EDGES.forEach { edge ->
                    val sample = benchmarkTiles(
                        backend = backend,
                        handle = handle,
                        kind = kind,
                        tileEdge = edge,
                        scale = HIGH_ZOOM_SCALE,
                        coverageScope = "VIEWPORT",
                        viewport = viewport,
                    )
                    record("tile-sample", sample)
                }
            } finally {
                handle.close()
            }
        }
    }

    @Test
    fun baseResolutionCandidatesHaveVisibleMarkersAndTextVariance() {
        assumePerformanceEnabled()
        val file = createFixtures()[FixtureKind.TEXT_VECTOR] ?: error("text fixture missing")
        val backend = PdfiumBackend(context)
        val handle = requireNotNull(backend.openDocument(file))
        val readable = mutableListOf<Float>()
        try {
            BASE_SCALES.forEach { scale ->
                val sample = benchmarkBase(backend, handle, scale)
                if (sample["readabilityPass"] == true) readable += scale
                record("base-sample", sample)
            }
        } finally {
            handle.close()
        }
        assertTrue("at least one BASE candidate must pass automatic readability probes", readable.isNotEmpty())
    }

    private fun assumePerformanceEnabled() {
        assumeTrue(
            "PDF performance benchmark is opt-in",
            InstrumentationRegistry.getArguments().getString("pdfPerformance") == "true",
        )
    }

    private fun benchmarkTiles(
        backend: PdfiumBackend,
        handle: com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle,
        kind: FixtureKind,
        tileEdge: Int,
        scale: Float,
        coverageScope: String,
        viewport: Viewport? = null,
    ): Map<String, Any> {
        val tiles = if (viewport == null) tilesFor(scale, tileEdge) else tilesForViewport(scale, tileEdge, viewport)
        val durations = ArrayList<Float>(tiles.size)
        var completed = 0
        var failed = 0
        var oomCount = 0
        var totalBitmapBytes = 0L
        var maxSingleBitmapBytes = 0L
        val wallStart = SystemClock.elapsedRealtimeNanos()
        tiles.forEach { tile ->
            val tileStart = SystemClock.elapsedRealtimeNanos()
            when (
                val result = backend.renderPage(
                    handle = handle,
                    pageIndex = 0,
                    widthPx = tile.widthPx,
                    heightPx = tile.heightPx,
                    renderScale = scale,
                    offsetX = -tile.leftPx.toFloat(),
                    offsetY = -tile.topPx.toFloat(),
                )
            ) {
                is PdfBackendRenderResult.Success -> {
                    val bytes = result.bitmap.byteCount.toLong()
                    totalBitmapBytes += bytes
                    maxSingleBitmapBytes = max(maxSingleBitmapBytes, bytes)
                    completed++
                    result.bitmap.recycle()
                }
                PdfBackendRenderResult.OutOfMemory -> {
                    failed++
                    oomCount++
                }
                PdfBackendRenderResult.InvalidSource,
                PdfBackendRenderResult.InvalidPage,
                PdfBackendRenderResult.StaleOrCanceled,
                is PdfBackendRenderResult.RenderError,
                -> failed++
            }
            durations += (SystemClock.elapsedRealtimeNanos() - tileStart) / 1_000_000f
        }
        val viewportValues = viewport?.let {
            mapOf<String, Any>(
                "viewportWidthPx" to it.widthPx,
                "viewportHeightPx" to it.heightPx,
                "viewportLeftPx" to it.leftPx,
                "viewportTopPx" to it.topPx,
                "pageScaledWidthPx" to it.pageWidthPx,
                "pageScaledHeightPx" to it.pageHeightPx,
            )
        }.orEmpty()
        return mapOf(
            "fixture" to kind.logName,
            "fixtureKind" to kind.logName,
            "coverageScope" to coverageScope,
            "tileEdge" to tileEdge,
            "scale" to scale,
            "visibleTileCount" to tiles.size,
            "tileCount" to tiles.size,
            "totalRasterWallMs" to elapsedMs(wallStart),
            "sumRasterMs" to durations.sum(),
            "perTileP50" to percentile(durations, 0.50f),
            "perTileP95" to percentile(durations, 0.95f),
            "maxTileMs" to (durations.maxOrNull() ?: 0f),
            "rasterP50Ms" to percentile(durations, 0.50f),
            "rasterP95Ms" to percentile(durations, 0.95f),
            "rasterMaxMs" to (durations.maxOrNull() ?: 0f),
            "totalBitmapBytes" to totalBitmapBytes,
            "maxSingleBitmapBytes" to maxSingleBitmapBytes,
            "rasterRequestCount" to tiles.size,
            "rasterCompletedCount" to completed,
            "rasterCanceledBeforeStartCount" to 0,
            "rasterFailedCount" to failed,
            "nativeRenderFailureCount" to failed,
            "nativeFailureCount" to failed,
            "oomCount" to oomCount,
        ) + viewportValues
    }

    private fun benchmarkBase(
        backend: PdfiumBackend,
        handle: com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle,
        scale: Float,
    ): Map<String, Any> {
        val width = (PAGE_WIDTH * scale).roundToInt().coerceAtLeast(1)
        val height = (PAGE_HEIGHT * scale).roundToInt().coerceAtLeast(1)
        val rasterStart = SystemClock.elapsedRealtimeNanos()
        val result = backend.renderPage(handle, 0, width, height, renderScale = scale)
        assertTrue("BASE render failed at scale=$scale", result is PdfBackendRenderResult.Success)
        val bitmap = (result as PdfBackendRenderResult.Success).bitmap
        val firstContentLatencyMs = elapsedMs(rasterStart)
        val markerVisible = hasBlueMarker(bitmap, scale)
        val edgeContrast = markerEdgeContrast(bitmap, scale)
        val textPixelVariance = pixelVariance(bitmap)
        val drawStart = SystemClock.elapsedRealtimeNanos()
        val drawTarget = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        Canvas(drawTarget).drawBitmap(bitmap, 0f, 0f, null)
        val drawCostMs = elapsedMs(drawStart)
        drawTarget.recycle()
        bitmap.recycle()
        return mapOf(
            "fixture" to FixtureKind.TEXT_VECTOR.logName,
            "scale" to scale,
            "firstContentLatencyMs" to firstContentLatencyMs,
            "bitmapBytes" to (width.toLong() * height.toLong() * 4L),
            "drawCostMs" to drawCostMs,
            "markerVisible" to markerVisible,
            "edgeContrast" to edgeContrast,
            "textPixelVariance" to textPixelVariance,
            "slowScrollReadability" to (markerVisible && edgeContrast >= MIN_EDGE_CONTRAST && textPixelVariance >= MIN_TEXT_VARIANCE),
            "readabilityPass" to (markerVisible && edgeContrast >= MIN_EDGE_CONTRAST && textPixelVariance >= MIN_TEXT_VARIANCE),
        )
    }

    private fun createFixtures(): Map<FixtureKind, File> {
        val files = linkedMapOf<FixtureKind, File>()
        FixtureKind.values().forEach { kind ->
            val file = File(context.cacheDir, "pdf-benchmark-${kind.logName.lowercase()}.pdf")
            createPdf(file, kind)
            fixtureFiles += file
            files[kind] = file
        }
        return files
    }

    private fun createPdf(destination: File, kind: FixtureKind) {
        val document = PdfDocument()
        try {
            val page = document.startPage(PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, 1).create())
            page.canvas.drawColor(Color.WHITE)
            if (kind != FixtureKind.SCAN_LIKE) drawTextAndVectors(page.canvas)
            if (kind != FixtureKind.TEXT_VECTOR) {
                val scan = scanBitmap()
                page.canvas.drawBitmap(scan, 0f, 0f, null)
                scan.recycle()
                if (kind == FixtureKind.MIXED) drawTextAndVectors(page.canvas)
            }
            document.finishPage(page)
            destination.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
    }

    private fun drawTextAndVectors(canvas: Canvas) {
        canvas.drawRect(100f, 100f, 140f, 140f, Paint().apply { color = Color.BLUE })
        canvas.drawRect(400f, 500f, 440f, 540f, Paint().apply { color = Color.RED })
        canvas.drawText(
            "Text/vector benchmark fixture",
            96f,
            220f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 24f },
        )
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(30, 110, 70)
            strokeWidth = 6f
        }
        repeat(12) { index ->
            val y = 270f + index * 34f
            canvas.drawLine(96f, y, PAGE_WIDTH - 96f - index * 8f, y, linePaint)
        }
    }

    private fun scanBitmap(): Bitmap = Bitmap.createBitmap(PAGE_WIDTH, PAGE_HEIGHT, Bitmap.Config.ARGB_8888).also { bitmap ->
        Canvas(bitmap).apply {
            drawColor(Color.rgb(242, 242, 242))
            val paint = Paint()
            for (y in 0 until PAGE_HEIGHT step 12) {
                paint.color = Color.rgb(180 + (y / 12 % 30), 180, 180 + (y / 18 % 35))
                drawRect(0f, y.toFloat(), PAGE_WIDTH.toFloat(), (y + 6).toFloat(), paint)
            }
            paint.color = Color.rgb(80, 80, 80)
            paint.strokeWidth = 2f
            for (x in 0 until PAGE_WIDTH step 16) drawLine(x.toFloat(), 0f, x.toFloat(), PAGE_HEIGHT.toFloat(), paint)
        }
    }

    private fun hasBlueMarker(bitmap: Bitmap, scale: Float): Boolean {
        val centerX = (120f * scale).roundToInt().coerceIn(0, bitmap.width - 1)
        val centerY = (120f * scale).roundToInt().coerceIn(0, bitmap.height - 1)
        for (x in (centerX - 8)..(centerX + 8)) {
            for (y in (centerY - 8)..(centerY + 8)) {
                val color = bitmap.getPixel(x.coerceIn(0, bitmap.width - 1), y.coerceIn(0, bitmap.height - 1))
                if (Color.blue(color) > 180 && Color.red(color) < 100) return true
            }
        }
        return false
    }

    private fun markerEdgeContrast(bitmap: Bitmap, scale: Float): Float {
        val markerX = (120f * scale).roundToInt().coerceIn(0, bitmap.width - 1)
        val markerY = (120f * scale).roundToInt().coerceIn(0, bitmap.height - 1)
        val outsideX = (80f * scale).roundToInt().coerceIn(0, bitmap.width - 1)
        val outsideY = (120f * scale).roundToInt().coerceIn(0, bitmap.height - 1)
        return abs(luma(bitmap.getPixel(markerX, markerY)) - luma(bitmap.getPixel(outsideX, outsideY)))
    }

    private fun pixelVariance(bitmap: Bitmap): Float {
        val values = ArrayList<Float>()
        val stepX = max(1, bitmap.width / 64)
        val stepY = max(1, bitmap.height / 64)
        for (x in 0 until bitmap.width step stepX) {
            for (y in 0 until bitmap.height step stepY) values += luma(bitmap.getPixel(x, y))
        }
        if (values.isEmpty()) return 0f
        val mean = values.average().toFloat()
        return values.sumOf { value -> ((value - mean) * (value - mean)).toDouble() }.toFloat() / values.size
    }

    private fun luma(color: Int): Float =
        Color.red(color) * 0.299f + Color.green(color) * 0.587f + Color.blue(color) * 0.114f

    private fun tilesFor(scale: Float, edge: Int): List<Tile> {
        val width = (PAGE_WIDTH * scale).roundToInt()
        val height = (PAGE_HEIGHT * scale).roundToInt()
        return buildList {
            for (top in 0 until height step edge) {
                for (left in 0 until width step edge) {
                    add(Tile(left, top, minOf(edge, width - left), minOf(edge, height - top)))
                }
            }
        }
    }

    private fun tilesForViewport(scale: Float, edge: Int, viewport: Viewport): List<Tile> {
        val right = viewport.leftPx + viewport.widthPx
        val bottom = viewport.topPx + viewport.heightPx
        return tilesFor(scale, edge).filter { tile ->
            tile.leftPx < right && tile.leftPx + tile.widthPx > viewport.leftPx &&
                tile.topPx < bottom && tile.topPx + tile.heightPx > viewport.topPx
        }
    }

    private fun deviceViewport(): Viewport {
        val metrics = context.resources.displayMetrics
        val pageWidthPx = (PAGE_WIDTH * HIGH_ZOOM_SCALE).roundToInt()
        val pageHeightPx = (PAGE_HEIGHT * HIGH_ZOOM_SCALE).roundToInt()
        val width = metrics.widthPixels.coerceAtMost(pageWidthPx).coerceAtLeast(1)
        val height = metrics.heightPixels.coerceAtMost(pageHeightPx).coerceAtLeast(1)
        return Viewport(
            widthPx = width,
            heightPx = height,
            leftPx = (pageWidthPx - width) / 2,
            topPx = (pageHeightPx - height) / 2,
            pageWidthPx = pageWidthPx,
            pageHeightPx = pageHeightPx,
        )
    }

    private fun elapsedMs(startNanos: Long): Float =
        (SystemClock.elapsedRealtimeNanos() - startNanos).coerceAtLeast(0L) / 1_000_000f

    private fun percentile(values: List<Float>, fraction: Float): Float {
        if (values.isEmpty()) return 0f
        val sorted = values.sorted()
        val index = ((sorted.size * fraction).roundToInt() - 1).coerceIn(0, sorted.lastIndex)
        return sorted[index]
    }

    private fun record(event: String, values: Map<String, Any>) {
        DebugTestDiagnostics.recordPdfPerformance(
            context = context,
            runId = TestRun.runId,
            testId = "PDF-TILE-RASTER-BENCHMARK-01",
            event = event,
            values = values,
        )
    }

    private enum class FixtureKind(val logName: String) {
        TEXT_VECTOR("TEXT_VECTOR"),
        SCAN_LIKE("SCAN_LIKE"),
        MIXED("MIXED"),
    }

    private data class Tile(val leftPx: Int, val topPx: Int, val widthPx: Int, val heightPx: Int)

    private data class Viewport(
        val widthPx: Int,
        val heightPx: Int,
        val leftPx: Int,
        val topPx: Int,
        val pageWidthPx: Int,
        val pageHeightPx: Int,
    )

    private companion object {
        const val PAGE_WIDTH = 612
        const val PAGE_HEIGHT = 792
        val CANDIDATE_TILE_EDGES = intArrayOf(384, 512, 768, 1024)
        val CANDIDATE_SCALES = floatArrayOf(1.0f, 2.0f, 4.0f, 6.75f)
        const val HIGH_ZOOM_SCALE = 6.75f
        val BASE_SCALES = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
        const val MIN_EDGE_CONTRAST = 10f
        const val MIN_TEXT_VARIANCE = 1f
    }
}
