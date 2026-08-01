/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

package com.lavacrafter.notes.ink.pdf

import kotlin.math.ceil

internal data class PdfDrawTimingSummary(
    val sampleCount: Int,
    val p50Ms: Float,
    val p95Ms: Float,
    val maxMs: Float,
    val over16MsCount: Int,
    val over32MsCount: Int,
)

/**
 * Fixed-size DEBUG-only timing window. It allocates only when a complete window is emitted, so
 * normal draw recording is one array write and a few scalar updates.
 */
internal class PdfDrawPerformanceTracker(
    windowSize: Int = DEFAULT_WINDOW_SIZE,
) {
    private val samples = FloatArray(windowSize.coerceAtLeast(1))
    private var sampleCount: Int = 0
    private var over16MsCount: Int = 0
    private var over32MsCount: Int = 0

    fun record(durationMs: Float): PdfDrawTimingSummary? {
        if (!durationMs.isFinite()) return null
        val normalizedDurationMs = durationMs.coerceAtLeast(0f)
        samples[sampleCount] = normalizedDurationMs
        sampleCount += 1
        if (normalizedDurationMs > 16f) over16MsCount += 1
        if (normalizedDurationMs > 32f) over32MsCount += 1
        if (sampleCount < samples.size) return null

        val sorted = samples.copyOf().also { it.sort() }
        val summary = PdfDrawTimingSummary(
            sampleCount = sampleCount,
            p50Ms = sorted[percentileIndex(sorted.size, 0.50f)],
            p95Ms = sorted[percentileIndex(sorted.size, 0.95f)],
            maxMs = sorted.last(),
            over16MsCount = over16MsCount,
            over32MsCount = over32MsCount,
        )
        clear()
        return summary
    }

    fun clear() {
        sampleCount = 0
        over16MsCount = 0
        over32MsCount = 0
    }

    private fun percentileIndex(size: Int, percentile: Float): Int {
        return (ceil(size * percentile).toInt() - 1).coerceIn(0, size - 1)
    }

    companion object {
        const val DEFAULT_WINDOW_SIZE: Int = 30
    }
}

internal object PdfTileScheduleDiagnostics {
    fun signature(
        requestClass: PdfRenderRequestClass,
        quality: PdfRenderQuality,
        pageCount: Int,
        stats: PdfTileScheduleStats,
    ): String = listOf(
        requestClass.name,
        quality.name,
        pageCount,
        stats.attempted,
        stats.enqueued,
        stats.cacheHits,
        stats.inFlight,
        stats.cooldown,
        stats.rejected,
        stats.rejectedReasons.toSortedMap().entries.joinToString(",") { (reason, count) -> "$reason=$count" },
    ).joinToString("|")
}
