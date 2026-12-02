// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

/** Future, explicitly selected measurement policy; never releases resources or requests GC/draw. */
internal class ProfileClosedStability {
    data class Sample(
        val startedAtNanos: Long, val endedAtNanos: Long,
        val nativeBytes: Long, val pssKb: Long, val graphicsKb: Long,
        val resourcesClosed: Boolean,
        /** Bounded measurement evidence was dropped; reported apart from resources (Phase 7 §17.32). */
        val measurementOverflow: Boolean = false,
    )

    private val captures = linkedMapOf<Int, Map<String, Any?>>()

    suspend fun capture(
        cycle: Int, closeRequestedAtNanos: Long, clock: () -> Long,
        delayUntil: suspend (Long) -> Unit, read: suspend (Int) -> Sample,
    ): Map<String, Any?> {
        require(cycle in -2..29 && cycle !in captures)
        val started = clock()
        require(closeRequestedAtNanos > 0 && started >= closeRequestedAtNanos) { "Invalid close clock" }
        val deadline = closeRequestedAtNanos + MAX_WAIT_NANOS
        val samples = mutableListOf<Sample>()
        var reason: String? = null
        var firstWindowIndex: Int? = null
        while (reason == null) {
            val target = started + samples.size * INTERVAL_NANOS
            if (target > deadline || clock() > deadline) { reason = "not-stable-within-5s"; break }
            delayUntil(target)
            if (clock() > deadline) { reason = "not-stable-within-5s"; break }
            // Read errors propagate to the workload failure path; no replacement read or retry.
            val sample = read(samples.size)
            val returnedAt = clock()
            samples += sample
            reason = when {
                sample.startedAtNanos < target || sample.startedAtNanos - target > MAX_LATENESS_NANOS -> "sample-cadence"
                sample.endedAtNanos < sample.startedAtNanos || sample.endedAtNanos - sample.startedAtNanos > INTERVAL_NANOS -> "sample-duration"
                returnedAt < sample.endedAtNanos -> "sample-clock"
                sample.endedAtNanos > deadline || returnedAt > deadline -> "not-stable-within-5s"
                samples.size > 1 && sample.startedAtNanos <= samples[samples.lastIndex - 1].endedAtNanos -> "sample-order"
                !sample.resourcesClosed -> "closed-resources-changed"
                sample.measurementOverflow -> "measurement-overflow"
                sample.nativeBytes <= 0 || sample.pssKb <= 0 || sample.graphicsKb < 0 -> "invalid-memory-reading"
                else -> null
            }
            if (reason != null) break
            // A full second between completed reads, at least five consecutive observations.
            val index = samples.indexOfLast { sample.endedAtNanos - it.endedAtNanos >= WINDOW_NANOS }
            if (index >= 0 && samples.size - index >= 5) {
                val window = samples.subList(index, samples.size)
                if (window.maxOf { it.nativeBytes } - window.minOf { it.nativeBytes } <= RANGE_BYTES &&
                    window.maxOf { it.pssKb } - window.minOf { it.pssKb } <= RANGE_KB &&
                    window.maxOf { it.graphicsKb } - window.minOf { it.graphicsKb } <= RANGE_KB) {
                    firstWindowIndex = index
                    break
                }
            }
        }
        val ended = clock()
        if (reason == null && ended > deadline) reason = "not-stable-within-5s"
        val capture = mapOf(
            "cycle" to cycle, "closeRequestedAtNanos" to closeRequestedAtNanos,
            "startedAtNanos" to started, "deadlineAtNanos" to deadline,
            "endedAtNanos" to ended, "sampleCount" to samples.size,
            "stable" to (reason == null), "failureReason" to reason,
            "windowFirstSequence" to firstWindowIndex,
            "selectedSequence" to if (reason == null) samples.lastIndex else null,
        )
        captures[cycle] = capture
        return capture
    }

    fun snapshot(): Map<String, Any?> = mapOf("contract" to CONTRACT, "captures" to captures.values.toList())

    companion object {
        const val POLICY = "stable-v1"
        const val CONTRACT = "phase6-closed-stability-v1"
        const val REVISION = "phase41c-lifecycle-stable-closed-v1"
        const val PURGEABLE_ACCOUNTING = "included-no-deduction-v1"
        const val INTERVAL_NANOS = 250_000_000L
        const val WINDOW_NANOS = 1_000_000_000L
        const val MAX_WAIT_NANOS = 5_000_000_000L
        const val MAX_LATENESS_NANOS = 125_000_000L
        const val RANGE_BYTES = 4_194_304L
        const val RANGE_KB = 4_096L

        /**
         * Suspends until [clock] has reached [target]. A millisecond delay runs on the uptime
         * clock and can wake a fraction of a millisecond before the elapsed-realtime target,
         * which the cadence rule correctly rejects; re-check rather than trust one delay.
         */
        suspend fun waitUntil(target: Long, clock: () -> Long, delayMs: suspend (Long) -> Unit) {
            while (true) {
                val remaining = target - clock()
                if (remaining <= 0L) return
                delayMs(((remaining + 999_999L) / 1_000_000L).coerceAtLeast(1L))
            }
        }

        fun resolve(policy: String?, allowed: Boolean): ProfileClosedStability? {
            require(policy == null || policy in setOf("immediate", POLICY)) { "Unknown closed measurement policy" }
            if (policy == null || policy == "immediate") return null
            require(allowed) { "Stable closed policy requires full, non-diagnostic lifecycle measurement" }
            return ProfileClosedStability()
        }
    }
}
