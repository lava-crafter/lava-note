package com.lavacrafter.notes.ink.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfTileSubmissionBudgetTest {
    @Test
    fun acceptedLimitStopsScheduling() {
        val budget = PdfTileSubmissionBudget(maxAccepted = 2, maxAttempts = 8, stopOnRejected = false)

        budget.record(PdfSnapshotRequestStatus.ENQUEUED)
        budget.record(PdfSnapshotRequestStatus.ENQUEUED)

        assertFalse(budget.canAttempt())
        assertEquals(PdfTileScheduleStats(attempted = 2, enqueued = 2), budget.snapshot())
    }

    @Test
    fun attemptLimitStopsRepeatedCooldownOrInflightStatuses() {
        val budget = PdfTileSubmissionBudget(maxAccepted = 4, maxAttempts = 3, stopOnRejected = false)

        budget.record(PdfSnapshotRequestStatus.COOLDOWN)
        budget.record(PdfSnapshotRequestStatus.IN_FLIGHT)
        budget.record(PdfSnapshotRequestStatus.COOLDOWN)

        assertFalse(budget.canAttempt())
        assertEquals(3, budget.snapshot().attempted)
        assertEquals(2, budget.snapshot().cooldown)
        assertEquals(1, budget.snapshot().inFlight)
    }

    @Test
    fun speculativeRejectedStatusStopsImmediately() {
        val budget = PdfTileSubmissionBudget(maxAccepted = 4, maxAttempts = 8, stopOnRejected = true)

        budget.record(PdfSnapshotRequestStatus.REJECTED)

        assertFalse(budget.canAttempt())
        assertEquals(1, budget.snapshot().attempted)
        assertEquals(1, budget.snapshot().rejected)
    }

    @Test
    fun cacheHitsDoNotConsumeAcceptedLimitButConsumeAttempts() {
        val budget = PdfTileSubmissionBudget(maxAccepted = 1, maxAttempts = 3, stopOnRejected = false)

        budget.record(PdfSnapshotRequestStatus.CACHE_HIT)
        assertTrue(budget.canAttempt())
        budget.record(PdfSnapshotRequestStatus.ENQUEUED)

        assertFalse(budget.canAttempt())
        assertEquals(2, budget.snapshot().attempted)
        assertEquals(1, budget.snapshot().cacheHits)
        assertEquals(1, budget.snapshot().enqueued)
    }

    @Test
    fun rejectedReasonIsRetainedForDiagnostics() {
        val budget = PdfTileSubmissionBudget(maxAccepted = 2, maxAttempts = 2, stopOnRejected = false)

        budget.record(
            PdfSnapshotRequestResult(
                status = PdfSnapshotRequestStatus.REJECTED,
                rejectionReason = PdfSnapshotRejectionReason.QUEUE_PRUNED,
            ),
        )

        assertEquals(1, budget.snapshot().rejectedReasons[PdfSnapshotRejectionReason.QUEUE_PRUNED])
    }
}
