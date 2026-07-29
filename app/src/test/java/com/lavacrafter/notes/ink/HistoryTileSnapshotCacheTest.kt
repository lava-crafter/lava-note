package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistoryTileSnapshotCacheTest {
    @Test
    fun reuseContextDistinguishesDocumentGeometry() {
        val context = TileReuseContextKey(
            hiddenStrokeIdsHash = 1,
            drawingDataIdentityHash = 2,
            documentWidthBits = 100f.toBits(),
            documentHeightBits = 200f.toBits(),
            pageLayoutRenderSignature = 3,
            canvasGeometrySignature = 4,
        )

        assertNotEquals(context, context.copy(documentHeightBits = 201f.toBits()))
        assertNotEquals(context, context.copy(pageLayoutRenderSignature = 5))
        assertNotEquals(context, context.copy(canvasGeometrySignature = 6))
    }

    @Test
    fun reuseContextDistinguishesHiddenStrokeSetsWithCollidingHashes() {
        val firstHiddenSet = setOf(1, 4)
        val secondHiddenSet = setOf(5)
        assertEquals(firstHiddenSet.hashCode(), secondHiddenSet.hashCode())

        val context = TileReuseContextKey(
            hiddenStrokeIdsHash = firstHiddenSet.hashCode(),
            drawingDataIdentityHash = 2,
            hiddenStrokeIds = firstHiddenSet,
        )

        assertNotEquals(context, context.copy(hiddenStrokeIds = secondHiddenSet))
    }

    @Test
    fun lowerPriorityEntryIsEvictedBeforeVisibleHighEntry() {
        val removed = mutableListOf<CacheEntry>()
        val cache = cache(removed)
        val visible = snapshot(1)
        val far = snapshot(2)

        cache.put(key(1), visible, TiledInkHistoryRenderer.HistoryPrefetchTier.VisibleExact)
        cache.put(key(2), far, TiledInkHistoryRenderer.HistoryPrefetchTier.FarLow)

        assertSame(visible, cache.get(key(1)))
        assertEquals(null, cache.get(key(2)))
        assertEquals(listOf(TiledInkHistoryRenderer.HistoryPrefetchTier.FarLow), removed.map { it.tier })
    }

    @Test
    fun staleVisibleEntryDemotesAndReplacementReportsOldAndNewEntries() {
        val events = mutableListOf<Pair<CacheEntry, CacheEntry?>>()
        val cache = PriorityTileSnapshotCache(
            maxSizeKb = 16,
            onEntryRemoved = { _, _, _, old, new -> events += old to new },
            isProtected = { _, _ -> false },
            isStale = { _, _ -> false },
            protectsSamePageFallbackFloor = { _, _ -> false },
        )
        val first = snapshot(1)
        val replacement = snapshot(2)

        cache.put(key(1), first, TiledInkHistoryRenderer.HistoryPrefetchTier.VisibleExact)
        assertEquals(1, cache.demoteStaleVisibleHigh { _, _ -> false })
        cache.put(key(1), replacement, TiledInkHistoryRenderer.HistoryPrefetchTier.CurrentPageHigh)

        assertEquals(TiledInkHistoryRenderer.HistoryPrefetchTier.CurrentPageHigh, cache.tierSnapshot().getValue(key(1)))
        assertEquals(1, events.size)
        assertSame(first, events.single().first.snapshot)
        assertSame(replacement, events.single().second!!.snapshot)
    }

    @Test
    fun demoteWhereChangesTierWithoutRemovalOrBitmapOwnershipChange() {
        val events = mutableListOf<CacheEntry>()
        val cache = PriorityTileSnapshotCache(
            maxSizeKb = 16,
            onEntryRemoved = { _, _, _, old, _ -> events += old },
            isProtected = { _, _ -> false },
            isStale = { _, _ -> false },
            protectsSamePageFallbackFloor = { _, _ -> false },
        )
        val kept = snapshot(1)
        val demoted = snapshot(2)
        cache.put(key(1), kept, TiledInkHistoryRenderer.HistoryPrefetchTier.ZoomOutCoverage)
        cache.put(key(2), demoted, TiledInkHistoryRenderer.HistoryPrefetchTier.ZoomOutCoverage)

        assertEquals(
            1,
            cache.demoteWhere(
                fromTier = TiledInkHistoryRenderer.HistoryPrefetchTier.ZoomOutCoverage,
                toTier = TiledInkHistoryRenderer.HistoryPrefetchTier.SamePageFallback,
                keep = { key, _ -> key == key(1) },
            ),
        )
        assertEquals(
            TiledInkHistoryRenderer.HistoryPrefetchTier.ZoomOutCoverage,
            cache.tierSnapshot().getValue(key(1)),
        )
        assertEquals(
            TiledInkHistoryRenderer.HistoryPrefetchTier.SamePageFallback,
            cache.tierSnapshot().getValue(key(2)),
        )
        assertSame(demoted, cache.get(key(2)))
        assertTrue(events.isEmpty())
    }

    @Test
    fun visibleHighEntriesFromTwoPagesCanRemainProtectedOverSoftBudget() {
        val protectedKeys = mutableSetOf(key(1, pageId = 11L), key(2, pageId = 22L))
        val cache = cache(maxSizeKb = 5, protectedKeys = protectedKeys)

        cache.put(key(1, 11L), snapshot(1, pageId = 11L), TiledInkHistoryRenderer.HistoryPrefetchTier.VisibleExact)
        val result = cache.put(
            key(2, 22L),
            snapshot(2, pageId = 22L),
            TiledInkHistoryRenderer.HistoryPrefetchTier.VisibleExact,
        ).trimResult

        assertTrue(cache.get(key(1, 11L)) != null)
        assertTrue(cache.get(key(2, 22L)) != null)
        assertEquals(3, result.remainingOverBudgetKb)
        assertTrue(result.blockedByProtectedEntries)
    }

    @Test
    fun staleVisibleHighIsNotProtectedAndIsEvictedBeforeLowerTierCurrentEntry() {
        val staleKeys = setOf(key(1, pageId = 11L))
        val protectedKeys = setOf(key(1, pageId = 11L))
        val cache = cache(
            maxSizeKb = 5,
            protectedKeys = protectedKeys,
            staleKeys = staleKeys,
        )

        cache.put(key(1, 11L), snapshot(1, pageId = 11L), TiledInkHistoryRenderer.HistoryPrefetchTier.VisibleExact)
        cache.put(key(2, 22L), snapshot(2, pageId = 22L), TiledInkHistoryRenderer.HistoryPrefetchTier.FarLow)

        assertNull(cache.get(key(1, 11L)))
        assertTrue(cache.get(key(2, 22L)) != null)
    }

    @Test
    fun protectionShrinkAllowsTrimBackToSoftBudget() {
        val firstKey = key(1, pageId = 11L)
        val secondKey = key(2, pageId = 22L)
        val protectedKeys = mutableSetOf(firstKey, secondKey)
        val cache = cache(maxSizeKb = 5, protectedKeys = protectedKeys)
        cache.put(firstKey, snapshot(1, pageId = 11L), TiledInkHistoryRenderer.HistoryPrefetchTier.VisibleExact)
        cache.put(secondKey, snapshot(2, pageId = 22L), TiledInkHistoryRenderer.HistoryPrefetchTier.VisibleExact)

        protectedKeys.remove(firstKey)
        val trimResult = cache.trimToSize(cache.maxSize(), reason = "protectionShrink")

        assertEquals(1, trimResult.evictedCount)
        assertEquals(0, trimResult.remainingOverBudgetKb)
        assertFalse(trimResult.blockedByProtectedEntries)
        assertNull(cache.get(firstKey))
        assertTrue(cache.get(secondKey) != null)
    }

    @Test
    fun ordinaryPrefetchEntryCannotCauseOverflowByItself() {
        val visibleKey = key(1, pageId = 11L)
        val prefetchKey = key(2, pageId = 22L)
        val cache = cache(maxSizeKb = 5, protectedKeys = setOf(visibleKey))
        cache.put(visibleKey, snapshot(1, pageId = 11L), TiledInkHistoryRenderer.HistoryPrefetchTier.VisibleExact)

        val result = cache.put(
            prefetchKey,
            snapshot(2, pageId = 22L),
            TiledInkHistoryRenderer.HistoryPrefetchTier.CurrentPageHigh,
        ).trimResult

        assertNull(cache.get(prefetchKey))
        assertTrue(cache.get(visibleKey) != null)
        assertEquals(0, result.remainingOverBudgetKb)
        assertFalse(result.blockedByProtectedEntries)
    }

    @Test
    fun directionalPrefetchCannotEvictProtectedCurrentScaleCoverage() {
        val coverageKey = key(1, pageId = 11L)
        val cache = cache(maxSizeKb = 5, protectedKeys = setOf(coverageKey))

        cache.put(
            coverageKey,
            snapshot(1, pageId = 11L),
            TiledInkHistoryRenderer.HistoryPrefetchTier.CurrentScaleCoverage,
        )
        cache.put(
            key(2, pageId = 11L),
            snapshot(2, pageId = 11L),
            TiledInkHistoryRenderer.HistoryPrefetchTier.DirectionalHigh,
        )

        assertTrue(cache.get(coverageKey) != null)
        assertNull(cache.get(key(2, pageId = 11L)))
    }

    private fun cache(removed: MutableList<CacheEntry>) = PriorityTileSnapshotCache(
        maxSizeKb = 5,
        onEntryRemoved = { _, _, _, old, _ -> removed += old },
        isProtected = { _, entry -> entry.tier == TiledInkHistoryRenderer.HistoryPrefetchTier.VisibleExact },
        isStale = { _, _ -> false },
        protectsSamePageFallbackFloor = { _, _ -> false },
    )

    private fun cache(
        maxSizeKb: Int,
        protectedKeys: Set<TileKey>,
        staleKeys: Set<TileKey> = emptySet(),
    ) = PriorityTileSnapshotCache(
        maxSizeKb = maxSizeKb,
        onEntryRemoved = { _, _, _, _, _ -> },
        isProtected = { key, _ -> key in protectedKeys && key !in staleKeys },
        isStale = { key, _ -> key in staleKeys },
        protectsSamePageFallbackFloor = { _, _ -> false },
    )

    private fun key(id: Int, pageId: Long = 0L) =
        TileKey(TileFallbackKey(TileReuseContextKey(id, id), pageId, 1, id, 0, 1, 1))

    private fun snapshot(id: Int, pageId: Long = 0L) = TileSnapshot(
        bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888),
        renderedStrokeIds = emptySet(), contentRevision = id.toLong(), coreDocumentRect = RectF(), renderDocumentRect = RectF(),
        scaleBucket = 1f, pageId = pageId, tileX = id, tileY = 0, reuseContextKey = TileReuseContextKey(id, id),
    )
}
