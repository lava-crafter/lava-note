package com.lavacrafter.notes.ink

import android.graphics.RectF
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.model.CanvasSurfaceModel
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasTilePlannerTest {
    private val planner = DefaultCanvasTilePlanner()

    @Test
    fun pagedTilePlanningInsideDocumentBounds() {
        val tiles = planner.planTiles(
            surface = pagedSurface(width = 200f, height = 200f),
            viewportRect = RectF(25f, 25f, 175f, 175f),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
            scaleBucket = 1f,
            tileSizePx = 100,
        )

        assertEquals(listOf(0 to 0, 0 to 1, 1 to 0, 1 to 1), tiles.map { it.tileX to it.tileY })
        assertRectEquals(RectF(0f, 0f, 100f, 100f), tiles[0].documentRect)
        assertRectEquals(RectF(100f, 100f, 200f, 200f), tiles[3].documentRect)
    }

    @Test
    fun pagedTilePlanningOutsideBoundsReturnsClippedTiles() {
        val tiles = planner.planTiles(
            surface = pagedSurface(width = 150f, height = 100f),
            viewportRect = RectF(75f, 0f, 225f, 100f),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
            scaleBucket = 1f,
            tileSizePx = 100,
        )

        assertEquals(listOf(0 to 0, 1 to 0), tiles.map { it.tileX to it.tileY })
        assertRectEquals(RectF(0f, 0f, 100f, 100f), tiles[0].documentRect)
        assertRectEquals(RectF(100f, 0f, 150f, 100f), tiles[1].documentRect)
    }

    @Test
    fun infiniteTilePlanningSupportsPositiveCoordinates() {
        val tiles = planner.planTiles(
            surface = CanvasSurfaceModel.Infinite(contentBounds = null),
            viewportRect = RectF(10f, 30f, 210f, 130f),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
            scaleBucket = 1f,
            tileSizePx = 100,
        )

        assertEquals(listOf(0 to 0, 0 to 1, 1 to 0, 1 to 1, 2 to 0, 2 to 1), tiles.map { it.tileX to it.tileY })
        assertRectEquals(RectF(200f, 100f, 300f, 200f), tiles.last().documentRect)
    }

    @Test
    fun infiniteTilePlanningSupportsNegativeCoordinates() {
        val tiles = planner.planTiles(
            surface = CanvasSurfaceModel.Infinite(contentBounds = null),
            viewportRect = RectF(-250f, -150f, -50f, -10f),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
            scaleBucket = 1f,
            tileSizePx = 100,
        )

        assertEquals(listOf(-3 to -2, -3 to -1, -2 to -2, -2 to -1, -1 to -2, -1 to -1), tiles.map { it.tileX to it.tileY })
        assertRectEquals(RectF(-300f, -200f, -200f, -100f), tiles.first().documentRect)
        assertRectEquals(RectF(-100f, -100f, 0f, 0f), tiles.last().documentRect)
    }

    @Test
    fun infiniteTilePlanningSupportsCrossingOrigin() {
        val tiles = planner.planTiles(
            surface = CanvasSurfaceModel.Infinite(contentBounds = null),
            viewportRect = RectF(-50f, -10f, 50f, 120f),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
            scaleBucket = 1f,
            tileSizePx = 100,
        )

        assertEquals(listOf(-1 to -1, -1 to 0, -1 to 1, 0 to -1, 0 to 0, 0 to 1), tiles.map { it.tileX to it.tileY })
        assertTrue(tiles.any { it.tileX < 0 && it.tileY < 0 })
        assertTrue(tiles.any { it.tileX == 0 && it.tileY == 1 })
    }

    @Test
    fun fullTileScreenSizeTracksTileSizeAcrossScaleBuckets() {
        val scaleOneTiles = planner.planTiles(
            surface = CanvasSurfaceModel.Infinite(contentBounds = null),
            viewportRect = RectF(0f, 0f, 200f, 200f),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
            scaleBucket = 1f,
            tileSizePx = 100,
        )
        val scaleTwoTiles = planner.planTiles(
            surface = CanvasSurfaceModel.Infinite(contentBounds = null),
            viewportRect = RectF(0f, 0f, 100f, 100f),
            viewportTransform = CanvasViewportTransform(scale = 2f, offsetX = 0f, offsetY = 0f),
            scaleBucket = 2f,
            tileSizePx = 100,
        )

        assertEquals(100f, rectWidth(scaleOneTiles.first().screenRect), 0.001f)
        assertEquals(100f, rectHeight(scaleOneTiles.first().screenRect), 0.001f)
        assertEquals(100f, rectWidth(scaleTwoTiles.first().screenRect), 0.001f)
        assertEquals(100f, rectHeight(scaleTwoTiles.first().screenRect), 0.001f)
    }

    private fun pagedSurface(width: Float, height: Float): CanvasSurfaceModel.Paged {
        return CanvasSurfaceModel.Paged(
            pageLayout = PageLayout(
                pageSpecs = listOf(
                    PageSpec(
                        index = 0,
                        topPx = 0f,
                        bottomPx = height,
                        widthPx = width,
                        heightPx = height,
                        content = PageContentData(pageIndex = 0),
                    ),
                ),
                pageGapPx = 0f,
            ),
            documentBounds = RectF(0f, 0f, width, height),
        )
    }

    private fun assertRectEquals(expected: RectF, actual: RectF) {
        assertEquals(expected.left, actual.left, 0.001f)
        assertEquals(expected.top, actual.top, 0.001f)
        assertEquals(expected.right, actual.right, 0.001f)
        assertEquals(expected.bottom, actual.bottom, 0.001f)
    }

    private fun rectWidth(rect: RectF): Float = rect.right - rect.left

    private fun rectHeight(rect: RectF): Float = rect.bottom - rect.top
}
