package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import android.graphics.RectF
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private typealias HistoryTier = TiledInkHistoryRenderer.HistoryPrefetchTier

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistoryTileCacheAdmissionPolicyTest {
    @Test
    fun farLowCannotEvictVisibleExact() {
        val cache = cache(maxSizeKb = 4)
        val visible = snapshot(1)
        cache.put(key(1), visible, HistoryTier.VisibleExact)

        val admission = cache.admit(key(2), incomingSizeKb = 4, tier = HistoryTier.FarLow)

        assertFalse(admission.accepted)
        assertSame(visible, cache.get(key(1)))
    }

    @Test
    fun samePageFallbackCannotEvictDirectionalHigh() {
        val cache = cache(maxSizeKb = 4, hint = HistoryPrefetchInteractionHint.PostPanOrFling)
        val directional = snapshot(1)
        cache.put(key(1), directional, HistoryTier.DirectionalHigh)

        val admission = cache.admit(key(2), incomingSizeKb = 4, tier = HistoryTier.SamePageFallback)

        assertFalse(admission.accepted)
        assertSame(directional, cache.get(key(1)))
    }

    @Test
    fun higherPriorityAdmissionCanBreakSamePageFallbackSoftFloor() {
        val cache = cache(
            maxSizeKb = 4,
            hint = HistoryPrefetchInteractionHint.PostPanOrFling,
            protectFallbackFloor = true,
        )
        cache.put(key(1), snapshot(1), HistoryTier.SamePageFallback)
        val incoming = snapshot(2)

        val admission = cache.admit(key(2), incomingSizeKb = 4, tier = HistoryTier.DirectionalHigh)
        assertTrue(cache.get(key(1)) != null)
        cache.put(key(2), incoming, HistoryTier.DirectionalHigh, admission)

        assertTrue(admission.accepted)
        assertNull(cache.get(key(1)))
        assertSame(incoming, cache.get(key(2)))
    }

    @Test
    fun admissionRejectsWhenOnlySameOrHigherValueVictimsExist() {
        val cache = cache(maxSizeKb = 8, hint = HistoryPrefetchInteractionHint.PostPanOrFling)
        cache.put(key(1), snapshot(1), HistoryTier.DirectionalHigh)
        cache.put(key(2), snapshot(2), HistoryTier.VisibleExact)

        val admission = cache.admit(key(3), incomingSizeKb = 4, tier = HistoryTier.ZoomSafetyHigh)

        assertFalse(admission.accepted)
        assertTrue(admission.plannedVictimKeys.isEmpty())
    }

    @Test
    fun acceptedAdmissionEvictsLowerValueAndAddsCoverage() {
        val cache = cache(maxSizeKb = 4, hint = HistoryPrefetchInteractionHint.PostPanOrFling)
        cache.put(key(1), snapshot(1), HistoryTier.FarLow)
        val incoming = snapshot(2)

        val admission = cache.admit(key(2), incomingSizeKb = 4, tier = HistoryTier.DirectionalHigh)
        assertTrue(cache.get(key(1)) != null)
        cache.put(key(2), incoming, HistoryTier.DirectionalHigh, admission)

        assertTrue(admission.accepted)
        assertNull(cache.get(key(1)))
        assertSame(incoming, cache.get(key(2)))
    }

    @Test
    fun protectedVisibleEntryIsNotAdmissionVictim() {
        val visibleKey = key(1)
        val cache = cache(maxSizeKb = 4, protectedKeys = setOf(visibleKey))
        cache.put(visibleKey, snapshot(1), HistoryTier.VisibleExact)

        val admission = cache.admit(key(2), incomingSizeKb = 4, tier = HistoryTier.DirectionalHigh)

        assertFalse(admission.accepted)
        assertTrue(cache.get(visibleKey) != null)
    }

    @Test
    fun staleEntryIsPreferredEvenWhenItsFormerTierWasHigher() {
        val staleKey = key(1)
        val cache = cache(maxSizeKb = 4, staleKeys = setOf(staleKey))
        cache.put(staleKey, snapshot(1), HistoryTier.VisibleExact)
        val incoming = snapshot(2)

        val admission = cache.admit(key(2), incomingSizeKb = 4, tier = HistoryTier.FarLow)
        cache.put(key(2), incoming, HistoryTier.FarLow, admission)

        assertTrue(admission.accepted)
        assertNull(cache.get(staleKey))
        assertSame(incoming, cache.get(key(2)))
    }

    @Test
    fun directionalAndZoomSafetyValueFollowRecentInteraction() {
        assertTrue(
            HistoryTileCacheValuePolicy.evictionRank(HistoryTier.DirectionalHigh, HistoryPrefetchInteractionHint.PostPanOrFling) >
                HistoryTileCacheValuePolicy.evictionRank(HistoryTier.ZoomSafetyHigh, HistoryPrefetchInteractionHint.PostPanOrFling)
        )
        assertTrue(
            HistoryTileCacheValuePolicy.evictionRank(HistoryTier.ZoomSafetyHigh, HistoryPrefetchInteractionHint.PostZoom) >
                HistoryTileCacheValuePolicy.evictionRank(HistoryTier.DirectionalHigh, HistoryPrefetchInteractionHint.PostZoom)
        )
    }

    @Test
    fun reservedTierValueOrderProtectsCoverageExactAndPresentation() {
        val hint = HistoryPrefetchInteractionHint.Idle
        fun rank(candidate: HistoryTier) = HistoryTileCacheValuePolicy.evictionRank(candidate, hint)

        assertTrue(rank(HistoryTier.FarLow) < rank(HistoryTier.IdleFallback))
        assertTrue(rank(HistoryTier.IdleFallback) < rank(HistoryTier.SamePageFallback))
        assertTrue(rank(HistoryTier.SamePageFallback) < rank(HistoryTier.AdjacentCoverage))
        assertTrue(rank(HistoryTier.AdjacentCoverage) < rank(HistoryTier.DirectionalHigh))
        assertTrue(rank(HistoryTier.DirectionalHigh) < rank(HistoryTier.CurrentScaleCoverage))
        assertTrue(rank(HistoryTier.CurrentPageHigh) < rank(HistoryTier.ZoomOutCoverage))
        assertTrue(rank(HistoryTier.ZoomSafetyHigh) < rank(HistoryTier.ZoomOutCoverage))
        assertTrue(rank(HistoryTier.DirectionalHigh) < rank(HistoryTier.ZoomOutCoverage))
        assertTrue(rank(HistoryTier.ZoomOutCoverage) < rank(HistoryTier.VisibleExact))
        assertTrue(rank(HistoryTier.ZoomOutCoverage) < rank(HistoryTier.CurrentPresentation))
        assertTrue(rank(HistoryTier.CurrentScaleCoverage) < rank(HistoryTier.ProjectedLandingExact))
        assertTrue(rank(HistoryTier.ProjectedLandingExact) < rank(HistoryTier.VisibleExact))
        assertTrue(rank(HistoryTier.VisibleExact) < rank(HistoryTier.CurrentPresentation))
    }

    private fun cache(
        maxSizeKb: Int,
        hint: HistoryPrefetchInteractionHint = HistoryPrefetchInteractionHint.Idle,
        protectedKeys: Set<TileKey> = emptySet(),
        staleKeys: Set<TileKey> = emptySet(),
        protectFallbackFloor: Boolean = false,
    ) = PriorityTileSnapshotCache(
        maxSizeKb = maxSizeKb,
        onEntryRemoved = { _, _, _, _, _ -> },
        isProtected = { candidateKey, _ -> candidateKey in protectedKeys },
        isStale = { candidateKey, _ -> candidateKey in staleKeys },
        protectsSamePageFallbackFloor = { entry, _ -> protectFallbackFloor && entry.tier == HistoryTier.SamePageFallback },
        valueRank = { candidateTier -> HistoryTileCacheValuePolicy.evictionRank(candidateTier, hint) },
    )

    private fun key(id: Int) =
        TileKey(TileFallbackKey(TileReuseContextKey(id, id), 0L, 1, id, 0, 1, 1))

    private fun snapshot(id: Int) = TileSnapshot(
        bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888),
        renderedStrokeIds = emptySet(),
        contentRevision = id.toLong(),
        coreDocumentRect = RectF(),
        renderDocumentRect = RectF(),
        scaleBucket = 1f,
        pageId = 0L,
        tileX = id,
        tileY = 0,
        reuseContextKey = TileReuseContextKey(id, id),
    )
}
