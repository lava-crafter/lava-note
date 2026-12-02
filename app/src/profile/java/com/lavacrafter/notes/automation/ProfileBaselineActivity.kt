// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.widget.TextView
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.ink.pdf.PdfBackendRenderResult
import com.lavacrafter.notes.ink.pdf.internal.PdfiumBackend
import java.io.File
import org.json.JSONObject

/**
 * Profile-only fixed raster workload. It deliberately has no debug instrumentation dependency:
 * the shell starts this exported activity and the host runner reads its structured log events.
 */
class ProfileBaselineActivity : Activity() {
    private val retainedBitmaps = mutableListOf<Bitmap>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply { text = "Preparing profile baseline…" })
        val runId = intent.getStringExtra(EXTRA_RUN_ID).orEmpty()
        Thread {
            runCatching { runBaseline(runId) }
                .onFailure { error ->
                    event(
                        runId,
                        "profile-baseline-failed",
                        mapOf("error" to (error.message ?: error::class.java.simpleName)),
                    )
                }
        }.start()
    }

    override fun onDestroy() {
        retainedBitmaps.forEach(Bitmap::recycle)
        retainedBitmaps.clear()
        super.onDestroy()
    }

    private fun runBaseline(runId: String) {
        event(runId, "profile-baseline-start", mapOf(
            "buildType" to BuildConfig.BUILD_TYPE,
            "refreshRateHz" to (display?.refreshRate ?: 60f),
        ))
        val backend = PdfiumBackend(this)
        val fixtures = Fixture.values().map { fixture -> fixture to createFixture(fixture) }
        var completed = 0
        try {
            fixtures.forEach { (fixture, file) ->
                val handle = requireNotNull(backend.openDocument(file))
                try {
                    repeat(SAMPLES_PER_FIXTURE) { sampleIndex ->
                        val startNs = SystemClock.elapsedRealtimeNanos()
                        when (val result = backend.renderPage(
                            handle = handle,
                            pageIndex = 0,
                            widthPx = TILE_EDGE,
                            heightPx = TILE_EDGE,
                            renderScale = SCALE,
                            offsetX = -((sampleIndex % 3) * TILE_EDGE).toFloat(),
                            offsetY = -((sampleIndex / 3) * TILE_EDGE).toFloat(),
                        )) {
                            is PdfBackendRenderResult.Success -> {
                                // Keep a bounded representative working set resident until the
                                // host has sampled PSS/native heap and CPU for this process.
                                retainedBitmaps += result.bitmap
                                completed++
                                event(
                                    runId,
                                    "profile-baseline-sample",
                                    mapOf(
                                        "fixture" to fixture.name,
                                        "sampleIndex" to sampleIndex,
                                        "tileEdge" to TILE_EDGE,
                                        "scale" to SCALE,
                                        "durationMs" to elapsedMs(startNs),
                                        "bitmapBytes" to result.bitmap.byteCount,
                                    ),
                                )
                            }
                            else -> error("PDF raster failed for ${fixture.name}: $result")
                        }
                    }
                } finally {
                    handle.close()
                }
            }
        } finally {
            fixtures.forEach { it.second.delete() }
        }
        check(completed == Fixture.values().size * SAMPLES_PER_FIXTURE)
        event(
            runId,
            "profile-baseline-complete",
            mapOf(
                "buildType" to BuildConfig.BUILD_TYPE,
                "profileable" to true,
                "sampleCount" to completed,
                "retainedBitmapBytes" to retainedBitmaps.sumOf { it.byteCount.toLong() },
            ),
        )
        runOnUiThread {
            (findViewById<android.view.View>(android.R.id.content) as? android.view.ViewGroup)
                ?.let { container -> (container.getChildAt(0) as? TextView)?.text = "Profile baseline complete" }
        }
    }

    private fun createFixture(fixture: Fixture): File {
        val destination = File(cacheDir, "profile-baseline-${fixture.name.lowercase()}.pdf")
        val document = PdfDocument()
        try {
            val page = document.startPage(PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, 1).create())
            page.canvas.drawColor(Color.WHITE)
            if (fixture != Fixture.SCAN_LIKE) drawVectors(page.canvas)
            if (fixture != Fixture.TEXT_VECTOR) drawScan(page.canvas)
            document.finishPage(page)
            destination.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
        return destination
    }

    private fun drawVectors(canvas: Canvas) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 30f }
        repeat(18) { index ->
            canvas.drawText("Profileable PDF raster baseline $index", 72f, 110f + index * 72f, paint)
            canvas.drawLine(72f, 130f + index * 72f, PAGE_WIDTH - 72f, 130f + index * 72f, paint)
        }
    }

    private fun drawScan(canvas: Canvas) {
        val paint = Paint()
        for (y in 0 until PAGE_HEIGHT step 12) {
            paint.color = Color.rgb(170 + (y / 12 % 50), 175, 180)
            canvas.drawRect(0f, y.toFloat(), PAGE_WIDTH.toFloat(), (y + 7).toFloat(), paint)
        }
    }

    private fun event(runId: String, event: String, values: Map<String, Any>) {
        val payload = JSONObject()
            .put("runId", runId)
            .put("step", "profile-pdf-baseline")
            .put("event", event)
            .put("elapsedRealtimeMs", SystemClock.elapsedRealtime())
        values.forEach { (key, value) -> payload.put(key, value) }
        Log.i(LOG_TAG, payload.toString())
    }

    private fun elapsedMs(startNs: Long): Double =
        (SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000.0

    private enum class Fixture { TEXT_VECTOR, SCAN_LIKE, MIXED }

    private companion object {
        const val EXTRA_RUN_ID = "runId"
        const val LOG_TAG = "LavaProfileBaseline"
        const val PAGE_WIDTH = 1_440
        const val PAGE_HEIGHT = 2_160
        const val TILE_EDGE = 512
        const val SCALE = 6.75f
        const val SAMPLES_PER_FIXTURE = 4
    }
}
