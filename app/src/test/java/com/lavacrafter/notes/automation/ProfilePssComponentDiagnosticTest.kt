// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.junit.Assert.*
import org.junit.Test

class ProfilePssComponentDiagnosticTest {
    private fun plan() = requireNotNull(ProfilePssComponentDiagnostic.resolve(
        requested = true, mode = ProfileMemoryDiagnosticMode.NONE, calibrationEnabled = false, window = "none",
        interfering = false))

    private val summary = ProfilePssComponentDiagnostic.SUMMARY_KEYS.associateWith { "7" }

    @Test fun offByDefaultAndRefusesEveryOtherDiagnosticCombination() {
        assertNull(ProfilePssComponentDiagnostic.resolve(false, ProfileMemoryDiagnosticMode.NONE, false, "none", false))
        val rejected = listOf<() -> Unit>(
            { ProfilePssComponentDiagnostic.resolve(true, ProfileMemoryDiagnosticMode.FULL, false, "none", false) },
            { ProfilePssComponentDiagnostic.resolve(true, ProfileMemoryDiagnosticMode.MEMORY_ONLY, false, "none", false) },
            { ProfilePssComponentDiagnostic.resolve(true, ProfileMemoryDiagnosticMode.NONE, true, "none", false) },
            { ProfilePssComponentDiagnostic.resolve(true, ProfileMemoryDiagnosticMode.NONE, false, "native-owner", false) },
            { ProfilePssComponentDiagnostic.resolve(true, ProfileMemoryDiagnosticMode.NONE, false, "extended-60", false) },
            { ProfilePssComponentDiagnostic.resolve(true, ProfileMemoryDiagnosticMode.NONE, false, "none", true) },
        )
        rejected.forEach { attempt ->
            try { attempt(); fail("Accepted an interfering PSS component combination") } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun parsesOnlyTheRegisteredStatusFieldsAndKeepsMissingOnesNull() {
        val parsed = ProfilePssComponentDiagnostic.parseStatus(listOf(
            "Name:\tcom.lavacrafter.notes.profile", "VmRSS:\t  1008400 kB", "RssAnon:\t  700000 kB",
            "RssFile:\t 300000 kB", "RssShmem:\t8400 kB", "VmSwap:\toops", "Threads:\t55", "no colon here"))
        assertEquals(ProfilePssComponentDiagnostic.STATUS_FIELDS, parsed.keys.toList())
        assertEquals(1008400L, parsed["VmRSS"])
        assertEquals(700000L, parsed["RssAnon"])
        assertEquals(300000L, parsed["RssFile"])
        assertEquals(8400L, parsed["RssShmem"])
        assertNull(parsed["VmSwap"])
    }

    @Test fun readsStatusBeforeMemoryInfoWithOwnClockSpansAndNeverMutatesTheReadings() {
        var now = 100L
        val order = mutableListOf<String>()
        val capture = plan().capture(
            clock = { now++ },
            readStatus = { order += "status"; listOf("VmRSS: 5 kB", "VmSwap: 0 kB") },
            readSummary = { order += "memoryInfo"; summary + ("summary.graphics" to "123") })
        assertEquals(listOf("status", "memoryInfo"), order)
        assertTrue((capture["statusStartedAtNanos"] as Long) < capture["statusEndedAtNanos"] as Long)
        assertTrue((capture["statusEndedAtNanos"] as Long) <= capture["memoryInfoStartedAtNanos"] as Long)
        assertTrue((capture["memoryInfoStartedAtNanos"] as Long) < capture["memoryInfoEndedAtNanos"] as Long)
        @Suppress("UNCHECKED_CAST") val status = capture["statusKb"] as Map<String, Long?>
        @Suppress("UNCHECKED_CAST") val groups = capture["summaryKb"] as Map<String, Long?>
        assertEquals(5L, status["VmRSS"])
        assertNull(status["RssAnon"])
        assertEquals(123L, groups["summary.graphics"])
        assertEquals(ProfilePssComponentDiagnostic.SUMMARY_KEYS, groups.keys.toList())
    }

    @Test fun aFailedReadIsRecordedAsMissingAndCountedNotRetried() {
        val plan = plan()
        var statusCalls = 0
        var summaryCalls = 0
        val capture = plan.capture(
            clock = { 1L },
            readStatus = { statusCalls++; throw java.io.IOException("denied") },
            readSummary = { summaryCalls++; throw IllegalStateException("memory info failed") })
        assertNull(capture["statusKb"])
        assertNull(capture["summaryKb"])
        assertEquals(1, statusCalls)
        assertEquals(1, summaryCalls)
        val snapshot = plan.snapshot()
        assertEquals(2L, snapshot["readErrors"])
        assertEquals(1L, snapshot["captures"])
        assertEquals(ProfilePssComponentDiagnostic.CONTRACT, snapshot["contract"])
    }
}
