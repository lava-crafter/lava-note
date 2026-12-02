// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import android.graphics.Bitmap
import com.lavacrafter.notes.ink.RenderMemoryAllocator
import com.lavacrafter.notes.performance.CanvasMeasurementRecorder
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
class HistoryRenderCoordinatorTest {
    @Test
    fun closeDelegatesToRasterizerExactlyOnce() {
        val closes = AtomicInteger()
        val rasterizer = object : HistoryRasterizer {
            override fun rasterize(request: HistoryRasterRequest, isCanceled: () -> Boolean) =
                HistoryRasterResult.StaleOrCanceled
            override fun close() { closes.incrementAndGet() }
        }
        val coordinator = coordinator(rasterizer)

        coordinator.close()
        coordinator.close()

        assertEquals(1, closes.get())
    }

    @Test
    fun actualDrawsRetireAMultiRegionSourceOnlyAfterEveryContributionIsReplaced() {
        val rasterizer = FakeRasterizer(blockCall = 3)
        val coordinator = HistoryRenderCoordinator(rasterizer, 256L, 256L, transitionHeadroomBytes = 0)
        val old = highRequest(content, 0).copy(widthPx = 8,
            coreBitmapRect = HistoryPixelRect(0, 0, 8, 4),
            renderDocumentRect = HistoryRect(0f, 0f, 8f, 4f), coreDocumentRect = HistoryRect(0f, 0f, 8f, 4f))
        val edited = content.copy(contentRevision = 2)
        val first = highRequest(edited, 0)
        val second = highRequest(edited, 1)
        val viewport = old.coreDocumentRect
        try {
            coordinator.publishDemand(demand(1, listOf(old)))
            assertTrue(eventually { coordinator.getHigh(old.key as HistoryHighKey) != null })
            val bitmap = coordinator.getHigh(old.key as HistoryHighKey)!!.bitmap!!
            coordinator.publishDemand(demand(2, listOf(first, second)).copy(mutationKind = HistoryMutationKind.REMOVE,
                minimumRepairScale = 1f,
                mutationDirtyBoundsByPageId = mapOf(1L to listOf(HistoryRect(0f, 0f, 1f, 4f)))))
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))
            val firstKeys = setOf(first.key, old.key)
            val stale = coordinator.protectPresentation(2, first.key.pageIdentity, viewport, firstKeys)!!
            coordinator.acknowledgePresentation(stale, firstKeys)
            assertFalse("first actual improvement must retain the source's second region", bitmap.isRecycled)
            assertTrue(coordinator.highPresentation().fallbackKeys.contains(old.key))
            assertEquals(setOf(first.key), coordinator.displayedHighKeys())

            rasterizer.releaseBlockedCall.countDown()
            assertTrue(eventually { coordinator.committedHighKeys().contains(second.key) })
            coordinator.acknowledgePresentation(stale, setOf(first.key, second.key))
            assertFalse("old-generation acknowledgement must not retire current protection", bitmap.isRecycled)
            assertEquals(HistoryMutationKind.REMOVE, coordinator.mutationTransitionKind())
            acknowledge(coordinator, first.key.pageIdentity, viewport, setOf(first.key, second.key))
            assertTrue(bitmap.isRecycled)
            assertEquals(HistoryMutationKind.NONE, coordinator.mutationTransitionKind())
            assertEquals(setOf(first.key, second.key), coordinator.displayedHighKeys())
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            coordinator.close()
        }
    }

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
    fun staleDemandDoesNotReplaceAllocatorWorkingSet() {
        val allocator = RenderMemoryAllocator(capBytes = 1L * 1024L * 1024L)
        val rasterizer = FakeRasterizer(blockCall = 1)
        val coordinator = HistoryRenderCoordinator(
            rasterizer = rasterizer,
            baseCacheBytes = allocator.capBytes,
            highCacheBytes = allocator.capBytes,
            memoryAllocator = allocator,
            memoryOwnerId = "history-working-set-test",
        )
        val first = highRequest(content, 0)
        val second = highRequest(content, 1)
        try {
            coordinator.publishDemand(demand(2L, listOf(first, second)))
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))
            val beforeStale = allocator.snapshot()

            coordinator.publishDemand(demand(1L, listOf(first)))

            val afterStale = allocator.snapshot()
            assertEquals(beforeStale.generation, afterStale.generation)
            assertEquals(
                first.estimatedBytes + second.estimatedBytes,
                afterStale.totalVisibleExactWorkingSetBytes,
            )
            assertEquals(2L, coordinator.snapshot().demandRevision)
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            coordinator.close()
        }
    }

    @Test
    fun clearedDemandCannotBeRepublishedAtItsOldRevision() {
        val allocator = RenderMemoryAllocator(capBytes = 1L * 1024L * 1024L)
        val rasterizer = FakeRasterizer(blockCall = 1)
        val coordinator = HistoryRenderCoordinator(
            rasterizer = rasterizer,
            baseCacheBytes = allocator.capBytes,
            highCacheBytes = allocator.capBytes,
            memoryAllocator = allocator,
            memoryOwnerId = "history-clear-working-set-test",
        )
        val request = highRequest(content, 0)
        try {
            coordinator.publishDemand(demand(1L, listOf(request)))
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))
            coordinator.clearDemand()
            val afterClear = allocator.snapshot()

            coordinator.publishDemand(demand(1L, listOf(request)))

            val afterStale = allocator.snapshot()
            assertEquals(afterClear.generation, afterStale.generation)
            assertEquals(0L, afterStale.totalVisibleExactWorkingSetBytes)

            coordinator.publishDemand(demand(2L, listOf(request)))
            assertEquals(request.estimatedBytes, allocator.snapshot().totalVisibleExactWorkingSetBytes)
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            coordinator.close()
        }
    }

    @Test
    fun visibleHighBecomesPresentableAsEachTileIsReady() {
        val rasterizer = FakeRasterizer(blockCall = 2)
        val coordinator = coordinator(rasterizer)
        val first = highRequest(content, 0)
        val second = highRequest(content, 1)
        try {
            coordinator.publishDemand(demand(1L, listOf(first, second)))
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))
            assertNotNull(coordinator.getHigh(first.key as HistoryHighKey))
            assertEquals(setOf(first.key), coordinator.committedHighKeys())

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
    fun sameContentViewportChangeLetsInFlightRasterFinishForCacheReuse() {
        val rasterizer = FakeRasterizer(blockCall = 1, honorCancellation = true)
        val coordinator = coordinator(rasterizer)
        val first = highRequest(content, 0)
        try {
            coordinator.publishDemand(demand(1L, listOf(first)))
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))

            coordinator.publishDemand(HistoryTileDemand.empty(2L, content))
            rasterizer.releaseBlockedCall.countDown()

            assertTrue(eventually { !coordinator.hasPendingWork() })
            assertNotNull(coordinator.getHigh(first.key as HistoryHighKey))
            assertEquals(1, rasterizer.callCount.get())

            coordinator.publishDemand(demand(3L, listOf(first)))
            assertTrue(eventually { coordinator.committedHighKeys() == setOf(first.key) })
            assertEquals(1, rasterizer.callCount.get())
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            coordinator.close()
        }
    }

    @Test
    fun fastMovePresentsCachedCurrentViewportWithoutSchedulingHighRaster() {
        val rasterizer = FakeRasterizer()
        val coordinator = coordinator(rasterizer)
        val first = highRequest(content, 0)
        val second = highRequest(content, 1)
        try {
            coordinator.publishDemand(demand(1L, listOf(first, second)))
            assertTrue(eventually { coordinator.committedHighKeys().size == 2 })
            coordinator.publishDemand(demand(2L, listOf(first)))
            val beforeCachedPlan = coordinator.presentationGeneration()

            val fast = HistoryTileDemand.empty(3L, content).copy(
                visiblePresentationHighKeys = setOf(second.key as HistoryHighKey),
            )
            coordinator.publishDemand(fast)

            assertEquals(setOf(second.key), coordinator.committedHighKeys())
            assertTrue(coordinator.presentationGeneration() > beforeCachedPlan)
            assertTrue(coordinator.highPresentation().currentKeysFor(1L).contains(second.key))
            assertEquals(0, coordinator.snapshot().missingVisibleHighCount)
            assertEquals(2, rasterizer.callCount.get())
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun fastMoveUncachedViewportDoesNotRasterUntilPanResumes() {
        val rasterizer = FakeRasterizer()
        val coordinator = coordinator(rasterizer)
        val first = highRequest(content, 0)
        val second = highRequest(content, 1)
        try {
            coordinator.publishDemand(demand(1L, listOf(first)))
            assertTrue(eventually { coordinator.committedHighKeys() == setOf(first.key) })

            coordinator.publishDemand(HistoryTileDemand.empty(2L, content).copy(
                visiblePresentationHighKeys = setOf(second.key as HistoryHighKey),
            ))
            assertTrue(coordinator.committedHighKeys().isEmpty())
            assertTrue(coordinator.highPresentation().fallbackKeys.isEmpty())
            assertEquals(1, rasterizer.callCount.get())

            coordinator.publishDemand(demand(3L, listOf(second)))
            assertTrue(eventually { coordinator.committedHighKeys() == setOf(second.key) })
            assertEquals(2, rasterizer.callCount.get())
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun missingVisibleCoverageCancelsAnOffscreenInFlightRaster() {
        val rasterizer = FakeRasterizer(blockCall = 1, honorCancellation = true)
        val coordinator = coordinator(rasterizer)
        val first = highRequest(content, 0)
        val second = highRequest(content, 1)
        try {
            coordinator.publishDemand(demand(1L, listOf(first)))
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))

            coordinator.publishDemand(demand(2L, listOf(second)))
            rasterizer.releaseBlockedCall.countDown()

            assertTrue(eventually { coordinator.getHigh(second.key as HistoryHighKey) != null })
            assertEquals(null, coordinator.getHigh(first.key as HistoryHighKey))
            assertEquals(2, rasterizer.callCount.get())
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            coordinator.close()
        }
    }

    @Test
    fun blockedWorkerTakesNewlyVisibleWorkBeforeOlderGuards() {
        val rasterizer = FakeRasterizer(blockCall = 1)
        val coordinator = coordinator(rasterizer)
        val visible = highRequest(content, 0)
        val guards = listOf(1, 2).map { highRequest(content, it).copy(priority = HistoryRasterPriority.GUARD_HIGH) }
        val newlyVisible = highRequest(content, 3)
        try {
            coordinator.publishDemand(demand(1L, listOf(visible)).copy(guardHigh = guards))
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))
            coordinator.publishDemand(demand(2L, listOf(visible, newlyVisible)).copy(guardHigh = guards))
            rasterizer.releaseBlockedCall.countDown()

            assertTrue(eventually { !coordinator.hasPendingWork() })
            assertEquals(listOf(visible.key, newlyVisible.key) + guards.map { it.key }, rasterizer.keys.toList())
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            coordinator.close()
        }
    }

    @Test
    fun queuedWorkNoLongerDemandedNeverReachesTheRasterizer() {
        val rasterizer = FakeRasterizer(blockCall = 1)
        val coordinator = coordinator(rasterizer)
        val running = highRequest(content, 0)
        val final = highRequest(content, 9)
        try {
            coordinator.publishDemand(demand(1L, (0..3).map { highRequest(content, it) }))
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))
            (2L..40L).forEach { revision ->
                coordinator.publishDemand(demand(revision, listOf(running, highRequest(content, 4 + (revision % 4).toInt()))))
            }
            coordinator.publishDemand(demand(41L, listOf(running, final)))
            rasterizer.releaseBlockedCall.countDown()

            assertTrue(eventually { coordinator.committedHighKeys() == setOf(running.key, final.key) })
            assertEquals(listOf(running.key, final.key), rasterizer.keys.toList())
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            coordinator.close()
        }
    }

    @Test
    fun oneWorkerLaunchAtATimeAndNothingIsScheduledOnceDemandIsSatisfiedOrFailed() {
        val dispatcher = com.lavacrafter.notes.ink.QueuedRasterTestDispatcher()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + dispatcher)
        val calls = AtomicInteger(0)
        val failing = highRequest(content, 1)
        val coordinator = HistoryRenderCoordinator(
            rasterizer = HistoryRasterizer { request, _ ->
                calls.incrementAndGet()
                if (request.key == failing.key) HistoryRasterResult.Failure
                else HistoryRasterResult.Success(Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888), emptySet())
            },
            baseCacheBytes = 1_024L * 1_024L,
            highCacheBytes = 1_024L * 1_024L,
            scope = scope,
        )
        val first = highRequest(content, 0)
        try {
            coordinator.publishDemand(demand(1L, listOf(first, failing)))
            repeat(20) { coordinator.publishDemand(demand(1L, listOf(first, failing))) }
            assertEquals("a blocked worker must not be launched again", 1, dispatcher.pendingCount)

            dispatcher.runAll()

            assertEquals(2, calls.get())
            assertNotNull(coordinator.getHigh(first.key as HistoryHighKey))
            assertFalse(coordinator.hasPendingWork())
            assertEquals("a failure is not retried within its demand revision", 0, dispatcher.pendingCount)
            coordinator.publishDemand(demand(1L, listOf(first, failing)))
            assertEquals(0, dispatcher.pendingCount)
        } finally {
            coordinator.close()
            dispatcher.runAll()
        }
    }

    @Test
    fun committedHighSurvivesPressureUntilSuccessfulReplacementPresentation() {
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
            assertFalse(oldBitmap.isRecycled)
            acknowledge(coordinator, replacement.key.pageIdentity, replacement.coreDocumentRect, setOf(replacement.key))
            assertTrue(eventually { oldBitmap.isRecycled })
            assertEquals(null, coordinator.getHigh(old.key as HistoryHighKey))
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun scaleChangeRetainsOldRegionCoverageEvenAfterTargetTileIsReady() {
        val rasterizer = FakeRasterizer(blockCall = 2)
        val coordinator = coordinator(rasterizer)
        val old = highRequest(content, 0, HistoryScaleBucketId(1_000))
        val target = highRequest(content, 0, HistoryScaleBucketId(1_250))
        try {
            coordinator.publishDemand(demand(1L, listOf(old)))
            assertTrue(eventually { coordinator.committedHighKeys() == setOf(old.key) })

            coordinator.publishDemand(demand(2L, listOf(target)))
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))

            val pending = coordinator.highPresentation()
            assertTrue(pending.currentKeys.isEmpty())
            assertEquals(setOf(old.key), pending.fallbackKeys)
            assertTrue(pending.currentKeysFor(old.key.pageIdentity.pageId).isEmpty())
            assertEquals(listOf(old.key), pending.fallbackKeysFor(old.key.pageIdentity.pageId))

            rasterizer.releaseBlockedCall.countDown()

            assertTrue(eventually { coordinator.committedHighKeys() == setOf(target.key) })
            val committed = coordinator.highPresentation()
            // The old 1x tile also covers a wider document region than the 1.25x tile.
            assertEquals(setOf(old.key), committed.fallbackKeys)
            assertEquals(listOf(target.key), committed.currentKeysFor(target.key.pageIdentity.pageId))
            assertNotNull(coordinator.getHigh(old.key as HistoryHighKey))
            acknowledge(coordinator, target.key.pageIdentity, target.coreDocumentRect, setOf(target.key))
            assertTrue(eventually { old.key !in coordinator.highPresentation().fallbackKeys })
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            coordinator.close()
        }
    }

    @Test
    fun uiHiddenKeepsOnlyCurrentVisibleTilesSoReturningNeedsNoRaster() {
        val rasterizer = FakeRasterizer()
        val coordinator = coordinator(rasterizer)
        val offscreen = highRequest(content, 1)
        val visible = highRequest(content, 0)
        try {
            coordinator.publishDemand(demand(1L, listOf(offscreen)))
            assertTrue(eventually { coordinator.committedHighKeys() == setOf(offscreen.key) })
            coordinator.publishDemand(demand(2L, listOf(visible)))
            assertTrue(eventually { coordinator.committedHighKeys() == setOf(visible.key) })

            coordinator.trimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)

            assertNotNull(coordinator.getHigh(visible.key as HistoryHighKey))
            assertNull(coordinator.getHigh(offscreen.key as HistoryHighKey))
            coordinator.publishDemand(demand(3L, listOf(visible)))
            assertTrue(eventually { coordinator.committedHighKeys() == setOf(visible.key) })
            assertEquals("returning reuses the kept tile", 2, rasterizer.callCount.get())
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun viewInactiveBeforeHiddenAndBackgroundTrimsStillKeepsVisibleTile() {
        val rasterizer = FakeRasterizer()
        val coordinator = coordinator(rasterizer)
        val offscreen = highRequest(content, 1)
        val visible = highRequest(content, 0)
        try {
            coordinator.publishDemand(demand(1L, listOf(offscreen)))
            assertTrue(eventually { coordinator.committedHighKeys() == setOf(offscreen.key) })
            coordinator.publishDemand(demand(2L, listOf(visible)))
            assertTrue(eventually { coordinator.committedHighKeys() == setOf(visible.key) })

            coordinator.clearDemand()
            coordinator.trimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            coordinator.trimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)

            assertNotNull(coordinator.getHigh(visible.key as HistoryHighKey))
            assertNull(coordinator.getHigh(offscreen.key as HistoryHighKey))
            coordinator.publishDemand(demand(3L, listOf(visible)))
            assertTrue(eventually { coordinator.committedHighKeys() == setOf(visible.key) })
            assertEquals("returning reuses the kept tile", 2, rasterizer.callCount.get())
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun hiddenAndBackgroundTrimsAttributeEvictionsToMemoryPressure() {
        listOf(
            android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
            android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
        ).forEach { level ->
            val recorder = CanvasMeasurementRecorder(clock = { 0L })
            val coordinator = HistoryRenderCoordinator(
                FakeRasterizer(), 1_024L * 1_024L, 1_024L * 1_024L, residencyRecorder = { recorder },
            )
            val offscreen = highRequest(content, 1)
            val visible = highRequest(content, 0)
            try {
                coordinator.publishDemand(demand(1L, listOf(offscreen)))
                assertTrue(eventually { coordinator.committedHighKeys() == setOf(offscreen.key) })
                coordinator.publishDemand(demand(2L, listOf(visible)))
                assertTrue(eventually { coordinator.committedHighKeys() == setOf(visible.key) })

                coordinator.trimMemory(level)

                assertNull(coordinator.getHigh(offscreen.key as HistoryHighKey))
                @Suppress("UNCHECKED_CAST")
                val removed = (recorder.snapshot()["residencyEvents"] as List<Map<String, Any?>>)
                    .filter { it["event"] == "removed" }
                assertEquals(listOf("memory-pressure:$level"), removed.map { it["cause"] })
            } finally {
                coordinator.close()
            }
        }
    }

    @Test
    fun runningLowReleasesOtherTilesAndCriticalAlsoReleasesGuards() {
        val rasterizer = FakeRasterizer()
        val coordinator = coordinator(rasterizer)
        val offscreen = highRequest(content, 1)
        val visible = highRequest(content, 0)
        val guard = highRequest(content, 2).copy(priority = HistoryRasterPriority.GUARD_HIGH)
        try {
            coordinator.publishDemand(demand(1L, listOf(offscreen)))
            assertTrue(eventually { coordinator.committedHighKeys() == setOf(offscreen.key) })
            coordinator.publishDemand(demand(2L, listOf(visible)).copy(guardHigh = listOf(guard)))
            assertTrue(eventually {
                coordinator.committedHighKeys() == setOf(visible.key) && coordinator.getHigh(guard.key as HistoryHighKey) != null
            })
            acknowledge(coordinator, visible.key.pageIdentity, visible.coreDocumentRect, setOf(visible.key))
            assertTrue(eventually { coordinator.highPresentation().fallbackKeys.isEmpty() })

            coordinator.trimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            assertNull(coordinator.getHigh(offscreen.key as HistoryHighKey))
            assertNotNull(coordinator.getHigh(visible.key as HistoryHighKey))
            assertNotNull("LOW keeps the guard", coordinator.getHigh(guard.key as HistoryHighKey))

            coordinator.trimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
            assertNull(coordinator.getHigh(guard.key as HistoryHighKey))
            assertNotNull(coordinator.getHigh(visible.key as HistoryHighKey))
            Thread.sleep(50L)
            assertEquals("pressure trims do not raster again", 3, rasterizer.callCount.get())
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun runningLowReleasesEverythingOfAPaneWithoutDemand() {
        val coordinator = coordinator(FakeRasterizer())
        val visible = highRequest(content, 0)
        try {
            coordinator.publishDemand(demand(1L, listOf(visible)))
            assertTrue(eventually { coordinator.committedHighKeys() == setOf(visible.key) })

            coordinator.clearDemand()
            coordinator.trimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)

            assertNull(coordinator.getHigh(visible.key as HistoryHighKey))
            assertEquals(0L, coordinator.residentBitmapBytes())
        } finally {
            coordinator.close()
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun moderateTrimReleasesVisibleTiles() {
        val coordinator = coordinator(FakeRasterizer())
        val visible = highRequest(content, 0)
        try {
            coordinator.publishDemand(demand(1L, listOf(visible)))
            assertTrue(eventually { coordinator.committedHighKeys() == setOf(visible.key) })

            coordinator.trimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE)

            assertNull(coordinator.getHigh(visible.key as HistoryHighKey))
            assertEquals(0L, coordinator.residentBitmapBytes())
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun returningToResidentHigherScaleReusesItInsteadOfLowerDensityRaster() {
        val rasterizer = FakeRasterizer()
        val coordinator = coordinator(rasterizer)
        val high = highRequest(content, 0, HistoryScaleBucketId(1_250))
        val low = highRequest(content, 0, HistoryScaleBucketId(1_000))
        try {
            coordinator.publishDemand(demand(1L, listOf(high)))
            assertTrue(eventually { coordinator.committedHighKeys() == setOf(high.key) })
            coordinator.publishDemand(demand(2L, listOf(low)))
            assertTrue(eventually { coordinator.committedHighKeys() == setOf(low.key) })
            assertTrue("a completed lower-density demand must retain higher-quality coverage",
                high.key in coordinator.highPresentation().fallbackKeys)
            coordinator.publishDemand(demand(3L, listOf(high)))

            assertTrue(eventually { coordinator.committedHighKeys() == setOf(high.key) })
            assertEquals("both buckets were rastered once; returning to high reuses its resident bitmap", 2, rasterizer.callCount.get())
            assertNotNull(coordinator.getHigh(high.key as HistoryHighKey))
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun zoomOutDrawAtTargetReleasesFinerFallbackProtectionButKeepsItResident() {
        val rasterizer = FakeRasterizer()
        val coordinator = coordinator(rasterizer)
        val fine = highRequest(content, 0, HistoryScaleBucketId(1_250))
            .copy(renderScale = 1.25f, widthPx = 5, heightPx = 5, coreBitmapRect = HistoryPixelRect(0, 0, 5, 5))
        val target = highRequest(content, 0, HistoryScaleBucketId(1_000))
        try {
            coordinator.publishDemand(demand(1L, listOf(fine)))
            assertTrue(eventually { coordinator.committedHighKeys() == setOf(fine.key) })
            acknowledge(coordinator, fine.key.pageIdentity, fine.coreDocumentRect, setOf(fine.key))
            coordinator.publishDemand(demand(2L, listOf(target)))
            assertTrue(eventually { coordinator.committedHighKeys() == setOf(target.key) })
            assertTrue(fine.key in coordinator.highPresentation().fallbackKeys)
            val protectedBefore = coordinator.displayProtectedBytes()

            acknowledge(coordinator, target.key.pageIdentity, target.coreDocumentRect, setOf(target.key))

            assertFalse("a draw meeting the target replaces finer coverage", fine.key in coordinator.highPresentation().fallbackKeys)
            assertTrue(coordinator.displayProtectedBytes() < protectedBefore)
            assertNotNull("released, not freed: a return can reuse it", coordinator.getHigh(fine.key as HistoryHighKey))
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun visibleHighSetLargerThanBudgetPreservesDesiredDemandInExplicitDegradedState() {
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

            assertEquals(listOf(first, second), accepted.visibleHigh)
            assertEquals(2, accepted.budgetBlockedVisibleHighCount)
            assertTrue(eventually { !coordinator.hasPendingWork() })
            assertEquals(0, rasterizer.callCount.get())
            assertEquals(2, coordinator.snapshot().budgetBlockedVisibleHighCount)
            assertEquals(
                HistoryDegradedReason.LOCAL_CACHE_LIMIT,
                coordinator.snapshot().degradedState?.reason,
            )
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
            assertNotNull(coordinator.getContinuityBase(currentBase.key.pageIdentity))

            rasterizer.releaseBlockedCall.countDown()
            assertTrue(eventually { coordinator.getBase(currentBase.key as HistoryBaseKey) != null })
            assertNotNull(coordinator.getContinuityBase(currentBase.key.pageIdentity))
            assertEquals(HistoryMutationKind.APPEND, coordinator.mutationTransitionKind())
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            coordinator.close()
        }
    }

    @Test
    fun appendSafeBaseIsNotDroppedWhileOverlayOwnsTheAppend() {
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

            assertTrue(eventually { !coordinator.hasPendingWork() })
            assertEquals(null, coordinator.getBase(currentBase.key as HistoryBaseKey))
            assertNotNull(coordinator.getContinuityBase(currentBase.key.pageIdentity))
            assertEquals(HistoryMutationKind.APPEND, coordinator.mutationTransitionKind())
            assertTrue(eventually { !coordinator.hasPendingWork() })
        } finally {
            coordinator.close()
        }
    }


    @Test
    fun appendRekeysCleanHighAndAtomicallyHandsOffDirtyVisibleHigh() {
        val rasterizer = FakeRasterizer(blockCall = 3)
        val coordinator = coordinator(rasterizer)
        val first = highRequest(content, 0)
        val second = highRequest(content, 1)
        val appendedContent = content.copy(contentRevision = 2L)
        val targetFirst = highRequest(appendedContent, 0)
        val targetSecond = highRequest(appendedContent, 1)
        try {
            coordinator.publishDemand(demand(1L, listOf(first, second)))
            assertTrue(eventually { coordinator.committedHighKeys().size == 2 })

            coordinator.publishDemand(
                HistoryTileDemand(
                    revision = 2L,
                    sceneGeneration = 2L,
                    contentIdentity = appendedContent,
                    targetHighBucket = HistoryScaleBucketId(1_000),
                    mutationKind = HistoryMutationKind.APPEND,
                    mutationDirtyBoundsByPageId = mapOf(1L to listOf(HistoryRect(4f, 0f, 8f, 4f))),
                    appendStrokeIds = setOf(42),
                    visibleHigh = listOf(targetFirst, targetSecond),
                ),
            )
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))

            val pending = coordinator.highPresentation()
            assertEquals(setOf(targetFirst.key), pending.currentKeys)
            assertEquals(setOf(second.key), pending.fallbackKeys)
            assertEquals(HistoryMutationKind.APPEND, pending.mutationKind)
            assertEquals(3, rasterizer.callCount.get())

            rasterizer.releaseBlockedCall.countDown()

            assertTrue(eventually { coordinator.committedHighKeys().size == 2 })
            assertEquals(setOf(targetFirst.key, targetSecond.key), coordinator.committedHighKeys())
            assertEquals(HistoryMutationKind.APPEND, coordinator.mutationTransitionKind())
            acknowledge(coordinator, targetFirst.key.pageIdentity, HistoryRect(0f, 0f, 8f, 4f),
                setOf(targetFirst.key, targetSecond.key))
            assertTrue(eventually { coordinator.mutationTransitionKind() == HistoryMutationKind.NONE })
            assertTrue(coordinator.highPresentation().fallbackKeys.isEmpty())
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            coordinator.close()
        }
    }

    @Test
    fun appendUsesBoundedTransitionHeadroomWithoutDroppingDirtyFallback() {
        val rasterizer = FakeRasterizer()
        val coordinator = HistoryRenderCoordinator(
            rasterizer = rasterizer,
            baseCacheBytes = 1_024L,
            highCacheBytes = 128L,
            transitionHeadroomBytes = 64L,
        )
        val first = highRequest(content, 0)
        val second = highRequest(content, 1)
        val appendedContent = content.copy(contentRevision = 2L)
        val targetFirst = highRequest(appendedContent, 0)
        val targetSecond = highRequest(appendedContent, 1)
        try {
            coordinator.publishDemand(demand(1L, listOf(first, second)))
            assertTrue(eventually { coordinator.committedHighKeys().size == 2 })

            coordinator.publishDemand(
                HistoryTileDemand(
                    revision = 2L,
                    sceneGeneration = 2L,
                    contentIdentity = appendedContent,
                    targetHighBucket = HistoryScaleBucketId(1_000),
                    mutationKind = HistoryMutationKind.APPEND,
                    mutationDirtyBoundsByPageId = mapOf(1L to listOf(HistoryRect(4f, 0f, 8f, 4f))),
                    appendStrokeIds = setOf(42),
                    visibleHigh = listOf(targetFirst, targetSecond),
                ),
            )

            assertTrue(eventually { coordinator.committedHighKeys().containsAll(setOf(targetFirst.key, targetSecond.key)) })
            assertEquals(HistoryMutationKind.APPEND, coordinator.mutationTransitionKind())
            acknowledge(coordinator, targetFirst.key.pageIdentity, HistoryRect(0f, 0f, 8f, 4f),
                setOf(targetFirst.key, targetSecond.key))
            assertTrue(eventually { coordinator.mutationTransitionKind() == HistoryMutationKind.NONE })
            assertEquals(setOf(targetFirst.key, targetSecond.key), coordinator.committedHighKeys())
            assertTrue(coordinator.snapshot().highCacheBytes <= coordinator.snapshot().highCacheBudgetBytes)
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun removalKeepsSourceHighWhenCurrentHighCannotFitBudget() {
        val rasterizer = FakeRasterizer()
        val coordinator = HistoryRenderCoordinator(
            rasterizer = rasterizer,
            baseCacheBytes = 1_024L,
            highCacheBytes = 64L,
        )
        val oldBase = baseRequest(content)
        val sourceHigh = highRequest(content, 0)
        val removedContent = content.copy(contentRevision = 2L)
        val currentBase = baseRequest(removedContent)
        val first = highRequest(removedContent, 0)
        val second = highRequest(removedContent, 1)
        try {
            coordinator.publishDemand(baseDemand(1L, oldBase, HistoryMutationKind.NONE))
            assertTrue(eventually { coordinator.getBase(oldBase.key as HistoryBaseKey) != null })
            coordinator.publishDemand(demand(2L, listOf(sourceHigh)))
            assertTrue(eventually { coordinator.getHigh(sourceHigh.key as HistoryHighKey) != null })

            val accepted = coordinator.publishDemand(
                HistoryTileDemand(
                    revision = 3L,
                    sceneGeneration = 2L,
                    contentIdentity = removedContent,
                    targetHighBucket = HistoryScaleBucketId(1_000),
                    mutationKind = HistoryMutationKind.REMOVE,
                    mutationDirtyBoundsByPageId = mapOf(1L to listOf(HistoryRect(0f, 0f, 2f, 4f))),
                    visibleBase = listOf(currentBase),
                    visibleHigh = listOf(first, second),
                ),
            )

            assertEquals(listOf(first, second), accepted.visibleHigh)
            assertEquals(2, accepted.budgetBlockedVisibleHighCount)
            assertTrue(eventually { coordinator.getBase(currentBase.key as HistoryBaseKey) != null })
            assertEquals(HistoryMutationKind.REMOVE, coordinator.mutationTransitionKind())
            assertNotNull(coordinator.getHigh(sourceHigh.key as HistoryHighKey))
            val callsAfterBase = rasterizer.callCount.get()
            coordinator.publishDemand(accepted)
            Thread.sleep(100L)
            assertEquals(callsAfterBase, rasterizer.callCount.get())
            assertEquals(HistoryMutationKind.REMOVE, coordinator.mutationTransitionKind())
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun mixedTransitionKeepsOldDirtyFallbackThenPublishesReadyCurrentHigh() {
        val rasterizer = FakeRasterizer(blockCall = 2)
        val coordinator = coordinator(rasterizer)
        val oldHigh = highRequest(content, 0)
        val edited = content.copy(contentRevision = 2L)
        val currentHigh = highRequest(edited, 0)
        val mixed = HistoryTileDemand(
            revision = 2L,
            sceneGeneration = 2L,
            contentIdentity = edited,
            targetHighBucket = HistoryScaleBucketId(1_000),
            mutationKind = HistoryMutationKind.MIXED,
                 mutationDirtyBoundsByPageId = mapOf(1L to listOf(HistoryRect(0f, 0f, 2f, 4f))),
            visibleHigh = listOf(currentHigh),
        )
        try {
            coordinator.publishDemand(demand(1L, listOf(oldHigh)))
            assertTrue(eventually { coordinator.getHigh(oldHigh.key as HistoryHighKey) != null })
            coordinator.publishDemand(mixed)
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))
            val pending = coordinator.highPresentation()
            assertEquals(HistoryMutationKind.MIXED, pending.mutationKind)
            assertTrue(pending.fallbackKeys.contains(oldHigh.key))
            assertTrue(pending.currentKeys.isEmpty())

            rasterizer.releaseBlockedCall.countDown()
            assertTrue(eventually { coordinator.getHigh(currentHigh.key as HistoryHighKey) != null })
            acknowledge(coordinator, currentHigh.key.pageIdentity, currentHigh.coreDocumentRect, setOf(currentHigh.key))
            assertTrue(eventually { coordinator.mutationTransitionKind() == HistoryMutationKind.NONE })
            assertEquals(setOf(currentHigh.key), coordinator.committedHighKeys())
            assertTrue(coordinator.highPresentation().currentKeys.contains(currentHigh.key))
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            coordinator.close()
        }
    }

    @Test
    fun appendDuringScaleChangeKeepsFallbackUntilDirtyAndCleanTargetsAreReady() {
        val rasterizer = FakeRasterizer(blockCall = 4)
        val coordinator = coordinator(rasterizer)
        val oldFirst = highRequest(content, 0)
        val oldSecond = highRequest(content, 1)
        val appendedContent = content.copy(contentRevision = 2L)
        val dirtyTarget = highRequest(appendedContent, 1, HistoryScaleBucketId(1_250))
        val cleanTarget = highRequest(appendedContent, 0, HistoryScaleBucketId(1_250))
        try {
            coordinator.publishDemand(demand(1L, listOf(oldFirst, oldSecond)))
            assertTrue(eventually { coordinator.committedHighKeys().size == 2 })

            coordinator.publishDemand(
                HistoryTileDemand(
                    revision = 2L,
                    sceneGeneration = 2L,
                    contentIdentity = appendedContent,
                    targetHighBucket = HistoryScaleBucketId(1_250),
                    mutationKind = HistoryMutationKind.APPEND,
                    mutationDirtyBoundsByPageId = mapOf(1L to listOf(HistoryRect(4f, 0f, 8f, 4f))),
                    appendStrokeIds = setOf(42),
                    visibleHigh = listOf(dirtyTarget, cleanTarget),
                ),
            )
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))

            val pending = coordinator.highPresentation()
            assertEquals(HistoryMutationKind.APPEND, pending.mutationKind)
            assertTrue(pending.fallbackKeys.isNotEmpty())
            assertEquals(setOf(dirtyTarget.key), pending.currentKeys)

            rasterizer.releaseBlockedCall.countDown()
            assertTrue(eventually { coordinator.committedHighKeys().containsAll(setOf(dirtyTarget.key, cleanTarget.key)) })
            acknowledge(coordinator, dirtyTarget.key.pageIdentity, HistoryRect(0f, 0f, 8f, 4f),
                setOf(dirtyTarget.key, cleanTarget.key))
            assertTrue(eventually { coordinator.mutationTransitionKind() == HistoryMutationKind.NONE })
            assertEquals(setOf(dirtyTarget.key, cleanTarget.key), coordinator.committedHighKeys())
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            coordinator.close()
        }
    }

    @Test
    fun sequentialAppendKeepsOriginalSafeBaseInsteadOfIntermediateCandidate() {
        val rasterizer = FakeRasterizer()
        val coordinator = coordinator(rasterizer)
        val original = baseRequest(content)
        val secondContent = content.copy(contentRevision = 2L)
        val second = baseRequest(secondContent)
        val thirdContent = content.copy(contentRevision = 3L)
        val third = baseRequest(thirdContent)
        try {
            coordinator.publishDemand(baseDemand(1L, original, HistoryMutationKind.NONE))
            assertTrue(eventually { coordinator.getBase(original.key as HistoryBaseKey) != null })
            coordinator.publishDemand(baseDemand(2L, second, HistoryMutationKind.APPEND))
            assertTrue(eventually { coordinator.getBase(second.key as HistoryBaseKey) != null })

            coordinator.publishDemand(baseDemand(3L, third, HistoryMutationKind.APPEND))

            val safe = coordinator.getContinuityBase(third.key.pageIdentity)
            assertEquals(content.contentRevision, safe?.key?.pageIdentity?.content?.contentRevision)
            assertEquals(null, coordinator.getBase(second.key as HistoryBaseKey))
        } finally {
            coordinator.close()
        }
    }

    @Test
    fun globalBudgetDenialPreservesHistoryHighAndRecoversAfterRelease() {
        val allocator = RenderMemoryAllocator(capBytes = 192L)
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
                bytes = 96L,
                residency = RenderMemoryAllocator.Residency.RESIDENT,
                tag = "held",
            ),
        ) as RenderMemoryAllocator.Reservation.Granted).lease
        val rasterizer = FakeRasterizer()
        val coordinator = HistoryRenderCoordinator(
            rasterizer = rasterizer,
            baseCacheBytes = 1_024L,
            highCacheBytes = 1_024L,
            memoryAllocator = allocator,
            memoryOwnerId = "history-under-test",
        )
        val safeRequest = highRequest(content, 0)
        val request = highRequest(content.copy(contentRevision = 2L), 0)
        try {
            coordinator.publishDemand(demand(1L, listOf(safeRequest)))
            assertTrue(eventually { coordinator.getHigh(safeRequest.key as HistoryHighKey) != null })
            val accepted = coordinator.publishDemand(demand(2L, listOf(request)).copy(
                mutationKind = HistoryMutationKind.REMOVE, minimumRepairScale = 1f,
                mutationDirtyBoundsByPageId = mapOf(1L to listOf(HistoryRect(0f, 0f, 2f, 4f))),
            ))

            assertEquals(listOf(request), accepted.visibleHigh)
            assertTrue(eventually {
                coordinator.snapshot().degradedState?.reason == HistoryDegradedReason.GLOBAL_BUDGET
            })
            assertEquals(1, rasterizer.callCount.get())
            assertNotNull(coordinator.getHigh(safeRequest.key as HistoryHighKey))

            blocker.release(held)

            assertTrue(eventually { coordinator.committedHighKeys() == setOf(request.key) })
            acknowledge(coordinator, request.key.pageIdentity, request.coreDocumentRect, setOf(request.key))
            assertEquals(null, coordinator.snapshot().degradedState)
            assertTrue(allocator.snapshot().grantedBytes <= allocator.capBytes)
        } finally {
            coordinator.close()
            blocker.close()
        }
        assertEquals(0L, allocator.snapshot().grantedBytes)
    }

    @Test
    fun visibleBaseThatOwnerWillNotDropIsNotAdvertisedAsReclaimableToOtherPanes() {
        val allocator = RenderMemoryAllocator(capBytes = 4_096L)
        fun exactHigh(owner: String, bytes: Long) = RenderMemoryAllocator.Request(
            ownerId = owner,
            paneId = owner,
            documentId = "other",
            resourceKind = RenderMemoryAllocator.ResourceKind.HIGH,
            priority = RenderMemoryAllocator.Priority.VISIBLE_EXACT_HIGH,
            bucket = "1000",
            demandRevision = 1L,
            bytes = bytes,
            residency = RenderMemoryAllocator.Residency.RESIDENT,
            tag = owner,
        )
        val coordinator = HistoryRenderCoordinator(
            rasterizer = FakeRasterizer(),
            baseCacheBytes = 1_024L,
            highCacheBytes = 1_024L,
            memoryAllocator = allocator,
            memoryOwnerId = "history-under-test",
        )
        val base = baseRequest(content(1L))
        val blocker = allocator.registerConsumer("blocker")
        val waiter = allocator.registerConsumer("waiter")
        val unrelated = allocator.registerConsumer("unrelated")
        try {
            coordinator.publishDemand(baseDemand(1L, base, HistoryMutationKind.NONE))
            assertTrue(eventually { coordinator.getBase(base.key as HistoryBaseKey) != null })
            val historyBytes = allocator.snapshot().grantedBytes
            assertTrue(historyBytes > 16L)
            assertTrue(blocker.reserve(exactHigh("blocker", allocator.capBytes - historyBytes - 8L))
                is RenderMemoryAllocator.Reservation.Granted)

            // Only the visible BASE could make room, and its owner refuses to drop visible keys.
            assertTrue(waiter.reserve(exactHigh("waiter", 16L)) is RenderMemoryAllocator.Reservation.Denied)

            // That refused claim must not make the waiter the admission head for everyone else.
            val small = unrelated.reserve(exactHigh("unrelated", 8L))
            assertTrue("unrelated admission stalled: $small", small is RenderMemoryAllocator.Reservation.Granted)
            assertNotNull(coordinator.getBase(base.key as HistoryBaseKey))
        } finally {
            coordinator.close()
            blocker.close()
            waiter.close()
            unrelated.close()
        }
    }

    @Test
    fun removalReportsImpossibleLocalRepairPeakWithoutDroppingHighOrRetrying() {
        val rasterizer = FakeRasterizer()
        val coordinator = HistoryRenderCoordinator(rasterizer, baseCacheBytes = 64,
            highCacheBytes = 64, transitionHeadroomBytes = 0)
        val old = highRequest(content, 0)
        val current = highRequest(content.copy(contentRevision = 2), 0)
        val repair = demand(2, listOf(current)).copy(mutationKind = HistoryMutationKind.REMOVE,
            minimumRepairScale = 1f,
            mutationDirtyBoundsByPageId = mapOf(1L to listOf(HistoryRect(0f, 0f, 4f, 4f))))
        try {
            coordinator.publishDemand(demand(1, listOf(old)))
            assertTrue(eventually { coordinator.committedHighKeys() == setOf(old.key) })
            coordinator.publishDemand(repair)
            assertEquals(HistoryDegradedReason.REPAIR_PEAK_EXCEEDS_LOCAL_LIMIT, coordinator.snapshot().degradedState?.reason)
            assertEquals(HistoryMutationKind.REMOVE, coordinator.mutationTransitionKind())
            assertNotNull(coordinator.getHigh(old.key as HistoryHighKey))
            assertFalse(coordinator.hasPendingWork())
            repeat(5) { coordinator.publishDemand(repair) }
            assertEquals(1, rasterizer.callCount.get())
            assertNotNull(coordinator.getHigh(old.key as HistoryHighKey))
            // A changed viewport/demand needing no dirty replacement can make progress.
            coordinator.publishDemand(repair.copy(revision = 3, mutationDirtyBoundsByPageId = emptyMap()))
            acknowledge(coordinator, current.key.pageIdentity, current.coreDocumentRect, setOf(current.key))
            assertEquals(HistoryMutationKind.NONE, coordinator.mutationTransitionKind())
            assertTrue(coordinator.committedHighKeys().contains(current.key))
            assertEquals(1, rasterizer.callCount.get())
        } finally { coordinator.close() }
    }

    @Test
    fun lowDensityHighCannotFinishRemovalEvenWhenBaseAndRasterAreReady() {
        val rasterizer = FakeRasterizer()
        val coordinator = coordinator(rasterizer)
        val old = highRequest(content, 0)
        val current = highRequest(content.copy(contentRevision = 2), 0)
        try {
            coordinator.publishDemand(demand(1, listOf(old)))
            assertTrue(eventually { coordinator.getHigh(old.key as HistoryHighKey) != null })
            coordinator.publishDemand(demand(2, listOf(current)).copy(mutationKind = HistoryMutationKind.REMOVE,
                minimumRepairScale = 2f,
                mutationDirtyBoundsByPageId = mapOf(1L to listOf(HistoryRect(0f, 0f, 4f, 4f)))))
            assertTrue(eventually { !coordinator.hasPendingWork() })
            assertEquals(HistoryMutationKind.REMOVE, coordinator.mutationTransitionKind())
            assertTrue(coordinator.highPresentation().currentKeys.isEmpty())
            assertTrue(coordinator.highPresentation().fallbackKeys.contains(old.key))
        } finally { coordinator.close() }
    }

    @Test
    fun repairReportsImpossibleOwnProcessPeakInsteadOfWaitingForAnUnrelatedRelease() {
        val allocator = RenderMemoryAllocator(capBytes = 96)
        val rasterizer = FakeRasterizer()
        val coordinator = HistoryRenderCoordinator(rasterizer, 1_024, 1_024,
            memoryAllocator = allocator, memoryOwnerId = "impossible-process-repair")
        val old = highRequest(content, 0)
        val current = highRequest(content.copy(contentRevision = 2), 0)
        try {
            coordinator.publishDemand(demand(1, listOf(old)))
            assertTrue(eventually { coordinator.committedHighKeys() == setOf(old.key) })
            val repair = demand(2, listOf(current)).copy(mutationKind = HistoryMutationKind.REMOVE,
                minimumRepairScale = 1f,
                mutationDirtyBoundsByPageId = mapOf(1L to listOf(HistoryRect(0f, 0f, 4f, 4f))))
            coordinator.publishDemand(repair)
            assertEquals(HistoryDegradedReason.REPAIR_PEAK_EXCEEDS_PROCESS_CAP, coordinator.snapshot().degradedState?.reason)
            assertNotNull(coordinator.getHigh(old.key as HistoryHighKey))
            assertFalse(coordinator.hasPendingWork())
            repeat(5) { coordinator.publishDemand(repair) }
            assertEquals(1, rasterizer.callCount.get())
        } finally { coordinator.close() }
        assertEquals(0L, allocator.snapshot().grantedBytes)
    }

    @Test
    fun rejectedOutputReleaseDoesNotLoopRasterWhenActualAllocationCannotFit() {
        val allocator = RenderMemoryAllocator(capBytes = 256)
        val calls = AtomicInteger()
        val coordinator = HistoryRenderCoordinator(HistoryRasterizer { _, _ ->
            val edge = if (calls.incrementAndGet() == 1) 4 else 8
            HistoryRasterResult.Success(Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888), emptySet())
        }, 1_024, 1_024, memoryAllocator = allocator, memoryOwnerId = "oversized-output-repair")
        val old = highRequest(content, 0)
        val current = highRequest(content.copy(contentRevision = 2), 0)
        try {
            coordinator.publishDemand(demand(1, listOf(old)))
            assertTrue(eventually { coordinator.committedHighKeys() == setOf(old.key) })
            coordinator.publishDemand(demand(2, listOf(current)).copy(mutationKind = HistoryMutationKind.REMOVE,
                minimumRepairScale = 1f,
                mutationDirtyBoundsByPageId = mapOf(1L to listOf(HistoryRect(0f, 0f, 4f, 4f)))))
            assertTrue(eventually { coordinator.snapshot().admissionFailureCount == 1L && !coordinator.hasPendingWork() })
            Thread.sleep(100) // Allow the allocator's self-release callback to run.
            assertEquals(2, calls.get())
            assertNotNull(coordinator.getHigh(old.key as HistoryHighKey))
        } finally { coordinator.close() }
    }

    @Test
    fun rejectedOutputDuringDrawPassIsNotRetriedWhenThePassEnds() {
        val allocator = RenderMemoryAllocator(capBytes = 256)
        val calls = AtomicInteger()
        val coordinator = HistoryRenderCoordinator(HistoryRasterizer { _, _ ->
            val edge = if (calls.incrementAndGet() == 1) 4 else 8
            HistoryRasterResult.Success(Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888), emptySet())
        }, 1_024, 1_024, memoryAllocator = allocator, memoryOwnerId = "oversized-output-draw-pass")
        val old = highRequest(content, 0)
        val current = highRequest(content.copy(contentRevision = 2), 0)
        try {
            coordinator.publishDemand(demand(1, listOf(old)))
            assertTrue(eventually { coordinator.committedHighKeys() == setOf(old.key) })
            coordinator.acquireDrawPass().use {
                coordinator.publishDemand(demand(2, listOf(current)).copy(mutationKind = HistoryMutationKind.REMOVE,
                    minimumRepairScale = 1f,
                    mutationDirtyBoundsByPageId = mapOf(1L to listOf(HistoryRect(0f, 0f, 4f, 4f)))))
                assertTrue(eventually { coordinator.snapshot().admissionFailureCount == 1L && !coordinator.hasPendingWork() })
            }
            Thread.sleep(100) // A release deferred to pass end would trigger a budget callback here.
            assertEquals(2, calls.get())
            assertNotNull(coordinator.getHigh(old.key as HistoryHighKey))
        } finally { coordinator.close() }
    }

    @Test
    fun clearAndCloseReleaseResidentLeaseAndReverseIndexAccounting() {
        val allocator = RenderMemoryAllocator(capBytes = 1L * 1024L * 1024L)
        val coordinator = HistoryRenderCoordinator(
            rasterizer = FakeRasterizer(),
            baseCacheBytes = allocator.capBytes,
            highCacheBytes = allocator.capBytes,
            memoryAllocator = allocator,
            memoryOwnerId = "history-lease-clear-test",
        )
        val request = highRequest(content, 0)
        try {
            coordinator.publishDemand(demand(1L, listOf(request)))
            assertTrue(eventually { allocator.snapshot().grantedBytes > 0L })

            coordinator.clear()

            assertTrue(eventually { allocator.snapshot().grantedBytes == 0L })
            assertEquals(null, coordinator.getHigh(request.key as HistoryHighKey))
        } finally {
            coordinator.close()
        }
        assertEquals(0L, allocator.snapshot().grantedBytes)
    }

    @Test
    fun closeKeepsInFlightTransientLeaseUntilLateOutputIsPhysicallyRecycled() {
        val allocator = RenderMemoryAllocator(capBytes = 1L * 1024L * 1024L)
        val rasterizer = FakeRasterizer(blockCall = 1, honorCancellation = false)
        val coordinator = HistoryRenderCoordinator(
            rasterizer = rasterizer,
            baseCacheBytes = allocator.capBytes,
            highCacheBytes = allocator.capBytes,
            memoryAllocator = allocator,
            memoryOwnerId = "history-transient-close-test",
        )
        val request = highRequest(content, 0)
        try {
            coordinator.publishDemand(demand(1L, listOf(request)))
            assertTrue(rasterizer.blockedCallStarted.await(2, TimeUnit.SECONDS))
            assertTrue(allocator.snapshot().grantedBytes > 0L)

            coordinator.close()

            assertEquals(request.estimatedBytes, allocator.snapshot().grantedBytes)
            assertEquals(request.estimatedBytes, allocator.snapshot().transientBytes)
            assertEquals(0, allocator.snapshot().consumerCount)
            rasterizer.releaseBlockedCall.countDown()
            assertTrue(eventually { allocator.snapshot().grantedBytes == 0L })
            assertEquals(1, rasterizer.bitmaps.size)
            assertTrue(rasterizer.bitmaps.single().isRecycled)
        } finally {
            rasterizer.releaseBlockedCall.countDown()
            coordinator.close()
        }
    }

    @Test
    fun clearAndCloseDuringDrawRetainChargeUntilPhysicalRecycle() {
        listOf(false, true).forEach { close ->
            val request = highRequest(content, 0)
            val allocator = RenderMemoryAllocator(request.estimatedBytes)
            val coordinator = HistoryRenderCoordinator(FakeRasterizer(), 64, 64, memoryAllocator = allocator)
            coordinator.publishDemand(demand(1, listOf(request)))
            assertTrue(eventually { coordinator.getHigh(request.key as HistoryHighKey) != null })
            val bitmap = coordinator.getHigh(request.key as HistoryHighKey)!!.bitmap!!
            val pass = coordinator.acquireDrawPass()
            try {
                if (close) coordinator.close() else coordinator.clear()
                assertFalse(bitmap.isRecycled)
                assertEquals(bitmap.allocationByteCount.toLong(), allocator.snapshot().grantedBytes)
                assertEquals(null, coordinator.getHigh(request.key as HistoryHighKey))
                pass.close()
                assertTrue(bitmap.isRecycled)
                assertEquals(0L, allocator.snapshot().grantedBytes)
                assertEquals(0, allocator.snapshot().leaseCount)
            } finally { pass.close(); coordinator.close() }
        }
    }

    @Test
    fun closeWithAllocatedInFlightOutputKeepsReservationThroughLateGuardedRetirement() {
        val request = highRequest(content, 0)
        val allocator = RenderMemoryAllocator(request.estimatedBytes)
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        lateinit var bitmap: Bitmap
        val rasterizer = HistoryRasterizer { req, _ ->
            bitmap = Bitmap.createBitmap(req.widthPx, req.heightPx, Bitmap.Config.ARGB_8888)
            started.countDown()
            check(finish.await(5, TimeUnit.SECONDS))
            HistoryRasterResult.Success(bitmap, emptySet())
        }
        val coordinator = HistoryRenderCoordinator(rasterizer, 64, 64, memoryAllocator = allocator)
        val pass = coordinator.acquireDrawPass()
        try {
            coordinator.publishDemand(demand(1, listOf(request)))
            assertTrue(started.await(2, TimeUnit.SECONDS))
            coordinator.close()
            assertEquals(request.estimatedBytes, allocator.snapshot().grantedBytes)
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
    fun cancelledBeforeWorkerEntryExceptionAndEmptyResultDoNotLeakLeases() {
        listOf("cancel", "exception", "empty").forEach { kind ->
            val request = highRequest(content, 0)
            val allocator = RenderMemoryAllocator(request.estimatedBytes)
            val dispatcher = com.lavacrafter.notes.ink.QueuedRasterTestDispatcher()
            val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + dispatcher)
            val rasterizer = HistoryRasterizer { _, canceled ->
                if (canceled()) HistoryRasterResult.StaleOrCanceled
                else if (kind == "empty") HistoryRasterResult.Success(null, emptySet())
                else error("injected native exception before allocation")
            }
            val coordinator = HistoryRenderCoordinator(rasterizer, 64, 64, scope = scope, memoryAllocator = allocator)
            coordinator.publishDemand(demand(1, listOf(request)))
            assertEquals(request.estimatedBytes, allocator.snapshot().grantedBytes)
            if (kind == "cancel") coordinator.close()
            dispatcher.runAll()
            assertEquals(0L, allocator.snapshot().grantedBytes)
            assertEquals(0, allocator.snapshot().leaseCount)
            coordinator.close()
        }
    }

    @Test
    fun rasterizerErrorReturnsLeaseAndWorkerSlotBeforePropagating() {
        val request = highRequest(content, 0)
        val allocator = RenderMemoryAllocator(request.estimatedBytes)
        val dispatcher = com.lavacrafter.notes.ink.QueuedRasterTestDispatcher()
        val uncaught = mutableListOf<Throwable>()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + dispatcher +
            kotlinx.coroutines.CoroutineExceptionHandler { _, error -> uncaught += error })
        var calls = 0
        val rasterizer = HistoryRasterizer { req, _ ->
            if (++calls == 1) throw StackOverflowError("injected non-Exception error")
            HistoryRasterResult.Success(Bitmap.createBitmap(req.widthPx, req.heightPx, Bitmap.Config.ARGB_8888), emptySet())
        }
        val coordinator = HistoryRenderCoordinator(rasterizer, 64, 64, scope = scope, memoryAllocator = allocator)
        try {
            coordinator.publishDemand(demand(1, listOf(request)))
            dispatcher.runAll()
            assertTrue(uncaught.single() is StackOverflowError)
            assertEquals(0L, allocator.snapshot().grantedBytes)
            assertEquals(0, allocator.snapshot().leaseCount)
            // The worker slot is free again: a new demand revision retries and is admitted.
            coordinator.publishDemand(demand(2, listOf(request)))
            dispatcher.runAll()
            assertEquals(2, calls)
            assertTrue(coordinator.getHigh(request.key as HistoryHighKey) != null)
        } finally { coordinator.close() }
        assertEquals(0L, allocator.snapshot().grantedBytes)
        assertEquals(0, allocator.snapshot().leaseCount)
    }

    private fun coordinator(rasterizer: HistoryRasterizer) = HistoryRenderCoordinator(
        rasterizer = rasterizer,
        baseCacheBytes = 1_024L * 1_024L,
        highCacheBytes = 1_024L * 1_024L,
    )

    private fun acknowledge(coordinator: HistoryRenderCoordinator, page: HistoryPageIdentity,
                            viewport: HistoryRect, drawnKeys: Set<HistoryRasterKey>) {
        val token = coordinator.protectPresentation(coordinator.snapshot().demandRevision, page, viewport, drawnKeys)
        coordinator.acknowledgePresentation(token, drawnKeys)
    }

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
            coreBitmapRect = HistoryPixelRect(0, 0, 4, 4),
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
            coreBitmapRect = HistoryPixelRect(0, 0, 4, 4),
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
        val keys: MutableList<HistoryRasterKey> = Collections.synchronizedList(mutableListOf())
        val bitmaps: MutableList<Bitmap> = Collections.synchronizedList(mutableListOf())
        val blockedCallStarted = CountDownLatch(1)
        val releaseBlockedCall = CountDownLatch(if (blockCall == null) 0 else 1)

        override fun rasterize(request: HistoryRasterRequest, isCanceled: () -> Boolean): HistoryRasterResult {
            val call = callCount.incrementAndGet()
            keys += request.key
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
