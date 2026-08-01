/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

package com.lavacrafter.notes.ink.pdf

/** Aggregate result for one page-background scheduling pass. */
internal data class PdfTileScheduleStats(
    val attempted: Int = 0,
    val enqueued: Int = 0,
    val cacheHits: Int = 0,
    val inFlight: Int = 0,
    val cooldown: Int = 0,
    val rejected: Int = 0,
    val rejectedReasons: Map<PdfSnapshotRejectionReason, Int> = emptyMap(),
) {
    operator fun plus(other: PdfTileScheduleStats): PdfTileScheduleStats = PdfTileScheduleStats(
        attempted = attempted + other.attempted,
        enqueued = enqueued + other.enqueued,
        cacheHits = cacheHits + other.cacheHits,
        inFlight = inFlight + other.inFlight,
        cooldown = cooldown + other.cooldown,
        rejected = rejected + other.rejected,
        rejectedReasons = (rejectedReasons.keys + other.rejectedReasons.keys).associateWith { reason ->
            (rejectedReasons[reason] ?: 0) + (other.rejectedReasons[reason] ?: 0)
        }.filterValues { it > 0 },
    )
}

/**
 * Bounds both accepted work and scheduling attempts. The attempt cap matters when an already-full
 * queue repeatedly returns IN_FLIGHT, COOLDOWN, or REJECTED without consuming the accepted limit.
 */
internal class PdfTileSubmissionBudget(
    maxAccepted: Int,
    maxAttempts: Int,
    private val stopOnRejected: Boolean,
) {
    private val acceptedLimit = maxAccepted.coerceAtLeast(0)
    private val attemptLimit = maxAttempts.coerceAtLeast(0)

    private var stats = PdfTileScheduleStats()

    fun canAttempt(): Boolean {
        return stats.enqueued < acceptedLimit &&
            stats.attempted < attemptLimit &&
            (!stopOnRejected || stats.rejected == 0)
    }

    fun record(status: PdfSnapshotRequestStatus) {
        record(PdfSnapshotRequestResult(status = status))
    }

    fun record(result: PdfSnapshotRequestResult) {
        val status = result.status
        check(canAttempt()) { "Cannot record a request after the submission budget is exhausted" }
        stats = when (status) {
            PdfSnapshotRequestStatus.CACHE_HIT -> stats.copy(
                attempted = stats.attempted + 1,
                cacheHits = stats.cacheHits + 1,
            )
            PdfSnapshotRequestStatus.ENQUEUED -> stats.copy(
                attempted = stats.attempted + 1,
                enqueued = stats.enqueued + 1,
            )
            PdfSnapshotRequestStatus.IN_FLIGHT -> stats.copy(
                attempted = stats.attempted + 1,
                inFlight = stats.inFlight + 1,
            )
            PdfSnapshotRequestStatus.COOLDOWN -> stats.copy(
                attempted = stats.attempted + 1,
                cooldown = stats.cooldown + 1,
            )
            PdfSnapshotRequestStatus.REJECTED -> stats.copy(
                attempted = stats.attempted + 1,
                rejected = stats.rejected + 1,
                rejectedReasons = result.rejectionReason?.let { reason ->
                    stats.rejectedReasons + (reason to ((stats.rejectedReasons[reason] ?: 0) + 1))
                } ?: stats.rejectedReasons,
            )
        }
    }

    fun snapshot(): PdfTileScheduleStats = stats
}
