// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingViewportPolicyTest {
    private val page = ReadingPageBounds(left = 100.0, top = 200.0, right = 1100.0, bottom = 2200.0)

    @Test
    fun fitCentersWholePageInsideViewport() {
        val viewport = ReadingViewportPolicy.fit(7L, page, viewportWidthPx = 1000f, viewportHeightPx = 1000f)

        assertEquals(0.5f, viewport.scale, 0.0001f)
        assertEquals(-400.0, viewport.originX, 0.0001)
        assertEquals(200.0, viewport.originY, 0.0001)
        assertTrue(viewport.fitMode)
    }

    @Test
    fun transformClampsPanToPageBoundsAndLimitsZoom() {
        val fit = ReadingViewportPolicy.fit(7L, page, 1000f, 1000f)
        val zoomed = ReadingViewportPolicy.transform(
            pageId = 7L,
            bounds = page,
            currentScale = fit.scale,
            currentOriginX = fit.originX,
            currentOriginY = fit.originY,
            viewportWidthPx = 1000f,
            viewportHeightPx = 1000f,
            centroidX = 500f,
            centroidY = 500f,
            panX = -100_000f,
            panY = -100_000f,
            zoomFactor = 20f,
        )

        assertEquals(fit.scale * 8f, zoomed.viewport.scale, 0.0001f)
        assertEquals(zoomed.maxOriginX, zoomed.viewport.originX, 0.0001)
        assertEquals(page.bottom - 1000f / zoomed.viewport.scale, zoomed.viewport.originY, 0.0001)
        assertFalse(zoomed.viewport.fitMode)
    }

    @Test
    fun edgeDragTurnsOnlyAfterThresholdAndResetsOnZoom() {
        val first = ReadingViewportPolicy.accumulateEdgeDrag(
            accumulatedPx = 0f,
            currentOriginX = 100.0,
            minOriginX = 100.0,
            maxOriginX = 850.0,
            panX = 40f,
            zoomFactor = 1f,
            thresholdPx = 72f,
        )
        val second = ReadingViewportPolicy.accumulateEdgeDrag(
            accumulatedPx = first.accumulatedPx,
            currentOriginX = 100.0,
            minOriginX = 100.0,
            maxOriginX = 850.0,
            panX = 35f,
            zoomFactor = 1f,
            thresholdPx = 72f,
        )
        val zoom = ReadingViewportPolicy.accumulateEdgeDrag(
            accumulatedPx = 50f,
            currentOriginX = 100.0,
            minOriginX = 100.0,
            maxOriginX = 850.0,
            panX = 30f,
            zoomFactor = 1.1f,
            thresholdPx = 72f,
        )

        assertEquals(40f, first.accumulatedPx)
        assertEquals(0, first.pageDelta)
        assertEquals(-1, second.pageDelta)
        assertEquals(0f, second.accumulatedPx)
        assertEquals(ReadingEdgeDragResult(0f, 0), zoom)
    }

    @Test
    fun draggingPastRightEdgeRequestsNextPage() {
        val result = ReadingViewportPolicy.accumulateEdgeDrag(
            accumulatedPx = 60f,
            currentOriginX = 850.0,
            minOriginX = 100.0,
            maxOriginX = 850.0,
            panX = -20f,
            zoomFactor = 1f,
            thresholdPx = 72f,
        )

        assertEquals(1, result.pageDelta)
    }
}
