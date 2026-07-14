package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import android.graphics.RectF
import org.junit.Assert.assertEquals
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
    fun lowerPriorityEntryIsEvictedBeforeVisibleHighEntry() {
        val removed = mutableListOf<CacheEntry>()
        val cache = cache(removed)
        val visible = snapshot(1)
        val far = snapshot(2)

        cache.put(key(1), visible, TiledInkHistoryRenderer.HistoryPrefetchTier.VisibleHigh)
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
            protectsSamePageFallbackFloor = { _, _ -> false },
        )
        val first = snapshot(1)
        val replacement = snapshot(2)

        cache.put(key(1), first, TiledInkHistoryRenderer.HistoryPrefetchTier.VisibleHigh)
        assertEquals(1, cache.demoteStaleVisibleHigh { _, _ -> false })
        cache.put(key(1), replacement, TiledInkHistoryRenderer.HistoryPrefetchTier.NearbyHigh)

        assertEquals(TiledInkHistoryRenderer.HistoryPrefetchTier.NearbyHigh, cache.tierSnapshot().getValue(key(1)))
        assertEquals(1, events.size)
        assertSame(first, events.single().first.snapshot)
        assertSame(replacement, events.single().second!!.snapshot)
    }

    private fun cache(removed: MutableList<CacheEntry>) = PriorityTileSnapshotCache(
        maxSizeKb = 5,
        onEntryRemoved = { _, _, _, old, _ -> removed += old },
        isProtected = { _, entry -> entry.tier == TiledInkHistoryRenderer.HistoryPrefetchTier.VisibleHigh },
        protectsSamePageFallbackFloor = { _, _ -> false },
    )

    private fun key(id: Int) = TileKey(TileFallbackKey(TileReuseContextKey(id, id), 0L, 1, id, 0, 1, 1))

    private fun snapshot(id: Int) = TileSnapshot(
        bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888),
        renderedStrokeIds = emptySet(), contentRevision = id.toLong(), coreDocumentRect = RectF(), renderDocumentRect = RectF(),
        scaleBucket = 1f, pageId = 0L, tileX = id, tileY = 0, reuseContextKey = TileReuseContextKey(id, id),
    )
}
