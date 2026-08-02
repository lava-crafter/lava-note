package com.lavacrafter.notes.ink.pdf

import com.lavacrafter.notes.ink.HistoryPrefetchEnvironment
import com.lavacrafter.notes.ink.HistoryPrefetchThermalLevel

/** Resource-policy boundary for PDF speculative work; visible final demand is never suppressed. */
internal data class PdfPrefetchEnvironmentPlan(
    val allowedSpeculativeQualities: Set<PdfRenderQuality>,
) {
    val visibleHighCatchUpAllowed: Boolean = true

    fun allowsSpeculative(quality: PdfRenderQuality): Boolean = quality in allowedSpeculativeQualities
}

internal object PdfPrefetchEnvironmentPolicy {
    fun resolve(environment: HistoryPrefetchEnvironment): PdfPrefetchEnvironmentPlan {
        if (!environment.runtimeActive || environment.powerSaveMode ||
            environment.thermalLevel == HistoryPrefetchThermalLevel.Severe
        ) {
            return PdfPrefetchEnvironmentPlan(emptySet())
        }
        if (environment.thermalLevel == HistoryPrefetchThermalLevel.Moderate) {
            return PdfPrefetchEnvironmentPlan(setOf(PdfRenderQuality.LOW))
        }
        return PdfPrefetchEnvironmentPlan(PdfRenderQuality.entries.toSet())
    }
}
