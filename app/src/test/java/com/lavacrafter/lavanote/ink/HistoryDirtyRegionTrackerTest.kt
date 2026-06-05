package com.lavacrafter.notes.ink

import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistoryDirtyRegionTrackerTest {
    @Test
    fun strokeMutationDirtiesOnlyIntersectingTilesForOlderSnapshot() {
        val tracker = HistoryDirtyRegionTracker()

        tracker.recordDirtyRects(
            dirtyRects = listOf(RectF(2f, 2f, 28f, 28f)),
            contentRevision = 1L,
        )

        assertTrue(
            tracker.isTileDirty(
                tileX = 0,
                tileY = 0,
                tileDocumentRect = RectF(0f, 0f, 100f, 100f),
                scaleBucket = 1f,
                snapshotContentRevision = 0L,
            )
        )
        assertFalse(
            tracker.isTileDirty(
                tileX = 1,
                tileY = 0,
                tileDocumentRect = RectF(100f, 0f, 200f, 100f),
                scaleBucket = 1f,
                snapshotContentRevision = 0L,
            )
        )
    }

    @Test
    fun renderedSnapshotAtDirtyRevisionIsCurrent() {
        val tracker = HistoryDirtyRegionTracker()

        tracker.recordDirtyRects(
            dirtyRects = listOf(RectF(2f, 2f, 28f, 28f)),
            contentRevision = 1L,
        )

        assertFalse(
            tracker.isTileDirty(
                tileX = 0,
                tileY = 0,
                tileDocumentRect = RectF(0f, 0f, 100f, 100f),
                scaleBucket = 1f,
                snapshotContentRevision = 1L,
            )
        )
    }

    @Test
    fun latePageDirtyRectAffectsOnlyLatePageTile() {
        val tracker = HistoryDirtyRegionTracker()

        tracker.recordDirtyRects(
            dirtyRects = listOf(RectF(2f, 10_002f, 28f, 10_028f)),
            contentRevision = 1L,
        )

        assertTrue(
            tracker.isTileDirty(
                tileX = 0,
                tileY = 100,
                tileDocumentRect = RectF(0f, 10_000f, 100f, 10_100f),
                scaleBucket = 1f,
                snapshotContentRevision = 0L,
            )
        )
        assertFalse(
            tracker.isTileDirty(
                tileX = 0,
                tileY = 0,
                tileDocumentRect = RectF(0f, 0f, 100f, 100f),
                scaleBucket = 1f,
                snapshotContentRevision = 0L,
            )
        )
    }

    @Test
    fun dirtyTileKeysForRectTracksScaleBucket() {
        val keys = HistoryDirtyRegionTracker.dirtyTileKeysForRect(
            documentRect = RectF(90f, 10f, 210f, 90f),
            documentBounds = RectF(0f, 0f, 500f, 500f),
            scaleBucket = 1f,
            tileSizePx = 100,
        )

        assertEquals(
            setOf(
                HistoryDirtyTileKey(scaleBucketBits = 1f.toBits(), tileX = 0, tileY = 0),
                HistoryDirtyTileKey(scaleBucketBits = 1f.toBits(), tileX = 1, tileY = 0),
                HistoryDirtyTileKey(scaleBucketBits = 1f.toBits(), tileX = 2, tileY = 0),
            ),
            keys,
        )
    }

    @Test
    fun dirtyRegionCanDirtyDifferentScaleBucketsIndependently() {
        val tracker = HistoryDirtyRegionTracker()

        tracker.recordDirtyRects(
            dirtyRects = listOf(RectF(2f, 2f, 28f, 28f)),
            contentRevision = 1L,
        )

        assertTrue(
            tracker.isTileDirty(
                tileX = 0,
                tileY = 0,
                tileDocumentRect = RectF(0f, 0f, 100f, 100f),
                scaleBucket = 1f,
                snapshotContentRevision = 0L,
            )
        )
        tracker.onTileRendered(
            tileX = 0,
            tileY = 0,
            tileDocumentRect = RectF(0f, 0f, 100f, 100f),
            scaleBucket = 1f,
            renderedContentRevision = 1L,
        )

        assertFalse(
            tracker.isTileDirty(
                tileX = 0,
                tileY = 0,
                tileDocumentRect = RectF(0f, 0f, 100f, 100f),
                scaleBucket = 1f,
                snapshotContentRevision = 1L,
            )
        )
        assertTrue(
            tracker.isTileDirty(
                tileX = 0,
                tileY = 0,
                tileDocumentRect = RectF(0f, 0f, 50f, 50f),
                scaleBucket = 2f,
                snapshotContentRevision = 0L,
            )
        )
    }

}
