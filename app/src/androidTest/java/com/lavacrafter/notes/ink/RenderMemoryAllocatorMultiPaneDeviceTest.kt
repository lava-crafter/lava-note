package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.ink.history.HistoryBitmapSnapshot
import com.lavacrafter.notes.ink.history.HistoryCompletionStamp
import com.lavacrafter.notes.ink.history.HistoryContentIdentity
import com.lavacrafter.notes.ink.history.HistoryHighKey
import com.lavacrafter.notes.ink.history.HistoryPageIdentity
import com.lavacrafter.notes.ink.history.HistoryPageSnapshot
import com.lavacrafter.notes.ink.history.HistoryPixelRect
import com.lavacrafter.notes.ink.history.HistoryRasterPriority
import com.lavacrafter.notes.ink.history.HistoryRasterRequest
import com.lavacrafter.notes.ink.history.HistoryRasterResult
import com.lavacrafter.notes.ink.history.HistoryRasterizer
import com.lavacrafter.notes.ink.history.HistoryRect
import com.lavacrafter.notes.ink.history.HistoryRenderCoordinator
import com.lavacrafter.notes.ink.history.HistoryScaleBucketId
import com.lavacrafter.notes.ink.history.HistoryTileDemand
import com.lavacrafter.notes.ink.pdf.PdfBackendRenderResult
import com.lavacrafter.notes.ink.pdf.PdfHighTileKey
import com.lavacrafter.notes.ink.pdf.PdfPageIdentity
import com.lavacrafter.notes.ink.pdf.PdfRasterRequest
import com.lavacrafter.notes.ink.pdf.PdfRasterState
import com.lavacrafter.notes.ink.pdf.PdfRasterizer
import com.lavacrafter.notes.ink.pdf.PdfRenderCoordinator
import com.lavacrafter.notes.ink.pdf.PdfScaleBucketId
import com.lavacrafter.notes.ink.pdf.PdfSourceRevision
import com.lavacrafter.notes.ink.pdf.PdfTileDemand
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real-Bitmap acceptance for one shared process broker serving one, two, and three panes. */
@LargeTest
@RunWith(AndroidJUnit4::class)
class RenderMemoryAllocatorMultiPaneDeviceTest {
    @Test
    fun oneTwoAndThreePdfPanesConvergeToExactHighUnderOneCap() {
        (1..3).forEach(::verifyPdfPanes)
    }

    @Test
    fun oneTwoAndThreeHistoryPanesCommitExactHighUnderOneCap() {
        (1..3).forEach(::verifyHistoryPanes)
    }

    private fun verifyPdfPanes(paneCount: Int) {
        val capBytes = 12L * 1024L * 1024L
        val allocator = RenderMemoryAllocator(capBytes)
        val source = File(
            InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "allocator-$paneCount.pdf",
        ).apply { writeText("render-memory-fixture-$paneCount") }
        val sourceRevision = PdfSourceRevision.from(source)
        val coordinators = (0 until paneCount).map { pane ->
            PdfRenderCoordinator(
                rasterizer = object : PdfRasterizer {
                    override fun rasterize(
                        request: PdfRasterRequest,
                        isCanceled: () -> Boolean,
                    ): PdfBackendRenderResult = if (isCanceled()) {
                        PdfBackendRenderResult.StaleOrCanceled
                    } else {
                        PdfBackendRenderResult.Success(
                            Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888),
                        )
                    }
                },
                baseCacheBytes = capBytes,
                highCacheBytes = capBytes,
                memoryAllocator = allocator,
                memoryOwnerId = "device-pdf-pane-$paneCount-$pane",
            )
        }
        try {
            val requestsByPane = coordinators.indices.map { pane ->
                val identity = PdfPageIdentity(pane.toLong() + 1L, source.absolutePath, pane)
                (0..1).map { tileX ->
                    val key = PdfHighTileKey(
                        identity,
                        sourceRevision,
                        PdfScaleBucketId(1_000),
                        tileX,
                        0,
                    )
                    PdfRasterRequest(
                        key = key,
                        sourceFile = source,
                        widthPx = 512,
                        heightPx = 512,
                        renderScale = 1f,
                        offsetX = -tileX * 512f,
                    )
                }
            }
            coordinators.forEachIndexed { pane, coordinator ->
                coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = requestsByPane[pane]))
            }

            assertTrue("$paneCount PDF panes did not converge", eventually {
                coordinators.all { coordinator ->
                    val snapshot = coordinator.snapshot()
                    snapshot.visibleHighRequiredCount == 2 &&
                        snapshot.missingVisibleCount == 0 &&
                        snapshot.degradedState == null
                }
            })
            requestsByPane.forEachIndexed { pane, requests ->
                requests.forEach { request ->
                    assertEquals(PdfRasterState.CACHED, coordinators[pane].state(request.key))
                    assertEquals(
                        (request.key as PdfHighTileKey).scaleBucketId,
                        coordinators[pane].getHigh(request.key)?.key?.scaleBucketId,
                    )
                }
            }
            val snapshot = allocator.snapshot()
            assertTrue("PDF grants exceeded cap: $snapshot", snapshot.grantedBytes <= snapshot.capBytes)
            assertEquals(0L, snapshot.shadowResidentDeltaBytes)
        } finally {
            coordinators.forEach(PdfRenderCoordinator::close)
            source.delete()
        }
        assertEquals(0L, allocator.snapshot().grantedBytes)
    }

    private fun verifyHistoryPanes(paneCount: Int) {
        val capBytes = 8L * 1024L * 1024L
        val allocator = RenderMemoryAllocator(capBytes)
        val coordinators = (0 until paneCount).map { pane ->
            HistoryRenderCoordinator(
                rasterizer = HistoryRasterizer { request, isCanceled ->
                    if (isCanceled()) {
                        HistoryRasterResult.StaleOrCanceled
                    } else {
                        HistoryRasterResult.Success(
                            Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888),
                            emptySet(),
                        )
                    }
                },
                baseCacheBytes = capBytes,
                highCacheBytes = capBytes,
                memoryAllocator = allocator,
                memoryOwnerId = "device-history-pane-$paneCount-$pane",
            )
        }
        try {
            val requestsByPane = coordinators.indices.map { pane -> historyRequests(pane) }
            coordinators.forEachIndexed { pane, coordinator ->
                val requests = requestsByPane[pane]
                val content = requests.first().key.pageIdentity.content
                coordinator.publishDemand(
                    HistoryTileDemand(
                        revision = 1L,
                        sceneGeneration = 1L,
                        contentIdentity = content,
                        targetHighBucket = HistoryScaleBucketId(1_000),
                        visibleHigh = requests,
                    ),
                )
            }

            assertTrue("$paneCount History panes did not converge", eventually {
                coordinators.all { coordinator ->
                    val snapshot = coordinator.snapshot()
                    snapshot.missingVisibleHighCount == 0 &&
                        snapshot.committedHighCount == 2 &&
                        snapshot.budgetBlockedVisibleHighCount == 0 &&
                        snapshot.degradedState == null
                }
            })
            coordinators.forEachIndexed { pane, coordinator ->
                assertEquals(requestsByPane[pane].mapTo(linkedSetOf()) { it.key }, coordinator.committedHighKeys())
                requestsByPane[pane].forEach { request ->
                    val cached: HistoryBitmapSnapshot<HistoryHighKey>? =
                        coordinator.getHigh(request.key as HistoryHighKey)
                    assertTrue(cached?.isDrawable == true)
                }
            }
            val snapshot = allocator.snapshot()
            assertTrue("History grants exceeded cap: $snapshot", snapshot.grantedBytes <= snapshot.capBytes)
            assertEquals(0L, snapshot.shadowResidentDeltaBytes)
        } finally {
            coordinators.forEach(HistoryRenderCoordinator::close)
        }
        assertEquals(0L, allocator.snapshot().grantedBytes)
    }

    private fun historyRequests(pane: Int): List<HistoryRasterRequest> {
        val content = HistoryContentIdentity(
            noteId = pane.toLong() + 1L,
            branchId = "main",
            sourceInstanceId = pane + 1,
            contentRevision = 1L,
            hiddenStrokeIds = emptyList(),
            geometrySignature = pane + 1,
        )
        val page = HistoryPageIdentity(
            content = content,
            pageId = pane.toLong() + 1L,
            pageIndex = 0,
            documentRect = HistoryRect(0f, 0f, 1_024f, 1_024f),
        )
        return (0..1).map { tileX ->
            HistoryRasterRequest(
                key = HistoryHighKey(page, HistoryScaleBucketId(1_000), tileX, 0),
                page = HistoryPageSnapshot(page, emptyList()),
                renderDocumentRect = HistoryRect(tileX * 256f, 0f, tileX * 256f + 256f, 256f),
                coreDocumentRect = HistoryRect(tileX * 256f, 0f, tileX * 256f + 256f, 256f),
                widthPx = 256,
                heightPx = 256,
                coreBitmapRect = HistoryPixelRect(0, 0, 256, 256),
                renderScale = 1f,
                priority = HistoryRasterPriority.VISIBLE_HIGH,
                completionStamp = HistoryCompletionStamp(1L, 1L, 1L, content.noteId, "main", null),
            )
        }
    }

    private fun eventually(timeoutMs: Long = 15_000L, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(10L)
        }
        return condition()
    }
}
