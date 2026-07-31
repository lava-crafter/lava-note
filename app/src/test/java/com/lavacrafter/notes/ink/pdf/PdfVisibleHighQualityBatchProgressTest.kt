package com.lavacrafter.notes.ink.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression coverage for bounded settled HIGH batches. */
class PdfVisibleHighQualityBatchProgressTest {
    @Test
    fun cachedFirstBatchLeavesAcceptedQuotaForTheNextTile() {
        val firstPass = PdfTileSubmissionBudget(maxAccepted = 6, maxAttempts = 6, stopOnRejected = false)
        repeat(6) { firstPass.record(PdfSnapshotRequestStatus.ENQUEUED) }
        assertEquals(6, firstPass.snapshot().enqueued)

        // This is the next scheduling pass, after the coordinator has completed the first batch.
        // CACHE_HIT is stable cache state and must not consume the six accepted submissions.
        val secondPass = PdfTileSubmissionBudget(maxAccepted = 6, maxAttempts = 14, stopOnRejected = false)
        repeat(6) { secondPass.record(PdfSnapshotRequestStatus.CACHE_HIT) }
        secondPass.record(PdfSnapshotRequestStatus.ENQUEUED)

        assertEquals(6, secondPass.snapshot().cacheHits)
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
            val budget = PdfTileSubmissionBudget(maxAccepted = 6, maxAttempts = 77, stopOnRejected = false)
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
