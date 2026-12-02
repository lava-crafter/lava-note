// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileCapacityBackgroundPhaseTest {
    private fun layer(name: String, high: Double = 100.0, low: Double = 0.0, missing: Double = 0.0, valid: Boolean = true) = mapOf(
        "layer" to name, "applicability" to "applicable", "contentValid" to valid, "requiredArea" to 100.0,
        "missingArea" to missing, "lowArea" to low, "nearHighArea" to 0.0, "invalidContentArea" to 0.0, "highArea" to high)

    private fun frame(vararg panes: List<Map<String, Any?>>) = mapOf("panes" to panes.map { mapOf("layers" to it) })

    @Test
    fun fullHighNeedsEveryPaneAndBothLayersFullyHigh() {
        val good = listOf(layer("pdf"), layer("ink"))
        assertTrue(ProfileCapacityBackgroundPhase.fullHigh(frame(good, good, good), 3))
        assertFalse(ProfileCapacityBackgroundPhase.fullHigh(frame(good, good), 3))
        assertFalse(ProfileCapacityBackgroundPhase.fullHigh(frame(good, good, listOf(layer("pdf", high = 90.0, low = 10.0), layer("ink"))), 3))
        assertFalse(ProfileCapacityBackgroundPhase.fullHigh(frame(good, good, listOf(layer("pdf"), layer("ink", valid = false))), 3))
        assertFalse(ProfileCapacityBackgroundPhase.fullHigh(frame(good, good, listOf(layer("pdf"), layer("pdf"))), 3))
        assertFalse(ProfileCapacityBackgroundPhase.fullHigh(null, 3))
        // Float noise inside the analyzer's 1e-6 tolerance is still full HIGH.
        assertTrue(ProfileCapacityBackgroundPhase.fullHigh(frame(listOf(layer("pdf", high = 99.99995, missing = 0.00004), layer("ink"))), 1))
        val notApplicable = mapOf("layer" to "ink", "applicability" to "not-applicable", "contentValid" to true)
        assertTrue(ProfileCapacityBackgroundPhase.fullHigh(frame(listOf(layer("pdf"), notApplicable)), 1))
    }

    @Test
    fun callbacksAreMatchedByLevelAndTime() {
        val phase = ProfileCapacityBackgroundPhase()
        phase.onTrimMemory(20, 100L)
        phase.onTrimMemory(20, 500L)
        phase.onTrimMemory(40, 900L)
        val hidden = { level: Int -> ProfileCapacityBackgroundPhase.accepts("UI_HIDDEN", level) }
        val background = { level: Int -> ProfileCapacityBackgroundPhase.accepts("BACKGROUND", level) }
        assertEquals(20 to 500L, phase.firstCallbackAfter(200L, hidden))
        assertEquals(40 to 900L, phase.firstCallbackAfter(200L, background))
        assertNull(phase.firstCallbackAfter(1_000L, background))
        assertEquals(3L, phase.callbackSnapshot()["count"])
    }

    @Test
    fun frameSummaryReportsEachLayersShares() {
        val summary = ProfileCapacityBackgroundPhase.frameSummary(mapOf("frameToken" to 7L, "committedAtNanos" to 9L,
            "accepted" to false, "currentIdentityOwners" to emptyList<String>(),
            "rejections" to mapOf("o" to "identity-not-current"),
            "identityDiffs" to mapOf("o" to mapOf("viewportGeneration" to listOf(1L, 2L))),
            "panes" to listOf(mapOf("identity" to mapOf("paneId" to "root", "ownerId" to "o", "viewportGeneration" to 1L),
                "layers" to listOf(layer("pdf", high = 60.0, low = 30.0, missing = 10.0),
                    layer("ink") + mapOf("contentValid" to false, "unknownReason" to "visible-content-not-materialized"))))))
        assertEquals(7L, summary["frameToken"])
        assertEquals(false, summary["accepted"])
        val pane = (summary["panes"] as List<*>).single() as Map<*, *>
        assertEquals(listOf("root", "o"), listOf(pane["paneId"], pane["ownerId"]))
        assertEquals(1L, (pane["identity"] as Map<*, *>)["viewportGeneration"])
        assertEquals(mapOf("o" to "identity-not-current"), summary["rejections"])
        assertEquals(mapOf("o" to mapOf("viewportGeneration" to listOf(1L, 2L))), summary["identityDiffs"])
        val (pdf, ink) = (pane["layers"] as List<*>).map { it as Map<*, *> }
        assertEquals(listOf(0.6, 0.3, 0.1), listOf(pdf["high"], pdf["low"], pdf["missing"]))
        assertEquals("visible-content-not-materialized", ink["unknownReason"])
    }

    @Test
    fun gateBuildsNeverReleaseEverythingAtUiHidden() {
        // Only a frozen §95 diagnostic APK flips this; the committed tree must stay a gate build.
        assertEquals(false, ProfileCapacityBackgroundPhase.UI_HIDDEN_RELEASE_ALL_DIAGNOSTIC)
    }

    @Test
    fun lastReadStartsInsideTheGateWindow() {
        val last = ProfileCapacityBackgroundPhase.READ_OFFSETS_MS.last()
        assertTrue(last in 4_000L until 5_000L)
        assertEquals(ProfileCapacityBackgroundPhase.READ_OFFSETS_MS.sorted(), ProfileCapacityBackgroundPhase.READ_OFFSETS_MS)
    }
}
