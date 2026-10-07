package com.lavacrafter.notes.automation

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileEditRestorationTest {
    @Test fun waitsForEachTransactionAndStopsBeforeOldHistory() = runBlocking {
        var count = 550
        var calls = 0
        val commits = listOf(607, 756, 900, 1_000, 1_100)
        val result = restoreProfileErasedStrokes(true, 1_000, 6, { count }, { calls++ }, {
            count = commits[calls - 1]
            count > it
        })
        assertTrue(result.complete)
        assertEquals(4, result.undoSteps)
        assertEquals(4, calls)
        assertEquals(1_000, result.strokeCount)
    }

    @Test fun failedAdmissionNeverUndoesOlderHistory() = runBlocking {
        var calls = 0
        val result = restoreProfileErasedStrokes(false, 1_000, 6, { 1_000 }, { calls++ }, { true })
        assertFalse(result.complete)
        assertEquals(0, calls)
    }

    @Test fun acceptedWithoutDeletionIsNotRestorationEvidence() = runBlocking {
        val result = restoreProfileErasedStrokes(true, 1_000, 6, { 1_000 }, { error("unexpected undo") }, { true })
        assertFalse(result.complete)
        assertEquals(0, result.undoSteps)
    }

    @Test fun noProgressStopsRatherThanUndoingUnboundedHistory() = runBlocking {
        var calls = 0
        val result = restoreProfileErasedStrokes(true, 1_000, 6, { 550 }, { calls++ }, { false })
        assertFalse(result.complete)
        assertEquals(1, calls)
    }

    @Test fun partialRestorationAtLimitFails() = runBlocking {
        var count = 550
        val result = restoreProfileErasedStrokes(true, 1_000, 2, { count }, { count += 50 }, { count > it })
        assertFalse(result.complete)
        assertEquals(2, result.undoSteps)
        assertEquals(650, result.strokeCount)
    }

    @Test fun overshootingOriginalCountFails() = runBlocking {
        var count = 550
        val result = restoreProfileErasedStrokes(true, 1_000, 6, { count }, { count = 1_100 }, { count > it })
        assertFalse(result.complete)
        assertEquals(1, result.undoSteps)
    }
}
