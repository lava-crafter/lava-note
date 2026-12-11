// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

/**
 * The scenarios one canvas profile run is limited to, so that a few of them can be repeated often in the time
 * the whole workload takes once. A limited run is never a complete profile: the host marks its report partial.
 * Fixtures are prepared in full either way, so the selected scenarios start from the same state as in a full run.
 */
internal object ProfileCanvasScenarioFilter {
    /** Every scenario name in workload order, with the scenario-result events it reports. */
    val RESULT_COUNTS: Map<String, Int> = linkedMapOf(
        "canvas-strokes" to 3,
        "history-handoff" to 1,
        "canvas-pdf" to 3,
        "canvas-mixed" to 1,
        // The joint measurement workloads report into the measurement journal, not as scenario results.
        "joint" to 0,
        "canvas-reading-idle" to 1,
        "canvas-hidden-idle" to 1,
        "canvas-background-idle" to 1,
        "canvas-panes" to 3,
    )

    /**
     * Reads a comma-separated list of scenario names. Null or blank, or every name, selects the whole workload and
     * gives null. The result is in workload order. History handoff continues the 50 000-stroke session, so it needs
     * canvas-strokes.
     */
    fun parse(value: String?): List<String>? {
        if (value.isNullOrBlank()) return null
        val requested = value.split(',').map(String::trim).filter(String::isNotEmpty).toSet()
        val unknown = requested - RESULT_COUNTS.keys
        require(unknown.isEmpty()) { "Unknown canvas profile scenarios: ${unknown.sorted().joinToString()}" }
        require(requested.isNotEmpty()) { "No canvas profile scenario selected" }
        require("history-handoff" !in requested || "canvas-strokes" in requested) {
            "history-handoff continues the canvas-strokes session and needs canvas-strokes"
        }
        if (requested == RESULT_COUNTS.keys) return null
        return RESULT_COUNTS.keys.filter { it in requested }
    }

    fun selects(filter: List<String>?, scenario: String): Boolean {
        require(scenario in RESULT_COUNTS) { "Unknown canvas profile scenario: $scenario" }
        return filter == null || scenario in filter
    }

    fun expectedResultCount(filter: List<String>?): Int =
        RESULT_COUNTS.filterKeys { selects(filter, it) }.values.sum()
}
