// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.junit.Assert.*
import org.junit.Test

class ProfileClosedFrameProbeTest {
    @Test fun gatesAndOneTicketThenLateAndDuplicateCommit() {
        val p = ProfileClosedFrameProbe(); p.beginClose(1, 10)
        assertNull(p.onRootDraw(11, 1, 0, true)); assertNull(p.onRootDraw(11, 0, 0, false))
        val t = p.onRootDraw(12, 0, 0, true)!!
        assertNull(p.onRootDraw(13, 0, 0, true)); p.endClose(1)
        p.beginClose(2, 20); p.onCommit(t, 15); p.onCommit(t, 16)
        val rows = p.snapshot()["history"] as List<*>
        assertEquals(15L, (rows[0] as Map<*, *>)["committedAtNanos"])
        assertNull((rows[1] as Map<*, *>)["committedAtNanos"])
    }

    @Test fun rejectsChronologyMarksInvalidTimingAndEvictsFifo() {
        val p = ProfileClosedFrameProbe(1); p.beginClose(1, 0)
        val t = p.onRootDraw(5, 0, 0, true)!!; p.onCommit(t, 4)
        assertEquals("commit-before-draw", ((p.snapshot()["history"] as List<*>).single() as Map<*, *>)["invalidTimingReason"])
        p.endClose(1); p.beginClose(2, 6)
        assertEquals(1L, p.snapshot()["droppedWindowCount"])
        try { p.beginClose(2, 7); fail("expected monotonic cycle check") } catch (_: IllegalArgumentException) { }
    }

    @Test fun snapshotUsesStringKeysAndIndependentCopies() {
        val p = ProfileClosedFrameProbe(); p.beginClose(1, 2)
        val snapshot = p.snapshot(); (snapshot["history"] as List<*>).let { assertEquals(1, it.size) }
        fun keys(value: Any?) { when(value) { is Map<*, *> -> value.forEach { (k,v) -> assertTrue(k is String); keys(v) }; is List<*> -> value.forEach(::keys) } }
        keys(snapshot)
        p.endClose(1); p.beginClose(2, 3)
        assertEquals(1, (snapshot["history"] as List<*>).size)
        assertEquals(2, (p.snapshot()["history"] as List<*>).size)
    }

    @Test fun nonActiveAndNonEmptyOwnersCannotSubmitFrame() {
        val p = ProfileClosedFrameProbe()
        assertNull(p.onRootDraw(1, 0, 0, true))
        p.beginClose(0, 2)
        assertNull(p.onRootDraw(3, 0, 1, true))
        p.endClose(0)
        assertNull(p.onRootDraw(4, 0, 0, true))
        p.beginClose(1, 5)
        p.endClose(0) // A late completion cannot deactivate a later cycle.
        assertNotNull(p.onRootDraw(6, 0, 0, true))
    }

    @Test fun evictedAndWrongSequenceTicketsCannotUpdateCurrentWindow() {
        val p = ProfileClosedFrameProbe(1)
        p.beginClose(0, 0)
        val old = p.onRootDraw(1, 0, 0, true)!!
        p.endClose(0)
        p.beginClose(1, 2)
        val current = p.onRootDraw(3, 0, 0, true)!!
        p.onCommit(old, 4)
        p.onCommit(ProfileClosedFrameProbe.Ticket(current.cycle, current.sequence + 1, current.drawAtNanos), 4)
        assertNull(((p.snapshot()["history"] as List<*>).single() as Map<*, *>)["committedAtNanos"])
        p.onCommit(current, 5)
        assertEquals(5L, ((p.snapshot()["history"] as List<*>).single() as Map<*, *>)["committedAtNanos"])
    }

    @Test fun drawBeforeCloseStartIsMarkedInvalidWithoutSubmittingCallback() {
        val p = ProfileClosedFrameProbe()
        p.beginClose(0, 10)
        assertNull(p.onRootDraw(9, 0, 0, true))
        assertEquals("draw-before-close", ((p.snapshot()["history"] as List<*>).single() as Map<*, *>)["invalidTimingReason"])
    }

    @Test fun invalidCommitCannotBeHiddenByALaterCallback() {
        val p = ProfileClosedFrameProbe()
        p.beginClose(0, 10)
        val ticket = p.onRootDraw(11, 0, 0, true)!!
        p.onCommit(ticket, 9)
        p.onCommit(ticket, 12)
        val row = (p.snapshot()["history"] as List<*>).single() as Map<*, *>
        assertEquals("commit-before-draw", row["invalidTimingReason"])
        assertEquals(9L, row["observedAtNanos"])
        assertNull(row["committedAtNanos"])
    }

    @Test fun snapshotDoesNotAcquireLaterCommitMutation() {
        val p = ProfileClosedFrameProbe()
        p.beginClose(0, 10)
        val ticket = p.onRootDraw(11, 0, 0, true)!!
        val before = p.snapshot()
        p.onCommit(ticket, 12)
        assertNull(((before["history"] as List<*>).single() as Map<*, *>)["committedAtNanos"])
        assertEquals(12L, ((p.snapshot()["history"] as List<*>).single() as Map<*, *>)["committedAtNanos"])
    }
}
