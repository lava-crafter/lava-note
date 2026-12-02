// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProfileInkGraphicsRetirementSerializationTest {
    @Test fun thirtyTwoCyclesSerializeAsPrimitiveEvidenceAndIncrementalEventStaysBounded() {
        val keepAlive = mutableListOf<Any>()
        val probe = ProfileInkGraphicsRetirementProbe(closed = { false })
        for (cycle in -2..29) {
            val resources = List(6) { Any() }.also(keepAlive::addAll)
            probe.observe(cycle, resources)
        }
        val snapshot = probe.snapshot(29)
        val complete = JSONObject(JSONObject(snapshot).toString())
        assertEquals(32, complete.getJSONArray("byCycle").length())
        assertEquals(186, complete.getInt("earlierReachableOpenCount"))
        val incremental = snapshot.filterKeys { it != "captures" && it != "byCycle" }
        val text = JSONObject(mapOf("event" to "memory-graphics-retirement-diagnostic", "retirement" to incremental)).toString()
        assertTrue(text.toByteArray(Charsets.UTF_8).size < 2048)
        val parsed = JSONObject(text).getJSONObject("retirement")
        assertEquals(8, parsed.getJSONArray("firstEarlierOpenCycles").length())
        assertFalse(parsed.getBoolean("overflow"))
        assertFalse(text.contains("java.lang.Object@"))
        assertEquals(192, keepAlive.size)
    }
}
