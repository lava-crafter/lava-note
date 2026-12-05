// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadingGesturesTest {
    @get:Rule val composeRule = createComposeRule()

    /** Records the callbacks; [unconsumed] says how much of a pan the page cannot take. */
    private class Recorder(var unconsumed: (Offset) -> Float = { it.x }) : ReadingGestureCallbacks {
        val events = mutableListOf<String>()
        override fun onTransform(centroid: Offset, pan: Offset, zoom: Float): Float {
            events += "transform"
            return if (zoom == 1f) unconsumed(pan) else 0f
        }
        override fun onSwipe(rawOffsetPx: Float) { events += "swipe" }
        override fun onSwipeEnd(rawOffsetPx: Float, velocityPxPerSecond: Float) { events += "swipeEnd" }
        override fun onSwipeCancel() { events += "swipeCancel" }
        override fun onSideTap(zone: Int) { events += "side$zone" }
        override fun onCenterTap() { events += "center" }
        override fun onCenterDoubleTap() { events += "double" }
        override fun onInteraction() = Unit
    }

    private fun setUp(recorder: Recorder) {
        composeRule.setContent {
            Box(Modifier.size(300.dp).testTag("surface").readingGestures(Unit) { recorder })
        }
    }

    private fun settle() {
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()
    }

    @Test
    fun releasedSwipeTurnsAndCancelledSwipeSpringsBack() {
        val recorder = Recorder()
        setUp(recorder)
        composeRule.onNodeWithTag("surface").performTouchInput {
            down(center)
            repeat(5) { moveBy(Offset(-40f, 0f)) }
            up()
        }
        settle()
        assertTrue(recorder.events.contains("swipeEnd"))

        recorder.events.clear()
        // The system takes the touch away mid-swipe, as on a back gesture from the edge.
        composeRule.onNodeWithTag("surface").performTouchInput {
            down(center)
            repeat(5) { moveBy(Offset(40f, 0f)) }
            cancel()
        }
        settle()
        assertTrue(recorder.events.contains("swipeCancel"))
        assertFalse(recorder.events.contains("swipeEnd"))
        assertFalse(recorder.events.any { it.startsWith("side") || it == "center" })
    }

    @Test
    fun longPressOnSideDoesNotTurnThePage() {
        val recorder = Recorder()
        setUp(recorder)
        composeRule.onNodeWithTag("surface").performTouchInput {
            down(Offset(width * 0.9f, centerY))
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 200L)
            up()
        }
        settle()
        assertEquals(emptyList<String>(), recorder.events)

        composeRule.onNodeWithTag("surface").performTouchInput { click(Offset(width * 0.9f, centerY)) }
        settle()
        assertEquals(listOf("side1"), recorder.events)
    }

    @Test
    fun centreTapThenQuickSwipeKeepsBoth() {
        val recorder = Recorder()
        setUp(recorder)
        composeRule.onNodeWithTag("surface").performTouchInput {
            click(center)
            advanceEventTime(80L)
            down(center)
            repeat(5) { moveBy(Offset(-40f, 0f)) }
            up()
        }
        settle()
        assertEquals(1, recorder.events.count { it == "center" })
        assertTrue(recorder.events.contains("swipeEnd"))
        assertFalse(recorder.events.contains("double"))
    }

    @Test
    fun centreDoubleTapFitsWithoutTogglingControls() {
        val recorder = Recorder()
        setUp(recorder)
        composeRule.onNodeWithTag("surface").performTouchInput {
            click(center)
            advanceEventTime(80L)
            click(center)
        }
        settle()
        assertEquals(listOf("double"), recorder.events)
    }

    @Test
    fun draggingBackPastTheSwipeStartPansInsteadOfTurning() {
        // The page sits at its right edge: it cannot move further left, but pans freely to the right.
        val recorder = Recorder(unconsumed = { pan -> if (pan.x < 0f) pan.x else 0f })
        setUp(recorder)
        composeRule.onNodeWithTag("surface").performTouchInput {
            down(center)
            repeat(3) { moveBy(Offset(-20f, 0f)) }
            repeat(6) { moveBy(Offset(40f, 0f)) }
            up()
        }
        settle()
        assertTrue(recorder.events.contains("swipe"))
        assertFalse(recorder.events.contains("swipeEnd"))
        assertEquals("transform", recorder.events.last())
    }

    @Test
    fun dragThatStartsVerticalNeverBecomesASwipe() {
        val recorder = Recorder()
        setUp(recorder)
        composeRule.onNodeWithTag("surface").performTouchInput {
            down(center)
            moveBy(Offset(0f, -60f))
            repeat(5) { moveBy(Offset(-40f, 0f)) }
            up()
        }
        settle()
        assertFalse(recorder.events.contains("swipe"))
        assertFalse(recorder.events.contains("swipeEnd"))
    }
}
