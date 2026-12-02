// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

/**
 * Opt-in read of PSS components next to each periodic/checkpoint PSS reading. After the unchanged
 * `Debug.getPss()` it reads `/proc/self/status` resident/swap counters and the public
 * `Debug.MemoryInfo` summary, each with its own clock span, so a reading that sits far above the
 * RSS-tracking relation can be compared with the groups that moved with it. Reads only: no GC, no
 * trim, no draw, no release, no hidden API. A failed read is recorded as missing, never retried.
 * It adds work to the PSS read, so a run that enables it is diagnostic only.
 */
internal class ProfilePssComponentDiagnostic private constructor() {
    private var captures = 0L
    private var readErrors = 0L

    fun capture(
        clock: () -> Long,
        readStatus: () -> List<String>,
        readSummary: () -> Map<String, String?>,
    ): Map<String, Any?> {
        val statusStarted = clock()
        val status = try { parseStatus(readStatus()) } catch (_: Exception) { readErrors++; null }
        val statusEnded = clock()
        val summaryStarted = clock()
        val summary = try {
            val values = readSummary()
            SUMMARY_KEYS.associateWith { values[it]?.toLongOrNull() }
        } catch (_: Exception) { readErrors++; null }
        val summaryEnded = clock()
        captures++
        return mapOf(
            "statusStartedAtNanos" to statusStarted, "statusEndedAtNanos" to statusEnded, "statusKb" to status,
            "memoryInfoStartedAtNanos" to summaryStarted, "memoryInfoEndedAtNanos" to summaryEnded,
            "summaryKb" to summary,
        )
    }

    fun snapshot(): Map<String, Any?> = mapOf(
        "contract" to CONTRACT, "scope" to SCOPE, "captures" to captures, "readErrors" to readErrors,
        "statusFields" to STATUS_FIELDS, "summaryKeys" to SUMMARY_KEYS,
    )

    companion object {
        const val CONTRACT = "phase6-pss-components-v1"
        const val SCOPE = "opt-in-extra-reads-after-getPss;public-api-only;category-not-owner;not-acceptance"
        val STATUS_FIELDS = listOf("VmRSS", "RssAnon", "RssFile", "RssShmem", "VmSwap")
        val SUMMARY_KEYS = listOf("summary.java-heap", "summary.native-heap", "summary.code", "summary.stack",
            "summary.graphics", "summary.private-other", "summary.system", "summary.total-pss", "summary.total-swap")

        /** kB values of [STATUS_FIELDS] from `/proc/<pid>/status` lines; an absent or non-numeric field is null. */
        fun parseStatus(lines: List<String>): Map<String, Long?> {
            val raw = lines.mapNotNull { line ->
                val name = line.substringBefore(':', "")
                if (name.isEmpty() || name == line) null else name to line.substringAfter(':').trim().substringBefore(' ')
            }.toMap()
            return STATUS_FIELDS.associateWith { raw[it]?.toLongOrNull() }
        }

        fun resolve(
            requested: Boolean,
            mode: ProfileMemoryDiagnosticMode,
            calibrationEnabled: Boolean,
            window: String,
            interfering: Boolean,
        ): ProfilePssComponentDiagnostic? {
            if (!requested) return null
            require(mode == ProfileMemoryDiagnosticMode.NONE) { "PSS components require lifecycle diagnostics to stay off" }
            require(!calibrationEnabled) { "PSS components cannot be combined with memory calibration" }
            require(window == "none") { "PSS components require the original 2+30 window" }
            require(!interfering) { "PSS components cannot be combined with another diagnostic intervention" }
            return ProfilePssComponentDiagnostic()
        }
    }
}
