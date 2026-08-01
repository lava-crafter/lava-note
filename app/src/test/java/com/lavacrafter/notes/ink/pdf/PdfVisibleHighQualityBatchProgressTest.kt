package com.lavacrafter.notes.ink.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression coverage for bounded settled HIGH batches. */
class PdfVisibleHighQualityBatchProgressTest {
    @Test
    fun cachedFirstBatchLeavesAcceptedQuotaForTheNextTile() {
        val firstPass = PdfTileSubmissionBudget(maxAccepted = 4, maxAttempts = 4, stopOnRejected = true)
        repeat(4) { firstPass.record(PdfSnapshotRequestStatus.ENQUEUED) }
        assertEquals(4, firstPass.snapshot().enqueued)

        // This is the next scheduling pass, after the coordinator has completed the first batch.
        // CACHE_HIT is stable cache state and must not consume the four accepted submissions.
        val secondPass = PdfTileSubmissionBudget(maxAccepted = 4, maxAttempts = 12, stopOnRejected = true)
        repeat(4) { secondPass.record(PdfSnapshotRequestStatus.CACHE_HIT) }
        secondPass.record(PdfSnapshotRequestStatus.ENQUEUED)

        assertEquals(4, secondPass.snapshot().cacheHits)
        assertEquals(1, secondPass.snapshot().enqueued)
        assertTrue(secondPass.canAttempt())
    }

    @Test
    fun transientEnqueuedResultCannotRepresentACompletedTile() {
        val result = PdfSnapshotRequestResult(PdfSnapshotRequestStatus.ENQUEUED)

        assertFalse(result.status == PdfSnapshotRequestStatus.CACHE_HIT)
        assertEquals(PdfSnapshotRequestStatus.ENQUEUED, result.status)
    }

    @Test
    fun seventySevenVisibleTilesEventuallyAdvancePastEverySixTileBatch() {
        val completed = BooleanArray(77)
        var next = 0
        var passes = 0
        while (completed.any { !it } && passes++ < 20) {
            val budget = PdfTileSubmissionBudget(maxAccepted = 4, maxAttempts = 77, stopOnRejected = true)
            completed.forEachIndexed { index, isComplete ->
                if (!budget.canAttempt()) return@forEachIndexed
                budget.record(
                    if (isComplete) PdfSnapshotRequestStatus.CACHE_HIT
                    else PdfSnapshotRequestStatus.ENQUEUED,
                )
                if (!isComplete && budget.snapshot().enqueued > 0) {
                    completed[index] = true
                }
            }
            next += budget.snapshot().enqueued
        }

        assertEquals(77, next)
        assertTrue(completed.all { it })
    }
}
