// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.ink.history.*
import com.lavacrafter.notes.ink.pdf.*
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real software Bitmap lifetime evidence; injected workers are not Pdfium/Ink native benchmarks. */
@RunWith(AndroidJUnit4::class)
class RenderBitmapLifetimeDeviceTest {
    @Test
    fun freshSoftwarePixelStorageFitsPreallocationBoundIncludingOddRows() {
        listOf(1 to 1, 3 to 7, 513 to 11, 512 to 512, 8192 to 3).forEach { (width, height) ->
            val bitmap = RenderBitmapAllocation.create(width, height)
            try {
                assertEquals(Bitmap.Config.ARGB_8888, bitmap.config)
                assertEquals(width * 4, bitmap.rowBytes)
                assertEquals(RenderBitmapAllocation.upperBoundBytes(width, height), bitmap.allocationByteCount.toLong())
                assertEquals(bitmap.byteCount.toLong(), bitmap.allocationByteCount.toLong())
            } finally { bitmap.recycle() }
        }
        assertThrows(IllegalArgumentException::class.java) {
            RenderBitmapAllocation.upperBoundBytes(Int.MAX_VALUE, Int.MAX_VALUE)
        }
    }

    @Test
    fun bothGuardsKeepAliasAndScratchChargedThroughNestedDrawsAndOwnerClose() {
        listOf(PdfBitmapRecycleGuard(), HistoryBitmapRecycleGuard()).forEach { guard ->
            val allocator = RenderMemoryAllocator(128)
            val consumer = allocator.registerConsumer("lifetime-owner")
            val physical = PhysicalOutputs()
            fun allocate(): Pair<Bitmap, RenderMemoryAllocator.Lease> {
                val lease = (consumer.reserve(request(64)) as RenderMemoryAllocator.Reservation.Granted).lease
                val bitmap = physical.allocate(4, 4)
                guard.bindLease(bitmap, consumer, lease)
                assertTrue(physical.liveBytes() <= allocator.snapshot().grantedBytes)
                return bitmap to lease
            }
            val (resident, lease) = allocate()
            consumer.transfer(lease, RenderMemoryAllocator.Residency.RESIDENT)
            guard.retain(resident)
            guard.retain(resident)
            val (scratch, _) = allocate()
            val first = guard.acquireDrawPass()
            val last = guard.acquireDrawPass()
            try {
                guard.release(resident)
                assertEquals(64L, guard.residentByteCount())
                assertEquals(0L, guard.retiredByteCount())
                guard.release(resident)
                guard.retire(resident)
                guard.retire(scratch)
                consumer.close()
                assertEquals(128L, physical.liveBytes())
                assertEquals(128L, physical.peakBytes)
                assertEquals(128L, allocator.snapshot().grantedBytes)
                assertEquals(128L, allocator.snapshot().retiredBytes)
                assertEquals(0, physical.recycledCount())
                val contender = allocator.registerConsumer("contender")
                assertTrue(contender.reserve(request(1).copy(ownerId = "contender")) is RenderMemoryAllocator.Reservation.Denied)
                contender.close()
                first.close()
                assertEquals(128L, allocator.snapshot().grantedBytes)
                last.close()
                last.close()
                assertEquals(physical.allocationCount(), physical.recycledCount())
                assertEquals(0L, physical.liveBytes())
                assertEquals(0L, allocator.snapshot().grantedBytes)
                assertEquals(0, allocator.snapshot().leaseCount)
            } finally { first.close(); last.close(); consumer.close() }
        }
    }

    @Test
    fun pdfCloseKeepsAllocatedInFlightOutputUntilLateGuardedRecycle() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File.createTempFile("phase41a-pdf-", ".pdf", context.cacheDir).apply { writeText("injected-worker") }
        val sourceRevision = PdfSourceRevision.from(source)
        val raster = PdfRasterRequest(
            PdfHighTileKey(PdfPageIdentity(-991, source.absolutePath, 0), sourceRevision, PdfScaleBucketId(1000), 0, 0),
            source, 513, 11, 1f,
        )
        val allocator = RenderMemoryAllocator(raster.estimatedBytes)
        val physical = PhysicalOutputs()
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val worker = object : PdfRasterizer {
            override fun rasterize(request: PdfRasterRequest, isCanceled: () -> Boolean): PdfBackendRenderResult {
                val bitmap = physical.allocate(request.widthPx, request.heightPx)
                started.countDown()
                check(finish.await(20, TimeUnit.SECONDS))
                return PdfBackendRenderResult.Success(bitmap) // Deliberately non-cancellable native-like output.
            }
        }
        val coordinator = PdfRenderCoordinator(worker, allocator.capBytes, memoryAllocator = allocator)
        val pass = coordinator.acquireDrawPass()
        try {
            coordinator.publishDemand(PdfTileDemand(1, visibleHigh = listOf(raster)))
            assertTrue(started.await(10, TimeUnit.SECONDS))
            coordinator.close()
            assertEquals(raster.estimatedBytes, physical.liveBytes())
            assertEquals(raster.estimatedBytes, allocator.snapshot().transientBytes)
            assertEquals(0, allocator.snapshot().consumerCount)
            finish.countDown()
            assertTrue(eventually { coordinator.measurementMemory()["inFlightReservedBytes"] == 0L })
            assertEquals(raster.estimatedBytes, allocator.snapshot().retiredBytes)
            assertEquals(physical.liveBytes(), allocator.snapshot().grantedBytes)
            assertEquals(0, physical.recycledCount())
            pass.close()
            assertEquals(1, physical.allocationCount())
            assertEquals(1, physical.recycledCount())
            assertEquals(raster.estimatedBytes, physical.peakBytes)
            assertEquals(0L, allocator.snapshot().grantedBytes)
            assertEquals(0, allocator.snapshot().leaseCount)
        } finally { finish.countDown(); pass.close(); coordinator.close(); source.delete() }
    }

    @Test
    fun historyCloseKeepsAllocatedInFlightOutputUntilLateGuardedRecycle() {
        val content = HistoryContentIdentity(-992, "test", 1, 1, emptyList(), 1)
        val rect = HistoryRect(0f, 0f, 513f, 11f)
        val page = HistoryPageIdentity(content, -992, 0, rect)
        val raster = HistoryRasterRequest(
            HistoryHighKey(page, HistoryScaleBucketId(1000), 0, 0), HistoryPageSnapshot(page, emptyList()),
            rect, rect, 513, 11, HistoryPixelRect(0, 0, 513, 11), 1f,
            HistoryRasterPriority.VISIBLE_HIGH, HistoryCompletionStamp(1, 1, 1, content.noteId, "test", null),
        )
        val allocator = RenderMemoryAllocator(raster.estimatedBytes)
        val physical = PhysicalOutputs()
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val worker = HistoryRasterizer { request, _ ->
            val bitmap = physical.allocate(request.widthPx, request.heightPx)
            started.countDown()
            check(finish.await(20, TimeUnit.SECONDS))
            HistoryRasterResult.Success(bitmap, emptySet())
        }
        val coordinator = HistoryRenderCoordinator(worker, allocator.capBytes, allocator.capBytes, memoryAllocator = allocator)
        val pass = coordinator.acquireDrawPass()
        try {
            coordinator.publishDemand(HistoryTileDemand(1, 1, content, HistoryScaleBucketId(1000), visibleHigh = listOf(raster)))
            assertTrue(started.await(10, TimeUnit.SECONDS))
            coordinator.close()
            assertEquals(raster.estimatedBytes, physical.liveBytes())
            assertEquals(raster.estimatedBytes, allocator.snapshot().transientBytes)
            assertEquals(0, allocator.snapshot().consumerCount)
            finish.countDown()
            assertTrue(eventually { coordinator.measurementMemory()["inFlightReservedBytes"] == 0L })
            assertEquals(raster.estimatedBytes, allocator.snapshot().retiredBytes)
            assertEquals(physical.liveBytes(), allocator.snapshot().grantedBytes)
            assertEquals(0, physical.recycledCount())
            pass.close()
            assertEquals(1, physical.allocationCount())
            assertEquals(1, physical.recycledCount())
            assertEquals(raster.estimatedBytes, physical.peakBytes)
            assertEquals(0L, allocator.snapshot().grantedBytes)
            assertEquals(0, allocator.snapshot().leaseCount)
        } finally { finish.countDown(); pass.close(); coordinator.close() }
    }

    /** Independent test-only physical observations, never derived from allocator/guard counters. */
    private class PhysicalOutputs {
        private val bitmaps = ArrayList<Bitmap>()
        var peakBytes = 0L
            private set
        @Synchronized fun allocate(width: Int, height: Int): Bitmap {
            val bitmap = RenderBitmapAllocation.create(width, height)
            bitmaps += bitmap
            peakBytes = maxOf(peakBytes, liveBytes())
            return bitmap
        }
        @Synchronized fun liveBytes(): Long = bitmaps.filterNot { it.isRecycled }.sumOf { it.allocationByteCount.toLong() }
        @Synchronized fun allocationCount(): Int = bitmaps.size
        @Synchronized fun recycledCount(): Int = bitmaps.count { it.isRecycled }
    }

    private fun request(bytes: Long) = RenderMemoryAllocator.Request(
        "lifetime-owner", "test-pane", null, RenderMemoryAllocator.ResourceKind.SCRATCH,
        RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH, null, 1, bytes, tag = "test-output",
    )

    private fun eventually(condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            Thread.sleep(10)
        }
        return condition()
    }
}
