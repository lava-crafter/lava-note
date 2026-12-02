// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ProfileClosedSettleDiagnosticTest {
    private val ms = 1_000_000L

    private fun plan() = requireNotNull(ProfileClosedSettleDiagnostic.resolve(
        requested = true, mode = ProfileMemoryDiagnosticMode.MEMORY_ONLY,
        calibrationEnabled = false, window = "none", interfering = false))

    private fun values(graphics: Long?) = ProfileClosedSettleDiagnostic.COLUMNS.associateWith { 1L } +
        mapOf("summary.graphics" to graphics)

    @Test fun offByDefaultAndRefusesEveryOtherDiagnosticCombination() {
        assertNull(ProfileClosedSettleDiagnostic.resolve(false, ProfileMemoryDiagnosticMode.NONE, false, "none", false))
        val rejected = listOf<() -> Unit>(
            { ProfileClosedSettleDiagnostic.resolve(true, ProfileMemoryDiagnosticMode.NONE, false, "none", false) },
            { ProfileClosedSettleDiagnostic.resolve(true, ProfileMemoryDiagnosticMode.FULL, false, "none", false) },
            { ProfileClosedSettleDiagnostic.resolve(true, ProfileMemoryDiagnosticMode.MEMORY_ONLY, true, "none", false) },
            { ProfileClosedSettleDiagnostic.resolve(true, ProfileMemoryDiagnosticMode.MEMORY_ONLY, false, "native-owner", false) },
            { ProfileClosedSettleDiagnostic.resolve(true, ProfileMemoryDiagnosticMode.MEMORY_ONLY, false, "single-cycle", false) },
            { ProfileClosedSettleDiagnostic.resolve(true, ProfileMemoryDiagnosticMode.MEMORY_ONLY, false, "extended-60", true) },
            { ProfileClosedSettleDiagnostic.resolve(true, ProfileMemoryDiagnosticMode.MEMORY_ONLY, false, "none", true) },
        )
        rejected.forEach { attempt ->
            try { attempt(); fail("Accepted an interfering closed settle combination") } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun selectsOnlyFormalEndpointCyclesOnce() = runBlocking {
        val plan = plan()
        assertEquals(listOf(0, 1, 2, 3, 4, 25, 26, 27, 28, 29), (-2 until 30).filter(plan::selected))
        var now = 0L
        plan.hold(0, 0L, { now }, { now = maxOf(now, it) }, { values(1L) }, { })
        assertFalse(plan.selected(0))
        try {
            plan.hold(0, 0L, { now }, { now = maxOf(now, it) }, { values(1L) }, { })
            fail("Captured the same cycle twice")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun extendedWindowUsesV2StrideAndLastCycleOnly() = runBlocking {
        val plan = requireNotNull(ProfileClosedSettleDiagnostic.resolve(
            requested = true, mode = ProfileMemoryDiagnosticMode.MEMORY_ONLY,
            calibrationEnabled = false, window = "extended-60", interfering = false))
        assertEquals(ProfileClosedSettleDiagnostic.EXTENDED_CONTRACT, plan.contract)
        assertEquals(listOf(0, 5, 10, 15, 20, 25, 30, 35, 40, 45, 50, 55, 59), (-2 until 60).filter(plan::selected))
        var now = 0L
        plan.hold(55, 0L, { now }, { now = maxOf(now, it) }, { values(1L) }, { })
        val snapshot = plan.snapshot()
        assertEquals("phase6-closed-settle-v2", snapshot["contract"])
        assertEquals(ProfileClosedSettleDiagnostic.OFFSETS_MS, snapshot["offsetsMs"])
        assertEquals(ProfileClosedSettleDiagnostic.HOLD_END_MS, snapshot["holdEndMs"])
        assertEquals(ProfileClosedSettleDiagnostic.CONTRACT, plan().contract)
    }

    @Test fun denseScheduleHoldsEveryLateCycleAndOnlyInTheExtendedWindow() {
        val plan = requireNotNull(ProfileClosedSettleDiagnostic.resolve(
            requested = true, mode = ProfileMemoryDiagnosticMode.MEMORY_ONLY,
            calibrationEnabled = false, window = "extended-60", interfering = false, dense = true))
        assertEquals("phase6-closed-settle-v3", plan.contract)
        assertEquals(listOf(0, 5, 10, 15, 20, 25) + (30 until 60), (-2 until 60).filter(plan::selected))
        for (attempt in listOf<() -> Unit>(
            { ProfileClosedSettleDiagnostic.resolve(true, ProfileMemoryDiagnosticMode.MEMORY_ONLY, false, "none", false, dense = true) },
            { ProfileClosedSettleDiagnostic.resolve(false, ProfileMemoryDiagnosticMode.NONE, false, "extended-60", false, dense = true) },
        )) {
            try { attempt(); fail("Accepted the dense schedule outside the extended settle run") } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun skipsPastOffsetsSignalsDumpAfterTwelveSecondReadAndHoldsToTwenty() = runBlocking {
        val plan = plan()
        var now = 900 * ms
        val events = mutableListOf<String>()
        val capture = plan.hold(1, 0L, { now }, { target -> now = maxOf(now, target) },
            { events += "read@${now / ms}"; values(200_000L - now / ms) }, { events += "dump@${it / ms}" })
        assertEquals(listOf(250L, 500L, 750L), capture["skippedOffsetsMs"])
        @Suppress("UNCHECKED_CAST") val rows = capture["rows"] as List<List<Long?>>
        assertEquals(ProfileClosedSettleDiagnostic.OFFSETS_MS.drop(3), rows.map { it[0] })
        assertEquals(listOf("read@11000", "read@12000", "dump@12000", "read@16000"), events.takeLast(4))
        assertEquals(12_000 * ms, capture["dumpReadyAtNanos"])
        assertEquals(20_000 * ms, capture["holdEndedAtNanos"])
        assertEquals(true, capture["complete"])
        assertEquals(1, (plan.snapshot()["captures"] as List<*>).size)
    }

    @Test fun lateReadsErrorsAndMissingCategoriesAreIncompleteNotDropped() = runBlocking {
        var now = 0L
        val late = plan().hold(2, 0L, { now }, { target -> now = maxOf(now, target) + 300 * ms }, { values(1L) }, { })
        assertEquals(false, late["complete"])
        assertEquals(ProfileClosedSettleDiagnostic.OFFSETS_MS.size, late["lateReads"])

        now = 0L
        var reads = 0
        val failing = plan().hold(3, 0L, { now }, { now = maxOf(now, it) },
            { if (++reads == 2) error("read failed") else values(if (reads == 3) null else 1L) }, { })
        assertEquals(1, failing["readErrors"])
        assertEquals(false, failing["complete"])
        @Suppress("UNCHECKED_CAST") val rows = failing["rows"] as List<List<Long?>>
        assertEquals(ProfileClosedSettleDiagnostic.OFFSETS_MS.size, rows.size)
        assertNull(rows[1][3])
        assertNull(rows[2][3])
    }
}
