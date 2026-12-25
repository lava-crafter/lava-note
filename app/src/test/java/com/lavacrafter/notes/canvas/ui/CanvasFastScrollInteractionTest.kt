// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasFastScrollInteractionTest {
    @Test
    fun cancelRetainsAcceptedRouteAndCannotAdmitPendingContact() {
        val owner = CanvasInputOwnership()
        owner.route(CanvasPointerAction.Down, 4, isFastScrollGutterHit = true, fastScrollInteractive = true)
        assertFalse(fastScrollContactRequiresPalmVeto(CanvasPointerAction.Cancel,
            contactAccepted = true, palmIntentRejected = true, multiContact = true))
        assertEquals(CanvasInputOwner.FastScroll, owner.route(CanvasPointerAction.Cancel, 4,
            isPalmLikeTouch = fastScrollContactRequiresPalmVeto(CanvasPointerAction.Cancel, true, true, true)))
        assertEquals(CanvasInputOwner.None, owner.activeOwner())
        assertTrue(fastScrollContactRequiresPalmVeto(CanvasPointerAction.Move, true, false, true))
        assertTrue(fastScrollContactRequiresPalmVeto(CanvasPointerAction.Move, false, true, false))

        val pending = CanvasFastScrollInteraction(confirmationTimeMs = 48L)
        val track = CanvasFastScrollTrack(100f, 0f, 148f, 300f, 60f, 0f)
        pending.start(4, Offset(120f, 130f), track, .5f)
        assertEquals(FastScrollAdmission.Pending, pending.admission())
        assertTrue(pending.finish())
        assertEquals(FastScrollAdmission.Idle, pending.admission())
    }

    @Test
    fun pendingContactCannotScrollAndAcceptanceDoesNotReplayMovement() {
        val interaction = CanvasFastScrollInteraction(touchSlopPx = 8f, confirmationTimeMs = 48L)
        val track = CanvasFastScrollTrack(left = 100f, top = 0f, right = 148f, bottom = 300f, thumbHeight = 60f, thumbVerticalHitSlop = 0f)
        interaction.start(4, Offset(120f, 130f), track, 0.5f)
        assertEquals(FastScrollAdmission.Pending, interaction.admission())
        assertEquals(null, interaction.move(4, Offset(120f, 150f), track, eventTime = 16))
        assertEquals(null, interaction.move(4, Offset(120f, 170f), track, eventTime = 64, contactConfirmed = false))
        assertEquals(0.5f, interaction.move(4, Offset(120f, 190f), track, eventTime = 120))
        assertEquals(FastScrollAdmission.Accepted, interaction.admission())
        assertTrue(requireNotNull(interaction.move(4, Offset(120f, 210f), track, eventTime = 136)) > 0.5f)
    }

    @Test
    fun trackAndVisibleIndicatorUseTheSameInsetsAndRightEdge() {
        val track = canvasFastScrollTrack(viewportWidth = 300f, viewportHeight = 500f, density = Density(1f))
        val indicator = fastScrollIndicatorGeometry(
            viewportWidth = 300f,
            viewportHeight = 500f,
            density = Density(1f),
            progress = 0.5f,
        )

        assertEquals(242f, track.left)
        assertEquals(290f, track.right)
        assertEquals(12f, track.top)
        assertEquals(488f, track.bottom)
        assertEquals(track.top, indicator.track.top)
        assertEquals(track.bottom, indicator.track.bottom)
        assertEquals(track.right, indicator.track.right)
        assertTrue(track.contains(Offset(250f, 20f)))
        assertFalse(track.contains(Offset(295f, 20f)))
        assertFalse(track.contains(Offset(250f, 10f)))
    }

    @Test
    fun startUsesCurrentProgressAndMoveUsesOnlyCapturedPointer() {
        val interaction = CanvasFastScrollInteraction()
        val track = CanvasFastScrollTrack(left = 100f, top = 12f, right = 148f, bottom = 288f, thumbHeight = 42f, thumbVerticalHitSlop = 0f)

        assertEquals(0.75f, interaction.start(4, Offset(120f, 200f), track, 0.75f))
        assertEquals(4, interaction.activePointerId())
        assertEquals(null, interaction.move(5, Offset(120f, 250f), track))
        assertEquals(1f, interaction.move(4, Offset(120f, 275f), track))
    }

    @Test
    fun trackClicksOutsideCurrentThumbDoNotStartFastScroll() {
        val interaction = CanvasFastScrollInteraction()
        val track = CanvasFastScrollTrack(left = 100f, top = 0f, right = 148f, bottom = 300f, thumbHeight = 60f, thumbVerticalHitSlop = 0f)

        assertEquals(null, interaction.start(4, Offset(120f, 20f), track, 0.5f))
        assertEquals(null, interaction.activePointerId())
        assertEquals(0.5f, interaction.start(4, Offset(120f, 130f), track, 0.5f))
    }

    @Test
    fun thumbHeightReflectsVisibleDocumentRatio() {
        val shortDocument = canvasFastScrollTrack(300f, 500f, Density(1f), visibleDocumentHeightPx = 400f, documentHeightPx = 800f)
        val longDocument = canvasFastScrollTrack(300f, 500f, Density(1f), visibleDocumentHeightPx = 400f, documentHeightPx = 8_000f)

        assertTrue(shortDocument.thumbHeight > longDocument.thumbHeight)
        assertEquals(42f, longDocument.thumbHeight, 0.001f)
    }

    @Test
    fun indicatorThumbMapsProgressToTrackEndpoints() {
        val top = fastScrollIndicatorGeometry(
            viewportWidth = 300f,
            viewportHeight = 500f,
            density = Density(1f),
            visibleDocumentHeightPx = 400f,
            documentHeightPx = 800f,
            progress = 0f,
        )
        val bottom = fastScrollIndicatorGeometry(
            viewportWidth = 300f,
            viewportHeight = 500f,
            density = Density(1f),
            visibleDocumentHeightPx = 400f,
            documentHeightPx = 800f,
            progress = 1f,
        )

        assertEquals(top.track.top, top.thumbBounds.top)
        assertEquals(bottom.track.bottom, bottom.thumbBounds.bottom)
        assertTrue(top.thumbBounds.height >= 42f)
    }

    @Test
    fun shortTrackKeepsThumbWithinTrackAndDoesNotDivideByZero() {
        val track = canvasFastScrollTrack(
            viewportWidth = 300f,
            viewportHeight = 8f,
            density = Density(1f),
        )
        val interaction = CanvasFastScrollInteraction()

        assertEquals(0f, track.thumbTravel)
        assertEquals(track.top, track.thumbBounds(1f).top)
        assertEquals(track.bottom, track.thumbBounds(1f).bottom)
        interaction.start(4, Offset(track.left, track.top), track, 0f)
        assertEquals(0f, interaction.move(4, Offset(track.left, track.bottom), track))
    }

    @Test
    fun finishOnlyReleasesTheCapturedPointer() {
        val interaction = CanvasFastScrollInteraction()
        val track = CanvasFastScrollTrack(left = 100f, top = 12f, right = 148f, bottom = 288f, thumbHeight = 42f, thumbVerticalHitSlop = 0f)
        interaction.start(4, Offset(120f, 100f), track, 0.25f)

        assertFalse(interaction.finish(5))
        assertEquals(4, interaction.activePointerId())
        assertTrue(interaction.finish(4))
        assertEquals(null, interaction.activePointerId())
        assertEquals(FastScrollAdmission.Idle, interaction.admission())
    }

    @Test
    fun theTrackStartsBelowATabBarThatLiesOverIt() {
        fun top(tabs: androidx.compose.ui.geometry.Rect?): Float {
            val density = Density(1f)
            return canvasFastScrollTrack(300f, 500f, density, topPx = fastScrollTopUnderTabs(tabs, 300f, 500f, density)).top
        }
        assertEquals(12f, top(null), 0.001f)
        assertEquals(54f, top(androidx.compose.ui.geometry.Rect(100f, 6f, 294f, 54f)), 0.001f)
        assertEquals("beside it", 12f, top(androidx.compose.ui.geometry.Rect(0f, 6f, 200f, 54f)), 0.001f)
        assertEquals("over another pane", 12f, top(androidx.compose.ui.geometry.Rect(100f, -300f, 294f, -250f)), 0.001f)
    }
}
