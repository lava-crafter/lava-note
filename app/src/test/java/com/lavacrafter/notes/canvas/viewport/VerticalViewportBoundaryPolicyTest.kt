// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.viewport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VerticalViewportBoundaryPolicyTest {
    private val configuration = VerticalViewportBoundaryConfiguration(maximumOverscrollPx = 72f)

    @Test
    fun inBoundsPositionIsUnchanged() {
        val result = resolve(proposedY = 120.0, strictY = 120.0)

        assertEquals(120.0, result.resolvedDocumentY, 0.001)
        assertEquals(0f, result.overscrollDistancePx, 0.001f)
        assertNull(result.edge)
    }

    @Test
    fun topAndBottomOverscrollHaveExpectedEdges() {
        val top = resolve(proposedY = -80.0, strictY = 0.0)
        val bottom = resolve(proposedY = 280.0, strictY = 200.0)

        assertEquals(ViewportEdge.Top, top.edge)
        assertEquals(ViewportEdge.Bottom, bottom.edge)
        assertTrue(top.resolvedDocumentY < 0.0)
        assertTrue(bottom.resolvedDocumentY > 200.0)
    }

    @Test
    fun dampingIsSymmetricMonotonicAndBounded() {
        val nearTop = resolve(proposedY = -20.0, strictY = 0.0)
        val farTop = resolve(proposedY = -400.0, strictY = 0.0)
        val nearBottom = resolve(proposedY = 220.0, strictY = 200.0)

        assertTrue(farTop.overscrollDistancePx > nearTop.overscrollDistancePx)
        assertTrue(farTop.overscrollDistancePx < 72f)
        assertEquals(nearTop.overscrollDistancePx, nearBottom.overscrollDistancePx, 0.001f)
    }

    @Test
    fun dampingUsesScreenPixelsAcrossScale() {
        val atOneX = resolve(proposedY = -80.0, strictY = 0.0, scale = 1f)
        val atTwoX = resolve(proposedY = -40.0, strictY = 0.0, scale = 2f)

        assertEquals(atOneX.overscrollDistancePx, atTwoX.overscrollDistancePx, 0.001f)
        assertNotNull(atOneX.edge)
    }

    @Test
    fun pullDistanceAccumulatesUndampedDragAcrossMoveEvents() {
        val first = resolve(proposedY = 20.0, strictY = 0.0)
        val secondUndampedY = VerticalViewportBoundaryPolicy.undampedProposedDocumentY(
            visualProposedDocumentY = first.resolvedDocumentY + 20.0,
            previousResult = first,
            scale = 1f,
        )
        val second = resolve(
            proposedY = secondUndampedY,
            strictY = 0.0,
        )
        val reversedUndampedY = VerticalViewportBoundaryPolicy.undampedProposedDocumentY(
            visualProposedDocumentY = second.resolvedDocumentY - 20.0,
            previousResult = second,
            scale = 1f,
        )
        val reversed = resolve(proposedY = reversedUndampedY, strictY = 0.0)

        assertEquals(20f, first.pullDistancePx, 0.001f)
        assertEquals(40f, second.pullDistancePx, 0.001f)
        assertEquals(20f, reversed.pullDistancePx, 0.001f)
        assertTrue(second.overscrollDistancePx < second.pullDistancePx)
    }

    @Test
    fun pageCreationRequiresFullDirectTouchPull() {
        val requiredDistance = 180f
        val almostReady = BottomEdgePullRelease(179f, 60f, 0f, 0L, wasDirectTouch = true)
        val ready = almostReady.copy(pullDistancePx = requiredDistance)
        val nonTouch = ready.copy(wasDirectTouch = false)

        assertEquals(179f / requiredDistance, BottomEdgePageCreationPolicy.progress(179f, requiredDistance), 0.001f)
        assertFalse(BottomEdgePageCreationPolicy.shouldCreatePage(almostReady, requiredDistance))
        assertTrue(BottomEdgePageCreationPolicy.shouldCreatePage(ready, requiredDistance))
        assertFalse(BottomEdgePageCreationPolicy.shouldCreatePage(nonTouch, requiredDistance))
    }

    private fun resolve(
        proposedY: Double,
        strictY: Double,
        scale: Float = 1f,
    ): VerticalDragBoundaryResult {
        return VerticalViewportBoundaryPolicy.resolveDirectDrag(
            proposedDocumentY = proposedY,
            strictDocumentY = strictY,
            scale = scale,
            viewportHeightPx = 1_600f,
            configuration = configuration,
        )
    }
}
