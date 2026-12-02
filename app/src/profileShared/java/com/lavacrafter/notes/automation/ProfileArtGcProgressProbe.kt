// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

/** Reads counters only, after raw memory reads. No GC/finalization or waiting. */
internal object ProfileArtGcProgressProbe {
    fun capture(enabled: Boolean, includeFullStats: Boolean, clock: () -> Long,
        gcCount: () -> String?, runtimeStats: () -> Map<String, String>): Map<String, Any?>? {
        if (!enabled) return null
        val at = clock()
        return try {
            val count = gcCount()?.toLongOrNull()
            val stats = if (includeFullStats) runtimeStats().filterKeys { it.startsWith("art.gc.") } else emptyMap()
            mapOf("scope" to "opt-in-natural-art-gc-progress;not-finalizer-or-native-release-evidence",
                "observedAtNanos" to at, "gcCount" to count,
                "gcCountSupported" to (count != null), "runtimeStatsRequested" to includeFullStats,
                "runtimeStats" to stats.toMap(), "readError" to null)
        } catch (error: Exception) {
            mapOf("scope" to "opt-in-natural-art-gc-progress;not-finalizer-or-native-release-evidence",
                "observedAtNanos" to at, "gcCount" to null, "gcCountSupported" to false,
                "runtimeStatsRequested" to includeFullStats, "runtimeStats" to emptyMap<String, String>(),
                "readError" to error.javaClass.simpleName)
        }
    }
}
