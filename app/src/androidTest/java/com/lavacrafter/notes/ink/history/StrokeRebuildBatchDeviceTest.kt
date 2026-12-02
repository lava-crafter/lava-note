// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lavacrafter.notes.data.PointData
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.manager.hasSameStoredContentAs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertSame
import org.junit.Assert.assertNotSame
import org.junit.Test
import org.junit.runner.RunWith

/** Real SDK scratch reuse: independent immutable output and pixels, never a memory verdict. */
@RunWith(AndroidJUnit4::class)
class StrokeRebuildBatchDeviceTest {
    @Test fun batchResetPreservesBrushInputsShapeAndPixelsAfterFurtherRebuilds() {
        val manager = StrokeManager()
        val data = (1..40).map { id ->
            StrokeData(id = id, points = listOf(
                PointData(8f + id, 8f + id, .3f, 0),
                PointData(40f + id, 18f + id, .9f, 8),
                PointData(65f + id, 28f + id, .6f, 24)),
                color = if (id % 2 == 0) 0x802060c0.toInt() else 0xff204020.toInt(),
                width = if (id % 3 == 0) 4f else 1.5f, toolType = if (id % 3 == 0) 1 else 0,
                pageIndex = 0, pageId = 19L)
        }
        val expected = data.map { checkNotNull(manager.buildStrokeFromData(it)) }
        val actual = manager.rebuildStrokeBatch { rebuild ->
            val outputs = data.map { checkNotNull(rebuild(it)) }
            // Reuse/clear after obtaining outputs must not mutate their native meshes.
            repeat(100) { checkNotNull(rebuild(data[it % data.size].copy(id = 100 + it))) }
            outputs
        }
        actual.zip(expected).forEach { (a, e) ->
            assertEquals(manager.toStrokeData(e), manager.toStrokeData(a))
            assertEquals(e.bounds, a.bounds)
            assertFalse(a.inkStroke === e.inkStroke)
        }
        val sameParameters = actual.groupBy { it.brush }
        sameParameters.values.forEach { strokes ->
            strokes.forEach { assertSame(strokes.first().inkStroke.brush, it.inkStroke.brush) }
        }
        // Ended load scratch must not become a hidden cross-load brush owner.
        val nextBatch = manager.rebuildStrokeBatch { rebuild -> checkNotNull(rebuild(data.first())) }
        assertNotSame(actual.first().inkStroke.brush, nextBatch.inkStroke.brush)
        val expectedPixels = raster(expected)
        val actualPixels = raster(actual)
        assertTrue("comparison must contain actual Ink", expectedPixels.any { it != 0 })
        assertTrue("batch scratch changed current pixels", expectedPixels.contentEquals(actualPixels))
    }

    /**
     * #164: a stroke moved or resized by the lasso is saved and later re-read from storage. The re-read copy must
     * count as the same stored content, or the canvas replaces the live stroke and history evicts the page's tiles.
     */
    @Test fun transformedStrokeReadBackFromStorageHasTheSameStoredContent() {
        assertReReadMatches(
            listOf(PointData(8.3f, 8.7f, .3f, 0), PointData(40.1f, 18.9f, .9f, 8), PointData(65.7f, 28.2f, .6f, 24)),
            Matrix().apply { setScale(1.37f, 0.83f, 30f, 20f); postTranslate(61.3f, 40.7f) },
            expectFewerStoredPoints = false,
        )
    }

    /** A shrink that packs two same-time samples closer than 0.01: the re-read keeps one of them. */
    @Test fun shrunkStrokeWhosePointsRoundTogetherStillHasTheSameStoredContent() {
        assertReReadMatches(
            listOf(PointData(10f, 10f, .5f, 4), PointData(13f, 10f, .5f, 4), PointData(60f, 30f, .6f, 20)),
            Matrix().apply { setScale(0.001f, 0.001f, 10f, 10f) },
            expectFewerStoredPoints = true,
        )
    }

    private fun assertReReadMatches(points: List<PointData>, matrix: Matrix, expectFewerStoredPoints: Boolean) {
        val manager = StrokeManager()
        val source = checkNotNull(manager.buildStrokeFromData(StrokeData(id = 7, points = points,
            color = 0xff204020.toInt(), width = 2.5f, toolType = 0, pageIndex = 0, pageId = 19L)))
        val moved = checkNotNull(com.lavacrafter.notes.transformStroke(source, matrix, manager))
        val stored = manager.toStrokeData(moved)
        val reRead = manager.rebuildStrokeBatch(mapOf(source.id to source)) { rebuild ->
            checkNotNull(rebuild(stored.copy(pageId = moved.pageId, pageIndex = moved.pageIndex)))
        }
        assertNotSame("the pool only held the old position", source, reRead)
        assertNotSame(moved, reRead)
        val diff = buildList {
            if (moved.pageId != reRead.pageId) add("pageId ${moved.pageId} ${reRead.pageId}")
            if (moved.pageIndex != reRead.pageIndex) add("pageIndex ${moved.pageIndex} ${reRead.pageIndex}")
            if (moved.coordinateSpace != reRead.coordinateSpace) add("space ${moved.coordinateSpace} ${reRead.coordinateSpace}")
            if (!moved.strokeUnitLengthCm.equals(reRead.strokeUnitLengthCm)) add("unit ${moved.strokeUnitLengthCm} ${reRead.strokeUnitLengthCm}")
            if (moved.brush != reRead.brush) add("brush ${moved.brush} ${reRead.brush}")
            if (moved.points != reRead.points) add("points ${moved.points} ${reRead.points}")
        }
        if (expectFewerStoredPoints) {
            assertTrue("case did not collapse points: ${moved.points} ${reRead.points}", reRead.points.size < moved.points.size)
        }
        assertTrue("stored content differs: $diff", moved.hasSameStoredContentAs(reRead))
    }

    private fun raster(strokes: List<Stroke>): IntArray {
        val bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val renderer = CanvasStrokeRenderer.create()
            strokes.forEach { renderer.draw(canvas, it.inkStroke, Matrix()) }
            return IntArray(128 * 128).also { bitmap.getPixels(it, 0, 128, 0, 0, 128, 128) }
        } finally { bitmap.recycle() }
    }
}
