// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

/** Measurement-only arms. Never changes production rendering, workload or acceptance limits. */
internal enum class ProfileMemoryCalibrationMode(val wireName: String) {
    NONE("none"), STANDARD("standard"), CHECKPOINTS_ONLY("checkpoints-only");

    val enabled: Boolean get() = this != NONE
    val periodicSamples: Boolean get() = this != CHECKPOINTS_ONLY

    companion object {
        fun resolve(requested: String?, diagnostics: ProfileMemoryDiagnosticMode): ProfileMemoryCalibrationMode {
            val mode = entries.singleOrNull { it.wireName == (requested ?: "none") }
                ?: throw IllegalArgumentException("Unknown memory calibration mode: $requested")
            require(!mode.enabled || diagnostics == ProfileMemoryDiagnosticMode.MEMORY_ONLY) {
                "Calibration requires explicit memory-only diagnostics"
            }
            return mode
        }
    }
}
