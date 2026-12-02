// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import android.graphics.RectF
import com.lavacrafter.notes.model.CanvasViewportTransform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistoryTileGeometryTest {
    @Test
    fun tileLocalRectRebasesLargeDocumentOffsetsToSmallValues() {
        val pageRect = RectF(0f, 16_790_240f, 1080f, 16_791_680f)

        val localRect = HistoryTileGeometry.tileLocalRect(
            documentRect = pageRect,
            tileOriginDocumentX = 0.0,
            tileOriginDocumentY = 16_790_000.0,
        )

        assertEquals(240f, localRect.top, 0.001f)
        assertEquals(1680f, localRect.bottom, 0.001f)
    }


    @Test
    fun snappedAdjacentHorizontalTileEdgesStayContinuousAtLatePages() {
        val tiles = HistoryTileGeometry.planVisibleTiles(
            visibleDocumentRect = RectF(0f, 16_790_240f, 160f, 16_790_360f),
            documentBounds = RectF(0f, 0f, 1000f, 17_000_000f),
            viewportTransform = CanvasViewportTransform(
                scale = 10f,
                offsetX = 0.25f,
                offsetY = -167_902_400f,
            ),
            scaleBucket = 10f,
            tileSizePx = 512,
            snapToPixels = true,
        ).filter { it.tileY == 327934 }

        assertTrue(tiles.size >= 2)
        val orderedTiles = tiles.sortedBy { it.tileX }
        for (index in 0 until orderedTiles.lastIndex) {
            assertEquals(orderedTiles[index].screenRect.right, orderedTiles[index + 1].screenRect.left, 0f)
        }
    }

    @Test
    fun snappedAdjacentTileEdgesStayContinuousAtLatePages() {
        val tiles = HistoryTileGeometry.planVisibleTiles(
            visibleDocumentRect = RectF(0f, 16_790_240f, 160f, 16_790_360f),
            documentBounds = RectF(0f, 0f, 1000f, 17_000_000f),
            viewportTransform = CanvasViewportTransform(
                scale = 10f,
                offsetX = 0.25f,
                offsetY = -167_902_400f,
            ),
            scaleBucket = 10f,
            tileSizePx = 512,
            snapToPixels = true,
        ).filter { it.tileX == 0 }

        assertTrue(tiles.size >= 2)
        val orderedTiles = tiles.sortedBy { it.tileY }
        for (index in 0 until orderedTiles.lastIndex) {
            assertEquals(orderedTiles[index].screenRect.bottom, orderedTiles[index + 1].screenRect.top, 0f)
        }
    }

    @Test
    fun pageLocalPlanningSkipsGapsAndNarrowPageSideSpace() {
        val pageRect = RectF(300f, 1_000f, 500f, 1_200f)
        val tiles = HistoryTileGeometry.planVisiblePageTiles(
            pageId = 42L,
            pageDocumentRect = pageRect,
            visibleDocumentRect = RectF(0f, 900f, 1_000f, 1_300f),
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
            scaleBucket = 1f,
            tileSizePx = 128,
            snapToPixels = false,
        )

        assertTrue(tiles.isNotEmpty())
        assertTrue(tiles.all { it.pageId == 42L && pageRect.contains(it.documentRect) })
        assertTrue(tiles.all { it.pageLocalRect.left >= 0f && it.pageLocalRect.right <= pageRect.width() })
    }
}
