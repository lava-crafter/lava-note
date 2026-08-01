package com.lavacrafter.notes.ink.pdf

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfRenderCoordinatorBudgetTest {
    @Test
    fun highMemoryDevicesAllowLargerCacheBudget() {
        val coordinator = coordinator()

        val baseline = coordinator.resolveCacheBudgetConfig(memoryClassMb = 128)
        val highMemory = coordinator.resolveCacheBudgetConfig(memoryClassMb = 256)

        assertTrue(highMemory.isHighMemoryDevice)
        assertTrue(highMemory.totalBudgetBytes > baseline.totalBudgetBytes)
        assertTrue(highMemory.mediumQualityBudgetBytes > baseline.mediumQualityBudgetBytes)
        assertTrue(highMemory.highQualityBudgetBytes > highMemory.mediumQualityBudgetBytes)
    }


    @Test
    fun highZoomWorkingSetKeepsAnEfficientGridWithoutReducingRequiredScale() {
        val result = PdfViewportWorkingSetPolicy.resolve(
            visiblePageLocal = PdfPageTileRect(0f, 0f, 1600f, 2560f),
            pageWidthPoints = 1600f,
            pageHeightPoints = 2560f,
            requestedRenderScale = 4f,
            highQualityBudgetBytes = 40 * 1024 * 1024,
            visiblePageCount = 2,
            activeViewportCount = 1,
        )

        assertTrue(result.tileSizePx in setOf(1024, 768, 512, 384, 256, 192, 128))
        assertEquals(4f, result.requiredScale, 0f)
        assertEquals(4f, result.actualScale, 0f)
        assertTrue(result.tileSizePx > 128)
        assertTrue(result.maxTileSubmissionsPerPass < 6)
        assertTrue(result.exceedsBudgetShare)
    }

    @Test
    fun fittingViewportKeepsRequestedEffectiveScale() {
        val result = PdfViewportWorkingSetPolicy.resolve(
            visiblePageLocal = PdfPageTileRect(0f, 0f, 300f, 400f),
            pageWidthPoints = 600f,
            pageHeightPoints = 900f,
            requestedRenderScale = 2f,
            highQualityBudgetBytes = 40 * 1024 * 1024,
            visiblePageCount = 1,
            activeViewportCount = 1,
        )

        assertEquals(2f, result.requiredScale, 0f)
        assertEquals(2f, result.actualScale, 0f)
        assertTrue(!result.exceedsBudgetShare)
    }

    @Test
    fun extremeBudgetKeepsRequiredAndActualScale() {
        val result = PdfViewportWorkingSetPolicy.resolve(
            visiblePageLocal = PdfPageTileRect(0f, 0f, 350f, 350f),
            pageWidthPoints = 350f,
            pageHeightPoints = 350f,
            requestedRenderScale = 0.75f,
            highQualityBudgetBytes = 1,
            visiblePageCount = 1,
            activeViewportCount = 1,
        )

        assertEquals(0.75f, result.requiredScale, 0f)
        assertEquals(0.75f, result.actualScale, 0f)
        assertTrue(result.maxTileSubmissionsPerPass < 6)
        assertTrue(result.exceedsBudgetShare)
    }

    @Test
    fun overBudgetHighZoomPrefersAnEfficientGridOverTinyTiles() {
        val result = PdfViewportWorkingSetPolicy.resolve(
            visiblePageLocal = PdfPageTileRect(210f, 252f, 494f, 430f),
            pageWidthPoints = 720f,
            pageHeightPoints = 913f,
            requestedRenderScale = 9.25f,
            highQualityBudgetBytes = 21 * 1024 * 1024,
            visiblePageCount = 1,
            activeViewportCount = 1,
        )

        val tileCount = PdfPageTilePlanner.tilesForVisiblePage(
            PdfPageTileRect(210f, 252f, 494f, 430f),
            pageWidthPoints = 720f,
            pageHeightPoints = 913f,
            renderScale = result.actualScale,
            tileSizePx = result.tileSizePx,
        ).size

        assertEquals(9.25f, result.requiredScale, 0f)
        assertTrue(result.tileSizePx >= 384)
        assertTrue(tileCount < 50)
        assertTrue(result.maxTileSubmissionsPerPass in 1..6)
    }

    @Test
    fun fourGbDeviceBudgetNeverLowersRequiredScale() {
        val processBudget = com.lavacrafter.notes.ink.RenderMemoryCoordinator.resolveBudget(memoryClassMb = 4096)
        val pdfBudget = PdfRenderQueuePolicy.resolveCacheBudgetConfig(
            memoryClassMb = 4096,
            totalBudgetOverrideBytes = processBudget.pdfCacheBytes,
        )

        val result = PdfViewportWorkingSetPolicy.resolve(
            visiblePageLocal = PdfPageTileRect(0f, 0f, 500f, 800f),
            pageWidthPoints = 600f,
            pageHeightPoints = 900f,
            requestedRenderScale = 10f,
            highQualityBudgetBytes = pdfBudget.highQualityBudgetBytes,
            visiblePageCount = 2,
            activeViewportCount = 2,
        )

        assertEquals(10f, result.requiredScale, 0f)
        assertEquals(10f, result.actualScale, 0f)
        assertTrue(result.tileSizePx in setOf(1024, 768, 512, 384, 256, 192, 128))
    }

    @Test
    fun publishedVisibleHighDemandWithoutCacheIsOutstanding() {
        val coordinator = coordinator()
        val request = PdfRenderRequest(
            identity = PdfPageIdentity(1L, "doc.pdf", 0),
            sourceFile = File("doc.pdf"),
            sourceRevision = PdfSourceRevision("doc.pdf", 100L, 10L),
            widthPx = 100,
            heightPx = 100,
            quality = PdfRenderQuality.HIGH,
            scaleBucket = 1f,
            requiredScaleBucket = 1f,
            visible = true,
            nearVisible = true,
            viewportId = 11L,
            requestClass = PdfRenderRequestClass.VISIBLE_FOREGROUND,
        )

        coordinator.protectVisibleHighQualityRequests(
            viewportId = 11L,
            noteId = 1L,
            generation = 1L,
            frameId = 1L,
            requests = listOf(request),
        )

        assertTrue(coordinator.hasOutstandingVisibleHighQualityDemand(11L))
        coordinator.clearViewport(11L)
        assertTrue(!coordinator.hasOutstandingVisibleHighQualityDemand(11L))
        coordinator.shutdown()
    }

    @Test
    fun currentForegroundHighWorkIsDetectedUntilQueuedBatchDrains() {
        val source = File.createTempFile("pdf-visible-high-work", ".pdf")
        val coordinator = coordinator()
        val revision = PdfSourceRevision.from(source)
        val request = PdfRenderRequest(
            identity = PdfPageIdentity(2L, source.absolutePath, 0),
            sourceFile = source,
            sourceRevision = revision,
            widthPx = 128,
            heightPx = 128,
            quality = PdfRenderQuality.HIGH,
            scaleBucket = 4f,
            requiredScaleBucket = 4f,
            visible = true,
            nearVisible = true,
            viewportId = 21L,
            requestClass = PdfRenderRequestClass.VISIBLE_FOREGROUND,
        )
        coordinator.updateViewportContext(
            noteId = 2L,
            currentCanvasPageIndex = 0,
            scrollDirection = com.lavacrafter.notes.ink.ScrollDirection.None,
            isFastScrolling = false,
            isInteracting = false,
            stableRenderScale = 4f,
            generation = 3L,
            viewportId = 21L,
        )
        val job = PdfRenderJob(
            request = request,
            priority = 120,
            generation = 3L,
            distanceToViewport = 0f,
            directionBias = 0,
            enqueuedAtUptimeMs = 1L,
        )
        val queueLock = coordinator.javaClass.getDeclaredField("queueLock").apply { isAccessible = true }
            .get(coordinator)!!
        synchronized(queueLock) {
            @Suppress("UNCHECKED_CAST")
            val jobsByKey = coordinator.javaClass.getDeclaredField("queuedJobsByKey")
                .apply { isAccessible = true }
                .get(coordinator) as MutableMap<PdfBitmapCacheKey, PdfRenderJob>
            @Suppress("UNCHECKED_CAST")
            val jobs = coordinator.javaClass.getDeclaredField("queuedJobs")
                .apply { isAccessible = true }
                .get(coordinator) as java.util.PriorityQueue<PdfRenderJob>
            jobsByKey[request.cacheKey()] = job
            jobs.add(job)
        }

        assertTrue(coordinator.hasOutstandingVisibleHighQualityWork(21L))

        coordinator.clearViewport(21L)
        assertTrue(!coordinator.hasOutstandingVisibleHighQualityWork(21L))
        source.delete()
        coordinator.shutdown()
    }

    @Test
    fun oversizeVisibleHighRequestReportsPermanentReasonAndStopsPendingWork() {
        val source = File.createTempFile("pdf-visible-high-oversize", ".pdf")
        val coordinator = coordinator()
        try {
            val revision = PdfSourceRevision.from(source)
            val request = PdfRenderRequest(
                identity = PdfPageIdentity(3L, source.absolutePath, 0),
                sourceFile = source,
                sourceRevision = revision,
                widthPx = PdfRenderScalePolicy.MAX_RENDER_DIMENSION,
                heightPx = PdfRenderScalePolicy.MAX_RENDER_DIMENSION,
                quality = PdfRenderQuality.HIGH,
                scaleBucket = 4f,
                requiredScaleBucket = 4f,
                visible = true,
                nearVisible = true,
                viewportId = 31L,
                requestClass = PdfRenderRequestClass.VISIBLE_FOREGROUND,
            )
            coordinator.updateViewportContext(
                noteId = 3L,
                currentCanvasPageIndex = 0,
                scrollDirection = com.lavacrafter.notes.ink.ScrollDirection.None,
                isFastScrolling = false,
                isInteracting = false,
                stableRenderScale = 4f,
                generation = 4L,
                viewportId = 31L,
            )
            coordinator.protectVisibleHighQualityRequests(
                viewportId = 31L,
                noteId = 3L,
                generation = 4L,
                frameId = 1L,
                requests = listOf(request),
            )

            val result = coordinator.requestSnapshot(request)

            assertEquals(PdfSnapshotRequestStatus.REJECTED, result.status)
            assertEquals(PdfSnapshotRejectionReason.BITMAP_TOO_LARGE, result.rejectionReason)
            assertTrue(coordinator.hasPendingVisibleHighQualityWork(31L))
        } finally {
            coordinator.clear()
            source.delete()
        }
    }

    @Test
    fun snapshotListenerRunsOutsideMemoryAdmissionLock() {
        val source = File.createTempFile("pdf-listener-lock", ".pdf")
        val coordinator = coordinator()
        val listenerEntered = CountDownLatch(1)
        val releaseListener = CountDownLatch(1)
        val updateCompleted = CountDownLatch(1)
        val revision = PdfSourceRevision.from(source)
        val request = PdfRenderRequest(
            identity = PdfPageIdentity(7L, source.absolutePath, 0),
            sourceFile = source,
            sourceRevision = revision,
            widthPx = 8,
            heightPx = 8,
            quality = PdfRenderQuality.HIGH,
            scaleBucket = 1f,
            visible = true,
            nearVisible = true,
            viewportId = 17L,
            requestClass = PdfRenderRequestClass.VISIBLE_FOREGROUND,
        )
        val snapshot = PdfBitmapSnapshot(
            cacheKey = request.cacheKey(),
            bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888),
            renderWidthPx = 8,
            renderHeightPx = 8,
            createdAtUptimeMs = 1L,
        )
        coordinator.updateViewportContext(
            noteId = 7L,
            currentCanvasPageIndex = 0,
            scrollDirection = com.lavacrafter.notes.ink.ScrollDirection.None,
            isFastScrolling = false,
            isInteracting = false,
            stableRenderScale = 1f,
            generation = 1L,
            viewportId = 17L,
        )
        coordinator.addOnSnapshotCachedListener {
            listenerEntered.countDown()
            releaseListener.await(2, TimeUnit.SECONDS)
        }

        val putThread = Thread {
            invokePutSnapshot(coordinator, snapshot, 1L, request)
        }
        try {
            putThread.start()
            assertTrue(listenerEntered.await(2, TimeUnit.SECONDS))

            Thread {
                coordinator.updateViewportContext(
                    noteId = 7L,
                    currentCanvasPageIndex = 0,
                    scrollDirection = com.lavacrafter.notes.ink.ScrollDirection.None,
                    isFastScrolling = false,
                    isInteracting = false,
                    stableRenderScale = 1f,
                    generation = 2L,
                    viewportId = 17L,
                )
                updateCompleted.countDown()
            }.start()

            assertTrue(updateCompleted.await(1, TimeUnit.SECONDS))
        } finally {
            releaseListener.countDown()
            putThread.join(2_000L)
            source.delete()
            coordinator.shutdown()
        }
    }

    @Test
    fun cacheBudgetBucketsSumToTotalBudget() {
        val coordinator = coordinator()
        val budget = coordinator.resolveCacheBudgetConfig(memoryClassMb = 512)

        assertEquals(
            budget.totalBudgetBytes,
            budget.lowQualityBudgetBytes + budget.mediumQualityBudgetBytes +
                budget.nearHighQualityBudgetBytes + budget.highQualityBudgetBytes,
        )
    }

    @Test
    fun cacheBudgetKeepsHighLargestWhileGivingLowFifteenPercentSafetyNet() {
        val totalBytes = 100 * 1024 * 1024
        val budget = PdfRenderQueuePolicy.resolveCacheBudgetConfig(
            memoryClassMb = 512,
            totalBudgetOverrideBytes = totalBytes,
        )

        assertEquals(totalBytes, budget.totalBudgetBytes)
        assertEquals((totalBytes * 0.15f).toInt(), budget.lowQualityBudgetBytes)
        assertEquals(budget.lowQualityBudgetBytes, budget.mediumQualityBudgetBytes)
        assertEquals(budget.lowQualityBudgetBytes, budget.nearHighQualityBudgetBytes)
        assertTrue(budget.highQualityBudgetBytes > budget.lowQualityBudgetBytes)
        assertTrue(budget.highQualityBudgetBytes > budget.mediumQualityBudgetBytes)
        assertTrue(budget.lowQualityBudgetBytes / (1024 * 1024) > (totalBytes * 0.08f).toInt() / (1024 * 1024))
    }

    @Test
    fun visibleNearHighMayExceedSoftBudgetOnlyForPresentedCoverageUnderHardCeiling() {
        val usage = PdfProcessMemoryUsage(20L, 0L, 0L, 0L)

        assertTrue(
            PdfRenderMemoryPolicy.canAdmitVisibleNearHighOverSoftBudget(
                currentNearHighBytes = 16L,
                incomingBytes = 8L,
                nearHighSoftBudgetBytes = 20L,
                hasPresentedVisibleCoverage = true,
                usageBeforeIncoming = usage,
                hardCeilingBytes = 32L,
            ),
        )
        assertTrue(
            !PdfRenderMemoryPolicy.canAdmitVisibleNearHighOverSoftBudget(
                currentNearHighBytes = 16L,
                incomingBytes = 8L,
                nearHighSoftBudgetBytes = 20L,
                hasPresentedVisibleCoverage = false,
                usageBeforeIncoming = usage,
                hardCeilingBytes = 32L,
            ),
        )
        assertTrue(
            !PdfRenderMemoryPolicy.canAdmitVisibleNearHighOverSoftBudget(
                currentNearHighBytes = 16L,
                incomingBytes = 16L,
                nearHighSoftBudgetBytes = 20L,
                hasPresentedVisibleCoverage = true,
                usageBeforeIncoming = usage,
                hardCeilingBytes = 32L,
            ),
        )
    }

    @Test
    fun speculativeNearHighUsesSoftBudgetRatherThanPhysicalCacheCeiling() {
        val limit = PdfRenderQueuePolicy.speculativeLimitBytes(
            PdfRenderQuality.NEAR_HIGH,
            softBudgetBytes = 20,
            physicalMaxBytes = 100,
        )

        assertEquals(20L, limit)
        assertTrue(!PdfRenderQueuePolicy.canInsertWithoutEviction(16L, 0L, 8L, limit))
    }

    @Test
    fun ordinaryNearHighAdmissionKeepsProtectedTilesAndReclaimsUnprotectedStaleTiles() {
        val currentDemand = cacheKey(PdfRenderQuality.HIGH, left = 0f)
        val protected = cacheKey(PdfRenderQuality.NEAR_HIGH, left = 300f)
        val intersecting = cacheKey(PdfRenderQuality.NEAR_HIGH, left = 50f)
        val stale = cacheKey(PdfRenderQuality.NEAR_HIGH, left = 200f)

        val victims = PdfNearHighAdmissionPolicy.ordinaryVictims(
            cachedKeys = listOf(protected, intersecting, stale),
            protectedKeys = setOf(protected),
            isCurrentSpatialDemand = { key ->
                PdfNearHighAdmissionPolicy.isCurrentSpatialDemand(key, setOf(currentDemand))
            },
            isExactCurrentGenerationBootstrap = { false },
        )

        assertEquals(listOf(stale), victims)
    }

    @Test
    fun staleMetadataAloneDoesNotProtectNearHighButExactCurrentBootstrapCanGrowInitialWorkingSet() {
        val stale = cacheKey(PdfRenderQuality.NEAR_HIGH, left = 200f)
        assertEquals(
            listOf(stale),
            PdfNearHighAdmissionPolicy.ordinaryVictims(
                cachedKeys = listOf(stale),
                protectedKeys = emptySet(),
                isCurrentSpatialDemand = { false },
                isExactCurrentGenerationBootstrap = { false },
            ),
        )
        assertTrue(
            !PdfNearHighAdmissionPolicy.isExactCurrentGenerationBootstrap(
                metadataVisible = true,
                cachedGeneration = 4L,
                currentGeneration = 5L,
                hasPublishedCurrentHighDemand = false,
            ),
        )
        assertTrue(
            PdfNearHighAdmissionPolicy.isExactCurrentGenerationBootstrap(
                metadataVisible = true,
                cachedGeneration = 5L,
                currentGeneration = 5L,
                hasPublishedCurrentHighDemand = false,
            ),
        )
        assertTrue(
            PdfNearHighAdmissionPolicy.permitsVisibleOverSoftGrowth(
                incomingIsCurrentSpatialDemand = false,
                incomingIsExactCurrentGenerationBootstrap = true,
                hasCurrentOrPresentedCoverage = false,
            ),
        )
    }

    private fun cacheKey(quality: PdfRenderQuality, left: Float) = PdfBitmapCacheKey(
        identity = PdfPageIdentity(1L, "page.pdf", 0),
        widthPx = 100,
        heightPx = 100,
        quality = quality,
        scaleBucket = 1f,
        isWholePage = false,
        offsetX = -left,
    )

    private fun coordinator(): PdfRenderCoordinator {
        val constructor = PdfRenderCoordinator::class.java.getDeclaredConstructor(android.content.Context::class.java)
        constructor.isAccessible = true
        return constructor.newInstance(RuntimeEnvironment.getApplication())
    }

    private fun invokePutSnapshot(
        coordinator: PdfRenderCoordinator,
        snapshot: PdfBitmapSnapshot,
        generation: Long,
        request: PdfRenderRequest,
    ) {
        coordinator.javaClass.getDeclaredMethod(
            "putSnapshot",
            PdfBitmapSnapshot::class.java,
            java.lang.Long.TYPE,
            PdfRenderRequest::class.java,
        ).apply { isAccessible = true }
            .invoke(coordinator, snapshot, generation, request)
    }
}
