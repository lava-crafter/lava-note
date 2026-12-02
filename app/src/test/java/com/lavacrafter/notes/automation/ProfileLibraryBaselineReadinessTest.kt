// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.junit.Assert.*
import org.junit.Test

class ProfileLibraryBaselineReadinessTest {
    private val start = 1_000_000_000L
    private val deadline = start + ProfileLibraryBaselineState.READINESS_TIMEOUT
    private fun foreground(focused: Boolean = true, interactive: Boolean = true, unlocked: Boolean = true) =
        mapOf("interactive" to interactive, "unlocked" to unlocked, "focused" to focused)

    @Test fun homeCanCommitBeforeDelayedFocusIsAccepted() {
        val gate = ProfileLibraryBaselineReadiness(start)
        gate.onResume(start + 1)
        assertFalse(gate.observe(start + 2, foreground(false), true))
        assertTrue(gate.onFocusChanged(start + 3, true).not())
        assertTrue(gate.observe(start + 4, foreground(), true))
    }

    @Test fun focusBeforeResumeWaits() {
        val gate = ProfileLibraryBaselineReadiness(start)
        gate.onFocusChanged(start + 1, true)
        assertFalse(gate.observe(start + 2, foreground(), true))
        gate.onResume(start + 3)
        assertTrue(gate.observe(start + 4, foreground(), true))
    }

    @Test fun resumeAndFocusWaitForNewHomeFrame() {
        val gate = ProfileLibraryBaselineReadiness(start)
        gate.onResume(start + 1); gate.onFocusChanged(start + 2, true)
        assertFalse(gate.observe(start + 3, foreground(), false))
        assertTrue(gate.observe(start + 4, foreground(), true))
    }

    @Test fun timeoutWithoutFocusFailsAfterOriginalTenSeconds() {
        val gate = ProfileLibraryBaselineReadiness(start)
        gate.onResume(start + 1)
        assertThrows(IllegalStateException::class.java) { gate.observe(deadline + 1, foreground(false), true) }
        assertNotNull(gate.snapshot()["failure"])
    }

    @Test fun observingRepeatedlyNeverResetsDeadline() {
        val gate = ProfileLibraryBaselineReadiness(start)
        gate.onResume(start + 1)
        repeat(3) { gate.observe(start + 2 + it, foreground(false), false) }
        assertEquals(deadline, gate.snapshot()["deadlineAtNanos"])
        assertThrows(IllegalStateException::class.java) { gate.observe(deadline + 1, foreground(false), false) }
    }

    @Test fun initialUnfocusedObservationDoesNotPoisonReadiness() {
        val gate = ProfileLibraryBaselineReadiness(start)
        gate.onResume(start + 1)
        assertFalse(gate.observe(start + 2, foreground(false), true))
        assertNull(gate.snapshot()["failure"])
        gate.onFocusChanged(start + 3, true)
        assertTrue(gate.observe(start + 4, foreground(), true))
    }

    @Test fun focusLossBeforeReadyIsStickyEvenAfterRegain() {
        val gate = ProfileLibraryBaselineReadiness(start)
        gate.onResume(start + 1); gate.onFocusChanged(start + 2, true)
        assertTrue(gate.onFocusChanged(start + 3, false))
        gate.onFocusChanged(start + 4, true)
        assertThrows(IllegalStateException::class.java) { gate.observe(start + 5, foreground(), true) }
    }

    @Test fun focusLossAfterReadyIsStickyEvenAfterRegain() {
        val gate = ProfileLibraryBaselineReadiness(start)
        gate.onResume(start + 1); gate.onFocusChanged(start + 2, true)
        assertTrue(gate.observe(start + 3, foreground(), true))
        gate.onFocusChanged(start + 4, false); gate.onFocusChanged(start + 5, true)
        assertThrows(IllegalStateException::class.java) { gate.observe(start + 6, foreground(), true) }
    }

    @Test fun pauseThenResumeIsPermanentlyFailed() {
        val gate = ProfileLibraryBaselineReadiness(start)
        gate.onResume(start + 1); gate.onPause(start + 2); gate.onResume(start + 3)
        assertThrows(IllegalStateException::class.java) { gate.observe(start + 4, foreground(), true) }
    }

    @Test fun lockAndScreenOffFailAndKeepFailingForegroundSnapshot() {
        listOf(foreground(interactive = false), foreground(unlocked = false)).forEach { bad ->
            val gate = ProfileLibraryBaselineReadiness(start)
            gate.onResume(start + 1); gate.onFocusChanged(start + 2, true)
            assertThrows(IllegalStateException::class.java) { gate.observe(start + 3, bad, true) }
            assertEquals(bad, gate.snapshot()["foreground"])
            assertEquals(start + 3, gate.snapshot()["foregroundCheckedAtNanos"])
        }
    }

    @Test fun falseObservationAfterFocusCannotBeWashedWithTrue() {
        val gate = ProfileLibraryBaselineReadiness(start)
        gate.onResume(start + 1); gate.onFocusChanged(start + 2, true)
        assertThrows(IllegalStateException::class.java) { gate.observe(start + 3, foreground(false), true) }
        assertThrows(IllegalStateException::class.java) { gate.observe(start + 4, foreground(), true) }
    }

    @Test fun snapshotSchemaAndEventOrderAndCheckedTimeAreStable() {
        val gate = ProfileLibraryBaselineReadiness(start)
        gate.onResume(start + 1); gate.onFocusChanged(start + 2, true)
        gate.observe(start + 3, foreground(), false)
        val snapshot = gate.snapshot()
        assertEquals(setOf("deadlineAtNanos", "resumedAtNanos", "firstFocusedAtNanos", "foregroundCheckedAtNanos", "resumed", "homeFrameReady", "foreground", "failure", "events"), snapshot.keys)
        assertEquals(start + 3, snapshot["foregroundCheckedAtNanos"])
        assertEquals(listOf("resumed", "focus-gained"), (snapshot["events"] as List<Map<String, Any>>).map { it["event"] })
    }

    @Test fun currentTrueFocusWithoutCallbackIsRecordedAsObserved() {
        val gate = ProfileLibraryBaselineReadiness(start)
        gate.onResume(start + 1)
        assertTrue(gate.observe(start + 2, foreground(), true))
        assertEquals("focus-observed", ((gate.snapshot()["events"] as List<Map<String, Any>>).last())["event"])
    }

    @Test fun exactDeadlineIsAcceptedAndOneNanosecondLateRejected() {
        val atDeadline = ProfileLibraryBaselineReadiness(start)
        atDeadline.onResume(start + 1); atDeadline.onFocusChanged(start + 2, true)
        assertTrue(atDeadline.observe(deadline, foreground(), true))
        val late = ProfileLibraryBaselineReadiness(start)
        late.onResume(start + 1); late.onFocusChanged(start + 2, true)
        assertThrows(IllegalStateException::class.java) { late.observe(deadline + 1, foreground(), true) }
    }

    @Test fun snapshotsAreNotMutatedByLaterCallbacks() {
        val gate = ProfileLibraryBaselineReadiness(start)
        gate.onResume(start + 1)
        val previous = gate.snapshot()
        gate.onFocusChanged(start + 2, true)
        gate.observe(start + 3, foreground(), true)
        assertNull(previous["firstFocusedAtNanos"])
        assertEquals(1, (previous["events"] as List<*>).size)
    }

    @Test fun reverseMonotonicClockFails() {
        val gate = ProfileLibraryBaselineReadiness(start)
        gate.onResume(start + 2)
        gate.onFocusChanged(start + 1, true)
        assertThrows(IllegalStateException::class.java) { gate.observe(start + 3, foreground(), true) }
    }

    @Test fun staleGenerationFrameNotReadyCannotPass() {
        val gate = ProfileLibraryBaselineReadiness(start)
        gate.onResume(start + 1); gate.onFocusChanged(start + 2, true)
        assertFalse(gate.observe(start + 3, foreground(), false))
    }

    @Test fun initialLockOrSleepFailsWithoutWaitingForResumeOrFocus() {
        for (value in listOf(foreground(false, interactive = false), foreground(false, unlocked = false))) {
            val gate = ProfileLibraryBaselineReadiness(start)
            assertThrows(IllegalStateException::class.java) { gate.observe(start + 1, value, false) }
            assertEquals(value, gate.snapshot()["foreground"])
        }
    }

    @Test fun observationsMustNotReverseClockEvenWithoutNewLifecycleEvents() {
        val gate = ProfileLibraryBaselineReadiness(start)
        gate.onResume(start + 1)
        gate.observe(start + 4, foreground(false), true)
        assertThrows(IllegalStateException::class.java) { gate.observe(start + 3, foreground(false), true) }
    }

    @Test fun coroutineTimeoutPreservesLastThreeBooleansAndOriginalDeadline() {
        val gate = ProfileLibraryBaselineReadiness(start)
        gate.onResume(start + 1)
        gate.observe(start + 2, foreground(false), true)
        gate.timedOut()
        assertEquals(foreground(false), gate.snapshot()["foreground"])
        assertEquals(deadline, gate.snapshot()["deadlineAtNanos"])
        assertNotNull(gate.snapshot()["failure"])
        assertThrows(IllegalStateException::class.java) { gate.observe(start + 3, foreground(), true) }
    }

    @Test fun duplicateInitialFocusCallbackDoesNotInventAnotherGain() {
        val gate = ProfileLibraryBaselineReadiness(start)
        gate.onResume(start + 1)
        assertTrue(gate.observe(start + 2, foreground(), true))
        gate.onFocusChanged(start + 3, true)
        assertEquals(2, (gate.snapshot()["events"] as List<*>).size)
    }
}
