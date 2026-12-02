// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.junit.Assert.*
import org.junit.Test

class ProfileLibraryBaselineWindowTest {
    private val ready = 1_000_000_000L
    private val start = ready + ProfileLibraryBaselineState.SETTLE

    @Test fun earlyAndLateStartAreRejectedWithoutShiftingWindow() {
        assertThrows(IllegalArgumentException::class.java) { ProfileLibraryBaselineWindow(ready, start - 1) }
        assertThrows(IllegalArgumentException::class.java) { ProfileLibraryBaselineWindow(ready, start + 250_000_001L) }
        assertEquals(start + 250_000_000L + 5_000_000_000L,
            ProfileLibraryBaselineWindow(ready, start + 250_000_000L).endedAtNanos)
    }

    @Test fun fiveSecondsIsNotExtendedForMissingSamples() {
        val window = ProfileLibraryBaselineWindow(ready, start)
        assertTrue(window.shouldSample(start))
        assertFalse(window.shouldSample(window.endedAtNanos - 50_000_000L))
        assertFalse(window.shouldSample(window.endedAtNanos))
        assertFalse(window.shouldSample(window.endedAtNanos + 1))
    }

    @Test fun pssUsesActualClockNotSampleCount() {
        val window = ProfileLibraryBaselineWindow(ready, start)
        assertTrue(window.pssDue(start))
        window.pssCollected(start)
        assertFalse(window.pssDue(start + 499_999_999L))
        assertTrue(window.pssDue(start + 500_000_000L))
    }

    @Test fun collectionIntervalsCannotCrossBoundaryOrReverseClock() {
        val window = ProfileLibraryBaselineWindow(ready, start)
        assertTrue(window.validInterval(start, start + 1, start + 2))
        assertFalse(window.validInterval(start - 1, start, start + 1))
        assertFalse(window.validInterval(start + 2, start + 1, start + 3))
        assertFalse(window.validInterval(window.endedAtNanos - 1, window.endedAtNanos, window.endedAtNanos + 1))
    }

    @Test fun finishHasFixedDeadlineNotMemoryConvergenceWaiting() {
        val window = ProfileLibraryBaselineWindow(ready, start)
        assertFalse(window.validFinish(window.endedAtNanos - 1))
        assertTrue(window.validFinish(window.endedAtNanos))
        assertTrue(window.validFinish(window.endedAtNanos + 250_000_000L))
        assertFalse(window.validFinish(window.endedAtNanos + 250_000_001L))
    }

    @Test fun fakeClockCanProduceCoverageWithoutChangingTheSchedule() {
        val window = ProfileLibraryBaselineWindow(ready, start)
        var now = start
        var samples = 0
        var pss = 0
        while (window.shouldSample(now)) {
            if (window.pssDue(now)) { window.pssCollected(now); pss++ }
            assertTrue(window.validInterval(now, now + 1, now + 20_000_000L))
            samples++
            now += 70_000_000L // Work + fixed delay, not an invented 50ms actual period.
        }
        assertTrue(samples >= 60)
        assertTrue(pss >= 8)
        assertEquals(start + 5_000_000_000L, window.endedAtNanos)
    }
}
