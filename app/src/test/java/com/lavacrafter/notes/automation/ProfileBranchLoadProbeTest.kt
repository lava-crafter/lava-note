// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ProfileBranchLoadProbeTest {
    @Test fun snapshotPreservesAwaitStageAndEarlierSnapshots() {
        var now = 1L
        val probe = ProfileBranchLoadProbe({ now })
        val id = probe.begin(7)
        now = 2L; probe.stage(id, "waiting-note-lock")
        val before = probe.snapshot(7)
        now = 3L; probe.stage(id, "reading-branch-index")
        now = 4L; probe.finish(id, false)
        val first = (before["operations"] as List<*>).single() as Map<*, *>
        val last = (probe.snapshot(7)["operations"] as List<*>).single() as Map<*, *>
        assertEquals("waiting-note-lock", first["stage"])
        assertEquals("completed", last["stage"])
        assertEquals(4L, last["finishedAtNanos"])
    }

    @Test fun capacityAndClearDoNotAllowLateWorkToReviveOldObservations() {
        val probe = ProfileBranchLoadProbe({ 1L }, capacity = 1)
        val old = probe.begin(7)
        val next = probe.begin(8)
        probe.finish(old, false)
        assertEquals(emptyList<Any>(), probe.snapshot(7)["operations"])
        assertEquals(1L, probe.snapshot(8)["evictedCount"])
        probe.clear()
        probe.finish(next, false)
        assertEquals(emptyList<Any>(), probe.snapshot(8)["operations"])
        assertNotEquals(next, probe.begin(8))
    }

    @Test fun failedLoadRemainsVisible() {
        val probe = ProfileBranchLoadProbe({ 1L })
        val id = probe.begin(7); probe.finish(id, true)
        val row = (probe.snapshot(7)["operations"] as List<*>).single() as Map<*, *>
        assertEquals("failed-or-cancelled", row["stage"])
    }
}
