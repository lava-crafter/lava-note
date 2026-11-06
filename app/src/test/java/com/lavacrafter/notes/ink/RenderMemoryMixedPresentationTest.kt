package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.lavacrafter.notes.ink.history.*
import com.lavacrafter.notes.ink.pdf.*
import com.lavacrafter.notes.performance.QualityRect
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RenderMemoryMixedPresentationTest {
    @Test
    fun mixedOwnersReplaceMultiRegionSourcesOnlyAfterActualDrawsUnderOneCap() {
        val source = File.createTempFile("mixed-presentation", ".pdf")
        val revision = PdfSourceRevision.from(source)
        val pdfPage = PdfPageTileRect(0f, 0f, 512f, 64f)
        val pdfIdentity = PdfPageIdentity(1, source.absolutePath, 0)
        fun pdfRequest(x: Int, grid: Int) = PdfRasterRequest.highTile(
            PdfHighTileKey(pdfIdentity, revision, PdfScaleBucketId(1_000), x, 0, grid), source, pdfPage)
        val oldPdf = pdfRequest(0, 512)
        val newPdf = (0..1).map { pdfRequest(it, 256) }
        val content = HistoryContentIdentity(2, "main", 2, 1, emptyList(), 2)
        val inkPage = HistoryPageIdentity(content, 2, 0, HistoryRect(0f, 0f, 1_024f, 64f))
        fun inkRequest(x: Int, scale: Float): HistoryRasterRequest {
            val core = HistoryRect(x * 512f / scale, 0f, (x + 1) * 512f / scale, 64f)
            return HistoryRasterRequest(
                HistoryHighKey(inkPage, HistoryScaleBucketId((scale * 1_000).toInt()), x, 0),
                HistoryPageSnapshot(inkPage, emptyList()), core, core, 512, (64 * scale).toInt(),
                HistoryPixelRect(0, 0, 512, (64 * scale).toInt()), scale, HistoryRasterPriority.VISIBLE_HIGH,
                HistoryCompletionStamp(1, 1, 1, 2, "main", null))
        }
        val oldInk = inkRequest(0, .5f)
        val newInk = (0..1).map { inkRequest(it, 1f) }
        // Pre-register a feasible peak, including both still-contributing source bitmaps and
        // every necessary replacement. Neither local cache nor the shared cap is raised later.
        val cap = oldPdf.estimatedBytes + oldInk.estimatedBytes +
            newPdf.sumOf { it.estimatedBytes } + newInk.sumOf { it.estimatedBytes }
        val allocator = RenderMemoryAllocator(cap)
        val pdfDispatcher = QueuedRasterTestDispatcher()
        val inkDispatcher = QueuedRasterTestDispatcher()
        val allocated = mutableListOf<Bitmap>()
        var peak = 0L
        fun observe() {
            val physical = allocated.filterNot { it.isRecycled }.sumOf { it.allocationByteCount.toLong() }
            val accounted = allocator.snapshot().grantedBytes
            assertTrue("live pixels cannot disappear from the ledger", physical <= accounted)
            assertTrue("controlled physical peak exceeded cap", accounted <= cap)
            peak = maxOf(peak, accounted)
        }
        fun bitmap(width: Int, height: Int, color: Int) =
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                it.eraseColor(color); allocated += it; observe()
            }
        val pdf = PdfRenderCoordinator(object : PdfRasterizer {
            override fun rasterize(request: PdfRasterRequest, isCanceled: () -> Boolean) =
                PdfBackendRenderResult.Success(bitmap(request.widthPx, request.heightPx, Color.BLUE))
        }, cap, newPdf.sumOf { it.estimatedBytes },
            scope = CoroutineScope(SupervisorJob() + pdfDispatcher), memoryAllocator = allocator, memoryOwnerId = "mixed-pdf")
        val ink = HistoryRenderCoordinator(HistoryRasterizer { request, _ ->
            HistoryRasterResult.Success(bitmap(request.widthPx, request.heightPx, Color.GREEN), emptySet())
        }, cap, newInk.sumOf { it.estimatedBytes },
            scope = CoroutineScope(SupervisorJob() + inkDispatcher), memoryAllocator = allocator, memoryOwnerId = "mixed-ink")
        val holder = allocator.registerConsumer("mixed-holder")
        var held: RenderMemoryAllocator.Lease? = null
        val pdfFrame = Bitmap.createBitmap(512, 64, Bitmap.Config.ARGB_8888)
        val inkFrame = Bitmap.createBitmap(1_024, 64, Bitmap.Config.ARGB_8888)
        fun until(firstOnly: Boolean = false, condition: () -> Boolean) {
            repeat(100) {
                if (condition()) return
                // Hold each owner's second output before coroutine entry, irrespective of which
                // owner wins admission first. Never mistake two completions for a partial draw.
                val pdfRan = if (!firstOnly || newPdf.none { pdf.getHigh(it.key as PdfHighTileKey) != null })
                    pdfDispatcher.runNext() else false
                val inkRan = if (!firstOnly || newInk.none { ink.getHigh(it.key as HistoryHighKey) != null })
                    inkDispatcher.runNext() else false
                assertTrue("no scheduled work can make a feasible replacement progress", pdfRan || inkRan)
                observe()
            }
            fail("replacement did not progress within bounded scheduled work")
        }
        fun publishInk(revision: Long, requests: List<HistoryRasterRequest>) = ink.publishDemand(
            HistoryTileDemand(revision, 1, content, HistoryScaleBucketId(1_000), visibleHigh = requests))
        fun drawPdf() {
            val token = pdf.selectPresentation(pdf.snapshot().demandRevision, pdfIdentity, revision,
                pdfPage, pdfPage, PdfBaseKey(pdfIdentity, revision), true)!!
            val canvas = Canvas(pdfFrame)
            pdfFrame.eraseColor(Color.TRANSPARENT)
            val claimed = mutableListOf<QualityRect>()
            val draws = token.high.mapNotNull { snapshot ->
                val core = PdfTilePlanner.tileRect(pdfPage, snapshot.key)!!
                var regions = listOf(QualityRect(core.left.toDouble(), core.top.toDouble(), core.right.toDouble(), core.bottom.toDouble()))
                claimed.forEach { cut -> regions = regions.flatMap { it.subtract(cut) } }
                if (regions.isEmpty()) return@mapNotNull null
                val save = canvas.save()
                claimed.forEach { canvas.clipOutRect(RectF(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat())) }
                canvas.drawBitmap(snapshot.bitmap, null, RectF(core.left, core.top, core.right, core.bottom), Paint())
                canvas.restoreToCount(save)
                claimed += regions
                PdfRenderCoordinator.PresentationDraw(snapshot.key, regions)
            }
            pdf.acknowledgePresentationRegions(token, draws)
            for (x in listOf(10, 300)) assertEquals(Color.BLUE, pdfFrame.getPixel(x, 10))
        }
        fun drawInk(requests: List<HistoryRasterRequest>) {
            val snapshots = requests.mapNotNull { ink.getHigh(it.key as HistoryHighKey) }.sortedByDescending { it.renderScale }
            val token = ink.protectPresentation(ink.snapshot().demandRevision, inkPage, inkPage.documentRect,
                snapshots.mapTo(linkedSetOf()) { it.key })!!
            val canvas = Canvas(inkFrame)
            inkFrame.eraseColor(Color.TRANSPARENT)
            val claimed = mutableListOf<HistoryRect>()
            val draws = snapshots.mapNotNull { snapshot ->
                val core = snapshot.coreDocumentRect
                val regions = remainingHistoryRects(listOf(core), claimed)
                check(regions.exact)
                if (regions.rects.isEmpty()) return@mapNotNull null
                val save = canvas.save()
                claimed.forEach { canvas.clipOutRect(RectF(it.left, it.top, it.right, it.bottom)) }
                canvas.drawBitmap(snapshot.bitmap!!, null, RectF(core.left, core.top, core.right, core.bottom), Paint())
                canvas.restoreToCount(save)
                claimed += regions.rects
                HistoryRenderCoordinator.PresentationDraw(snapshot.key, regions.rects)
            }
            ink.acknowledgePresentationRegions(token, draws)
            for (x in listOf(10, 600)) assertEquals(Color.GREEN, inkFrame.getPixel(x, 10))
        }
        try {
            pdf.publishDemand(PdfTileDemand(1, visibleHigh = listOf(oldPdf)))
            publishInk(1, listOf(oldInk))
            pdfDispatcher.runAll(); inkDispatcher.runAll()
            pdf.acquireDrawPass().use { drawPdf() }
            ink.acquireDrawPass().use { drawInk(listOf(oldInk)) }
            val pdfSource = pdf.getHigh(oldPdf.key as PdfHighTileKey)!!.bitmap
            val inkSource = ink.getHigh(oldInk.key as HistoryHighKey)!!.bitmap!!
            held = (holder.reserve(RenderMemoryAllocator.Request("mixed-holder", "pane", null,
                RenderMemoryAllocator.ResourceKind.SCRATCH, RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH,
                null, 1, cap - allocator.snapshot().grantedBytes, tag = "full-cap")) as RenderMemoryAllocator.Reservation.Granted).lease
            pdf.publishDemand(PdfTileDemand(2, visibleHigh = newPdf))
            publishInk(2, newInk)
            assertEquals(2, allocated.size)
            assertTrue(allocator.snapshot().deniedCount >= 2)
            assertFalse(pdfSource.isRecycled); assertFalse(inkSource.isRecycled)
            holder.release(held); held = null
            until(firstOnly = true) { newPdf.any { pdf.getHigh(it.key as PdfHighTileKey) != null } &&
                newInk.any { ink.getHigh(it.key as HistoryHighKey) != null } }
            assertEquals(1, newPdf.count { pdf.getHigh(it.key as PdfHighTileKey) != null })
            assertEquals(1, newInk.count { ink.getHigh(it.key as HistoryHighKey) != null })
            pdf.acquireDrawPass().use { drawPdf() }
            ink.acquireDrawPass().use { drawInk(listOf(oldInk) + newInk) }
            assertFalse("first region cannot retire a two-region PDF source", pdfSource.isRecycled)
            assertFalse("first region cannot retire a two-region ink source", inkSource.isRecycled)
            until { newPdf.all { pdf.getHigh(it.key as PdfHighTileKey) != null } &&
                newInk.all { ink.getHigh(it.key as HistoryHighKey) != null } }
            assertFalse("raster completion is not display retirement", pdfSource.isRecycled)
            assertFalse(inkSource.isRecycled)
            val pdfPass = pdf.acquireDrawPass()
            val inkPass = ink.acquireDrawPass()
            try {
                drawPdf(); drawInk(listOf(oldInk) + newInk)
                assertFalse(pdfSource.isRecycled); assertFalse(inkSource.isRecycled)
                observe()
            } finally { pdfPass.close(); inkPass.close() }
            pdfDispatcher.runAll(); inkDispatcher.runAll()
            assertEquals(0L, pdf.displayProtectedBytes() - newPdf.sumOf { pdf.getHigh(it.key as PdfHighTileKey)!!.allocationBytes })
            assertEquals(newInk.sumOf { ink.getHigh(it.key as HistoryHighKey)!!.allocationBytes }, ink.displayProtectedBytes())
            assertTrue("a real overlap peak was observed", peak > newPdf.sumOf { it.estimatedBytes } + newInk.sumOf { it.estimatedBytes })
        } finally {
            held?.let(holder::release); holder.close(); pdf.close(); ink.close()
            pdfDispatcher.runAll(); inkDispatcher.runAll()
            pdfFrame.recycle(); inkFrame.recycle(); source.delete()
        }
        assertTrue(allocated.all { it.isRecycled })
        assertEquals(0L, allocator.snapshot().grantedBytes)
    }

    @Test
    fun blockedPdfWorkerAndAnotherPanesGuardsCannotStarveVisibleInk() {
        val source = File.createTempFile("fair-presentation", ".pdf")
        val revision = PdfSourceRevision.from(source)
        val pdfPage = PdfPageTileRect(0f, 0f, 512f, 64f)
        val pdfRequest = PdfRasterRequest.highTile(
            PdfHighTileKey(PdfPageIdentity(1, source.absolutePath, 0), revision, PdfScaleBucketId(1_000), 0, 0, 512),
            source, pdfPage)
        val content = HistoryContentIdentity(2, "main", 2, 1, emptyList(), 2)
        val inkPage = HistoryPageIdentity(content, 2, 0, HistoryRect(0f, 0f, 1_024f, 64f))
        fun inkRequest(x: Int, priority: HistoryRasterPriority): HistoryRasterRequest {
            val core = HistoryRect(x * 64f, 0f, (x + 1) * 64f, 64f)
            return HistoryRasterRequest(HistoryHighKey(inkPage, HistoryScaleBucketId(1_000), x, 0),
                HistoryPageSnapshot(inkPage, emptyList()), core, core, 64, 64, HistoryPixelRect(0, 0, 64, 64), 1f,
                priority, HistoryCompletionStamp(1, 1, 1, 2, "main", null))
        }
        val guards = (0..1).map { inkRequest(it, HistoryRasterPriority.GUARD_HIGH) }
        val visible = inkRequest(5, HistoryRasterPriority.VISIBLE_HIGH)
        val cap = pdfRequest.estimatedBytes + guards.sumOf { it.estimatedBytes }
        val allocator = RenderMemoryAllocator(cap)
        val pdfDispatcher = QueuedRasterTestDispatcher()
        val guardDispatcher = QueuedRasterTestDispatcher()
        val visibleDispatcher = QueuedRasterTestDispatcher()
        var pdfCalls = 0
        var guardCalls = 0
        fun ink(dispatcher: QueuedRasterTestDispatcher, owner: String, onRaster: () -> Unit) = HistoryRenderCoordinator(
            HistoryRasterizer { request, _ ->
                onRaster()
                HistoryRasterResult.Success(Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888), emptySet())
            }, cap, cap, scope = CoroutineScope(SupervisorJob() + dispatcher), memoryAllocator = allocator, memoryOwnerId = owner)
        val pdf = PdfRenderCoordinator(object : PdfRasterizer {
            override fun rasterize(request: PdfRasterRequest, isCanceled: () -> Boolean): PdfBackendRenderResult {
                pdfCalls += 1
                return PdfBackendRenderResult.Success(Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888))
            }
        }, cap, cap, scope = CoroutineScope(SupervisorJob() + pdfDispatcher), memoryAllocator = allocator, memoryOwnerId = "fair-pdf")
        val guardPane = ink(guardDispatcher, "fair-guard-pane") { guardCalls += 1 }
        val visiblePane = ink(visibleDispatcher, "fair-visible-pane") {}
        try {
            // Pane A's PDF raster holds its in-flight reservation and never runs (a blocked native worker).
            pdf.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(pdfRequest)))
            assertEquals(1, pdfDispatcher.pendingCount)
            // Pane B fills the rest of the cap with speculative guard tiles.
            guardPane.publishDemand(HistoryTileDemand(1L, 1L, content, HistoryScaleBucketId(1_000), guardHigh = guards))
            guardDispatcher.runAll()
            assertEquals(cap, allocator.snapshot().grantedBytes)

            // Pane C's visible tile must be admitted by reclaiming B's guards, without any ping-pong.
            visiblePane.publishDemand(HistoryTileDemand(1L, 1L, content, HistoryScaleBucketId(1_000), visibleHigh = listOf(visible)))
            var steps = 0
            while (guardDispatcher.runNext() or visibleDispatcher.runNext()) {
                steps += 1
                assertTrue("reclaim and retry must settle, not loop", steps < 50)
            }

            assertNotNull(visiblePane.getHigh(visible.key as HistoryHighKey))
            assertEquals(setOf(visible.key), visiblePane.committedHighKeys())
            assertEquals("reclaimed guards are not re-rastered against the visible winner", 2, guardCalls)
            assertEquals(0, pdfCalls)
            assertTrue(allocator.snapshot().grantedBytes <= cap)
        } finally {
            pdf.close(); guardPane.close(); visiblePane.close()
            pdfDispatcher.runAll(); guardDispatcher.runAll(); visibleDispatcher.runAll()
            source.delete()
        }
        assertEquals(0L, allocator.snapshot().grantedBytes)
    }
}
