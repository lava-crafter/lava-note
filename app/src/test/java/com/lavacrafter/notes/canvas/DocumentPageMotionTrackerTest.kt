// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import android.graphics.RectF
import com.lavacrafter.notes.data.DocumentViewportMotion
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DocumentPageMotionTrackerTest {
    @Test
    fun slowCrossPagePanLoadsImmediatelyButFlingAndJumpRemainDeferred() {
        val tracker = DocumentPageMotionTracker()
        fun sample(y: Float, ms: Long, fling: Boolean = false) = tracker.resolve(
            RectF(0f, y, 100f, y + 100f), ms, transforming = true,
            pinch = false, flingOrFastScroll = fling,
        )

        assertEquals(DocumentViewportMotion.FastFling, sample(0f, 1_000L)) // No velocity evidence yet.
        for (step in 1..12) {
            assertEquals(DocumentViewportMotion.SlowPan, sample(step * 20f, 1_000L + step * 100L))
        }
        assertEquals(DocumentViewportMotion.FastFling, sample(260f, 2_300L, fling = true))
        assertEquals(DocumentViewportMotion.FastFling, sample(600f, 2_400L)) // Jump across pages.
        assertEquals(DocumentViewportMotion.SlowPan, sample(620f, 2_500L)) // Far from origin, now slow.
        assertEquals(DocumentViewportMotion.FastFling, sample(620f, 2_800L)) // Stale speed is not slow.
        assertEquals(DocumentViewportMotion.SlowPan, sample(640f, 2_980L)) // Sparse 480ms slow MOVE.
        assertEquals(DocumentViewportMotion.Settled, tracker.resolve(
            RectF(0f, 640f, 100f, 740f), 3_100L, false, false, false,
        ))
    }

    @Test
    fun pinchAndUnreliableSamplesNeverTriggerSlowPagePrefetch() {
        val tracker = DocumentPageMotionTracker()
        val first = RectF(0f, 0f, 100f, 100f)
        val next = RectF(0f, 20f, 100f, 120f)
        tracker.resolve(first, 1_000L, true, false, false)
        assertEquals(DocumentViewportMotion.FastFling, tracker.resolve(next, 1_002L, true, false, false))
        assertEquals(DocumentViewportMotion.Pinch, tracker.resolve(next, 1_040L, true, true, false))
        assertEquals(DocumentViewportMotion.FastFling, tracker.resolve(next, 1_100L, true, false, false))
    }
}
