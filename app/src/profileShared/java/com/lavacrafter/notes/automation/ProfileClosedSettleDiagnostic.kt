// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

/**
 * Opt-in hold after the original closed checkpoint is already written. Reads memory
 * categories at fixed offsets from the close request and never requests GC, trim, a draw,
 * a cache purge or any release. Holding delays the next cycle, so a run that enables it is
 * diagnostic only. Offsets already past when the hold starts are skipped, not read late.
 */
internal class ProfileClosedSettleDiagnostic private constructor(
    private val cycles: Set<Int>,
    val contract: String,
) {
    private val captures = linkedMapOf<Int, Map<String, Any?>>()

    fun selected(cycle: Int): Boolean = cycle in cycles && cycle !in captures

    suspend fun hold(
        cycle: Int,
        closeRequestedAtNanos: Long,
        clock: () -> Long,
        delayUntil: suspend (Long) -> Unit,
        read: () -> Map<String, Long?>,
        dumpReady: (Long) -> Unit,
    ): Map<String, Any?> {
        require(selected(cycle)) { "Closed settle hold not selected or already captured for cycle $cycle" }
        val startedAt = clock()
        val skipped = mutableListOf<Long>()
        val rows = mutableListOf<List<Long?>>()
        var readErrors = 0
        var lateReads = 0
        var dumpReadyAt: Long? = null
        for (offset in OFFSETS_MS) {
            val target = closeRequestedAtNanos + offset * NANOS_PER_MS
            if (target < startedAt) { skipped += offset; continue }
            delayUntil(target)
            val readStarted = clock()
            val values = try { read() } catch (_: Exception) { readErrors++; null }
            val readEnded = clock()
            if (readStarted - target > LATE_TOLERANCE_MS * NANOS_PER_MS) lateReads++
            rows += listOf(offset, readStarted - closeRequestedAtNanos, readEnded - readStarted) +
                COLUMNS.map { values?.get(it) }
            if (offset == DUMP_READY_MS) {
                dumpReadyAt = clock()
                dumpReady(dumpReadyAt)
            }
        }
        delayUntil(closeRequestedAtNanos + HOLD_END_MS * NANOS_PER_MS)
        val capture = mapOf(
            "cycle" to cycle, "closeRequestedAtNanos" to closeRequestedAtNanos,
            "holdStartedAtNanos" to startedAt, "dumpReadyAtNanos" to dumpReadyAt,
            "holdEndedAtNanos" to clock(), "skippedOffsetsMs" to skipped.toList(),
            "rowColumns" to ROW_COLUMNS, "rows" to rows.toList(),
            "readErrors" to readErrors, "lateReads" to lateReads,
            "complete" to (readErrors == 0 && lateReads == 0 && dumpReadyAt != null &&
                rows.all { row -> row.drop(3).all { it != null } }),
        )
        captures[cycle] = capture
        return capture
    }

    fun snapshot(): Map<String, Any?> = mapOf(
        "contract" to contract, "scope" to SCOPE, "selectedCycles" to cycles.sorted(),
        "offsetsMs" to OFFSETS_MS, "dumpReadyMs" to DUMP_READY_MS, "holdEndMs" to HOLD_END_MS,
        "captures" to captures.values.toList(),
    )

    companion object {
        const val CONTRACT = "phase6-closed-settle-v1"
        const val EXTENDED_CONTRACT = "phase6-closed-settle-v2"
        const val DENSE_CONTRACT = "phase6-closed-settle-v3"
        const val SCOPE = "opt-in-closed-hold;reads-only;no-gc-trim-draw-or-release;delays-next-cycle;not-acceptance"
        const val DUMP_READY_MS = 12_000L
        const val HOLD_END_MS = 20_000L
        const val LATE_TOLERANCE_MS = 200L
        private const val NANOS_PER_MS = 1_000_000L
        // Past HWUI's default 10s minimum resource retention before the host dump at 12s.
        val OFFSETS_MS = listOf(250L, 500L, 750L, 1_000L, 1_500L, 2_000L, 3_000L, 4_000L, 6_000L,
            8_000L, 11_000L, 12_000L, 16_000L)
        val COLUMNS = listOf("summary.graphics", "summary.native-heap", "summary.java-heap",
            "summary.private-other", "summary.total-pss", "nativeHeapAllocatedBytes", "gcCount")
        val ROW_COLUMNS = listOf("targetOffsetMs", "readStartedOffsetNanos", "readDurationNanos") + COLUMNS
        val CYCLES: Set<Int> = (0..4).toSet() + (25..29)
        // Same hold at a fixed stride over 0..59, plus the last cycle, for a saturation trend.
        val EXTENDED_CYCLES: Set<Int> = (0 until 60 step 5).toSet() + 59
        // Phase 6 §70: v2's 5-7 late points could not separate saturation from slow growth.
        // Every cycle 30..59 gives the trend 30 points; the early stride stays for context.
        val DENSE_CYCLES: Set<Int> = (0 until 30 step 5).toSet() + (30 until 60)

        fun resolve(
            requested: Boolean,
            mode: ProfileMemoryDiagnosticMode,
            calibrationEnabled: Boolean,
            window: String,
            interfering: Boolean,
            dense: Boolean = false,
        ): ProfileClosedSettleDiagnostic? {
            require(requested || !dense) { "The dense schedule is a closed settle option" }
            if (!requested) return null
            require(mode == ProfileMemoryDiagnosticMode.MEMORY_ONLY) { "Closed settle hold requires memory-only diagnostics" }
            require(!calibrationEnabled) { "Closed settle hold cannot be combined with memory calibration" }
            require(!interfering) { "Closed settle hold cannot be combined with another diagnostic intervention" }
            require(!dense || window == ProfileMemoryDiagnosticWindow.EXTENDED_60) {
                "The dense closed settle schedule requires the extended 2+60 window"
            }
            return when (window) {
                "none" -> ProfileClosedSettleDiagnostic(CYCLES, CONTRACT)
                ProfileMemoryDiagnosticWindow.EXTENDED_60 -> if (dense) {
                    ProfileClosedSettleDiagnostic(DENSE_CYCLES, DENSE_CONTRACT)
                } else {
                    ProfileClosedSettleDiagnostic(EXTENDED_CYCLES, EXTENDED_CONTRACT)
                }
                else -> throw IllegalArgumentException("Closed settle hold requires the full 2+30 or extended 2+60 window")
            }
        }
    }
}
