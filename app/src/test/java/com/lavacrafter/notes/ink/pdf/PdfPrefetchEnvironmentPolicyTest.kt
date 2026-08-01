package com.lavacrafter.notes.ink.pdf

import com.lavacrafter.notes.ink.HistoryPrefetchEnvironment
import com.lavacrafter.notes.ink.HistoryPrefetchThermalLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfPrefetchEnvironmentPolicyTest {
    @Test
    fun normalEnvironmentAllowsAllSpeculativeQualities() {
        val plan = PdfPrefetchEnvironmentPolicy.resolve(HistoryPrefetchEnvironment())

        assertEquals(PdfRenderQuality.entries.toSet(), plan.allowedSpeculativeQualities)
        assertTrue(plan.visibleHighCatchUpAllowed)
    }

    @Test
    fun powerSaveKeepsVisibleCatchUpButStopsSpeculativeWork() {
        val plan = PdfPrefetchEnvironmentPolicy.resolve(HistoryPrefetchEnvironment(powerSaveMode = true))

        assertTrue(plan.allowedSpeculativeQualities.isEmpty())
        assertTrue(plan.visibleHighCatchUpAllowed)
    }

    @Test
    fun moderateThermalKeepsOnlyLowCostPrefetch() {
        val plan = PdfPrefetchEnvironmentPolicy.resolve(
            HistoryPrefetchEnvironment(thermalLevel = HistoryPrefetchThermalLevel.Moderate),
        )

        assertEquals(setOf(PdfRenderQuality.LOW), plan.allowedSpeculativeQualities)
        assertTrue(plan.visibleHighCatchUpAllowed)
    }

    @Test
    fun severeThermalStopsSpeculativeWork() {
        val plan = PdfPrefetchEnvironmentPolicy.resolve(
            HistoryPrefetchEnvironment(thermalLevel = HistoryPrefetchThermalLevel.Severe),
        )

        assertTrue(plan.allowedSpeculativeQualities.isEmpty())
        assertTrue(plan.visibleHighCatchUpAllowed)
    }
}
