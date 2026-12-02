// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

/** Builds a separate diagnostic event from memory data already captured at profile close. */
internal fun profileClosedMemoryDiagnosticEvent(
    mode: ProfileMemoryDiagnosticMode,
    kind: String,
    stage: String,
    cycle: Int,
    header: Map<String, Any?>,
    diagnosticMemory: Map<String, Any?>?,
): Map<String, Any?>? {
    if (mode == ProfileMemoryDiagnosticMode.NONE || kind != "checkpoint" || stage != "closed" ||
        cycle !in -2..29 || diagnosticMemory == null
    ) return null

    val runId = header["runId"] as? String
    val iteration = header["iteration"] as? Int
    val processId = header["processId"] as? Int
    val processStartTicks = header["processStartTicks"] as? String
    if (runId.isNullOrEmpty() || iteration == null || iteration <= 0 || processId == null ||
        processId <= 0 || processStartTicks.isNullOrEmpty()
    ) return null

    return mapOf(
        "runId" to runId,
        "iteration" to iteration,
        "processId" to processId,
        "processStartTicks" to processStartTicks,
        "step" to "profile-canvas-performance",
        "event" to "memory-closed-diagnostic",
        "cycle" to cycle,
        "stage" to stage,
        "diagnosticMode" to mode.wireName,
        "scope" to "incremental-late-diagnostic-not-acceptance",
        "lifecycleDiagnosticMemory" to diagnosticMemory,
    )
}
