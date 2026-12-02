// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

internal object ProfileNativeConstructionDiagnostic {
    const val CONTRACT = "page-rebuild-cancellation-v2"

    fun resolve(installed: String?, requested: Boolean, applicationId: String, debuggable: Boolean,
        kind: String?, panes: Int, density: Int, acceptance: String?, references: Boolean,
        mode: String?, calibration: String?, window: String?, interfering: Boolean): Boolean {
        if (installed == null && !requested) return false
        require(installed == CONTRACT && applicationId.endsWith(".profile") && debuggable)
        require(kind == "memory" || kind == "memory-fixture-import")
        require(requested == (kind == "memory")) { "Explicit counter flag required only in measurement process" }
        require(panes == 3 && density == 5000 && acceptance == "phase41c-lifecycle")
        require(references && mode == "memory-only")
        require(calibration in listOf(null, "none") && window in listOf(null, "none") && !interfering)
        return requested
    }
}
