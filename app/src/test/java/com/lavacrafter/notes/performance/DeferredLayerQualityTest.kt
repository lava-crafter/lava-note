// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.performance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Phase 9B record §16: layer quality computed on the measurement worker equals the one computed in place. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DeferredLayerQualityTest {
    private val viewport = QualityRect(0.0, 0.0, 400.0, 300.0)

    private fun inkCollector() = LayerQualityCollector("ink", viewport, 2.0).apply {
        // Content bounds reach past the viewport, so the worker's clip matters.
        requiredLazy { listOf(QualityRect(-50.0, 10.0, 120.0, 90.0), QualityRect(200.0, 100.0, 520.0, 260.0)) }
        draw(QualityRect(0.0, 0.0, 256.0, 256.0), 2.0)
        draw(QualityRect(256.0, 0.0, 512.0, 256.0), 1.9, excluded = listOf(QualityRect(300.0, 120.0, 340.0, 160.0)))
        draw(QualityRect(0.0, 256.0, 512.0, 512.0), 1.0)
        allHighTilesComplete = true
        capacity = mapOf("targetScale" to 2.0)
        pageOutcome(0, "drawn", 3, true)
    }

    private fun pdfCollector() = LayerQualityCollector("pdf", viewport, 2.0).apply {
        required(listOf(QualityRect(0.0, 0.0, 400.0, 300.0)))
        draw(QualityRect(0.0, 0.0, 400.0, 150.0), 2.0)
        draw(QualityRect(0.0, 150.0, 400.0, 300.0), 1.85)
    }

    @Test fun theWorkerGivesExactlyTheQualityComputedInPlace() {
        for (collector in listOf(inkCollector(), pdfCollector())) {
            val inPlace = collector.finish()
            val deferred = collector.finishDeferred().get()
            assertEquals(inPlace, deferred)
            assertEquals("applicable", deferred.applicability)
        }
    }

    @Test fun theDeferredQualityEqualsTheSynchronousFinishBeforeTheChange() {
        // The body finish() had before §16, written out from the same inputs the ink collector records.
        val required = listOf(QualityRect(-50.0, 10.0, 120.0, 90.0), QualityRect(200.0, 100.0, 520.0, 260.0))
            .mapNotNull { it.intersect(viewport) }
        val draws = listOf(QualityRect(0.0, 0.0, 256.0, 256.0) to 2.0) +
            QualityRect(256.0, 0.0, 512.0, 256.0).subtract(QualityRect(300.0, 120.0, 340.0, 160.0))
                .mapNotNull { it.intersect(viewport) }.map { it to 1.9 } +
            listOf(QualityRect(0.0, 256.0, 512.0, 512.0) to 1.0)
        val clippedDraws = draws.mapNotNull { (rect, scale) -> rect.intersect(viewport)?.let { QualityDrawRegion(it, scale) } }
        val capacity = mapOf<String, Any?>("targetScale" to 2.0)
        val result = measureLayerQuality("ink", required, clippedDraws, 2.0, "content-bounds", true, capacity,
            normalizedRequired = true)
        val expected = result.copy(allHighTilesComplete = result.complete,
            capacity = capacity + mapOf("actualDisplayedBytes" to 0L, "actualRasterScale" to 1.0) +
                mapOf("pageOutcomes" to listOf(mapOf("pageIndex" to 0, "outcome" to "drawn", "highTilesDrawn" to 3,
                    "planMatchesViewport" to true))))
        assertEquals(expected, inkCollector().finishDeferred().get())
    }

    @Test fun drawsRecordedAfterFinishDoNotReachTheDeferredQuality() {
        val collector = inkCollector()
        val expected = collector.finish()
        val deferred = collector.finishDeferred()
        collector.draw(QualityRect(0.0, 0.0, 400.0, 300.0), 0.1)
        collector.pageOutcome(1, "late", 0, false)
        assertEquals(expected, deferred.get())
    }

    /**
     * 9B record §17: the recorder reads layers inside its own monitor and waits for the worker there. A worker that
     * reported its cost through the recorder waited for that monitor: a deadlock on the UI thread. Here the sink
     * needs the monitor the reader holds; the worker must finish anyway, and every cost comes from the reader.
     */
    @Test(timeout = 10_000) fun theWorkerNeverReportsSoAReaderHoldingTheRecorderLockCannotDeadlock() {
        val monitor = Object()
        val threads = mutableListOf<String>()
        val kinds = mutableListOf<String>()
        val sink = MeasurementCostSink { _, _, kind -> synchronized(monitor) { threads += Thread.currentThread().name; kinds += kind } }
        val release = CountDownLatch(1)
        val expected = LayerQuality("ink", "not-applicable", "content-bounds")
        val pending = DeferredLayerQuality.submit("ink", sink) { release.await(5, TimeUnit.SECONDS); expected }
        val quality = synchronized(monitor) {
            release.countDown()
            pending.get()
        }
        assertEquals(expected, quality)
        assertEquals(setOf(Thread.currentThread().name), threads.toSet())
        assertTrue("draw-measurement-deferred" in kinds)
        pending.get()
        assertEquals("costs are reported once", kinds.size, kinds.toSet().size)
    }

    @Test(timeout = 10_000) fun aCollectorFinishedThroughTheSinkReportsOnlyOnTheReadingThread() {
        val threads = mutableSetOf<String>()
        val sink = MeasurementCostSink { _, _, _ -> synchronized(threads) { threads += Thread.currentThread().name } }
        val deferred = inkCollector().finishDeferred(sink = sink)
        synchronized(threads) { deferred.get() }
        assertEquals(setOf(Thread.currentThread().name), threads)
    }

    @Test fun aFailedComputationIsAnUnknownLayerNotACrash() {
        val failed = DeferredLayerQuality.submit("ink") { error("boom") }.get()
        assertEquals("unknown", failed.applicability)
        assertEquals("deferred-quality-failed", failed.unknownReason)
        assertFalse(failed.contentValid)
    }

    @Test fun anErrorInTheWorkerIsAnUnknownLayerNotACrash() {
        val failed = DeferredLayerQuality.submit("ink") { throw OutOfMemoryError("dense page") }.get()
        assertEquals("deferred-quality-failed", failed.unknownReason)
        assertEquals(mapOf("error" to "OutOfMemoryError"), failed.unknownDetail)
    }

    /** PR-9B review: a wait belongs to the frame that reads the layer, not the draw that created it. */
    @Test(timeout = 10_000) fun aWaitIsChargedToTheReadingFrame() {
        val waits = mutableListOf<Long?>()
        val sink = MeasurementCostSink { _, token, kind -> if (kind == "draw-measurement-wait") synchronized(waits) { waits += token } }
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val quality = LayerQuality("ink", "not-applicable", "content-bounds")
        val pending = DeferredLayerQuality.submit("ink", sink) { started.countDown(); release.await(5, TimeUnit.SECONDS); quality }
        started.await(5, TimeUnit.SECONDS)
        Thread { Thread.sleep(50); release.countDown() }.start()
        DeferredLayerList(listOf(pending)).resolve(readerFrameToken = 42L)
        assertEquals(listOf<Long?>(42L), waits)
    }

    @Test fun getWaitsForAComputationStillRunning() {
        val release = CountDownLatch(1)
        val quality = LayerQuality("pdf", "not-applicable", "visible-page")
        val pending = DeferredLayerQuality.submit("pdf") { release.await(5, TimeUnit.SECONDS); quality }
        assertFalse(pending.isDone)
        release.countDown()
        assertEquals(quality, pending.get())
        assertTrue(pending.isDone)
    }

    @Test fun aPaneOfDeferredLayersReadsLikeAPaneOfPlainLayers() {
        val identity = CanvasMeasurementIdentity("owner", "pane", 1L, "main", 0L, 0L, 0L, 1L, viewport, 2.0, 1L, 1L)
        val pdf = pdfCollector()
        val ink = inkCollector()
        val plain = PaneQualityFrame(identity, listOf(pdf.finish(), ink.finish()))
        val deferred = PaneQualityFrame(identity, DeferredLayerList(listOf(pdf.finishDeferred(), ink.finishDeferred())))
        assertEquals(plain, deferred)
        assertEquals(plain.complete, deferred.complete)
        assertEquals(plain.asMap(), deferred.asMap())
    }
}
