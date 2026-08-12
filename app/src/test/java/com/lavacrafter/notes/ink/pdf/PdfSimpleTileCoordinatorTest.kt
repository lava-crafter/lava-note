package com.lavacrafter.notes.ink.pdf

import android.graphics.Bitmap
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfSimpleTileCoordinatorTest {
    private lateinit var source: File
    private lateinit var revision: PdfSourceRevision
    private lateinit var identity: PdfPageIdentity

    @Before
    fun setUp() {
        source = File.createTempFile("simple-coordinator", ".pdf").apply { writeText("fixture") }
        revision = PdfSourceRevision.from(source)
        identity = PdfPageIdentity(1L, source.absolutePath, 0)
    }

    @After
    fun tearDown() {
        source.delete()
    }

    @Test
    fun repeatedDemandForSameKeyProducesOneNativeRaster() {
        val rasterizer = FakeRasterizer()
        val coordinator = coordinator(rasterizer)
        val high = highRequest(0)
        try {
            repeat(100) { revisionNumber ->
                coordinator.publishDemand(PdfSimpleTileDemand(revisionNumber.toLong(), visibleHigh = listOf(high)))
            }

            assertTrue(eventually { coordinator.state(high.key) == PdfRasterState.CACHED })
            assertEquals(1, rasterizer.callCount.get())
            assertNotNull(coordinator.getHigh(high.key as PdfHighTileKey))
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun inFlightKeySurvivesGenerationChangeWhenStillDemanded() {
        val rasterizer = FakeRasterizer(blockFirst = true)
        val coordinator = coordinator(rasterizer)
        val high = highRequest(0)
        try {
            coordinator.publishDemand(PdfSimpleTileDemand(1L, visibleHigh = listOf(high)))
            assertTrue(rasterizer.firstStarted.await(2, TimeUnit.SECONDS))

            coordinator.publishDemand(PdfSimpleTileDemand(2L, visibleHigh = listOf(high)))
            rasterizer.releaseFirst.countDown()

            assertTrue(eventually { coordinator.state(high.key) == PdfRasterState.CACHED })
            assertEquals(1, rasterizer.callCount.get())
        } finally {
            rasterizer.releaseFirst.countDown()
            coordinator.close()
        }
    }

    @Test
    fun staleQueuedGuardDropsBeforeNativeCall() {
        val rasterizer = FakeRasterizer(blockFirst = true)
        val coordinator = coordinator(rasterizer)
        val base = baseRequest()
        val guard = highRequest(0)
        try {
            coordinator.publishDemand(PdfSimpleTileDemand(1L, visibleBase = listOf(base), guardHigh = listOf(guard)))
            assertTrue(rasterizer.firstStarted.await(2, TimeUnit.SECONDS))
            coordinator.publishDemand(PdfSimpleTileDemand(2L, visibleBase = listOf(base)))
            rasterizer.releaseFirst.countDown()

            assertTrue(eventually { coordinator.state(base.key) == PdfRasterState.CACHED })
            Thread.sleep(50L)
            assertEquals(listOf(base.key), rasterizer.calls.toList())
            assertEquals(PdfRasterState.ABSENT, coordinator.state(guard.key))
        } finally {
            rasterizer.releaseFirst.countDown()
            coordinator.close()
        }
    }

    @Test
    fun visibleWorkRunsBeforeGuardAndCompletionPumpsNext() {
        val rasterizer = FakeRasterizer()
        val coordinator = coordinator(rasterizer)
        val visible = highRequest(0)
        val guard = highRequest(1)
        try {
            coordinator.publishDemand(PdfSimpleTileDemand(1L, visibleHigh = listOf(visible), guardHigh = listOf(guard)))

            assertTrue(eventually { coordinator.state(guard.key) == PdfRasterState.CACHED })
            assertEquals(listOf(visible.key, guard.key), rasterizer.calls.toList())
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun completionEmitsReadyOnlyForCurrentVisibleKey() {
        val rasterizer = FakeRasterizer()
        val coordinator = coordinator(rasterizer)
        val visible = highRequest(0)
        val guard = highRequest(1)
        val events = Collections.synchronizedList(mutableListOf<PdfSimpleResourceReady>())
        coordinator.addOnResourceReadyListener(events::add)
        try {
            coordinator.publishDemand(PdfSimpleTileDemand(42L, visibleHigh = listOf(visible), guardHigh = listOf(guard)))

            assertTrue(eventually { coordinator.state(guard.key) == PdfRasterState.CACHED })
            assertEquals(listOf(PdfSimpleResourceReady(visible.key, 42L)), events.toList())
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun oldRevisionCompletionIsRetiredAndNeverAdmitted() {
        val rasterizer = FakeRasterizer(blockFirst = true, honorCancellation = false)
        val coordinator = coordinator(rasterizer)
        val old = highRequest(0)
        try {
            coordinator.publishDemand(PdfSimpleTileDemand(1L, visibleHigh = listOf(old)))
            assertTrue(rasterizer.firstStarted.await(2, TimeUnit.SECONDS))
            source.appendText("changed")
            val freshRevision = PdfSourceRevision.from(source)
            val freshKey = (old.key as PdfHighTileKey).copy(sourceRevision = freshRevision)
            val fresh = old.copy(key = freshKey)
            coordinator.publishDemand(PdfSimpleTileDemand(2L, visibleHigh = listOf(fresh)))
            rasterizer.releaseFirst.countDown()

            assertTrue(eventually { coordinator.state(freshKey) == PdfRasterState.CACHED })
            assertNull(coordinator.getHigh(old.key))
            assertEquals(2, rasterizer.callCount.get())
        } finally {
            rasterizer.releaseFirst.countDown()
            coordinator.close()
        }
    }

    @Test
    fun renderErrorUsesEventDrivenCooldownWithoutTimerRetry() {
        var now = 1_000L
        val rasterizer = FakeRasterizer(results = ArrayDeque(listOf(PdfBackendRenderResult.RenderError())))
        val coordinator = coordinator(rasterizer, uptime = { now })
        val high = highRequest(0)
        try {
            coordinator.publishDemand(PdfSimpleTileDemand(1L, visibleHigh = listOf(high)))
            assertTrue(eventually { coordinator.failure(high.key) != null })
            repeat(10) { coordinator.publishDemand(PdfSimpleTileDemand((it + 2).toLong(), visibleHigh = listOf(high))) }
            Thread.sleep(50L)
            assertEquals(1, rasterizer.callCount.get())

            now += PdfSimpleTileCoordinator.DEFAULT_FAILURE_COOLDOWN_MS
            coordinator.publishDemand(PdfSimpleTileDemand(20L, visibleHigh = listOf(high)))
            assertTrue(eventually { coordinator.state(high.key) == PdfRasterState.CACHED })
            assertEquals(2, rasterizer.callCount.get())
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun invalidSourceIsTerminalForRevision() {
        val rasterizer = FakeRasterizer(
            results = ArrayDeque(listOf(PdfBackendRenderResult.InvalidSourceOrPage)),
        )
        val coordinator = coordinator(rasterizer)
        val first = highRequest(0)
        val second = highRequest(1)
        try {
            coordinator.publishDemand(PdfSimpleTileDemand(1L, visibleHigh = listOf(first, second)))
            assertTrue(eventually { coordinator.failure(first.key)?.terminal == true })
            repeat(10) { coordinator.publishDemand(PdfSimpleTileDemand((it + 2).toLong(), visibleHigh = listOf(first, second))) }
            Thread.sleep(50L)
            assertEquals(1, rasterizer.callCount.get())
            assertFalse(rasterizer.calls.contains(second.key))
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun oomTriggersAtMostOnePressureReplanPerDemandRevision() {
        val events = Collections.synchronizedList(mutableListOf<PdfSimplePressureReplan>())
        val rasterizer = FakeRasterizer(
            results = ArrayDeque(listOf(PdfBackendRenderResult.OutOfMemory, PdfBackendRenderResult.OutOfMemory)),
        )
        val coordinator = coordinator(rasterizer, cooldownMs = 0L, onPressure = events::add)
        val high = highRequest(0, PdfScaleBucketId(2_440))
        try {
            coordinator.publishDemand(PdfSimpleTileDemand(1L, visibleHigh = listOf(high)))
            assertTrue(eventually { events.size == 1 })
            repeat(5) { coordinator.publishDemand(PdfSimpleTileDemand(1L, visibleHigh = listOf(high))) }
            Thread.sleep(50L)

            assertEquals(1, rasterizer.callCount.get())
            assertEquals(1, events.size)
            assertEquals(PdfScaleBucketId(1_952), events.single().suggestedScaleBucket)
            assertEquals(1, coordinator.snapshot().pressureReplanCount)
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun pressureReplanStopsOtherHighWorkUntilDemandIsRepublished() {
        val events = Collections.synchronizedList(mutableListOf<PdfSimplePressureReplan>())
        val rasterizer = FakeRasterizer(
            results = ArrayDeque(listOf(PdfBackendRenderResult.OutOfMemory)),
        )
        val coordinator = coordinator(rasterizer, cooldownMs = 0L, onPressure = events::add)
        val first = highRequest(0, PdfScaleBucketId(2_440))
        val second = highRequest(1, PdfScaleBucketId(2_440))
        try {
            coordinator.publishDemand(PdfSimpleTileDemand(1L, visibleHigh = listOf(first, second)))
            assertTrue(eventually { events.size == 1 })
            Thread.sleep(50L)

            assertEquals(listOf(first.key), rasterizer.calls.toList())
            assertEquals(PdfRasterState.ABSENT, coordinator.state(second.key))
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun lowerBucketDemandResumesAfterPressureWithoutAdditionalViewportInput() {
        val events = Collections.synchronizedList(mutableListOf<PdfSimplePressureReplan>())
        val rasterizer = FakeRasterizer(
            results = ArrayDeque(listOf(PdfBackendRenderResult.OutOfMemory)),
        )
        val coordinator = coordinator(rasterizer, onPressure = events::add)
        val original = highRequest(0, PdfScaleBucketId(2_440))
        val lowerBucket = PdfScaleBucketId(1_952)
        val replanned = highRequest(0, lowerBucket)
        try {
            coordinator.publishDemand(PdfSimpleTileDemand(10L, visibleHigh = listOf(original)))
            assertTrue(eventually { events.size == 1 })
            assertTrue(coordinator.snapshot().pressureReplanAwaitingRepublish)

            // The renderer/control-plane bridge publishes this fresh lower-bucket demand; no
            // coordinator retry or additional viewport input is needed.
            coordinator.publishDemand(PdfSimpleTileDemand(11L, visibleHigh = listOf(replanned)))

            assertTrue(eventually { coordinator.snapshot().missingVisibleCount == 0 })
            assertEquals(2, rasterizer.callCount.get())
            assertFalse(coordinator.snapshot().pressureReplanAwaitingRepublish)
        } finally {
            coordinator.close()
        }
    }

    private fun coordinator(
        rasterizer: FakeRasterizer,
        uptime: () -> Long = { System.currentTimeMillis() },
        cooldownMs: Long = PdfSimpleTileCoordinator.DEFAULT_FAILURE_COOLDOWN_MS,
        onPressure: (PdfSimplePressureReplan) -> Unit = {},
    ) = PdfSimpleTileCoordinator(
        rasterizer = rasterizer,
        baseCacheBytes = 4L * 1024L * 1024L,
        highCacheBytes = 8L * 1024L * 1024L,
        uptimeMillis = uptime,
        failureCooldownMs = cooldownMs,
        onPressureReplan = onPressure,
    )

    private fun baseRequest(): PdfSimpleRasterRequest = PdfSimpleRasterRequest(
        key = PdfBaseKey(identity, revision),
        sourceFile = source,
        widthPx = 16,
        heightPx = 16,
        renderScale = PDF_BASE_RASTER_SCALE,
    )

    private fun highRequest(
        x: Int,
        bucket: PdfScaleBucketId = PdfScaleBucketId(1_000),
    ): PdfSimpleRasterRequest = PdfSimpleRasterRequest(
        key = PdfHighTileKey(identity, revision, bucket, x, 0),
        sourceFile = source,
        widthPx = 16,
        heightPx = 16,
        renderScale = bucket.rasterScale,
        offsetX = -x * 16f,
    )

    private fun eventually(timeoutMs: Long = 2_000L, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(10L)
        }
        return condition()
    }

    private class FakeRasterizer(
        private val blockFirst: Boolean = false,
        private val honorCancellation: Boolean = true,
        private val results: ArrayDeque<PdfBackendRenderResult> = ArrayDeque(),
    ) : PdfSimpleRasterizer {
        val callCount = AtomicInteger(0)
        val calls: MutableList<PdfRasterKey> = Collections.synchronizedList(mutableListOf())
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(if (blockFirst) 1 else 0)

        override fun rasterize(
            request: PdfSimpleRasterRequest,
            isCanceled: () -> Boolean,
        ): PdfBackendRenderResult {
            val call = callCount.incrementAndGet()
            calls += request.key
            if (call == 1) {
                firstStarted.countDown()
                releaseFirst.await(2, TimeUnit.SECONDS)
            }
            if (honorCancellation && isCanceled()) return PdfBackendRenderResult.StaleOrCanceled
            return synchronized(results) {
                if (results.isEmpty()) {
                    PdfBackendRenderResult.Success(
                        Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888),
                    )
                } else {
                    results.removeFirst()
                }
            }
        }
    }
}
