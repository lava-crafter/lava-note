// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

/** Gate for a separately registered causal diagnostic; never a normal Profile acceptance mode. */
internal object ProfileSdkFormatDiagnostic {
    fun resolve(
        actual: String?, requested: String?, applicationId: String, debuggable: Boolean,
        kind: String?, referencesRequested: Boolean, mode: String?, panes: Int, density: Int,
        acceptance: String?, calibration: String?, window: String?, interfering: Boolean,
    ): String? {
        if (actual == null) {
            require(requested == null) { "Requested SDK variant is not installed" }
            return null
        }
        require(actual in setOf("control-v1", "reuse-v1") && requested == actual) { "SDK diagnostic variant differs" }
        require(applicationId.endsWith(".profile") && debuggable) { "SDK variant requires isolated debuggable Profile" }
        require(kind in setOf("memory-fixture-import", "memory")) { "SDK memory variant rejects other workloads" }
        require(referencesRequested && mode == "memory-only") { "SDK memory variant is diagnostic-only" }
        require(panes == 3 && density == 5000 && acceptance == "phase41c-lifecycle") { "SDK causal diagnostic requires original3pane5k" }
        require(calibration in setOf(null, "none") && window in setOf(null, "none") && !interfering) {
            "SDK causal diagnostic cannot change collection/window or combine interventions"
        }
        return actual
    }
}
