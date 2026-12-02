// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.image

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import com.lavacrafter.notes.ink.RenderMemoryAllocator
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ImageRenderCoordinatorTest {
    @Test
    fun duplicateDemandDecodesOnceAndCachedRasterPreventsRepeat() {
        val decoder = FakeDecoder()
        val coordinator = coordinator(decoder)
        val request = request("images/photo.png", 128, consumers = setOf("one", "two"))
        try {
            repeat(5) { coordinator.publishDemand(ImageDemand(it.toLong(), listOf(request))) }
            assertTrue(eventually { coordinator.snapshot().cacheEntryCount == 1 })
            coordinator.publishDemand(ImageDemand(6L, listOf(request)))
            Thread.sleep(50L)

            assertEquals(1, decoder.calls.get())
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun staleDemandDoesNotReplaceAllocatorWorkingSet() {
        val allocator = RenderMemoryAllocator(capBytes = 1L * 1024L * 1024L)
        val decoder = FakeDecoder(blockFirst = true)
        val coordinator = ImageRenderCoordinator(
            decoder = decoder,
            cacheBytes = allocator.capBytes,
            memoryAllocator = allocator,
            memoryOwnerId = "image-working-set-test",
        )
        val first = request("images/first.png", 128)
        val second = request("images/second.png", 128)
        try {
            coordinator.publishDemand(ImageDemand(2L, listOf(first, second)))
            assertTrue(decoder.firstStarted.await(2, TimeUnit.SECONDS))
            val beforeStale = allocator.snapshot()

            coordinator.publishDemand(ImageDemand(1L, listOf(first)))

            val afterStale = allocator.snapshot()
            assertEquals(beforeStale.generation, afterStale.generation)
            assertEquals(2L, coordinator.snapshot().demandRevision)
        } finally {
            decoder.releaseFirst.countDown()
            coordinator.close()
        }
    }

    @Test
    fun clearedDemandCannotBeRepublishedAtItsOldRevision() {
        val allocator = RenderMemoryAllocator(capBytes = 1L * 1024L * 1024L)
        val decoder = FakeDecoder(blockFirst = true)
        val coordinator = ImageRenderCoordinator(
            decoder = decoder,
            cacheBytes = allocator.capBytes,
            memoryAllocator = allocator,
            memoryOwnerId = "image-clear-working-set-test",
        )
        val request = request("images/cleared.png", 128)
        try {
            coordinator.publishDemand(ImageDemand(1L, listOf(request)))
            assertTrue(decoder.firstStarted.await(2, TimeUnit.SECONDS))
            coordinator.clearDemand()
            val afterClear = allocator.snapshot()

            coordinator.publishDemand(ImageDemand(1L, listOf(request)))

            val afterStale = allocator.snapshot()
            assertEquals(afterClear.generation, afterStale.generation)
            assertEquals(2L, coordinator.snapshot().demandRevision)

            coordinator.publishDemand(ImageDemand(2L, listOf(request)))
            assertTrue(allocator.snapshot().generation > afterStale.generation)
        } finally {
            decoder.releaseFirst.countDown()
            coordinator.close()
        }
    }

    @Test
    fun lowerCachedRasterRemainsReadableWhileHigherTargetDecodes() {
        val decoder = FakeDecoder(blockSecond = true)
        val coordinator = coordinator(decoder)
        val low = request("images/photo.png", 128)
        val high = request("images/photo.png", 256)
        try {
            coordinator.publishDemand(ImageDemand(1L, listOf(low)))
            assertTrue(eventually { cachedSnapshot(coordinator, low) != null })
            coordinator.publishDemand(ImageDemand(2L, listOf(high)))
            assertTrue(decoder.secondStarted.await(2, TimeUnit.SECONDS))

            assertTrue(cachedSnapshot(coordinator, high)?.actualMaxDimensionPx == 128)
        } finally {
            decoder.releaseSecond.countDown()
            coordinator.close()
        }
    }

    @Test
    fun visibleDemandPromotesAlreadyQueuedPrefetch() {
        val decoder = FakeDecoder(blockFirst = true)
        val coordinator = coordinator(decoder)
        val blocking = request("images/blocking.png", 128)
        val prefetched = request("images/prefetch.png", 128, priority = ImageRasterPriority.NEARBY_PREFETCH)
        val visible = prefetched.copy(priority = ImageRasterPriority.VISIBLE)
        try {
            coordinator.publishDemand(ImageDemand(1L, listOf(blocking, prefetched)))
            assertTrue(decoder.firstStarted.await(2, TimeUnit.SECONDS))
            coordinator.publishDemand(ImageDemand(2L, listOf(blocking, visible)))
            decoder.releaseFirst.countDown()

            assertTrue(eventually { decoder.calledKeys.size >= 2 })
            assertEquals(visible.key, decoder.calledKeys[1])
        } finally {
            decoder.releaseFirst.countDown()
            coordinator.close()
        }
    }

    @Test
    fun newDemandPrunesObsoleteQueuedRequest() {
        val decoder = FakeDecoder(blockFirst = true)
        val coordinator = coordinator(decoder)
        val blocking = request("images/blocking.png", 128)
        val obsolete = request("images/obsolete.png", 128)
        val current = request("images/current.png", 128)
        try {
            coordinator.publishDemand(ImageDemand(1L, listOf(blocking, obsolete)))
            assertTrue(decoder.firstStarted.await(2, TimeUnit.SECONDS))
            coordinator.publishDemand(ImageDemand(2L, listOf(blocking, current)))
            decoder.releaseFirst.countDown()

            assertTrue(eventually { decoder.calledKeys.contains(current.key) })
            assertFalse(decoder.calledKeys.contains(obsolete.key))
        } finally {
            decoder.releaseFirst.countDown()
            coordinator.close()
        }
    }

    @Test
    fun workerNeverRunsMoreThanOneDecodeAndOnlyReportsCurrentConsumers() {
        val decoder = FakeDecoder(blockFirst = true)
        val events = Collections.synchronizedList(mutableListOf<ImageResourceReady>())
        val coordinator = coordinator(decoder, events::add)
        val old = request("images/photo.png", 128, consumers = setOf("old"))
        val current = old.copy(consumerImageIds = setOf("current"))
        try {
            coordinator.publishDemand(ImageDemand(1L, listOf(old)))
            assertTrue(decoder.firstStarted.await(2, TimeUnit.SECONDS))
            coordinator.publishDemand(ImageDemand(2L, listOf(current)))
            decoder.releaseFirst.countDown()

            assertTrue(eventually { events.isNotEmpty() })
            assertEquals(setOf("current"), events.single().consumerImageIds)
            assertEquals(1, decoder.maxConcurrent.get())
        } finally {
            decoder.releaseFirst.countDown()
            coordinator.close()
        }
    }

    @Test
    fun failedDecodeDoesNotBusyLoopAndLaterValidRequestRuns() {
        val decoder = FakeDecoder(failFirst = true)
        val coordinator = coordinator(decoder)
        val failed = request("images/fail.png", 128)
        val cached = request("images/cached.png", 128)
        try {
            coordinator.publishDemand(ImageDemand(1L, listOf(failed)))
            assertTrue(eventually { decoder.calls.get() == 1 })
            Thread.sleep(50L)
            assertEquals(1, decoder.calls.get())

            coordinator.publishDemand(ImageDemand(2L, listOf(cached)))
            assertTrue(eventually { coordinator.snapshot().cacheEntryCount == 1 })
            assertEquals(listOf(failed.key, cached.key), decoder.calledKeys.toList())
            coordinator.clearDemand()
            assertTrue(cachedSnapshot(coordinator, cached) != null)
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun detachClearsQueuedWorkAndRejectsInflightStaleDecode() {
        val decoder = FakeDecoder(blockFirst = true)
        val coordinator = coordinator(decoder)
        val inflight = request("images/inflight.png", 128)
        val queued = request("images/queued.png", 128)
        try {
            coordinator.publishDemand(ImageDemand(1L, listOf(inflight, queued)))
            assertTrue(decoder.firstStarted.await(2, TimeUnit.SECONDS))
            coordinator.clearDemand()
            decoder.releaseFirst.countDown()

            assertTrue(eventually { decoder.decodedBitmaps.singleOrNull()?.isRecycled == true })
            assertEquals(listOf(inflight.key), decoder.calledKeys.toList())
            assertEquals(0, coordinator.snapshot().cacheEntryCount)
            assertNull(cachedSnapshot(coordinator, inflight))
            assertNull(cachedSnapshot(coordinator, queued))
            assertTrue(decoder.decodedBitmaps.single().isRecycled)
        } finally {
            decoder.releaseFirst.countDown()
            coordinator.close()
        }
    }

    @Test
    fun cacheClearDoesNotLeaveNewDemandBlockedBehindOldInflightDecode() {
        val decoder = FakeDecoder(blockFirst = true)
        val coordinator = coordinator(decoder)
        val old = request("images/old.png", 128)
        val fresh = request("images/fresh.png", 128)
        try {
            coordinator.publishDemand(ImageDemand(1L, listOf(old)))
            assertTrue(decoder.firstStarted.await(2, TimeUnit.SECONDS))
            coordinator.clear()
            coordinator.publishDemand(ImageDemand(3L, listOf(fresh)))
            decoder.releaseFirst.countDown()

            assertTrue(eventually { cachedSnapshot(coordinator, fresh) != null })
            assertEquals(listOf(old.key, fresh.key), decoder.calledKeys.toList())
            assertNull(cachedSnapshot(coordinator, old))
            assertTrue(decoder.decodedBitmaps.first().isRecycled)
        } finally {
            decoder.releaseFirst.countDown()
            coordinator.close()
        }
    }

    @Test
    fun trimReducesResidentBytes() {
        val decoder = FakeDecoder()
        val coordinator = coordinator(decoder)
        val first = request("images/first.png", 128)
        val second = request("images/second.png", 128, priority = ImageRasterPriority.NEARBY_PREFETCH)
        val third = request("images/third.png", 128, priority = ImageRasterPriority.NEARBY_PREFETCH)
        try {
            coordinator.publishDemand(ImageDemand(1L, listOf(first, second, third)))
            assertTrue(eventually { coordinator.snapshot().cacheEntryCount == 3 })
            val before = coordinator.snapshot().cacheBytes
            val decodeCalls = decoder.calls.get()
            coordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)

            assertTrue(coordinator.snapshot().cacheBytes < before)
            assertTrue(cachedSnapshot(coordinator, first) != null)
            Thread.sleep(100L)
            assertEquals(decodeCalls, decoder.calls.get())
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun runningLowReleasesImagesOutsideDemandAndCriticalKeepsOnlyVisible() {
        val decoder = FakeDecoder()
        val coordinator = coordinator(decoder)
        val old = request("images/old.png", 16)
        val visible = request("images/visible.png", 16)
        val nearby = request("images/nearby.png", 16, priority = ImageRasterPriority.NEARBY_PREFETCH)
        try {
            coordinator.publishDemand(ImageDemand(1L, listOf(old)))
            assertTrue(eventually { cachedSnapshot(coordinator, old) != null })
            coordinator.publishDemand(ImageDemand(2L, listOf(visible, nearby)))
            assertTrue(eventually { coordinator.snapshot().cacheEntryCount == 3 })

            coordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            assertNull(cachedSnapshot(coordinator, old))
            assertNotNull(cachedSnapshot(coordinator, visible))
            assertNotNull(cachedSnapshot(coordinator, nearby))

            coordinator.publishDemand(ImageDemand(3L, listOf(visible, nearby)))
            coordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
            assertNull(cachedSnapshot(coordinator, nearby))
            assertNotNull(cachedSnapshot(coordinator, visible))
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun repeatedForegroundTrimsWithoutANewDemandKeepTheVisibleImage() {
        val coordinator = coordinator(FakeDecoder())
        val visible = request("images/visible.png", 16)
        val nearby = request("images/nearby.png", 16, priority = ImageRasterPriority.NEARBY_PREFETCH)
        try {
            coordinator.publishDemand(ImageDemand(1L, listOf(visible, nearby)))
            assertTrue(eventually { coordinator.snapshot().cacheEntryCount == 2 })

            coordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            coordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            assertNotNull(cachedSnapshot(coordinator, visible))
            assertNotNull(cachedSnapshot(coordinator, nearby))

            coordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
            coordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
            assertNotNull(cachedSnapshot(coordinator, visible))
            assertNull(cachedSnapshot(coordinator, nearby))
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun foregroundTrimLetsAVisibleDecodeFinishAndDoesNotDecodeReleasedPrefetchBack() {
        val decoder = FakeDecoder(blockSecond = true)
        val coordinator = coordinator(decoder, cacheBytes = 100_000L)
        val nearby = request("images/nearby.png", 128, priority = ImageRasterPriority.NEARBY_PREFETCH)
        val visible = request("images/visible.png", 16)
        try {
            coordinator.publishDemand(ImageDemand(1L, listOf(nearby)))
            assertTrue(eventually { cachedSnapshot(coordinator, nearby) != null })
            coordinator.publishDemand(ImageDemand(2L, listOf(visible, nearby)))
            assertTrue(decoder.secondStarted.await(2, TimeUnit.SECONDS))

            coordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            assertNull("The prefetch does not fit half the budget", cachedSnapshot(coordinator, nearby))
            decoder.releaseSecond.countDown()

            assertTrue(eventually { cachedSnapshot(coordinator, visible) != null })
            Thread.sleep(100L)
            assertEquals(2, decoder.calls.get())
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun runningLowReleasesEveryImageOfAPaneWithoutDemand() {
        val coordinator = coordinator(FakeDecoder())
        val visible = request("images/visible.png", 16)
        try {
            coordinator.publishDemand(ImageDemand(1L, listOf(visible)))
            assertTrue(eventually { cachedSnapshot(coordinator, visible) != null })

            coordinator.clearDemand()
            coordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)

            assertEquals(0, coordinator.snapshot().cacheEntryCount)
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun aggressiveTrimClearsDemandAndCacheThenLaterDemandCanDecode() {
        val decoder = FakeDecoder()
        val coordinator = coordinator(decoder)
        val initial = request("images/initial.png", 128)
        val later = request("images/later.png", 128)
        try {
            coordinator.publishDemand(ImageDemand(1L, listOf(initial)))
            assertTrue(eventually { coordinator.snapshot().cacheEntryCount == 1 })

            coordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)

            assertEquals(0, coordinator.snapshot().cacheEntryCount)
            assertEquals(0, coordinator.snapshot().queuedCount)
            coordinator.publishDemand(ImageDemand(3L, listOf(later)))
            assertTrue(eventually { cachedSnapshot(coordinator, later) != null })
            assertEquals(listOf(initial.key, later.key), decoder.calledKeys.toList())
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun fullSourceRasterSatisfiesLaterHigherZoomDemandWithoutAnotherDecode() {
        val decoder = FakeDecoder(fullSourceFirst = true)
        val coordinator = coordinator(decoder)
        val low = request("images/small-source.png", 128)
        val high = request("images/small-source.png", 512)
        try {
            coordinator.publishDemand(ImageDemand(1L, listOf(low)))
            assertTrue(eventually { cachedSnapshot(coordinator, low) != null })

            coordinator.publishDemand(ImageDemand(2L, listOf(high)))
            Thread.sleep(50L)

            assertEquals(1, decoder.calls.get())
            assertTrue(cachedSnapshot(coordinator, high)?.isFullSource == true)
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun repeatedMemoryCallbacksDoNotAdvancePastNextExternalDemandRevision() {
        val decoder = FakeDecoder()
        val coordinator = coordinator(decoder)
        val initial = request("images/initial.png", 128)
        val later = request("images/later.png", 128)
        try {
            coordinator.publishDemand(ImageDemand(1L, listOf(initial)))
            assertTrue(eventually { cachedSnapshot(coordinator, initial) != null })

            coordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            coordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            coordinator.publishDemand(ImageDemand(2L, listOf(later)))

            assertTrue(eventually { cachedSnapshot(coordinator, later) != null })
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun rejectedPrefetchIsNotDecodedAgainOnEveryMotionRevision() {
        val decoder = FakeDecoder()
        val coordinator = coordinator(decoder, cacheBytes = 128L * 128L * 4L)
        val visible = request("images/visible.png", 128)
        val oversizedPrefetch = request(
            "images/prefetch.png",
            256,
            priority = ImageRasterPriority.NEARBY_PREFETCH,
        )
        try {
            coordinator.publishDemand(ImageDemand(1L, listOf(visible, oversizedPrefetch)))
            assertTrue(eventually { decoder.calls.get() == 2 })
            coordinator.publishDemand(ImageDemand(2L, listOf(visible, oversizedPrefetch)))
            Thread.sleep(100L)

            assertEquals(2, decoder.calls.get())
            assertTrue(decoder.decodedBitmaps.last().isRecycled)
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun newlyVisibleSourceRebalancesFormerSingleImageRasterWithoutBlankingEitherSource() {
        val decoder = FakeDecoder()
        val coordinator = coordinator(decoder, cacheBytes = 300L * 1024L)
        val formerSingle = request("images/first.png", 256)
        val balancedFirst = request("images/first.png", 96)
        val entering = request("images/second.png", 96)
        try {
            coordinator.publishDemand(ImageDemand(1L, listOf(formerSingle)))
            assertTrue(eventually { cachedSnapshot(coordinator, formerSingle)?.actualMaxDimensionPx == 256 })

            coordinator.publishDemand(ImageDemand(2L, listOf(balancedFirst, entering)))

            assertTrue(eventually {
                cachedSnapshot(coordinator, balancedFirst)?.actualMaxDimensionPx == 96 &&
                    cachedSnapshot(coordinator, entering)?.actualMaxDimensionPx == 96
            })
            assertEquals(3, decoder.calls.get())
            assertTrue(decoder.decodedBitmaps.first().isRecycled)
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun removedInflightDemandReleasesAllocatorReservation() {
        val allocator = RenderMemoryAllocator(capBytes = 1L * 1024L * 1024L)
        val decoder = FakeDecoder(blockFirst = true)
        val coordinator = ImageRenderCoordinator(
            decoder = decoder,
            cacheBytes = allocator.capBytes,
            memoryAllocator = allocator,
            memoryOwnerId = "image-stale-test",
        )
        val inflight = request("images/stale.png", 128)
        try {
            coordinator.publishDemand(ImageDemand(1L, listOf(inflight)))
            assertTrue(decoder.firstStarted.await(2, TimeUnit.SECONDS))
            assertEquals(inflight.estimatedMaximumBytes, allocator.snapshot().transientBytes)

            coordinator.publishDemand(ImageDemand.empty(2L))
            decoder.releaseFirst.countDown()

            assertTrue(eventually { allocator.snapshot().grantedBytes == 0L })
            assertTrue(decoder.decodedBitmaps.single().isRecycled)
            assertEquals(0, coordinator.snapshot().cacheEntryCount)
        } finally {
            decoder.releaseFirst.countDown()
            coordinator.close()
        }
    }

    @Test
    fun sameKeyReplacementReleasesOldBitmapLeaseByIdentity() {
        val allocator = RenderMemoryAllocator(capBytes = 1L * 1024L * 1024L)
        val decoder = FakeDecoder()
        val coordinator = ImageRenderCoordinator(
            decoder = decoder,
            cacheBytes = allocator.capBytes,
            memoryAllocator = allocator,
            memoryOwnerId = "image-replacement-test",
        )
        val request = request("images/replaced.png", 128)
        try {
            coordinator.publishDemand(ImageDemand(1L, listOf(request)))
            assertTrue(eventually { coordinator.snapshot().cacheEntryCount == 1 })
            val first = decoder.decodedBitmaps.single()
            first.recycle()

            coordinator.publishDemand(ImageDemand(2L, listOf(request)))

            assertTrue(eventually { decoder.calls.get() == 2 && coordinator.snapshot().cacheEntryCount == 1 })
            assertTrue(eventually {
                val snapshot = allocator.snapshot()
                snapshot.residentBytes == coordinator.snapshot().cacheBytes &&
                    snapshot.shadowResidentDeltaBytes == 0L
            })
        } finally {
            coordinator.close()
        }
        // close stops admission, but an already dispatched decode still owns its reservation.
        assertTrue(eventually { allocator.snapshot().grantedBytes == 0L })
        assertTrue(decoder.decodedBitmaps.all { it.isRecycled })
    }

    private fun coordinator(
        decoder: FakeDecoder,
        onReady: (ImageResourceReady) -> Unit = {},
        cacheBytes: Long = 256L * 1024L,
    ) = ImageRenderCoordinator(decoder, cacheBytes = cacheBytes, onResourceReady = onReady)

    private fun cachedSnapshot(
        coordinator: ImageRenderCoordinator,
        request: ImageRasterRequest,
    ): ImageBitmapSnapshot? = coordinator.acquireBestCachedBitmap(request.key.sourceKey, request.key.bucket)
        ?.use { it.snapshot }

    private fun request(
        path: String,
        bucket: Int,
        consumers: Set<String> = setOf("image"),
        priority: ImageRasterPriority = ImageRasterPriority.VISIBLE,
    ): ImageRasterRequest {
        val source = ImageSourceKey.of(1L, path)
        return ImageRasterRequest(
            key = ImageRasterKey(source, ImageRasterBucket(bucket)),
            sourcePath = path,
            noteId = 1L,
            fileStore = null,
            consumerImageIds = consumers,
            priority = priority,
        )
    }

    private fun eventually(timeoutMs: Long = 2_000L, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(10L)
        }
        return condition()
    }

    private class FakeDecoder(
        private val blockFirst: Boolean = false,
        private val blockSecond: Boolean = false,
        private val failFirst: Boolean = false,
        private val fullSourceFirst: Boolean = false,
    ) : ImageBitmapDecoder {
        val calls = AtomicInteger(0)
        val concurrent = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val calledKeys = Collections.synchronizedList(mutableListOf<ImageRasterKey>())
        val decodedBitmaps = Collections.synchronizedList(mutableListOf<Bitmap>())
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(if (blockFirst) 1 else 0)
        val secondStarted = CountDownLatch(1)
        val releaseSecond = CountDownLatch(if (blockSecond) 1 else 0)

        override fun decode(request: ImageRasterRequest): ImageDecodeResult {
            val call = calls.incrementAndGet()
            calledKeys += request.key
            val active = concurrent.incrementAndGet()
            maxConcurrent.updateAndGet { maxOf(it, active) }
            try {
                if (call == 1) {
                    firstStarted.countDown()
                    releaseFirst.await(2, TimeUnit.SECONDS)
                    if (failFirst) return ImageDecodeResult.Failure
                }
                if (call == 2) {
                    secondStarted.countDown()
                    releaseSecond.await(2, TimeUnit.SECONDS)
                }
                val bitmap = Bitmap.createBitmap(
                    request.key.bucket.maxDimensionPx,
                    request.key.bucket.maxDimensionPx,
                    Bitmap.Config.ARGB_8888,
                )
                decodedBitmaps += bitmap
                return ImageDecodeResult.Success(
                    bitmap = bitmap,
                    sourceWidthPx = request.key.bucket.maxDimensionPx,
                    sourceHeightPx = request.key.bucket.maxDimensionPx,
                    isFullSource = fullSourceFirst && call == 1,
                )
            } finally {
                concurrent.decrementAndGet()
            }
        }
    }
}
