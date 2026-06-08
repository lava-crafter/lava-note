package com.lavacrafter.notes.ink

import android.graphics.RectF
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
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
    fun strokeMutationDirtiesTilesFromStrokeBounds() {
        val tracker = HistoryDirtyRegionTracker()

        tracker.recordInvalidation(
            scope = HistoryInvalidationScope.strokeAdded(testStroke(bounds = RectF(10f, 10f, 20f, 20f))),
            contentRevision = 1L,
            pageLayout = null,
            canvasDimensions = null,
            canvasConfig = CanvasConfig(),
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
    fun pageLocalStrokeMutationDirtiesTranslatedDocumentTile() {
        val tracker = HistoryDirtyRegionTracker()
        val pageLayout = PageLayout.build(
            pageContents = emptyList(),
            defaultPageWidthPx = 100f,
            defaultPageHeightPx = 100f,
            pageGapPx = 10f,
            minimumPageCount = 3,
        )

        tracker.recordInvalidation(
            scope = HistoryInvalidationScope.strokeAdded(
                testStroke(
                    bounds = RectF(10f, 10f, 20f, 20f),
                    pageIndex = 2,
                    coordinateSpace = StrokeCoordinateSpace.PageLocal,
                )
            ),
            contentRevision = 1L,
            pageLayout = pageLayout,
            canvasDimensions = null,
            canvasConfig = CanvasConfig(),
        )

        assertTrue(
            tracker.isTileDirty(
                tileX = 0,
                tileY = 2,
                tileDocumentRect = RectF(0f, 200f, 100f, 300f),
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
    fun missingPageRectForStrokeMutationFallsBackToFullDirty() {
        val tracker = HistoryDirtyRegionTracker()
        val pageLayout = PageLayout.build(
            pageContents = emptyList(),
            defaultPageWidthPx = 100f,
            defaultPageHeightPx = 100f,
            pageGapPx = 10f,
            minimumPageCount = 1,
        )

        tracker.recordInvalidation(
            scope = HistoryInvalidationScope.strokeAdded(
                testStroke(
                    bounds = RectF(10f, 10f, 20f, 20f),
                    pageIndex = 9,
                    coordinateSpace = StrokeCoordinateSpace.PageLocal,
                )
            ),
            contentRevision = 1L,
            pageLayout = pageLayout,
            canvasDimensions = null,
            canvasConfig = CanvasConfig(),
        )

        assertTrue(
            tracker.isTileDirty(
                tileX = 42,
                tileY = 42,
                tileDocumentRect = RectF(4_200f, 4_200f, 4_300f, 4_300f),
                scaleBucket = 1f,
                snapshotContentRevision = 0L,
            )
        )
    }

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

    private fun testStroke(
        bounds: RectF,
        pageIndex: Int = 0,
        coordinateSpace: StrokeCoordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
    ): Stroke {
        return Stroke(
            id = nextStrokeId++,
            brush = Brush(type = ToolType.PEN, color = android.graphics.Color.BLACK, size = 4f),
            inkStroke = allocateWithoutConstructor(InkStroke::class.java),
            bounds = bounds,
            pageIndex = pageIndex,
            coordinateSpace = coordinateSpace,
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafe = unsafeField.get(null) as sun.misc.Unsafe
        return unsafe.allocateInstance(clazz) as T
    }

    private companion object {
        var nextStrokeId = 1
    }

}
