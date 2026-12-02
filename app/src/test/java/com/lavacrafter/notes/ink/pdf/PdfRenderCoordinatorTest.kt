// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.pdf

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import com.lavacrafter.notes.ink.RenderMemoryAllocator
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
class PdfRenderCoordinatorTest {
    private lateinit var source: File
    private lateinit var revision: PdfSourceRevision
    private lateinit var identity: PdfPageIdentity

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test
    fun partialCanvasClipKeepsUndrawnOldContributionProtected() {
        val page = PdfPageTileRect(0f, 0f, 64f, 64f)
        val old = PdfRasterRequest.highTile(PdfHighTileKey(identity, revision, PdfScaleBucketId(1_000), 0, 0, 64), source, page)
        val replacement = PdfRasterRequest.highTile(PdfHighTileKey(identity, revision, PdfScaleBucketId(2_000), 0, 0, 128), source, page)
        val coordinator = PdfRenderCoordinator(object : PdfRasterizer {
            override fun rasterize(request: PdfRasterRequest, isCanceled: () -> Boolean): PdfBackendRenderResult =
                PdfBackendRenderResult.Success(Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888))
        }, 64L * 64 * 4 + 128L * 128 * 4)
        val output = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            coordinator.publishDemand(PdfTileDemand(1, visibleHigh = listOf(old)))
            assertTrue(eventually { coordinator.state(old.key) == PdfRasterState.CACHED })
            coordinator.selectPresentation(1, identity, revision, page, page)
            coordinator.publishDemand(PdfTileDemand(2, visibleHigh = listOf(replacement)))
            assertTrue(eventually { coordinator.state(replacement.key) == PdfRasterState.CACHED })
            val canvas = android.graphics.Canvas(output)
            canvas.clipRect(0f, 0f, 32f, 64f)
            val regions = com.lavacrafter.notes.ink.pdfClippedDrawRegions(canvas,
                android.graphics.RectF(0f, 0f, 64f, 64f), android.graphics.RectF(0f, 0f, 64f, 64f), emptyList())
            assertEquals(listOf(com.lavacrafter.notes.performance.QualityRect(0.0, 0.0, 32.0, 64.0)), regions)
            val token = coordinator.selectPresentation(2, identity, revision, page, page)!!
            val before = coordinator.displayProtectedBytes()
            coordinator.acknowledgePresentationRegions(token, listOf(PdfRenderCoordinator.PresentationDraw(replacement.key, regions)))
            assertEquals("undrawn right half cannot retire the old display", before, coordinator.displayProtectedBytes())
            val full = coordinator.selectPresentation(2, identity, revision, page, page)!!
            coordinator.acknowledgePresentationRegions(full, listOf(PdfRenderCoordinator.PresentationDraw(replacement.key,
                listOf(com.lavacrafter.notes.performance.QualityRect(0.0, 0.0, 64.0, 64.0)))))
            assertTrue(coordinator.displayProtectedBytes() < before)
        } finally { coordinator.close(); output.recycle() }
    }

    /**
     * Duplicated pages present one source page, so they share an identity but show different
     * regions. One page's acknowledgement must not retire what its sibling still displays.
     */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test
    fun acknowledgingOnePageDoesNotRetireTilesASiblingPageStillShows() {
        val page = PdfPageTileRect(0f, 0f, 64f, 128f)
        val tiles = (0..1).map { y -> PdfRasterRequest.highTile(
            PdfHighTileKey(identity, revision, PdfScaleBucketId(1_000), 0, y, 64), source, page) }
        val top = PdfPageTileRect(0f, 0f, 64f, 64f)
        val bottom = PdfPageTileRect(0f, 64f, 64f, 128f)
        val coordinator = PdfRenderCoordinator(object : PdfRasterizer {
            override fun rasterize(request: PdfRasterRequest, isCanceled: () -> Boolean): PdfBackendRenderResult =
                PdfBackendRenderResult.Success(Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888))
        }, 64L * 64 * 4 * 4)
        try {
            coordinator.publishDemand(PdfTileDemand(1, visibleHigh = tiles))
            assertTrue(eventually { tiles.all { coordinator.state(it.key) == PdfRasterState.CACHED } })
            val pageA = coordinator.selectPresentation(1, identity, revision, page, top, owner = "A")!!
            val pageB = coordinator.selectPresentation(1, identity, revision, page, bottom, owner = "B")!!
            val bothShown = coordinator.displayProtectedBytes()
            assertEquals(2 * 64L * 64 * 4, bothShown)

            coordinator.acknowledgePresentationRegions(pageA, listOf(PdfRenderCoordinator.PresentationDraw(
                tiles[0].key, listOf(com.lavacrafter.notes.performance.QualityRect(0.0, 0.0, 64.0, 64.0)))))
            assertEquals("A's ack keeps B's tile protected", bothShown, coordinator.displayProtectedBytes())

            coordinator.acknowledgePresentationRegions(pageB, listOf(PdfRenderCoordinator.PresentationDraw(
                tiles[1].key, listOf(com.lavacrafter.notes.performance.QualityRect(0.0, 64.0, 64.0, 128.0)))))
            assertEquals("B's ack keeps A's tile protected", bothShown, coordinator.displayProtectedBytes())
        } finally { coordinator.close() }
    }

    @Test
    fun oneSourceTileKeepsEveryContributionUntilBothReplacementRegionsActuallyDraw() {
        val secondStarted = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)
        val page = PdfPageTileRect(0f, 0f, 512f, 64f)
        val old = PdfRasterRequest.highTile(PdfHighTileKey(identity, revision, PdfScaleBucketId(1_000), 0, 0, 512), source, page)
        val targets = (0..1).map { x -> PdfRasterRequest.highTile(
            PdfHighTileKey(identity, revision, PdfScaleBucketId(1_000), x, 0, 256), source, page) }
        val coordinator = PdfRenderCoordinator(object : PdfRasterizer {
            override fun rasterize(request: PdfRasterRequest, isCanceled: () -> Boolean): PdfBackendRenderResult {
                if (request.key == targets[1].key) { secondStarted.countDown(); check(releaseSecond.await(5, TimeUnit.SECONDS)) }
                return PdfBackendRenderResult.Success(Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888))
            }
        }, highCacheBytes = 512L * 64 * 4)
        try {
            coordinator.publishDemand(PdfTileDemand(1, visibleHigh = listOf(old)))
            assertTrue(eventually { coordinator.state(old.key) == PdfRasterState.CACHED })
            val original = coordinator.getHigh(old.key)!!.bitmap
            coordinator.publishDemand(PdfTileDemand(2, visibleHigh = targets))
            assertTrue(secondStarted.await(2, TimeUnit.SECONDS))
            val first = coordinator.selectPresentation(2, identity, revision, page, page)!!
            assertEquals(setOf(old.key, targets[0].key), first.high.map { it.key }.toSet())
            coordinator.acknowledgePresentation(first, first.high.mapTo(linkedSetOf()) { it.key })
            assertFalse("first actual replacement leaves the second source contribution alive", original.isRecycled)
            releaseSecond.countDown()
            assertTrue(eventually { coordinator.state(targets[1].key) == PdfRasterState.CACHED })
            assertFalse("raster completion alone cannot retire the old display", original.isRecycled)
            val last = coordinator.selectPresentation(2, identity, revision, page, page)!!
            assertEquals(targets.map { it.key }.toSet(), last.high.map { it.key }.toSet())
            coordinator.acknowledgePresentation(first, targets.mapTo(linkedSetOf()) { it.key })
            assertFalse("superseded presentation token is ignored", original.isRecycled)
            val drawPass = coordinator.acquireDrawPass()
            coordinator.acknowledgePresentation(last, last.high.mapTo(linkedSetOf()) { it.key })
            assertNull(coordinator.getHigh(old.key))
            assertFalse("retirement retains physical lifetime until the draw guard closes", original.isRecycled)
            drawPass.close()
            assertTrue(original.isRecycled)
        } finally { releaseSecond.countDown(); coordinator.close() }
    }

    @Test
    fun globalGrantAndLocalProtectedRefusalSuspendWithoutDiscardingTheOnlyClearDisplay() {
        val allocator = RenderMemoryAllocator(1_024L)
        val rasterizer = FakeRasterizer()
        val coordinator = PdfRenderCoordinator(rasterizer, highCacheBytes = 64,
            memoryAllocator = allocator, memoryOwnerId = "local-refusal", transitionHeadroomBytes = 0)
        val page = PdfPageTileRect(0f, 0f, 4f, 4f)
        val old = highRequest(0).copy(pageRect = page, widthPx = 4, heightPx = 4)
        val replacement = highRequest(0, PdfScaleBucketId(1_250)).copy(pageRect = page, widthPx = 4, heightPx = 4)
        try {
            coordinator.publishDemand(PdfTileDemand(1, visibleHigh = listOf(old)))
            assertTrue(eventually { coordinator.state(old.key) == PdfRasterState.CACHED })
            val original = coordinator.getHigh(old.key)!!.bitmap
            val oldToken = coordinator.selectPresentation(1, identity, revision, page, page)!!
            coordinator.acknowledgePresentation(oldToken, setOf(old.key))
            val demand = PdfTileDemand(2, visibleHigh = listOf(replacement))
            coordinator.publishDemand(demand)
            assertTrue(eventually { coordinator.snapshot().lastAdmissionFailureReason == "PROTECTED_NO_SPACE" })
            assertFalse(original.isRecycled)
            assertNotNull(coordinator.getHigh(old.key))
            assertEquals(2, rasterizer.callCount.get())
            repeat(5) { coordinator.publishDemand(demand) }
            assertEquals("identical demand cannot spin after local refusal", 2, rasterizer.callCount.get())
            assertTrue(allocator.snapshot().grantedBytes <= allocator.capBytes)
            // Dropping this viewport's demand makes its old display reclaimable; no cap was raised.
            coordinator.clearDemand()
            coordinator.publishDemand(PdfTileDemand(4, visibleHigh = listOf(replacement.copy(pageRect = page.copy(right = 3f)))))
            assertTrue(eventually { coordinator.state(replacement.key) == PdfRasterState.CACHED })
        } finally { coordinator.close() }
        assertEquals(0L, allocator.snapshot().grantedBytes)
    }

    @Test
    fun smallestBucketLocalRefusalStillReportsInfeasibleReplacementWithoutRetrying() {
        val dispatcher = com.lavacrafter.notes.ink.QueuedRasterTestDispatcher()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + dispatcher)
        val rasterizer = FakeRasterizer()
        val coordinator = PdfRenderCoordinator(rasterizer, 64, scope = scope, transitionHeadroomBytes = 0)
        val page = PdfPageTileRect(0f, 0f, 4f, 4f)
        val old = highRequest(0, PdfScaleBucketPolicy.DEFAULT_BUCKETS.first()).copy(pageRect = page, widthPx = 4, heightPx = 4)
        val target = old.copy(key = old.key.copy(fixedTileEdgePx = 256))
        try {
            coordinator.publishDemand(PdfTileDemand(1, visibleHigh = listOf(old)))
            dispatcher.runAll()
            val original = coordinator.getHigh(old.key)!!.bitmap
            val demand = PdfTileDemand(2, visibleHigh = listOf(target))
            coordinator.publishDemand(demand)
            dispatcher.runAll()
            assertEquals("absence of a lower bucket is not success", PdfDegradedReason.PROTECTED_NO_SPACE,
                coordinator.snapshot().degradedState?.reason)
            repeat(5) { coordinator.publishDemand(demand); dispatcher.runAll() }
            assertEquals(2, rasterizer.callCount.get())
            assertFalse(original.isRecycled)
            assertNotNull(coordinator.getHigh(old.key))
            assertEquals(1, coordinator.snapshot().missingVisibleCount)
            // A real geometry/demand change is a recovery trigger even within one revision.
            coordinator.publishDemand(demand.copy(visibleHigh = listOf(target.copy(pageRect = page.copy(right = 3f)))))
            dispatcher.runAll()
            assertEquals(PdfRasterState.CACHED, coordinator.state(target.key))
            assertEquals(3, rasterizer.callCount.get())
            assertNull(coordinator.snapshot().degradedState)
        } finally { coordinator.close(); dispatcher.runAll() }
    }

    @Test
    fun coverageMatchesDocumentRegionsAcrossBucketsAndTileEdgesNotEqualCoordinates() {
        val rasterizer = FakeRasterizer()
        val coordinator = coordinator(rasterizer)
        val page = PdfPageTileRect(0f, 0f, 1_000f, 100f)
        val high = PdfRasterRequest.highTile(PdfHighTileKey(identity, revision, PdfScaleBucketId(2_000), 1, 0, 512), source, page)
        val low = PdfRasterRequest.highTile(PdfHighTileKey(identity, revision, PdfScaleBucketId(1_000), 1, 0, 256), source, page)
        val misleading = PdfRasterRequest.highTile(PdfHighTileKey(identity, revision, PdfScaleBucketId(1_000), 1, 0, 512), source, page)
        try {
            coordinator.publishDemand(PdfTileDemand(1, visibleHigh = listOf(high)))
            assertTrue(eventually { coordinator.state(high.key) == PdfRasterState.CACHED })
            val original = coordinator.getHigh(high.key)!!.bitmap
            coordinator.publishDemand(PdfTileDemand(2, visibleHigh = listOf(low, misleading)))
            assertTrue(eventually { coordinator.state(misleading.key) == PdfRasterState.CACHED })
            val region = PdfPageTileRect(300f, 10f, 400f, 90f)
            val candidates = coordinator.highCoverage(identity, revision, page, region)
            assertEquals(setOf(high.key, low.key), candidates.map { it.key }.toSet())
            assertTrue(candidates.maxBy { it.renderScale }.bitmap === original)
            assertTrue(coordinator.highCoverage(identity, revision, page.copy(right = 900f), region).isEmpty())
            assertTrue(coordinator.highCoverage(identity, revision.copy(fileLength = revision.fileLength + 1), page, region).isEmpty())
            val pass = coordinator.acquireDrawPass()
            coordinator.clear()
            assertTrue(coordinator.highCoverage(identity, revision, page, region).isEmpty())
            assertFalse("queried bitmap remains safe during the draw pass", original.isRecycled)
            pass.close()
            assertTrue(original.isRecycled)
        } finally { coordinator.close() }
    }

    @Test
    fun changedGeometryWithSameKeyRejectsInFlightResultAndRastersNewPage() {
        val rasterizer = FakeRasterizer(blockFirst = true, honorCancellation = false)
        val coordinator = coordinator(rasterizer)
        val key = PdfHighTileKey(identity, revision, PdfScaleBucketId(1_000), 0, 0)
        val old = PdfRasterRequest.highTile(key, source, PdfPageTileRect(0f, 0f, 400f, 100f))
        val fresh = PdfRasterRequest.highTile(key, source, PdfPageTileRect(0f, 0f, 450f, 100f))
        try {
            coordinator.publishDemand(PdfTileDemand(1, visibleHigh = listOf(old)))
            assertTrue(rasterizer.firstStarted.await(2, TimeUnit.SECONDS))
            coordinator.publishDemand(PdfTileDemand(2, visibleHigh = listOf(fresh)))
            rasterizer.releaseFirst.countDown()
            assertTrue(eventually { coordinator.getHigh(key)?.pageRect == fresh.pageRect })
            assertEquals(2, rasterizer.callCount.get())
            assertTrue(coordinator.snapshot().staleHighCompletionCount > 0)
            assertTrue(coordinator.highCoverage(identity, revision, old.pageRect!!, old.pageRect).isEmpty())
        } finally { rasterizer.releaseFirst.countDown(); coordinator.close() }
    }

    @Test
    fun sameKeyResidentBitmapIsInvalidatedWhenPageGeometryChanges() {
        val rasterizer = FakeRasterizer()
        val coordinator = coordinator(rasterizer)
        val key = PdfHighTileKey(identity, revision, PdfScaleBucketId(1_000), 0, 0)
        val old = PdfRasterRequest.highTile(key, source, PdfPageTileRect(0f, 0f, 400f, 100f))
        val fresh = PdfRasterRequest.highTile(key, source, PdfPageTileRect(0f, 0f, 450f, 100f))
        try {
            coordinator.publishDemand(PdfTileDemand(1, visibleHigh = listOf(old)))
            assertTrue(eventually { coordinator.getHigh(key) != null })
            val original = coordinator.getHigh(key)!!.bitmap
            coordinator.publishDemand(PdfTileDemand(2, visibleHigh = listOf(fresh)))
            assertTrue(eventually { coordinator.getHigh(key)?.pageRect == fresh.pageRect })
            assertTrue(original.isRecycled)
            assertEquals(2, rasterizer.callCount.get())
        } finally { coordinator.close() }
    }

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
                coordinator.publishDemand(PdfTileDemand(revisionNumber.toLong(), visibleHigh = listOf(high)))
            }

            assertTrue(eventually { coordinator.state(high.key) == PdfRasterState.CACHED })
            assertEquals(1, rasterizer.callCount.get())
            assertNotNull(coordinator.getHigh(high.key))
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
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(high)))
            assertTrue(rasterizer.firstStarted.await(2, TimeUnit.SECONDS))

            coordinator.publishDemand(PdfTileDemand(2L, visibleHigh = listOf(high)))
            rasterizer.releaseFirst.countDown()

            assertTrue(eventually { coordinator.state(high.key) == PdfRasterState.CACHED })
            assertEquals(1, rasterizer.callCount.get())
        } finally {
            rasterizer.releaseFirst.countDown()
            coordinator.close()
        }
    }

    @Test
    fun staleDemandDoesNotReplaceAllocatorWorkingSet() {
        val allocator = RenderMemoryAllocator(capBytes = 1L * 1024L * 1024L)
        val rasterizer = FakeRasterizer(blockFirst = true)
        val coordinator = PdfRenderCoordinator(
            rasterizer = rasterizer,
            highCacheBytes = allocator.capBytes,
            memoryAllocator = allocator,
            memoryOwnerId = "pdf-working-set-test",
        )
        val first = highRequest(0)
        val second = highRequest(1)
        try {
            coordinator.publishDemand(PdfTileDemand(2L, visibleHigh = listOf(first, second)))
            assertTrue(rasterizer.firstStarted.await(2, TimeUnit.SECONDS))
            val beforeStale = allocator.snapshot()

            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(first)))

            val afterStale = allocator.snapshot()
            assertEquals(beforeStale.generation, afterStale.generation)
            assertEquals(
                first.estimatedBytes + second.estimatedBytes,
                afterStale.totalVisibleExactWorkingSetBytes,
            )
            assertEquals(2L, coordinator.snapshot().demandRevision)
        } finally {
            rasterizer.releaseFirst.countDown()
            coordinator.close()
        }
    }

    @Test
    fun staleQueuedGuardDropsBeforeNativeCall() {
        val rasterizer = FakeRasterizer(blockFirst = true)
        val coordinator = coordinator(rasterizer)
        val base = highRequest(1)
        val guard = highRequest(0)
        try {
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(base), guardHigh = listOf(guard)))
            assertTrue(rasterizer.firstStarted.await(2, TimeUnit.SECONDS))
            coordinator.publishDemand(PdfTileDemand(2L, visibleHigh = listOf(base)))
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
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(visible), guardHigh = listOf(guard)))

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
        val events = Collections.synchronizedList(mutableListOf<PdfResourceReady>())
        coordinator.addOnResourceReadyListener(events::add)
        try {
            coordinator.publishDemand(PdfTileDemand(42L, visibleHigh = listOf(visible), guardHigh = listOf(guard)))

            assertTrue(eventually { coordinator.state(guard.key) == PdfRasterState.CACHED })
            assertEquals(listOf(PdfResourceReady(visible.key, 42L)), events.toList())
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun snapshotRecordsCurrentRevisionHighCompletionAndQueueState() {
        val rasterizer = FakeRasterizer(blockFirst = true)
        val coordinator = coordinator(rasterizer)
        val first = highRequest(0)
        val second = highRequest(1)
        try {
            coordinator.publishDemand(PdfTileDemand(7L, visibleHigh = listOf(first, second)))
            assertTrue(rasterizer.firstStarted.await(2, TimeUnit.SECONDS))
            val rendering = coordinator.snapshot()
            assertEquals(2, rendering.visibleHighRequiredCount)
            assertEquals(1, rendering.renderingHighCount)
            assertEquals(1, rendering.queuedHighCount)
            assertEquals(0, rendering.completedHighCount)
            assertEquals(0, rendering.completedVisibleHighCount)

            rasterizer.releaseFirst.countDown()

            assertTrue(eventually { coordinator.snapshot().completedHighCount == 2 })
            val complete = coordinator.snapshot()
            assertEquals(7L, complete.demandRevision)
            assertEquals(2, complete.completedVisibleHighCount)
            assertEquals(0, complete.queuedHighCount)
            assertEquals(0, complete.renderingHighCount)
            assertEquals(0L, complete.staleHighCompletionCount)
        } finally {
            rasterizer.releaseFirst.countDown()
            coordinator.close()
        }
    }

    @Test
    fun oldRevisionCompletionIsRetiredAndNeverAdmitted() {
        val rasterizer = FakeRasterizer(blockFirst = true, honorCancellation = false)
        val coordinator = coordinator(rasterizer)
        val old = highRequest(0)
        try {
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(old)))
            assertTrue(rasterizer.firstStarted.await(2, TimeUnit.SECONDS))
            source.appendText("changed")
            val freshRevision = PdfSourceRevision.from(source)
            val freshKey = old.key.copy(sourceRevision = freshRevision)
            val fresh = old.copy(key = freshKey)
            coordinator.publishDemand(PdfTileDemand(2L, visibleHigh = listOf(fresh)))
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
    fun renderErrorCooldownLimitsRepeatedDemandBeforeDeadline() {
        var now = 1_000L
        val rasterizer = FakeRasterizer(results = ArrayDeque(listOf(PdfBackendRenderResult.RenderError())))
        val coordinator = coordinator(rasterizer, uptime = { now }, cooldownMs = 200L)
        val high = highRequest(0)
        try {
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(high)))
            assertTrue(eventually { coordinator.failure(high.key) != null })
            repeat(10) { coordinator.publishDemand(PdfTileDemand((it + 2).toLong(), visibleHigh = listOf(high))) }
            Thread.sleep(50L)
            assertEquals(1, rasterizer.callCount.get())

            now += 200L
            coordinator.publishDemand(PdfTileDemand(20L, visibleHigh = listOf(high)))
            assertTrue(eventually { coordinator.state(high.key) == PdfRasterState.CACHED })
            assertEquals(2, rasterizer.callCount.get())
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun stationaryVisibleRenderErrorRetriesAfterCooldown() {
        val rasterizer = FakeRasterizer(
            results = ArrayDeque(listOf(PdfBackendRenderResult.RenderError(), PdfBackendRenderResult.Success(
                Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888),
            ))),
        )
        val coordinator = coordinator(rasterizer, cooldownMs = 75L)
        val high = highRequest(0)
        try {
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(high)))

            assertTrue(eventually { coordinator.state(high.key) == PdfRasterState.CACHED })
            assertEquals(2, rasterizer.callCount.get())
            assertFalse(coordinator.failure(high.key)?.terminal == true)
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun budgetDeniedRetryOfARenderErrorWaitsForReleaseWithoutSpinningTheWakeup() {
        val clockReads = AtomicInteger(0)
        val allocator = RenderMemoryAllocator(capBytes = 1_024L)
        val blocker = allocator.registerConsumer("retry-spin-blocker")
        val rasterizer = FakeRasterizer(results = ArrayDeque(listOf(PdfBackendRenderResult.RenderError())))
        val coordinator = PdfRenderCoordinator(
            rasterizer = rasterizer,
            highCacheBytes = 8L * 1_024L,
            uptimeMillis = { clockReads.incrementAndGet(); System.currentTimeMillis() },
            failureCooldownMs = 100L,
            memoryAllocator = allocator,
            memoryOwnerId = "retry-spin-pdf",
        )
        val high = highRequest(0)
        var held: RenderMemoryAllocator.Lease? = null
        try {
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(high)))
            assertTrue(eventually { coordinator.failure(high.key) != null })
            held = (blocker.reserve(RenderMemoryAllocator.Request(
                "retry-spin-blocker", "other-pane", "other", RenderMemoryAllocator.ResourceKind.HIGH,
                RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH, "1000", 1L, allocator.capBytes,
                residency = RenderMemoryAllocator.Residency.RESIDENT, tag = "held", reclaimable = false,
            )) as RenderMemoryAllocator.Reservation.Granted).lease
            assertTrue(eventually { coordinator.snapshot().degradedState?.reason == PdfDegradedReason.GLOBAL_BUDGET })

            val before = clockReads.get()
            Thread.sleep(300L)
            assertTrue("a budget-blocked retry must wait for the release callback, not poll the clock " +
                "(${clockReads.get() - before} reads in 300 ms)", clockReads.get() - before <= 10)
            assertEquals(1, rasterizer.callCount.get())

            blocker.release(held!!)
            held = null
            assertTrue(eventually { coordinator.state(high.key) == PdfRasterState.CACHED })
            assertEquals(2, rasterizer.callCount.get())
        } finally {
            held?.let(blocker::release)
            coordinator.close()
            blocker.close()
        }
    }

    @Test
    fun pressureReplanPendingKeepsARenderErrorRetryQuietUntilDemandIsRepublished() {
        val clockReads = AtomicInteger(0)
        val rasterizer = FakeRasterizer(results = ArrayDeque(listOf(
            PdfBackendRenderResult.RenderError(), PdfBackendRenderResult.OutOfMemory)))
        val coordinator = coordinator(rasterizer, uptime = { clockReads.incrementAndGet(); System.currentTimeMillis() },
            cooldownMs = 100L)
        val failed = highRequest(0)
        val oom = highRequest(1)
        try {
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(failed, oom)))
            assertTrue(eventually { coordinator.failure(oom.key) != null && !coordinator.snapshot().let { it.queuedHighCount + it.renderingHighCount > 0 } })
            Thread.sleep(150L)

            val before = clockReads.get()
            Thread.sleep(300L)
            assertTrue("a pressure-blocked retry must wait for the republished demand " +
                "(${clockReads.get() - before} clock reads in 300 ms)", clockReads.get() - before <= 10)
            assertEquals(2, rasterizer.callCount.get())

            coordinator.publishDemand(PdfTileDemand(2L, visibleHigh = listOf(failed, oom)))
            assertTrue(eventually { coordinator.state(failed.key) == PdfRasterState.CACHED && coordinator.state(oom.key) == PdfRasterState.CACHED })
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun clearDemandCancelsStationaryRetryWakeup() {
        val rasterizer = FakeRasterizer(results = ArrayDeque(listOf(PdfBackendRenderResult.RenderError())))
        val coordinator = coordinator(rasterizer, cooldownMs = 100L)
        val high = highRequest(0)
        try {
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(high)))
            assertTrue(eventually { coordinator.failure(high.key) != null })

            coordinator.clearDemand()
            Thread.sleep(250L)

            assertEquals(1, rasterizer.callCount.get())
            assertEquals(PdfRasterState.ABSENT, coordinator.state(high.key))
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun clearDemandInvalidatesInflightAndQueuedWorkWithoutReadyCompletion() {
        val rasterizer = FakeRasterizer(blockFirst = true, honorCancellation = false)
        val coordinator = coordinator(rasterizer)
        val first = highRequest(0)
        val second = highRequest(1)
        val events = Collections.synchronizedList(mutableListOf<PdfResourceReady>())
        coordinator.addOnResourceReadyListener(events::add)
        try {
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(first, second)))
            assertTrue(rasterizer.firstStarted.await(2, TimeUnit.SECONDS))

            coordinator.clearDemand()
            val suspended = coordinator.snapshot()
            assertEquals(0, suspended.visibleRequiredCount)
            assertEquals(0, suspended.queuedCount)
            rasterizer.releaseFirst.countDown()

            assertTrue(eventually { coordinator.snapshot().renderingKey == null })
            assertTrue(events.isEmpty())
            assertNull(coordinator.getHigh(first.key))
            assertEquals(1, rasterizer.callCount.get())
        } finally {
            rasterizer.releaseFirst.countDown()
            coordinator.close()
        }
    }

    @Test
    fun clearDemandPreservesReusableResidentCache() {
        val rasterizer = FakeRasterizer()
        val coordinator = coordinator(rasterizer)
        val high = highRequest(0)
        try {
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(high)))
            assertTrue(eventually { coordinator.state(high.key) == PdfRasterState.CACHED })
            val residentEntries = coordinator.snapshot().highCacheEntries

            coordinator.clearDemand()

            val suspended = coordinator.snapshot()
            assertEquals(0, suspended.visibleRequiredCount)
            assertEquals(0, suspended.queuedCount)
            assertEquals(residentEntries, suspended.highCacheEntries)
            assertNotNull(coordinator.getHigh(high.key))
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun closeCancelsStationaryRetryWakeup() {
        val rasterizer = FakeRasterizer(results = ArrayDeque(listOf(PdfBackendRenderResult.RenderError())))
        val coordinator = coordinator(rasterizer, cooldownMs = 100L)
        val high = highRequest(0)
        coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(high)))
        assertTrue(eventually { coordinator.failure(high.key) != null })

        coordinator.close()
        Thread.sleep(250L)

        assertEquals(1, rasterizer.callCount.get())
    }

    @Test
    fun invalidSourceIsTerminalForRevision() {
        val rasterizer = FakeRasterizer(
            results = ArrayDeque(listOf(PdfBackendRenderResult.InvalidSource)),
        )
        val coordinator = coordinator(rasterizer)
        val first = highRequest(0)
        val second = highRequest(1)
        try {
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(first, second)))
            assertTrue(eventually { coordinator.failure(first.key)?.terminal == true })
            repeat(10) { coordinator.publishDemand(PdfTileDemand((it + 2).toLong(), visibleHigh = listOf(first, second))) }
            Thread.sleep(50L)
            assertEquals(1, rasterizer.callCount.get())
            assertFalse(rasterizer.calls.contains(second.key))
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun invalidPageIsTerminalOnlyForThatPage() {
        val rasterizer = FakeRasterizer(
            results = ArrayDeque(listOf(PdfBackendRenderResult.InvalidPage)),
        )
        val coordinator = coordinator(rasterizer)
        val invalidPage = highRequest(0, pageIndex = 0)
        val otherPage = highRequest(0, pageIndex = 1)
        try {
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(invalidPage, otherPage)))

            assertTrue(eventually { coordinator.failure(invalidPage.key)?.terminal == true })
            assertTrue(eventually { coordinator.state(otherPage.key) == PdfRasterState.CACHED })
            assertEquals(listOf(invalidPage.key, otherPage.key), rasterizer.calls.toList())
            assertEquals(1, coordinator.snapshot().terminalVisibleFailureCount)
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun genericRenderErrorIsRetryableRatherThanTerminal() {
        val rasterizer = FakeRasterizer(
            results = ArrayDeque(listOf(PdfBackendRenderResult.RenderError(IllegalStateException("retry")))),
        )
        val coordinator = coordinator(rasterizer, cooldownMs = 50L)
        val high = highRequest(0)
        try {
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(high)))
            assertTrue(eventually { coordinator.failure(high.key)?.reason == PdfRasterFailureReason.RENDER_ERROR })
            assertFalse(coordinator.failure(high.key)?.terminal == true)
            Thread.sleep(75L)
            assertEquals(2, rasterizer.callCount.get())
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun oomTriggersAtMostOnePressureReplanPerDemandRevision() {
        val events = Collections.synchronizedList(mutableListOf<PdfPressureReplan>())
        val rasterizer = FakeRasterizer(
            results = ArrayDeque(listOf(PdfBackendRenderResult.OutOfMemory, PdfBackendRenderResult.OutOfMemory)),
        )
        val coordinator = coordinator(rasterizer, cooldownMs = 0L, onPressure = events::add)
        val high = highRequest(0, PdfScaleBucketId(2_440))
        try {
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(high)))
            assertTrue(eventually { events.size == 1 })
            repeat(5) { coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(high))) }
            Thread.sleep(50L)

            assertEquals(1, rasterizer.callCount.get())
            assertEquals(1, events.size)
            assertEquals(PdfScaleBucketId(1_952), events.single().suggestedScaleBucket)
            assertEquals(PdfPressureReplanReason.OUT_OF_MEMORY, events.single().reason)
            assertEquals(1, coordinator.snapshot().pressureReplanCount)
            assertEquals(PdfPressureReplanReason.OUT_OF_MEMORY, coordinator.snapshot().pressureReplanReason)
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun guardCacheAdmissionFailureDoesNotPressureReplan() {
        val events = Collections.synchronizedList(mutableListOf<PdfPressureReplan>())
        val coordinator = coordinator(
            rasterizer = FakeRasterizer(),
            highCacheBytes = 1_024L,
            onPressure = events::add,
        )
        val visible = highRequest(0, PdfScaleBucketId(2_440))
        val guard = highRequest(1, PdfScaleBucketId(2_440))
        try {
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(visible), guardHigh = listOf(guard)))

            assertTrue(eventually { coordinator.failure(guard.key)?.reason == PdfRasterFailureReason.CACHE_ADMISSION })
            assertNotNull(coordinator.getHigh(visible.key))
            assertEquals(emptyList<PdfPressureReplan>(), events.toList())
            assertEquals(0, coordinator.snapshot().pressureReplanCount)
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun guardOutOfMemoryDoesNotPressureReplan() {
        val events = Collections.synchronizedList(mutableListOf<PdfPressureReplan>())
        val rasterizer = FakeRasterizer(
            results = ArrayDeque(listOf(
                PdfBackendRenderResult.Success(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)),
                PdfBackendRenderResult.OutOfMemory,
            )),
        )
        val coordinator = coordinator(rasterizer, onPressure = events::add)
        val visible = highRequest(0, PdfScaleBucketId(2_440))
        val guard = highRequest(1, PdfScaleBucketId(2_440))
        try {
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(visible), guardHigh = listOf(guard)))

            assertTrue(eventually { coordinator.failure(guard.key)?.reason == PdfRasterFailureReason.OUT_OF_MEMORY })
            assertNotNull(coordinator.getHigh(visible.key))
            assertEquals(emptyList<PdfPressureReplan>(), events.toList())
            assertEquals(0, coordinator.snapshot().pressureReplanCount)
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun visibleHighCacheAdmissionFailureStillPressureReplans() {
        val events = Collections.synchronizedList(mutableListOf<PdfPressureReplan>())
        val coordinator = coordinator(
            rasterizer = FakeRasterizer(),
            highCacheBytes = 1_024L,
            onPressure = events::add,
        )
        val first = highRequest(0, PdfScaleBucketId(2_440))
        val second = highRequest(1, PdfScaleBucketId(2_440))
        try {
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(first, second)))

            assertTrue(eventually { events.size == 1 })
            assertEquals(second.key, events.single().failedKey)
            assertEquals(PdfScaleBucketId(1_952), events.single().suggestedScaleBucket)
            assertEquals(PdfPressureReplanReason.PROTECTED_NO_SPACE, events.single().reason)
            assertEquals(1, coordinator.snapshot().pressureReplanCount)
            assertEquals(1L, coordinator.snapshot().admissionFailureCount)
            assertEquals("PROTECTED_NO_SPACE", coordinator.snapshot().lastAdmissionFailureReason)
            assertEquals(PdfPressureReplanReason.PROTECTED_NO_SPACE, coordinator.snapshot().pressureReplanReason)
            assertEquals(PdfScaleBucketId(2_440), coordinator.snapshot().pressureFailedBucket)
            assertEquals(PdfScaleBucketId(1_952), coordinator.snapshot().pressureSuggestedBucket)
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun pressureReplanStopsOtherHighWorkUntilDemandIsRepublished() {
        val events = Collections.synchronizedList(mutableListOf<PdfPressureReplan>())
        val rasterizer = FakeRasterizer(
            results = ArrayDeque(listOf(PdfBackendRenderResult.OutOfMemory)),
        )
        val coordinator = coordinator(rasterizer, cooldownMs = 0L, onPressure = events::add)
        val first = highRequest(0, PdfScaleBucketId(2_440))
        val second = highRequest(1, PdfScaleBucketId(2_440))
        try {
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(first, second)))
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
        val events = Collections.synchronizedList(mutableListOf<PdfPressureReplan>())
        val rasterizer = FakeRasterizer(
            results = ArrayDeque(listOf(PdfBackendRenderResult.OutOfMemory)),
        )
        val coordinator = coordinator(rasterizer, onPressure = events::add)
        val original = highRequest(0, PdfScaleBucketId(2_440))
        val lowerBucket = PdfScaleBucketId(1_952)
        val replanned = highRequest(0, lowerBucket)
        try {
            coordinator.publishDemand(PdfTileDemand(10L, visibleHigh = listOf(original)))
            assertTrue(eventually { events.size == 1 })
            assertTrue(coordinator.snapshot().pressureReplanAwaitingRepublish)

            // The renderer/control-plane bridge publishes this fresh lower-bucket demand; no
            // coordinator retry or additional viewport input is needed.
            coordinator.publishDemand(PdfTileDemand(11L, visibleHigh = listOf(replanned)))

            assertTrue(eventually { coordinator.snapshot().missingVisibleCount == 0 })
            assertEquals(2, rasterizer.callCount.get())
            assertFalse(coordinator.snapshot().pressureReplanAwaitingRepublish)
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun aggressiveTrimDropsVisibleCacheAndFreshDemandRecovers() {
        val coordinator = coordinator(FakeRasterizer())
        val high = highRequest(0)
        try {
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(high)))
            assertTrue(eventually { coordinator.state(high.key) == PdfRasterState.CACHED })
            assertEquals(1, coordinator.snapshot().highCacheEntries)

            coordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)

            assertEquals(0, coordinator.snapshot().visibleRequiredCount)
            assertEquals(0, coordinator.snapshot().highCacheEntries)
            assertEquals(PdfRasterState.ABSENT, coordinator.state(high.key))

            coordinator.publishDemand(PdfTileDemand(2L, visibleHigh = listOf(high)))
            assertTrue(eventually { coordinator.state(high.key) == PdfRasterState.CACHED })
        } finally {
            coordinator.close()
        }
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test
    fun uiHiddenKeepsOnlyDisplayedTilesSoReturningNeedsNoRaster() {
        val (coordinator, calls, shown) = presentedWithCachedGuard()
        try {
            coordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            assertTrue("the open document is released", eventually { closedSources.toList() == listOf(revision) })

            assertEquals(0, coordinator.snapshot().visibleRequiredCount)
            assertEquals("only the displayed tile stays", 1, coordinator.snapshot().highCacheEntries)
            assertNotNull(coordinator.getHigh(shown.key))
            coordinator.publishDemand(PdfTileDemand(2L, visibleHigh = listOf(shown)))
            assertEquals(PdfRasterState.CACHED, coordinator.state(shown.key))
            assertEquals(0, coordinator.snapshot().missingVisibleCount)
            Thread.sleep(50L)
            assertEquals("returning reuses the kept tile", 2, calls.get())
        } finally {
            coordinator.close()
        }
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test
    fun viewInactiveBeforeHiddenAndBackgroundTrimsStillKeepsShownTile() {
        val (coordinator, calls, shown) = presentedWithCachedGuard()
        try {
            coordinator.clearDemand()
            coordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            coordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)

            assertEquals("only the shown tile stays", 1, coordinator.snapshot().highCacheEntries)
            coordinator.publishDemand(PdfTileDemand(3L, visibleHigh = listOf(shown)))
            assertEquals(PdfRasterState.CACHED, coordinator.state(shown.key))
            Thread.sleep(50L)
            assertEquals("returning reuses the kept tile", 2, calls.get())
        } finally {
            coordinator.close()
        }
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Suppress("DEPRECATION")
    @Test
    fun moderateTrimReleasesShownTiles() {
        val (coordinator, _, shown) = presentedWithCachedGuard()
        try {
            coordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_MODERATE)
            assertTrue("the open document is released", eventually { closedSources.toList() == listOf(revision) })

            assertEquals(0, coordinator.snapshot().highCacheEntries)
            assertEquals(PdfRasterState.ABSENT, coordinator.state(shown.key))
        } finally {
            coordinator.close()
        }
    }

    /**
     * P7-D2 (Phase 7 §17.28, §17.33): a moving demand at an intermediate bucket over the process budget
     * reclaims the finer resident tile that already covers the view; demanding that resident tile instead
     * keeps it and rasters nothing.
     */
    @Test
    fun overBudgetIntermediateDemandReclaimsFinerResidentButReusingItKeepsIt() {
        for (reuse in listOf(false, true)) {
            val allocator = RenderMemoryAllocator(capBytes = 1_536L)
            val rasterizer = FakeRasterizer()
            val coordinator = PdfRenderCoordinator(rasterizer, highCacheBytes = 8L * 1_024L,
                memoryAllocator = allocator, memoryOwnerId = "reuse-$reuse")
            val finer = highRequest(0, PdfScaleBucketId(1_250))
            val intermediate = highRequest(0)
            try {
                coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(finer)))
                assertTrue(eventually { coordinator.state(finer.key) == PdfRasterState.CACHED })
                coordinator.publishDemand(PdfTileDemand(2L, visibleHigh = listOf(if (reuse) finer else intermediate)))
                if (reuse) {
                    Thread.sleep(100L)
                    assertEquals(PdfRasterState.CACHED, coordinator.state(finer.key))
                    assertEquals(PdfRasterState.ABSENT, coordinator.state(intermediate.key))
                    assertEquals("reusing a resident tile rasters nothing", 1, rasterizer.callCount.get())
                } else {
                    assertTrue(eventually { coordinator.state(intermediate.key) == PdfRasterState.CACHED })
                    assertEquals(PdfRasterState.ABSENT, coordinator.state(finer.key))
                }
                assertTrue(allocator.snapshot().grantedBytes <= allocator.capBytes)
            } finally {
                coordinator.close()
            }
            assertEquals(0L, allocator.snapshot().grantedBytes)
        }
    }

    @Test
    fun runningLowAndCriticalKeepOnlyTheVisibleSet() {
        val rasterizer = FakeRasterizer()
        val coordinator = coordinator(rasterizer)
        val otherBucket = highRequest(0, PdfScaleBucketId(2_000))
        val visible = highRequest(0)
        val guard = highRequest(1)
        val all = listOf(otherBucket, visible, guard)
        try {
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(otherBucket)))
            assertTrue(eventually { coordinator.state(otherBucket.key) == PdfRasterState.CACHED })
            coordinator.publishDemand(PdfTileDemand(2L, visibleHigh = listOf(visible), guardHigh = listOf(guard)))
            assertTrue(eventually { all.drop(1).all { coordinator.state(it.key) == PdfRasterState.CACHED } })

            coordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            assertEquals(listOf(PdfRasterState.ABSENT, PdfRasterState.CACHED, PdfRasterState.ABSENT),
                all.map { coordinator.state(it.key) })

            coordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
            assertEquals(PdfRasterState.CACHED, coordinator.state(visible.key))
            Thread.sleep(50L)
            assertEquals("pressure trims do not raster again", 3, rasterizer.callCount.get())
        } finally {
            coordinator.close()
        }
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test
    fun runningLowReleasesEverythingOfAPaneWithoutDemand() {
        val (coordinator, calls, shown) = presentedWithCachedGuard()
        try {
            coordinator.clearDemand()
            coordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)

            assertEquals(0, coordinator.snapshot().highCacheEntries)
            coordinator.publishDemand(PdfTileDemand(3L, visibleHigh = listOf(shown)))
            assertTrue(eventually { coordinator.state(shown.key) == PdfRasterState.CACHED })
            assertEquals("returning rasters the released tile again", 3, calls.get())
        } finally {
            coordinator.close()
        }
    }

    private val closedSources = Collections.synchronizedList(mutableListOf<PdfSourceRevision>())

    /** One displayed tile plus one cached guard tile that is not on screen. */
    private fun presentedWithCachedGuard(): Triple<PdfRenderCoordinator, java.util.concurrent.atomic.AtomicInteger, PdfRasterRequest> {
        val page = PdfPageTileRect(0f, 0f, 128f, 64f)
        val shown = PdfRasterRequest.highTile(PdfHighTileKey(identity, revision, PdfScaleBucketId(1_000), 0, 0, 64), source, page)
        val guard = PdfRasterRequest.highTile(PdfHighTileKey(identity, revision, PdfScaleBucketId(1_000), 1, 0, 64), source, page)
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val coordinator = PdfRenderCoordinator(object : PdfRasterizer {
            override fun rasterize(request: PdfRasterRequest, isCanceled: () -> Boolean): PdfBackendRenderResult {
                calls.incrementAndGet()
                return PdfBackendRenderResult.Success(Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888))
            }
            override fun closeSource(sourceRevision: PdfSourceRevision) { closedSources += sourceRevision }
        }, 1L shl 20)
        coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(shown), guardHigh = listOf(guard)))
        assertTrue(eventually { coordinator.state(guard.key) == PdfRasterState.CACHED })
        assertNotNull(coordinator.selectPresentation(1L, identity, revision, page, PdfPageTileRect(0f, 0f, 64f, 64f)))
        return Triple(coordinator, calls, shown)
    }

    @Test
    fun aggressiveTrimRetiresStaleInflightResultBeforeFreshDemand() {
        val rasterizer = FakeRasterizer(blockFirst = true, honorCancellation = false)
        val coordinator = coordinator(rasterizer)
        val high = highRequest(0)
        try {
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(high)))
            assertTrue(rasterizer.firstStarted.await(2, TimeUnit.SECONDS))

            coordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            assertEquals(0, coordinator.snapshot().highCacheEntries)
            coordinator.publishDemand(PdfTileDemand(2L, visibleHigh = listOf(high)))
            rasterizer.releaseFirst.countDown()

            assertTrue(eventually { coordinator.state(high.key) == PdfRasterState.CACHED })
            assertEquals(2, rasterizer.callCount.get())
        } finally {
            rasterizer.releaseFirst.countDown()
            coordinator.close()
        }
    }

    @Test
    fun delayedBudgetCallbackCannotRetryANewerDeniedDemand() {
        val allocator = RenderMemoryAllocator(1_024L)
        val blocker = allocator.registerConsumer("delayed-budget-blocker")
        val blockRequest = RenderMemoryAllocator.Request(
            "delayed-budget-blocker", "pane", null, RenderMemoryAllocator.ResourceKind.SCRATCH,
            RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH, null, 1, allocator.capBytes, tag = "held")
        var held = (blocker.reserve(blockRequest) as RenderMemoryAllocator.Reservation.Granted).lease
        val dispatcher = com.lavacrafter.notes.ink.QueuedRasterTestDispatcher()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + dispatcher)
        val rasterizer = FakeRasterizer()
        val coordinator = PdfRenderCoordinator(rasterizer, 1_024, scope = scope,
            memoryAllocator = allocator, memoryOwnerId = "delayed-budget-pdf")
        try {
            val high = highRequest(0)
            coordinator.publishDemand(PdfTileDemand(1, visibleHigh = listOf(high)))
            assertEquals(PdfDegradedReason.GLOBAL_BUDGET, coordinator.snapshot().degradedState?.reason)
            blocker.release(held) // Queues a wakeup, without delivering it yet.
            coordinator.clearDemand() // Cancels the old owner's admission turn.
            held = (blocker.reserve(blockRequest) as RenderMemoryAllocator.Reservation.Granted).lease
            coordinator.publishDemand(PdfTileDemand(3, visibleHigh = listOf(high)))
            val denied = allocator.snapshot().deniedCount
            dispatcher.runAll()
            assertEquals("an old generation must not wake a newer budget denial", denied, allocator.snapshot().deniedCount)
            assertEquals(0, rasterizer.callCount.get())
            blocker.release(held)
            dispatcher.runAll()
            assertEquals(PdfRasterState.CACHED, coordinator.state(high.key))
            assertEquals(1, rasterizer.callCount.get())
        } finally { coordinator.close(); blocker.release(held); blocker.close(); dispatcher.runAll() }
        assertEquals(0L, allocator.snapshot().grantedBytes)
    }

    /** Phase 9 (#139 review): without BASE, a visible tile refused for its size must not hold back one that fits. */
    @Test
    fun aRefusedVisibleTileDoesNotHoldBackASmallerVisibleTileThatFits() {
        val big = highRequest(0)
        val small = highRequest(1).copy(widthPx = 4, heightPx = 4)
        assertTrue(small.estimatedBytes < big.estimatedBytes)
        val allocator = RenderMemoryAllocator(capBytes = 64L * 1_024L)
        val blocker = allocator.registerConsumer("fit-blocker")
        val held = (blocker.reserve(RenderMemoryAllocator.Request("fit-blocker", "pane", null,
            RenderMemoryAllocator.ResourceKind.HIGH, RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH, null, 1,
            allocator.capBytes - small.estimatedBytes, tag = "held")) as RenderMemoryAllocator.Reservation.Granted).lease
        val rasterizer = FakeRasterizer()
        val coordinator = PdfRenderCoordinator(rasterizer, highCacheBytes = 8L * 1_024L * 1_024L,
            memoryAllocator = allocator, memoryOwnerId = "fit-pdf")
        try {
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(big, small)))
            assertTrue("the tile that fits is rastered", eventually { coordinator.state(small.key) == PdfRasterState.CACHED })
            assertEquals(PdfRasterState.ABSENT, coordinator.state(big.key))
            assertEquals(listOf(small.key), rasterizer.calls.toList())
            blocker.release(held)
            assertTrue("the refused tile recovers on release", eventually { coordinator.state(big.key) == PdfRasterState.CACHED })
        } finally { coordinator.close(); blocker.close() }
    }

    /** Phase 9 review: guard tiles wait for a visible tile the allocator refused, even after it left the queue. */
    @Test
    fun aGuardTileWaitsForAVisibleTileTheAllocatorRefused() {
        val big = highRequest(0)
        val guard = highRequest(1).copy(widthPx = 4, heightPx = 4)
        val allocator = RenderMemoryAllocator(capBytes = 64L * 1_024L)
        val blocker = allocator.registerConsumer("guard-blocker")
        val held = (blocker.reserve(RenderMemoryAllocator.Request("guard-blocker", "pane", null,
            RenderMemoryAllocator.ResourceKind.HIGH, RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH, null, 1,
            allocator.capBytes - guard.estimatedBytes, tag = "held")) as RenderMemoryAllocator.Reservation.Granted).lease
        val rasterizer = FakeRasterizer()
        val coordinator = PdfRenderCoordinator(rasterizer, highCacheBytes = 8L * 1_024L * 1_024L,
            memoryAllocator = allocator, memoryOwnerId = "guard-pdf")
        try {
            val demand = PdfTileDemand(1L, visibleHigh = listOf(big), guardHigh = listOf(guard))
            coordinator.publishDemand(demand)
            // Any later pump (here an unchanged republish; in production a reclaim or retry wakeup) reaches the guard.
            coordinator.publishDemand(demand)
            Thread.sleep(100L)
            assertEquals(emptyList<PdfHighTileKey>(), rasterizer.calls.toList())
            assertEquals(PdfRasterState.QUEUED, coordinator.state(guard.key))
            blocker.release(held)
            assertTrue(eventually { coordinator.state(guard.key) == PdfRasterState.CACHED })
            assertEquals(listOf(big.key, guard.key), rasterizer.calls.toList())
        } finally { coordinator.close(); blocker.close() }
    }

    /** Phase 9 review: going past a size refusal without starting any tile leaves no retry flag behind. */
    @Test
    fun aSizeRefusalWithoutAGrantLeavesNoCompletionRetryPending() {
        val big = highRequest(0)
        val small = highRequest(1).copy(widthPx = 4, heightPx = 4)
        val allocator = RenderMemoryAllocator(capBytes = 64L * 1_024L)
        val blocker = allocator.registerConsumer("turn-blocker")
        val held = (blocker.reserve(RenderMemoryAllocator.Request("turn-blocker", "pane", null,
            RenderMemoryAllocator.ResourceKind.HIGH, RenderMemoryAllocator.Priority.GUARD, null, 1,
            allocator.capBytes - small.estimatedBytes, RenderMemoryAllocator.Residency.RESIDENT,
            tag = "held")) as RenderMemoryAllocator.Reservation.Granted).lease
        // Another owner waits first for the whole cap, so this owner has no admission turn even for a tile that fits.
        val waiter = allocator.registerConsumer("turn-waiter")
        assertTrue(waiter.reserve(RenderMemoryAllocator.Request("turn-waiter", "pane", null,
            RenderMemoryAllocator.ResourceKind.HIGH, RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH, null, 1,
            allocator.capBytes, tag = "wait")) is RenderMemoryAllocator.Reservation.Denied)
        val rasterizer = FakeRasterizer()
        val coordinator = PdfRenderCoordinator(rasterizer, highCacheBytes = 8L * 1_024L * 1_024L,
            memoryAllocator = allocator, memoryOwnerId = "turn-pdf")
        try {
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(big, small)))
            assertEquals(emptyList<PdfHighTileKey>(), rasterizer.calls.toList())
            val flag = PdfRenderCoordinator::class.java.getDeclaredField("retryBlockedOnCompletion")
                .apply { isAccessible = true }
            assertFalse("no tile started, so no completion will run the retry", flag.getBoolean(coordinator))
        } finally { coordinator.close(); blocker.release(held); blocker.close(); waiter.close() }
    }

    /**
     * Phase 9 review: a visible page whose motion state requests no visible HIGH (writing, far scrollbar, unsettled
     * zoom) keeps what it shows protected; without BASE nothing else would be shown (MP §0.3.2).
     */
    @Test
    fun aVisiblePageWithoutVisibleRequestsKeepsItsShownTilesProtected() {
        val page = PdfPageTileRect(0f, 0f, 64f, 64f)
        val tile = PdfRasterRequest.highTile(PdfHighTileKey(identity, revision, PdfScaleBucketId(1_000), 0, 0, 64), source, page)
        val shown = setOf(PdfVisiblePage(identity, revision))
        val coordinator = PdfRenderCoordinator(FakeRasterizer(), highCacheBytes = 8L * 1_024L * 1_024L)
        try {
            coordinator.publishDemand(PdfTileDemand(1, visibleHigh = listOf(tile), visiblePages = shown))
            assertTrue(eventually { coordinator.state(tile.key) == PdfRasterState.CACHED })
            coordinator.selectPresentation(1, identity, revision, page, page)
            val protectedBytes = coordinator.displayProtectedBytes()
            assertTrue(protectedBytes > 0L)

            coordinator.publishDemand(PdfTileDemand(2, visiblePages = shown))
            assertEquals("writing keeps the shown tile", protectedBytes, coordinator.displayProtectedBytes())
            coordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            assertNotNull("pressure keeps the only content of a visible page", coordinator.getHigh(tile.key))

            coordinator.publishDemand(PdfTileDemand(3))
            assertEquals("a page that left the screen is no longer protected", 0L, coordinator.displayProtectedBytes())
        } finally { coordinator.close() }
    }

    /**
     * Phase 9 review: UI_HIDDEN keeps the shown tile but forgets the source. Returning into a motion state that asks
     * for no visible HIGH publishes only [PdfTileDemand.visiblePages]; the kept tile must still be presentable.
     */
    @Test
    fun aVisiblePagesOnlyDemandAfterUiHiddenPresentsTheKeptTile() {
        val page = PdfPageTileRect(0f, 0f, 64f, 64f)
        val tile = PdfRasterRequest.highTile(PdfHighTileKey(identity, revision, PdfScaleBucketId(1_000), 0, 0, 64), source, page)
        val shown = setOf(PdfVisiblePage(identity, revision))
        val coordinator = PdfRenderCoordinator(FakeRasterizer(), highCacheBytes = 8L * 1_024L * 1_024L)
        try {
            coordinator.publishDemand(PdfTileDemand(1, visibleHigh = listOf(tile), visiblePages = shown))
            assertTrue(eventually { coordinator.state(tile.key) == PdfRasterState.CACHED })
            coordinator.trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            assertNotNull("UI_HIDDEN keeps the visible tile", coordinator.getHigh(tile.key))

            coordinator.publishDemand(PdfTileDemand(2, visiblePages = shown))
            val token = coordinator.selectPresentation(2, identity, revision, page, page)
            assertNotNull("the kept tile is presentable", token)
            assertEquals(listOf(tile.key), token!!.high.map { it.key })
        } finally { coordinator.close() }
    }

    @Test
    fun globalBudgetDenialKeepsDesiredHighAndRecoversAfterLeaseRelease() {
        val allocator = RenderMemoryAllocator(capBytes = 1_024L)
        val blocker = allocator.registerConsumer("blocker")
        val held = (blocker.reserve(
            RenderMemoryAllocator.Request(
                ownerId = "blocker",
                paneId = "blocker",
                documentId = "other",
                resourceKind = RenderMemoryAllocator.ResourceKind.HIGH,
                priority = RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH,
                bucket = "1000",
                demandRevision = 1L,
                bytes = 1_024L,
                residency = RenderMemoryAllocator.Residency.RESIDENT,
                tag = "held",
            ),
        ) as RenderMemoryAllocator.Reservation.Granted).lease
        val rasterizer = FakeRasterizer()
        val coordinator = PdfRenderCoordinator(
            rasterizer = rasterizer,
            highCacheBytes = 8L * 1_024L,
            memoryAllocator = allocator,
            memoryOwnerId = "pdf-under-test",
        )
        val high = highRequest(0)
        try {
            coordinator.publishDemand(PdfTileDemand(1L, visibleHigh = listOf(high)))

            assertTrue(eventually {
                coordinator.snapshot().degradedState?.reason == PdfDegradedReason.GLOBAL_BUDGET
            })
            assertEquals(0, rasterizer.callCount.get())
            assertEquals(1, coordinator.snapshot().visibleHighRequiredCount)

            blocker.release(held)

            assertTrue(eventually { coordinator.state(high.key) == PdfRasterState.CACHED })
            assertEquals(null, coordinator.snapshot().degradedState)
            assertTrue(allocator.snapshot().grantedBytes <= allocator.capBytes)
        } finally {
            coordinator.close()
            blocker.close()
        }
        assertEquals(0L, allocator.snapshot().grantedBytes)
    }

    @Test
    fun clearAndCloseDuringDrawKeepPhysicalChargeUntilLastPassEnds() {
        listOf(false, true).forEach { close ->
            val request = highRequest(0)
            val allocator = RenderMemoryAllocator(request.estimatedBytes)
            val coordinator = PdfRenderCoordinator(FakeRasterizer(), 1024,
                memoryAllocator = allocator, memoryOwnerId = "draw-owner")
            coordinator.publishDemand(PdfTileDemand(1, visibleHigh = listOf(request)))
            assertTrue(eventually { coordinator.getHigh(request.key) != null })
            val bitmap = coordinator.getHigh(request.key)!!.bitmap
            val first = coordinator.acquireDrawPass()
            val last = coordinator.acquireDrawPass()
            try {
                if (close) coordinator.close() else coordinator.clear()
                assertFalse(bitmap.isRecycled)
                assertEquals(bitmap.allocationByteCount.toLong(), allocator.snapshot().grantedBytes)
                assertEquals(0, coordinator.snapshot().highCacheEntries)
                val contender = allocator.registerConsumer("contender")
                val denied = contender.reserve(com.lavacrafter.notes.ink.RenderMemoryAllocator.Request(
                    "contender", "pane", null, RenderMemoryAllocator.ResourceKind.SCRATCH,
                    RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH, null, 1, 1, tag = "blocked"))
                assertTrue(denied is RenderMemoryAllocator.Reservation.Denied)
                contender.close()
                first.close()
                assertEquals(request.estimatedBytes, allocator.snapshot().grantedBytes)
                last.close()
                assertTrue(bitmap.isRecycled)
                assertEquals(0L, allocator.snapshot().grantedBytes)
                assertEquals(0, allocator.snapshot().leaseCount)
            } finally { first.close(); last.close(); coordinator.close() }
        }
    }

    @Test
    fun closeWithAllocatedInFlightOutputKeepsReservationThroughLateGuardedRetirement() {
        val request = highRequest(0)
        val allocator = RenderMemoryAllocator(request.estimatedBytes)
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        lateinit var bitmap: Bitmap
        val rasterizer = object : PdfRasterizer {
            override fun rasterize(request: PdfRasterRequest, isCanceled: () -> Boolean): PdfBackendRenderResult {
                bitmap = Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888)
                started.countDown()
                check(finish.await(5, TimeUnit.SECONDS))
                return PdfBackendRenderResult.Success(bitmap)
            }
        }
        val coordinator = PdfRenderCoordinator(rasterizer, 1024, memoryAllocator = allocator)
        val pass = coordinator.acquireDrawPass()
        try {
            coordinator.publishDemand(PdfTileDemand(1, visibleHigh = listOf(request)))
            assertTrue(started.await(2, TimeUnit.SECONDS))
            coordinator.close()
            assertEquals(request.estimatedBytes, allocator.snapshot().grantedBytes)
            assertFalse(bitmap.isRecycled)
            finish.countDown()
            assertTrue(eventually { coordinator.measurementMemory()["inFlightReservedBytes"] == 0L })
            assertFalse(bitmap.isRecycled)
            assertEquals(request.estimatedBytes, allocator.snapshot().grantedBytes)
            pass.close()
            assertTrue(bitmap.isRecycled)
            assertEquals(0L, allocator.snapshot().grantedBytes)
        } finally { finish.countDown(); pass.close(); coordinator.close() }
    }

    @Test
    fun cancellationBeforeWorkerEntryAndRasterizerExceptionBothReturnReservations() {
        listOf(false, true).forEach { cancel ->
            val request = highRequest(0)
            val allocator = RenderMemoryAllocator(request.estimatedBytes)
            val dispatcher = com.lavacrafter.notes.ink.QueuedRasterTestDispatcher()
            val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + dispatcher)
            val rasterizer = object : PdfRasterizer {
                override fun rasterize(request: PdfRasterRequest, isCanceled: () -> Boolean): PdfBackendRenderResult {
                    if (isCanceled()) return PdfBackendRenderResult.StaleOrCanceled
                    error("injected native exception before allocation")
                }
            }
            val coordinator = PdfRenderCoordinator(rasterizer, 1024, scope = scope, memoryAllocator = allocator)
            coordinator.publishDemand(PdfTileDemand(1, visibleHigh = listOf(request)))
            assertEquals(request.estimatedBytes, allocator.snapshot().grantedBytes)
            if (cancel) coordinator.close()
            dispatcher.runAll()
            assertEquals(0L, allocator.snapshot().grantedBytes)
            assertEquals(0, allocator.snapshot().leaseCount)
            coordinator.close()
        }
    }

    @Test
    fun rasterizerErrorReturnsLeaseAndWorkerSlotBeforePropagating() {
        val request = highRequest(0)
        val allocator = RenderMemoryAllocator(request.estimatedBytes)
        val dispatcher = com.lavacrafter.notes.ink.QueuedRasterTestDispatcher()
        val uncaught = mutableListOf<Throwable>()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + dispatcher +
            kotlinx.coroutines.CoroutineExceptionHandler { _, error -> uncaught += error })
        val rasterizer = object : PdfRasterizer {
            override fun rasterize(request: PdfRasterRequest, isCanceled: () -> Boolean): PdfBackendRenderResult =
                throw StackOverflowError("injected non-Exception error")
        }
        val coordinator = PdfRenderCoordinator(rasterizer, 1024, scope = scope, memoryAllocator = allocator)
        try {
            coordinator.publishDemand(PdfTileDemand(1, visibleHigh = listOf(request)))
            dispatcher.runAll()
            assertTrue(uncaught.single() is StackOverflowError)
            assertEquals(0L, allocator.snapshot().grantedBytes)
            assertEquals(0, allocator.snapshot().leaseCount)
            assertEquals(0L, coordinator.measurementMemory()["inFlightReservedBytes"])
        } finally { coordinator.close() }
        assertEquals(0L, allocator.snapshot().grantedBytes)
        assertEquals(0, allocator.snapshot().leaseCount)
    }

    private fun coordinator(
        rasterizer: FakeRasterizer,
        uptime: () -> Long = { System.currentTimeMillis() },
        cooldownMs: Long = PdfRenderCoordinator.DEFAULT_FAILURE_COOLDOWN_MS,
        highCacheBytes: Long = 8L * 1024L * 1024L,
        onPressure: (PdfPressureReplan) -> Unit = {},
    ) = PdfRenderCoordinator(
        rasterizer = rasterizer,
        highCacheBytes = highCacheBytes,
        uptimeMillis = uptime,
        failureCooldownMs = cooldownMs,
        onPressureReplan = onPressure,
    )

    private fun highRequest(
        x: Int,
        bucket: PdfScaleBucketId = PdfScaleBucketId(1_000),
        pageIndex: Int = identity.pageIndex,
    ): PdfRasterRequest = PdfRasterRequest(
        key = PdfHighTileKey(identity.copy(pageIndex = pageIndex), revision, bucket, x, 0),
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
    ) : PdfRasterizer {
        val callCount = AtomicInteger(0)
        val calls: MutableList<PdfHighTileKey> = Collections.synchronizedList(mutableListOf())
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(if (blockFirst) 1 else 0)

        override fun rasterize(
            request: PdfRasterRequest,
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
