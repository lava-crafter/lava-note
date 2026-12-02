// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class FastScrollVisibilityPolicyTest {
    @Test
    fun slowDragStaysHiddenAndFastDragBecomesInteractive() {
        assertEquals(FastScrollVisibilityState.Hidden, reduce(FastScrollVisibilityState.Hidden, velocity = 99f, direct = true))
        assertEquals(FastScrollVisibilityState.VisibleInteractive, reduce(FastScrollVisibilityState.Hidden, velocity = 100f, direct = true))
    }

    @Test
    fun fastFlingAndDragKeepThumbInteractive() {
        assertEquals(FastScrollVisibilityState.VisibleInteractive, reduce(FastScrollVisibilityState.Hidden, velocity = 300f, fling = true))
        assertEquals(FastScrollVisibilityState.VisibleInteractive, reduce(FastScrollVisibilityState.VisibleInteractive, velocity = 300f, fling = true))
        assertEquals(FastScrollVisibilityState.Dragging, reduce(FastScrollVisibilityState.Hidden, dragging = true))
    }

    @Test
    fun gracePeriodTransitionsThroughFadingToHidden() {
        assertEquals(FastScrollVisibilityState.VisibleInteractive, reduce(FastScrollVisibilityState.VisibleInteractive, now = 400L))
        assertEquals(FastScrollVisibilityState.Fading, reduce(FastScrollVisibilityState.VisibleInteractive, now = 500L))
        assertEquals(FastScrollVisibilityState.Hidden, reduce(FastScrollVisibilityState.Fading, now = 501L))
    }

    @Test
    fun nonScrollableDocumentIsAlwaysHidden() {
        assertEquals(FastScrollVisibilityState.Hidden, reduce(FastScrollVisibilityState.Dragging, velocity = 500f, direct = true, canScroll = false))
    }

    private fun reduce(
        state: FastScrollVisibilityState,
        velocity: Float = 0f,
        direct: Boolean = false,
        fling: Boolean = false,
        dragging: Boolean = false,
        canScroll: Boolean = true,
        now: Long = 0L,
    ) = FastScrollVisibilityPolicy.reduce(
        FastScrollVisibilityInput(
            state = state,
            verticalVelocityPxPerSecond = velocity,
            directDragActive = direct,
            flingActive = fling,
            dragging = dragging,
            canScroll = canScroll,
            nowUptimeMs = now,
            lastFastActivityUptimeMs = 0L,
            showVelocityThresholdPxPerSecond = 100f,
            hideVelocityThresholdPxPerSecond = 50f,
        ),
    )
}
