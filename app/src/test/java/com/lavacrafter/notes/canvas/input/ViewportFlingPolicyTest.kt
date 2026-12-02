// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import org.junit.Assert.assertEquals
import org.junit.Test

class ViewportFlingPolicyTest {
    @Test fun releaseEvidenceKeepsTheProductionDecisionWithoutChangingItsPolicy() {
        val req = request(releaseUptimeMs = 201L)
        val decision = ViewportFlingPolicy.evaluate(req)
        val evidence = ViewportFlingPolicy.evidence(req, decision)
        assertEquals(false, evidence["accepted"])
        assertEquals("ReleaseIdleTooLong", evidence["rejectionReason"])
        assertEquals(101L, evidence["releaseIdleMs"])
        assertEquals(300f, evidence["rawVelocityX"])
        val invalid = request(rawVelocityX = Float.NaN)
        assertEquals(null, ViewportFlingPolicy.evidence(invalid, ViewportFlingPolicy.evaluate(invalid))["rawVelocityX"])
    }
    @Test
    fun inactiveAndMultiTouchGesturesAreRejected() {
        assertRejected(request(gestureActivated = false), ViewportFlingRejectionReason.GestureNotActivated)
        assertRejected(request(gestureHadMultiTouch = true), ViewportFlingRejectionReason.MultiTouchGesture)
    }

    @Test
    fun stationaryReleaseAndSlowVelocityAreRejected() {
        assertRejected(request(releaseUptimeMs = 201L), ViewportFlingRejectionReason.ReleaseIdleTooLong)
        assertRejected(request(rawVelocityX = 99f, rawVelocityY = -99f), ViewportFlingRejectionReason.BelowMinimumVelocity)
    }

    @Test
    fun eachAxisUsesIndependentMinimumVelocity() {
        assertAccepted(request(rawVelocityX = 99f, rawVelocityY = -300f), 0f, -300f)
        assertAccepted(request(rawVelocityX = 300f, rawVelocityY = -99f), 300f, 0f)
    }

    @Test
    fun acceptedVelocityIsClampedPerAxis() {
        assertAccepted(request(rawVelocityX = 2_000f, rawVelocityY = -3_000f), 800f, -800f)
    }

    @Test
    fun invalidInputAndNoEffectiveDragAreRejected() {
        assertRejected(request(rawVelocityX = Float.NaN), ViewportFlingRejectionReason.InvalidInput)
        assertRejected(request(totalDragDistancePx = 0f), ViewportFlingRejectionReason.NoMeaningfulDrag)
    }

    private fun request(
        gestureActivated: Boolean = true,
        gestureHadMultiTouch: Boolean = false,
        totalDragDistancePx: Float = 24f,
        releaseUptimeMs: Long = 100L,
        rawVelocityX: Float = 300f,
        rawVelocityY: Float = -300f,
    ) = ViewportFlingRequest(
        gestureActivated = gestureActivated,
        gestureHadMultiTouch = gestureHadMultiTouch,
        totalDragDistancePx = totalDragDistancePx,
        releaseUptimeMs = releaseUptimeMs,
        lastMeaningfulMoveUptimeMs = 100L,
        rawVelocityX = rawVelocityX,
        rawVelocityY = rawVelocityY,
        minimumFlingVelocity = 100f,
        maximumFlingVelocity = 800f,
        releaseIdleTimeoutMs = 100L,
    )

    private fun assertAccepted(request: ViewportFlingRequest, velocityX: Float, velocityY: Float) {
        val result = ViewportFlingPolicy.evaluate(request) as ViewportFlingDecision.Accepted
        assertEquals(velocityX, result.velocityX, 0.001f)
        assertEquals(velocityY, result.velocityY, 0.001f)
    }

    private fun assertRejected(request: ViewportFlingRequest, reason: ViewportFlingRejectionReason) {
        val result = ViewportFlingPolicy.evaluate(request) as ViewportFlingDecision.Rejected
        assertEquals(reason, result.reason)
    }
}
