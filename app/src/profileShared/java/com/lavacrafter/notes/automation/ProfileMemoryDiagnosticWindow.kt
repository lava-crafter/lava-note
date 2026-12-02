// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

/** Bounds diagnostic work without treating a short native sample as a completed production run. */
internal data class ProfileMemoryDiagnosticWindow(
    val wireName: String,
    val firstCycle: Int,
    val endExclusive: Int,
    val warmupCycles: Int,
) {
    /** Only the 2+60 settle run outlasts the device's maximum 10 minute screen timeout. */
    val keepsScreenOn: Boolean get() = wireName == EXTENDED_60

    companion object {
        const val EXTENDED_60 = "extended-60"

        fun resolve(
            requested: String?,
            mode: ProfileMemoryDiagnosticMode,
            appDebuggable: Boolean,
        ): ProfileMemoryDiagnosticWindow = when (requested) {
            null, "none" -> ProfileMemoryDiagnosticWindow("none", -2, 30, 2)
            "single-cycle" -> {
                require(mode == ProfileMemoryDiagnosticMode.MEMORY_ONLY) {
                    "Single-cycle window requires memory-only diagnostics"
                }
                require(appDebuggable) { "Single-cycle window requires a debuggable app" }
                ProfileMemoryDiagnosticWindow("single-cycle", 0, 1, 0)
            }
            // Longer than the formal 30 so a closed settle trend can show saturation;
            // never a production run, so the formal analyzer rejects it by wire name.
            EXTENDED_60 -> {
                require(mode == ProfileMemoryDiagnosticMode.MEMORY_ONLY) {
                    "Extended window requires memory-only diagnostics"
                }
                ProfileMemoryDiagnosticWindow(EXTENDED_60, -2, 60, 2)
            }
            else -> throw IllegalArgumentException("Unknown memory diagnostic window: $requested")
        }
    }
}
