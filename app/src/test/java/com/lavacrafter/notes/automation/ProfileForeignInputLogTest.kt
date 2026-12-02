// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.junit.Assert.assertEquals
import org.junit.Test

class ProfileForeignInputLogTest {
    @Test
    fun countsEveryEventButKeepsBoundedSamples() {
        val log = ProfileForeignInputLog()
        repeat(ProfileForeignInputLog.MAX_SAMPLES + 5) {
            log.record(observedAtNanos = it.toLong(), eventTimeUptimeMs = 10L + it, action = 3, toolType = 1,
                source = 4098, deviceId = 7, pointerCount = 1, x = 0f, y = 0f)
        }
        val snapshot = log.snapshot()
        assertEquals(ProfileForeignInputLog.CONTRACT, snapshot["contract"])
        assertEquals((ProfileForeignInputLog.MAX_SAMPLES + 5).toLong(), snapshot["events"])
        val samples = snapshot["samples"] as List<*>
        assertEquals(ProfileForeignInputLog.MAX_SAMPLES, samples.size)
        val first = samples.first() as Map<*, *>
        assertEquals(3, first["actionMasked"])
        assertEquals(10L, first["eventTimeUptimeMs"])
    }

    @Test
    fun snapshotIsACopy() {
        val log = ProfileForeignInputLog()
        val before = log.snapshot()["samples"] as List<*>
        log.record(1L, 1L, 0, 1, 4098, 7, 1, 1f, 2f)
        assertEquals(0, before.size)
        assertEquals(1L, log.snapshot()["events"])
    }
}
