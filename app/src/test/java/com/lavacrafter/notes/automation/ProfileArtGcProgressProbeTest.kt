// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.junit.Assert.*
import org.junit.Test

class ProfileArtGcProgressProbeTest {
    @Test fun disabledDoesNotReadClockOrArt() {
        assertNull(ProfileArtGcProgressProbe.capture(false, true,
            { error("clock") }, { error("count") }, { error("stats") }))
    }
    @Test fun sampleReadsOnlyCountAndIndependentTime() {
        val value = ProfileArtGcProgressProbe.capture(true, false, { 100L }, { "42" }, { error("stats") })!!
        assertEquals(42L, value["gcCount"])
        assertEquals(100L, value["observedAtNanos"])
        assertEquals(true, value["gcCountSupported"])
        assertEquals(emptyMap<String, String>(), value["runtimeStats"])
    }
    @Test fun checkpointFiltersAndCopiesArtFields() {
        val stats = mutableMapOf("art.gc.gc-count" to "5", "art.gc.bytes-freed" to "1024", "other" to "omit")
        val value = ProfileArtGcProgressProbe.capture(true, true, { 200L }, { "5" }, { stats })!!
        stats["art.gc.bytes-freed"] = "2048"
        assertEquals(5L, value["gcCount"])
        assertEquals(mapOf("art.gc.gc-count" to "5", "art.gc.bytes-freed" to "1024"), value["runtimeStats"])
        assertNull(value["readError"])
    }
    @Test fun unsupportedCountIsNotFabricatedAsZero() {
        for (count in listOf(null, "unknown")) {
            val value = ProfileArtGcProgressProbe.capture(true, false, { 1L }, { count }, { emptyMap() })!!
            assertNull(value["gcCount"])
            assertEquals(false, value["gcCountSupported"])
        }
    }
    @Test fun readFailureIsExplicitInsteadOfReportedAsSuccessfulEmptyStats() {
        val value = ProfileArtGcProgressProbe.capture(true, true, { 1L }, { "3" }, { throw IllegalStateException("fail") })!!
        assertEquals("IllegalStateException", value["readError"])
        assertNull(value["gcCount"])
        assertEquals(false, value["gcCountSupported"])
    }
}
