// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.view.InputDevice
import android.view.MotionEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PalmNavigationIntentTest {
    @Test fun contactCollapseNeedsReexpansionToReject() {
        val intent = PalmNavigationIntent()
        assertFalse(observe(intent, 0, 19f, 0.061f))
        assertFalse(observe(intent, 16, 0f, 0f))
        assertFalse(observe(intent, 28, 4f, 0.014f))
        assertFalse(intent.canNavigate(100))
        assertTrue(observe(intent, 153, 25f, 0.076f))
        assertFalse(intent.canNavigate(500))
    }

    @Test fun broadStableFingerIsAllowedAfterSettling() {
        val intent = PalmNavigationIntent()
        assertFalse(observe(intent, 0, 32f, 0.11f))
        assertFalse(intent.canNavigate(48))
        assertFalse(observe(intent, 120, 32f, 0.11f))
        assertTrue(intent.canNavigate(120))
    }

    @Test fun missingAxesAndOrdinaryFingerGrowthAreNotPalmEvidence() {
        val intent = PalmNavigationIntent()
        assertFalse(observe(intent, 0, 0f, 0f))
        assertFalse(observe(intent, 48, 16f, 0.056f))
        assertTrue(intent.canNavigate(48))
        assertFalse(observe(intent, 64, 20f, 0.07f))
        assertTrue(intent.canNavigate(64))
    }

    @Test fun newDownClearsRejectionWithoutStylusCooldown() {
        val intent = PalmNavigationIntent()
        assertTrue(observe(intent, 0, 150f, 0.1f))
        assertFalse(observe(intent, 0, 10f, 0.035f))
        assertFalse(observe(intent, 48, 10f, 0.035f))
        assertTrue(intent.canNavigate(48))
    }

    private fun observe(intent: PalmNavigationIntent, time: Long, major: Float, size: Float): Boolean {
        val event = MotionEvent.obtain(0, time, if (time == 0L) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_MOVE,
            1, arrayOf(MotionEvent.PointerProperties().apply { id = 7; toolType = MotionEvent.TOOL_TYPE_FINGER }),
            arrayOf(MotionEvent.PointerCoords().apply { touchMajor = major; this.size = size }),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        return try { intent.observe(event) { false } } finally { event.recycle() }
    }
}
