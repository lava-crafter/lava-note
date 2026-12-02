// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import android.graphics.RectF
import android.util.Size
import com.lavacrafter.notes.model.CanvasViewportTransform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasHistoryPresentationPolicyTest {
    @Test
    fun transformingUsesSuppliedSharedPresentationViewport() {
        val live = CanvasViewportTransform(scale = 2f, offsetX = -20f, offsetY = -30f)
        val presented = CanvasViewportTransform(scale = 1.5f, offsetX = -15f, offsetY = -25f)

        assertEquals(
            presented,
            CanvasHistoryPresentationPolicy.resolve(
                isTransforming = true,
                viewportTransform = live,
                historyPresentationTransform = presented,
            ),
        )
    }

    @Test
    fun transformingOnlyUsesPresentationForZoomAndClearsAfterward() {
        val live = CanvasViewportTransform(scale = 2f, offsetX = -20f, offsetY = -30f)

        assertNull(
            CanvasHistoryPresentationPolicy.resolve(
                isTransforming = true,
                viewportTransform = live,
                historyPresentationTransform = null,
            )
        )
        assertNull(
            CanvasHistoryPresentationPolicy.resolve(
                isTransforming = false,
                viewportTransform = live,
                historyPresentationTransform = live,
            ),
        )
    }

    @Test
    fun backgroundUsesMeasuredSurfaceInsteadOfMultiPageDocumentDimensionsDuringZoomAndPan() {
        val settled = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f)
        val live = CanvasViewportTransform(
            scale = 2.984f,
            offsetX = -400f,
            offsetY = -600f,
            screenOriginDocumentX = 20.0,
            screenOriginDocumentY = 30.0,
        )
        val documentCanvasDimensions = Size(794, 9_424)
        val surfaceWidthPx = 2_560
        val surfaceHeightPx = 1_600

        val result = CanvasHistoryPresentationPolicy.resolveLiveViewport(
            isTransforming = true,
            settledTransform = settled,
            settledViewport = RectF(0f, 0f, 200f, 100f),
            historyPresentationTransform = live,
            surfaceWidthPx = surfaceWidthPx,
            surfaceHeightPx = surfaceHeightPx,
        )

        assertEquals(live, result.transform)
        assertNotEquals(documentCanvasDimensions.width, surfaceWidthPx)
        assertNotEquals(documentCanvasDimensions.height, surfaceHeightPx)
        assertEquals(20f, result.documentRect.left, 0.001f)
        assertEquals(30f, result.documentRect.top, 0.001f)
        assertEquals(surfaceWidthPx / live.safeScale, result.documentRect.width(), 0.001f)
        assertEquals(surfaceHeightPx / live.safeScale, result.documentRect.height(), 0.001f)
    }

    @Test
    fun backgroundUsesSettledViewportWithoutLivePresentationAndSupportsInvertedY() {
        val settled = CanvasViewportTransform(scale = 1f, offsetX = -5f, offsetY = -10f)
        val inverted = CanvasViewportTransform(
            scale = 2f,
            offsetX = -40f,
            offsetY = 60f,
            invertYAxis = true,
            screenOriginDocumentX = 20.0,
            screenOriginDocumentY = 30.0,
        )

        val live = CanvasHistoryPresentationPolicy.resolveLiveViewport(
            isTransforming = true,
            settledTransform = settled,
            settledViewport = RectF(5f, 10f, 205f, 110f),
            historyPresentationTransform = inverted,
            surfaceWidthPx = 200,
            surfaceHeightPx = 100,
        )
        assertEquals(inverted, live.transform)
        assertEquals(20f, live.documentRect.left, 0.001f)
        assertEquals(-20f, live.documentRect.top, 0.001f)
        assertEquals(120f, live.documentRect.right, 0.001f)
        assertEquals(30f, live.documentRect.bottom, 0.001f)

        val settledResult = CanvasHistoryPresentationPolicy.resolveLiveViewport(
            isTransforming = false,
            settledTransform = settled,
            settledViewport = RectF(5f, 10f, 205f, 110f),
            historyPresentationTransform = inverted,
            surfaceWidthPx = 200,
            surfaceHeightPx = 100,
        )
        assertEquals(settled, settledResult.transform)
        assertEquals(RectF(5f, 10f, 205f, 110f), settledResult.documentRect)
    }
}
