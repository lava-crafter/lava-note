package com.lavacrafter.notes.ink.image

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun lowerCachedRasterRemainsReadableWhileHigherTargetDecodes() {
        val decoder = FakeDecoder(blockSecond = true)
        val coordinator = coordinator(decoder)
        val low = request("images/photo.png", 128)
        val high = request("images/photo.png", 256)
        try {
            coordinator.publishDemand(ImageDemand(1L, listOf(low)))
            assertTrue(eventually { coordinator.bestCachedBitmap(low.key.sourceKey, low.key.bucket) != null })
            coordinator.publishDemand(ImageDemand(2L, listOf(high)))
            assertTrue(decoder.secondStarted.await(2, TimeUnit.SECONDS))

            assertTrue(coordinator.bestCachedBitmap(high.key.sourceKey, high.key.bucket)?.actualMaxDimensionPx == 128)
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
            assertTrue(coordinator.bestCachedBitmap(cached.key.sourceKey, cached.key.bucket) != null)
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun detachClearsQueuedWorkWhileInflightDecodeMayPopulateCache() {
        val decoder = FakeDecoder(blockFirst = true)
        val coordinator = coordinator(decoder)
        val inflight = request("images/inflight.png", 128)
        val queued = request("images/queued.png", 128)
        try {
            coordinator.publishDemand(ImageDemand(1L, listOf(inflight, queued)))
            assertTrue(decoder.firstStarted.await(2, TimeUnit.SECONDS))
            coordinator.clearDemand()
            decoder.releaseFirst.countDown()

            assertTrue(eventually { coordinator.snapshot().cacheEntryCount == 1 })
            assertEquals(listOf(inflight.key), decoder.calledKeys.toList())
            assertTrue(coordinator.bestCachedBitmap(inflight.key.sourceKey, inflight.key.bucket) != null)
            assertNull(coordinator.bestCachedBitmap(queued.key.sourceKey, queued.key.bucket))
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

            assertTrue(eventually { coordinator.bestCachedBitmap(fresh.key.sourceKey, fresh.key.bucket) != null })
            assertEquals(listOf(old.key, fresh.key), decoder.calledKeys.toList())
            assertNull(coordinator.bestCachedBitmap(old.key.sourceKey, old.key.bucket))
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
        val second = request("images/second.png", 128)
        val third = request("images/third.png", 128)
        try {
            coordinator.publishDemand(ImageDemand(1L, listOf(first, second, third)))
            assertTrue(eventually { coordinator.snapshot().cacheEntryCount == 3 })
            val before = coordinator.snapshot().cacheBytes
            coordinator.clearDemand()
            coordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)

            assertTrue(coordinator.snapshot().cacheBytes < before)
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
            assertTrue(eventually { coordinator.bestCachedBitmap(later.key.sourceKey, later.key.bucket) != null })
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
            assertTrue(eventually { coordinator.bestCachedBitmap(low.key.sourceKey, low.key.bucket) != null })

            coordinator.publishDemand(ImageDemand(2L, listOf(high)))
            Thread.sleep(50L)

            assertEquals(1, decoder.calls.get())
            assertTrue(coordinator.bestCachedBitmap(high.key.sourceKey, high.key.bucket)?.isFullSource == true)
        } finally {
            coordinator.close()
        }
    }

    private fun coordinator(
        decoder: FakeDecoder,
        onReady: (ImageResourceReady) -> Unit = {},
    ) = ImageRenderCoordinator(decoder, cacheBytes = 256L * 1024L, onResourceReady = onReady)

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
                return ImageDecodeResult.Success(
                    bitmap = Bitmap.createBitmap(
                        request.key.bucket.maxDimensionPx,
                        request.key.bucket.maxDimensionPx,
                        Bitmap.Config.ARGB_8888,
                    ),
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
