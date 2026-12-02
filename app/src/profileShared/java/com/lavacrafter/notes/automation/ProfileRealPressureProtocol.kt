// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

/** Fixed, separately registered experiment; never an alias for the synthetic trim ladder. */
internal object ProfileRealPressureProtocol {
    const val CONTRACT = "phase6-real-pressure-phase-v1"
    const val MAX_HOST_WAIT_MS = 80_000L

    fun validateControl(control: Map<String, Any?>, runId: String, iteration: Int,
        pid: Int, startTicks: String): String {
        require(control["contract"] == CONTRACT && control["runId"] == runId &&
            control["iteration"] == iteration && control["processId"] == pid && control["processStartTicks"] == startTicks) {
            "unbound real pressure control"
        }
        return (control["state"] as? String).also { require(it in setOf("started", "stopped")) }!!
    }
}
