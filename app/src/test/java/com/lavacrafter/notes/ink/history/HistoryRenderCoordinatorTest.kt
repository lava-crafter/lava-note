package com.lavacrafter.notes.ink.history

import android.graphics.Bitmap
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistoryRenderCoordinatorTest {
    private val content = content(1L)

    @Test
    fun repeatedDemandForSameKeyProducesOneRaster() {
        val rasterizer = FakeRasterizer()
        val coordinator = coordinator(rasterizer)
        val request = highRequest(content, 0)
        try {
            repeat(100) { revision -> coordinator.publishDemand(demand(revision.toLong(), listOf(request))) }

            assertTrue(eventually { coordinator.getHigh(request.key as HistoryHighKey) != null })
            assertEquals(1, rasterizer.callCount.get())
            assertEquals(setOf(request.key), coordinator.committedHighKeys())
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun visibleHighCommitsOnlyWhenWholeVisibleSetIsReady() {
        val rasterizer = FakeRasterizer(blockCall = 2)
        val coordinator = coordinator(rasterizer)
        val first = highRequest(content, 0)
        val second = highRequest(content, 1)
        try {
            coordinator.publishDemand(demand(1L, listOf(first, second)))
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))
            assertNotNull(coordinator.getHigh(first.key as HistoryHighKey))
            assertTrue(coordinator.committedHighKeys().isEmpty())

            rasterizer.releaseBlockedCall.countDown()

            assertTrue(eventually { coordinator.committedHighKeys().size == 2 })
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            coordinator.close()
        }
    }

    @Test
    fun explicitEmptyHighMarkersSatisfyAtomicCommitBarrier() {
        val calls = AtomicInteger(0)
        val coordinator = coordinator(
            HistoryRasterizer { _, _ ->
                calls.incrementAndGet()
                HistoryRasterResult.Success(null, emptySet())
            },
        )
        val first = highRequest(content, 0)
        val second = highRequest(content, 1)
        try {
            coordinator.publishDemand(demand(1L, listOf(first, second)))

            assertTrue(eventually { coordinator.committedHighKeys() == setOf(first.key, second.key) })
            assertEquals(2, calls.get())
            assertNotNull(coordinator.getHigh(first.key as HistoryHighKey))
            assertNotNull(coordinator.getHigh(second.key as HistoryHighKey))
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun obsoleteInFlightResultIsRecycledAndNeverAdmitted() {
        val rasterizer = FakeRasterizer(blockCall = 1, honorCancellation = false)
        val coordinator = coordinator(rasterizer)
        val obsolete = highRequest(content, 0)
        val replacementContent = content.copy(contentRevision = 2L)
        val replacement = highRequest(replacementContent, 0)
        try {
            coordinator.publishDemand(demand(1L, listOf(obsolete)))
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))
            coordinator.publishDemand(demand(2L, listOf(replacement)))
            rasterizer.releaseBlockedCall.countDown()

            assertTrue(eventually { coordinator.getHigh(replacement.key as HistoryHighKey) != null })
            val obsoleteBitmap = rasterizer.bitmaps.first()
            assertTrue(eventually { obsoleteBitmap.isRecycled })
            assertEquals(null, coordinator.getHigh(obsolete.key as HistoryHighKey))
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            coordinator.close()
        }
    }

    @Test
    fun committedHighIsRetiredAsOneSetBeforePressureAdmitsReplacement() {
        val rasterizer = FakeRasterizer()
        val coordinator = HistoryRenderCoordinator(
            rasterizer = rasterizer,
            baseCacheBytes = 1_024L,
            highCacheBytes = 64L,
        )
        val old = highRequest(content, 0, HistoryScaleBucketId(1_000))
        val replacement = highRequest(content, 0, HistoryScaleBucketId(1_250))
        try {
            coordinator.publishDemand(demand(1L, listOf(old)))
            assertTrue(eventually { coordinator.committedHighKeys() == setOf(old.key) })
            val oldBitmap = rasterizer.bitmaps.single()

            coordinator.publishDemand(demand(2L, listOf(replacement)))

            assertTrue(eventually { coordinator.committedHighKeys() == setOf(replacement.key) })
            assertTrue(eventually { oldBitmap.isRecycled })
            assertEquals(null, coordinator.getHigh(old.key as HistoryHighKey))
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun visibleHighSetLargerThanBudgetIsSuppressedWithoutPermanentPendingWork() {
        val rasterizer = FakeRasterizer()
        val coordinator = HistoryRenderCoordinator(
            rasterizer = rasterizer,
            baseCacheBytes = 1_024L,
            highCacheBytes = 64L,
        )
        val first = highRequest(content, 0)
        val second = highRequest(content, 1)
        try {
            val accepted = coordinator.publishDemand(demand(1L, listOf(first, second)))

            assertTrue(accepted.visibleHigh.isEmpty())
            assertEquals(2, accepted.budgetBlockedVisibleHighCount)
            assertTrue(eventually { !coordinator.hasPendingWork() })
            assertEquals(0, rasterizer.callCount.get())
            assertEquals(2, coordinator.snapshot().budgetBlockedVisibleHighCount)
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun appendKeepsPreviousBaseUntilCurrentBaseIsReady() {
        val rasterizer = FakeRasterizer(blockCall = 2)
        val coordinator = coordinator(rasterizer)
        val oldBase = baseRequest(content)
        val appendedContent = content.copy(contentRevision = 2L)
        val currentBase = baseRequest(appendedContent)
        try {
            coordinator.publishDemand(baseDemand(1L, oldBase, HistoryMutationKind.NONE))
            assertTrue(eventually { coordinator.getBase(oldBase.key as HistoryBaseKey) != null })

            coordinator.publishDemand(baseDemand(2L, currentBase, HistoryMutationKind.APPEND))
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))
            assertNotNull(coordinator.getAppendSafeBase(currentBase.key.pageIdentity))

            rasterizer.releaseBlockedCall.countDown()
            assertTrue(eventually { coordinator.getBase(currentBase.key as HistoryBaseKey) != null })
            assertTrue(eventually { coordinator.getAppendSafeBase(currentBase.key.pageIdentity) == null })
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            coordinator.close()
        }
    }

    @Test
    fun currentBaseReplacesAppendSafeBaseWhenBudgetFitsOnlyOneSnapshot() {
        val rasterizer = FakeRasterizer()
        val coordinator = HistoryRenderCoordinator(
            rasterizer = rasterizer,
            baseCacheBytes = 64L,
            highCacheBytes = 1_024L,
        )
        val oldBase = baseRequest(content)
        val appendedContent = content.copy(contentRevision = 2L)
        val currentBase = baseRequest(appendedContent)
        try {
            coordinator.publishDemand(baseDemand(1L, oldBase, HistoryMutationKind.NONE))
            assertTrue(eventually { coordinator.getBase(oldBase.key as HistoryBaseKey) != null })

            coordinator.publishDemand(baseDemand(2L, currentBase, HistoryMutationKind.APPEND))

            assertTrue(eventually { coordinator.getBase(currentBase.key as HistoryBaseKey) != null })
            assertEquals(null, coordinator.getAppendSafeBase(currentBase.key.pageIdentity))
            assertTrue(eventually { !coordinator.hasPendingWork() })
        } finally {
            coordinator.close()
        }
    }

    private fun coordinator(rasterizer: HistoryRasterizer) = HistoryRenderCoordinator(
        rasterizer = rasterizer,
        baseCacheBytes = 1_024L * 1_024L,
        highCacheBytes = 1_024L * 1_024L,
    )

    private fun demand(revision: Long, high: List<HistoryRasterRequest>): HistoryTileDemand = HistoryTileDemand(
        revision = revision,
        sceneGeneration = revision,
        contentIdentity = high.first().key.pageIdentity.content,
        targetHighBucket = (high.first().key as HistoryHighKey).scaleBucket,
        visibleBase = emptyList(),
        visibleHigh = high,
        guardHigh = emptyList(),
        nearPageBase = emptyList(),
    )

    private fun baseDemand(
        revision: Long,
        base: HistoryRasterRequest,
        mutationKind: HistoryMutationKind,
    ): HistoryTileDemand = HistoryTileDemand(
        revision = revision,
        sceneGeneration = revision,
        contentIdentity = base.key.pageIdentity.content,
        targetHighBucket = HistoryScaleBucketId(1_000),
        mutationKind = mutationKind,
        visibleBase = listOf(base),
    )

    private fun highRequest(
        contentIdentity: HistoryContentIdentity,
        x: Int,
        bucket: HistoryScaleBucketId = HistoryScaleBucketId(1_000),
    ): HistoryRasterRequest {
        val pageIdentity = HistoryPageIdentity(
            content = contentIdentity,
            pageId = 1L,
            pageIndex = 0,
            documentRect = HistoryRect(0f, 0f, 1_000f, 1_000f),
        )
        return HistoryRasterRequest(
            key = HistoryHighKey(pageIdentity, bucket, x, 0),
            page = HistoryPageSnapshot(pageIdentity, emptyList()),
            widthPx = 4,
            heightPx = 4,
            renderScale = 1f,
            renderDocumentRect = HistoryRect(x * 4f, 0f, x * 4f + 4f, 4f),
            coreDocumentRect = HistoryRect(x * 4f, 0f, x * 4f + 4f, 4f),
            priority = HistoryRasterPriority.VISIBLE_HIGH,
            completionStamp = HistoryCompletionStamp(
                anchorGeneration = 1L,
                sceneGeneration = 1L,
                contentRevision = contentIdentity.contentRevision,
                noteId = contentIdentity.noteId,
                branchId = contentIdentity.branchId,
                reuseContextSignature = null,
            ),
        )
    }

    private fun baseRequest(contentIdentity: HistoryContentIdentity): HistoryRasterRequest {
        val pageIdentity = HistoryPageIdentity(
            content = contentIdentity,
            pageId = 1L,
            pageIndex = 0,
            documentRect = HistoryRect(0f, 0f, 100f, 100f),
        )
        return HistoryRasterRequest(
            key = HistoryBaseKey(pageIdentity, HistoryScaleBucketId(750)),
            page = HistoryPageSnapshot(pageIdentity, emptyList()),
            widthPx = 4,
            heightPx = 4,
            renderScale = .75f,
            renderDocumentRect = pageIdentity.documentRect,
            coreDocumentRect = pageIdentity.documentRect,
            priority = HistoryRasterPriority.VISIBLE_BASE,
            completionStamp = HistoryCompletionStamp(
                anchorGeneration = 1L,
                sceneGeneration = contentIdentity.contentRevision,
                contentRevision = contentIdentity.contentRevision,
                noteId = contentIdentity.noteId,
                branchId = contentIdentity.branchId,
                reuseContextSignature = null,
            ),
        )
    }

    private fun content(revision: Long) = HistoryContentIdentity(
        noteId = 1L,
        branchId = "main",
        sourceInstanceId = 1,
        contentRevision = revision,
        hiddenStrokeIds = emptyList(),
        geometrySignature = 1,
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
        private val blockCall: Int? = null,
        private val honorCancellation: Boolean = true,
    ) : HistoryRasterizer {
        val callCount = AtomicInteger(0)
        val bitmaps: MutableList<Bitmap> = Collections.synchronizedList(mutableListOf())
        val blockedCallStarted = CountDownLatch(1)
        val releaseBlockedCall = CountDownLatch(if (blockCall == null) 0 else 1)

        override fun rasterize(request: HistoryRasterRequest, isCanceled: () -> Boolean): HistoryRasterResult {
            val call = callCount.incrementAndGet()
            if (call == blockCall) {
                blockedCallStarted.countDown()
                releaseBlockedCall.await(2, TimeUnit.SECONDS)
            }
            if (honorCancellation && isCanceled()) return HistoryRasterResult.StaleOrCanceled
            val bitmap = Bitmap.createBitmap(request.widthPx, request.heightPx, Bitmap.Config.ARGB_8888)
            bitmaps += bitmap
            return HistoryRasterResult.Success(bitmap, emptySet())
        }
    }
}
