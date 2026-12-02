// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import com.lavacrafter.notes.ink.history.*
import com.lavacrafter.notes.ink.pdf.*
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Deterministic model of the Phase 7 3-pane capacity cycle's tail: every pane holds the previous
 * (old-bucket) tiles plus its current visible tiles near the process cap, all panes are hidden,
 * then restored with a shifted visible set that needs new rasters. Every owner's scheduled work
 * is run to quiescence; a restored visible key that is still missing then is a liveness stall.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RenderMemoryMultiPaneRestoreSimTest {
    private class Pane(
        val name: String,
        val pdf: PdfRenderCoordinator,
        val ink: HistoryRenderCoordinator,
        val pdfDispatcher: QueuedRasterTestDispatcher,
        val inkDispatcher: QueuedRasterTestDispatcher,
    )

    private class Scenario(val panes: Int, val tilesPerPane: Int, val capFill: Double, val order: String,
        val seed: Long? = null, val oldTiles: Int = tilesPerPane)

    private fun run(s: Scenario): String {
        val source = File.createTempFile("sim-restore", ".pdf")
        val revision = PdfSourceRevision.from(source)
        val pdfIdentity = PdfPageIdentity(1, source.absolutePath, 0)
        val pageWidth = 512f * 16
        val pdfPage = PdfPageTileRect(0f, 0f, pageWidth, 64f)
        fun pdfRequest(bucket: Int, x: Int) = PdfRasterRequest.highTile(
            PdfHighTileKey(pdfIdentity, revision, PdfScaleBucketId(bucket), x, 0, 512), source, pdfPage)
        val content = HistoryContentIdentity(2, "main", 2, 1, emptyList(), 2)
        val inkPage = HistoryPageIdentity(content, 2, 0, HistoryRect(0f, 0f, pageWidth, 64f))
        fun inkRequest(bucket: Int, x: Int): HistoryRasterRequest {
            val core = HistoryRect(x * 512f, 0f, (x + 1) * 512f, 64f)
            return HistoryRasterRequest(
                HistoryHighKey(inkPage, HistoryScaleBucketId(bucket), x, 0),
                HistoryPageSnapshot(inkPage, emptyList()), core, core, 512, 64,
                HistoryPixelRect(0, 0, 512, 64), 1f, HistoryRasterPriority.VISIBLE_HIGH,
                HistoryCompletionStamp(1, 1, 1, 2, "main", null))
        }
        val n = s.tilesPerPane
        val oldPdf = (0 until s.oldTiles).map { pdfRequest(1_001, it) }
        val curPdf = (0 until n).map { pdfRequest(1_000, it) }
        val newPdf = (2 until n + 2).map { pdfRequest(1_000, it) } // shifted: n-2 reused, 2 new
        val oldInk = (0 until s.oldTiles).map { inkRequest(2_000, it) }
        val curInk = (0 until n).map { inkRequest(1_000, it) }
        val newInk = (2 until n + 2).map { inkRequest(1_000, it) }
        val tileBytes = curPdf.first().estimatedBytes + curInk.first().estimatedBytes
        // per pane: old + current (both layers) are resident when hidden
        val perPane = (oldPdf + curPdf).sumOf { it.estimatedBytes } + (oldInk + curInk).sumOf { it.estimatedBytes }
        val cap = (s.panes * perPane / s.capFill).toLong()
        val allocator = RenderMemoryAllocator(cap)
        val allocated = mutableListOf<Bitmap>()
        val panes = (0 until s.panes).map { i ->
            val pd = QueuedRasterTestDispatcher(); val id = QueuedRasterTestDispatcher()
            val pdfScope = CoroutineScope(SupervisorJob() + pd)
            val inkScope = CoroutineScope(SupervisorJob() + id)
            Pane("pane$i",
                PdfRenderCoordinator(object : PdfRasterizer {
                    override fun rasterize(request: PdfRasterRequest, isCanceled: () -> Boolean): PdfBackendRenderResult {
                        return PdfBackendRenderResult.Success(Bitmap.createBitmap(request.widthPx, request.heightPx,
                            Bitmap.Config.ARGB_8888).also { synchronized(allocated) { allocated += it } })
                    }
                }, cap, scope = pdfScope, memoryAllocator = allocator,
                    memoryOwnerId = "pane$i-pdf"),
                HistoryRenderCoordinator(HistoryRasterizer { request, _ ->
                    HistoryRasterResult.Success(Bitmap.createBitmap(request.widthPx, request.heightPx,
                        Bitmap.Config.ARGB_8888).also { synchronized(allocated) { allocated += it } }, emptySet())
                }, cap, cap, scope = inkScope, memoryAllocator = allocator,
                    memoryOwnerId = "pane$i-ink"),
                pd, id)
        }
        fun pdfDemand(rev: Long, reqs: List<PdfRasterRequest>) = PdfTileDemand(rev, visibleHigh = reqs)
        fun inkDemand(rev: Long, reqs: List<HistoryRasterRequest>) =
            HistoryTileDemand(rev, 1, content, HistoryScaleBucketId(1_000), visibleHigh = reqs)
        val rnd = java.util.Random(s.seed ?: 0L)
        fun order(): List<Pane> = if (s.order == "reverse") panes.reversed() else panes
        // Random mode picks which owner's queue runs next, so reclaim/budget callbacks interleave with
        // raster completions in every legal order; ordered mode is the old deterministic sweep.
        fun runSteps(limit: Int, done: () -> Boolean = { false }): Int {
            var steps = 0
            while (steps < limit) {
                if (done()) return steps
                if (s.seed != null) {
                    val ready = panes.flatMap { listOf(it.pdfDispatcher, it.inkDispatcher) }.filter { it.pendingCount > 0 }
                    if (ready.isEmpty()) return steps
                    ready[rnd.nextInt(ready.size)].runNext(); steps++
                } else {
                    var ran = false
                    for (p in order()) {
                        if (p.pdfDispatcher.runNext()) { ran = true; steps++ }
                        if (p.inkDispatcher.runNext()) { ran = true; steps++ }
                    }
                    if (!ran) return steps
                }
            }
            return -1
        }
        fun settle(maxSteps: Int = 20_000, done: () -> Boolean = { false }): Int = runSteps(maxSteps, done)
        fun partial(maxSteps: Int) { if (s.seed != null) runSteps(rnd.nextInt(maxSteps + 1)) else Unit }
        fun staggered(action: (Pane) -> Unit) {
            val list = if (s.seed != null) panes.shuffled(rnd) else panes
            list.forEach { action(it); partial(6) }
        }
        fun missing(pdfReqs: List<PdfRasterRequest>, inkReqs: List<HistoryRasterRequest>) = panes.sumOf { p ->
            pdfReqs.count { p.pdf.getHigh(it.key) == null } +
                inkReqs.count { p.ink.getHigh(it.key as HistoryHighKey) == null }
        }
        val log = StringBuilder()
        fun snap(label: String) {
            val a = allocator.snapshot()
            log.append("  $label: granted=${a.grantedBytes * 100 / cap}% gen=${a.generation} leases=${a.leaseCount} denied=${a.deniedCount}\n")
        }
        try {
            // old bucket (scale10 stage), then current bucket (edit/1x), visible each time
            staggered { it.pdf.publishDemand(pdfDemand(1, oldPdf)); it.ink.publishDemand(inkDemand(1, oldInk)) }
            if (s.seed != null) partial(60) else settle(done = { missing(oldPdf, oldInk) == 0 })
            snap("old   missing=${missing(oldPdf, oldInk)}")
            staggered { it.pdf.publishDemand(pdfDemand(2, curPdf)); it.ink.publishDemand(inkDemand(2, curInk)) }
            if (s.seed != null) partial(80) else settle(done = { missing(curPdf, curInk) == 0 })
            snap("cur   missing=${missing(curPdf, curInk)}")
            staggered { it.pdf.clearDemand(); it.ink.clearDemand() }
            partial(30)
            snap("hide")
            // restore: staggered, as sessions re-register one by one
            staggered { it.pdf.publishDemand(pdfDemand(3, newPdf)); it.ink.publishDemand(inkDemand(3, newInk)) }
            val s4 = settle(done = { missing(newPdf, newInk) == 0 })
            val miss = missing(newPdf, newInk)
            snap("rest  steps=$s4 missing=$miss")
            if (miss > 0) {
                // second chance: a redraw/new identical demand revision, as the harness's requestDraw does
                panes.forEach { it.pdf.publishDemand(pdfDemand(4, newPdf)); it.ink.publishDemand(inkDemand(4, newInk)) }
                val s5 = settle(done = { missing(newPdf, newInk) == 0 }); snap("redraw steps=$s5 missing=${missing(newPdf, newInk)}")
            }
            if (missing(newPdf, newInk) > 0) panes.forEach { p ->
                log.append("  STALL ${p.name} pdf=${p.pdf.snapshot().let { "degraded=${it.degradedState} adm=${it.admissionFailureCount} missingVis=${it.missingVisibleCount}" }} " +
                    "ink=${p.ink.snapshot().let { "degraded=${it.degradedState} adm=${it.admissionFailureCount}" }}\n")
            }
            log.append("  RESULT missing=${missing(newPdf, newInk)} cap=$cap tileBytes=$tileBytes\n")
        } finally {
            panes.forEach { it.pdf.close(); it.ink.close() }
            panes.forEach { it.pdfDispatcher.runAll(); it.inkDispatcher.runAll() }
            source.delete()
        }
        return log.toString()
    }

    @Test
    fun randomInterleavingNeverLeavesARestoredVisibleKeyMissing() {
        val failures = StringBuilder()
        for (fill in listOf(0.90, 0.97)) for (oldTiles in listOf(2, 6)) for (seed in 1..60) {
            val out = run(Scenario(3, 6, fill, "fwd", seed = seed.toLong(), oldTiles = oldTiles))
            if (!out.contains("RESULT missing=0") || out.contains("redraw"))
                failures.append("fill=$fill old=$oldTiles seed=$seed\n$out")
        }
        assertEquals(failures.toString(), "", failures.toString())
    }

    @Test
    fun orderedSweepRestoresEveryVisibleKey() {
        val failures = StringBuilder()
        for (fill in listOf(0.80, 0.90, 0.94, 0.97)) for (n in listOf(4, 6)) for (order in listOf("fwd", "reverse")) {
            val out = run(Scenario(3, n, fill, order))
            if (!out.contains("RESULT missing=0") || out.contains("redraw")) failures.append("fill=$fill n=$n order=$order\n$out")
        }
        assertEquals(failures.toString(), "", failures.toString())
    }
}
