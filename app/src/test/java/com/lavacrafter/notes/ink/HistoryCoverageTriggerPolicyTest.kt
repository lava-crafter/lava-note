// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import android.graphics.RectF
import com.lavacrafter.notes.canvas.render.CanvasViewportMotionSnapshot
import com.lavacrafter.notes.canvas.render.CanvasViewportMotionState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryCoverageTriggerPolicyTest {
    @Test
    fun settledStateAllowsAnchorAndCoreCoverage() {
        val plan = resolve(CanvasViewportMotionState.Settled)

        assertTrue(plan.updateStableAnchor)
        assertTrue(plan.scheduleVisibleExact)
        assertTrue(plan.scheduleCoreCoverage)
        assertTrue(plan.scheduleProgressiveCoverage)
        assertFalse(plan.cacheOnlyComposition)
    }

    @Test
    fun zoomUnsettledFreezesAnchorAndDisallowsRasterScheduling() {
        val plan = resolve(CanvasViewportMotionState.ZoomUnsettled)

        assertFalse(plan.updateStableAnchor)
        assertFalse(plan.scheduleVisibleExact)
        assertFalse(plan.scheduleCoreCoverage)
        assertFalse(plan.scheduleProgressiveCoverage)
        assertTrue(plan.suspendParticipantCallbacks)
        assertTrue(plan.cacheOnlyComposition)
    }

    @Test
    fun fastPanSuspendsCoverageWork() {
        val plan = resolve(CanvasViewportMotionState.FarOrFastMove)

        assertFalse(plan.scheduleVisibleExact)
        assertFalse(plan.scheduleCoreCoverage)
        assertTrue(plan.suspendParticipantCallbacks)
        assertTrue(plan.cacheOnlyComposition)
    }

    @Test
    fun realtimeInkSuspendsCoverageWork() {
        val plan = resolve(CanvasViewportMotionState.RealtimeInk)

        assertFalse(plan.updateStableAnchor)
        assertFalse(plan.scheduleVisibleExact)
        assertFalse(plan.scheduleCoreCoverage)
        assertTrue(plan.suspendParticipantCallbacks)
        assertTrue(plan.cacheOnlyComposition)
    }

    private fun resolve(state: CanvasViewportMotionState): HistoryCoverageTriggerPlan {
        return HistoryCoverageTriggerPolicy.resolve(
            motion = CanvasViewportMotionSnapshot(
                state = state,
                stableViewportRect = RectF(0f, 0f, 100f, 100f),
                currentViewportRect = RectF(0f, 0f, 100f, 100f),
                stableScale = 1f,
                liveScale = 1f,
                screenfulDistance = 0f,
                documentVelocityX = 0f,
                documentVelocityY = 0f,
                anchorGeneration = 1L,
            ),
            renderingActive = true,
            environment = HistoryPrefetchEnvironment(),
            deferCacheMisses = false,
        )
    }
}
