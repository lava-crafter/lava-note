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
    fun fitPageHandsWholeHorizontalPanToTheSwipe() {
        val fit = ReadingViewportPolicy.fit(7L, page, 1000f, 1000f)
        val result = ReadingViewportPolicy.transform(
            pageId = 7L,
            bounds = page,
            currentScale = fit.scale,
            currentOriginX = fit.originX,
            currentOriginY = fit.originY,
            viewportWidthPx = 1000f,
            viewportHeightPx = 1000f,
            centroidX = 500f,
            centroidY = 500f,
            panX = -60f,
            panY = 25f,
            zoomFactor = 1f,
        )

        assertEquals(-60f, result.unconsumedPanX, 0.0001f)
        assertEquals(fit.originX, result.viewport.originX, 0.0001)
        assertEquals(fit.originY, result.viewport.originY, 0.0001)
    }

    @Test
    fun zoomedPageKeepsPanUntilItsEdgeThenPassesTheRest() {
        // Scale 1: the page is 1000 wide and fills the 1000 wide viewport, origin can stay at 100 only.
        // Scale 2: visible width 500, origin may run from 100 to 600.
        val result = ReadingViewportPolicy.transform(
            pageId = 7L,
            bounds = page,
            currentScale = 2f,
            currentOriginX = 580.0,
            currentOriginY = 200.0,
            viewportWidthPx = 1000f,
            viewportHeightPx = 1000f,
            centroidX = 500f,
            centroidY = 500f,
            panX = -100f,
            panY = 0f,
            zoomFactor = 1f,
        )

        assertEquals(600.0, result.viewport.originX, 0.0001)
        assertEquals(-60f, result.unconsumedPanX, 0.0001f)
    }

    @Test
    fun panInsideZoomedPageReportsExactlyNoUnconsumedPan() {
        // Any residue here would start a page swipe in the middle of a zoomed page.
        for (scale in listOf(1.37f, 2f, 2.74f, 3.1f, 5.5f, 1.9f)) {
            for (pan in listOf(-7f, -3.3f, 5.1f, -1.7f, 12.4f, -0.2f)) {
                val result = ReadingViewportPolicy.transform(
                    pageId = 7L,
                    bounds = page,
                    currentScale = scale,
                    currentOriginX = 350.123,
                    currentOriginY = 900.0,
                    viewportWidthPx = 1000f,
                    viewportHeightPx = 1000f,
                    centroidX = 540.5f,
                    centroidY = 433.3f,
                    panX = pan,
                    panY = 0f,
                    zoomFactor = 1f,
                )
                assertEquals("scale $scale pan $pan", 0f, result.unconsumedPanX)
            }
        }
    }

    @Test
    fun verticalPanAtSideEdgeReportsNoUnconsumedPan() {
        val result = ReadingViewportPolicy.transform(
            pageId = 7L,
            bounds = page,
            currentScale = 2f,
            currentOriginX = 600.0,
            currentOriginY = 900.0,
            viewportWidthPx = 1000f,
            viewportHeightPx = 1000f,
            centroidX = 540.5f,
            centroidY = 433.3f,
            panX = 0f,
            panY = -40f,
            zoomFactor = 1f,
        )

        assertEquals(0f, result.unconsumedPanX)
    }

    @Test
    fun pageStartingOutsideItsRangeNeverReportsMoreThanThePan() {
        // Origin 700 is past the right limit of 600; the clamp moves it back by 100 document px.
        val result = ReadingViewportPolicy.transform(
            pageId = 7L,
            bounds = page,
            currentScale = 2f,
            currentOriginX = 700.0,
            currentOriginY = 200.0,
            viewportWidthPx = 1000f,
            viewportHeightPx = 1000f,
            centroidX = 500f,
            centroidY = 500f,
            panX = -10f,
            panY = 0f,
            zoomFactor = 1f,
        )
        val against = ReadingViewportPolicy.transform(
            pageId = 7L,
            bounds = page,
            currentScale = 2f,
            currentOriginX = 700.0,
            currentOriginY = 200.0,
            viewportWidthPx = 1000f,
            viewportHeightPx = 1000f,
            centroidX = 500f,
            centroidY = 500f,
            panX = 10f,
            panY = 0f,
            zoomFactor = 1f,
        )

        assertEquals(-10f, result.unconsumedPanX, 0.0001f)
        assertEquals(0f, against.unconsumedPanX)
    }

    @Test
    fun pinchNeverReportsUnconsumedPan() {
        val fit = ReadingViewportPolicy.fit(7L, page, 1000f, 1000f)
        val result = ReadingViewportPolicy.transform(
            pageId = 7L,
            bounds = page,
            currentScale = fit.scale,
            currentOriginX = fit.originX,
            currentOriginY = fit.originY,
            viewportWidthPx = 1000f,
            viewportHeightPx = 1000f,
            centroidX = 500f,
            centroidY = 500f,
            panX = -60f,
            panY = 0f,
            zoomFactor = 1.2f,
        )

        assertEquals(0f, result.unconsumedPanX)
    }

    @Test
    fun swipeOffsetIsDampedOnlyWhereNoPageLies() {
        assertEquals(-200f, ReadingViewportPolicy.swipeOffset(-200f, hasPrevious = false, hasNext = true))
        assertEquals(-60f, ReadingViewportPolicy.swipeOffset(-200f, hasPrevious = true, hasNext = false), 0.0001f)
        assertEquals(60f, ReadingViewportPolicy.swipeOffset(200f, hasPrevious = false, hasNext = true), 0.0001f)
        assertEquals(200f, ReadingViewportPolicy.swipeOffset(200f, hasPrevious = true, hasNext = false))
    }

    @Test
    fun swipeTurnsPageByDistance() {
        fun delta(offset: Float) = ReadingViewportPolicy.swipePageDelta(
            offsetPx = offset,
            velocityPxPerSecond = 0f,
            viewportWidthPx = 1000f,
            minFlingVelocityPxPerSecond = 800f,
            hasPrevious = true,
            hasNext = true,
        )

        assertEquals(0, delta(-200f))
        assertEquals(1, delta(-260f))
        assertEquals(-1, delta(260f))
        assertEquals(0, delta(0f))
    }

    @Test
    fun swipeTurnsPageByFlingButNotWhenFlungBack() {
        fun delta(offset: Float, velocity: Float) = ReadingViewportPolicy.swipePageDelta(
            offsetPx = offset,
            velocityPxPerSecond = velocity,
            viewportWidthPx = 1000f,
            minFlingVelocityPxPerSecond = 800f,
            hasPrevious = true,
            hasNext = true,
        )

        assertEquals(1, delta(-40f, -1200f))
        assertEquals(-1, delta(40f, 1200f))
        assertEquals(0, delta(-400f, 1200f))
        assertEquals(0, delta(-40f, -300f))
    }

    @Test
    fun swipeNeverLeavesFirstOrLastPage() {
        assertEquals(
            0,
            ReadingViewportPolicy.swipePageDelta(-600f, -2000f, 1000f, 800f, hasPrevious = true, hasNext = false),
        )
        assertEquals(
            0,
            ReadingViewportPolicy.swipePageDelta(600f, 2000f, 1000f, 800f, hasPrevious = false, hasNext = true),
        )
    }

    @Test
    fun tapZonesSplitWidthInThirds() {
        assertEquals(-1, ReadingViewportPolicy.tapZone(100f, 900f))
        assertEquals(0, ReadingViewportPolicy.tapZone(450f, 900f))
        assertEquals(1, ReadingViewportPolicy.tapZone(800f, 900f))
    }
}
