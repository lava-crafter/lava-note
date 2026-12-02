// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileEditRestorationTest {
    @Test fun rejectedNavigationMustNotPreventRestoringAnAcceptedRealDeletion() = runBlocking {
        val erase = mapOf<String, Any?>("inputAccepted" to true, "targetRemoved" to true,
            "inputDispatchCount" to 6, "startedAtNanos" to 1L)
        val combined = profileEditThenNavigation(erase,
            mapOf("inputAccepted" to false, "inputDispatchCount" to 3, "finishedAtNanos" to 2L,
                "failureReason" to "viewport-did-not-move"), "erase-neighbours")
        val original = setOf(1, 2, 3)
        var current = setOf(1)
        val restored = restoreProfileErasedStrokeIds(profileAcceptedEraseDeletion(combined, 10L, 11L),
            original, 6, { current }, { current = original }, { current.size > it.size })
        assertTrue("The accepted deletion must be undone even when navigation failed", restored.complete)
        assertEquals(1, restored.undoSteps)
        assertEquals(false, combined["inputAccepted"]) // Never turn failed navigation into acceptance.
    }

    @Test fun deletionEffectOrNavigationAloneCannotAuthorizeUndo() {
        fun result(accepted: Boolean, removed: Boolean) = mapOf<String, Any?>(
            "inputAccepted" to true, "editInput" to mapOf("inputAccepted" to accepted, "targetRemoved" to removed))
        assertFalse(profileAcceptedEraseDeletion(result(false, true), 10L, 11L))
        assertFalse(profileAcceptedEraseDeletion(result(true, false), 10L, 11L))
        assertFalse(profileAcceptedEraseDeletion(result(true, true), 10L, 10L))
    }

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

    @Test fun unrelatedMaterializationCannotHideDeletionOnTheEditedPage() = runBlocking {
        val original = (1..1_000).toSet()
        var editedPage = (1..390).toSet()
        val unrelatedPages = (1_001..10_000).toSet()
        assertTrue(editedPage.size + unrelatedPages.size > original.size)
        var calls = 0
        val commits = listOf((1..650).toSet(), (1..900).toSet(), original)
        val result = restoreProfileErasedStrokeIds(true, original, 6, { editedPage }, { calls++ }, {
            editedPage = commits[calls - 1]
            editedPage.intersect(original).size > it.size
        })
        assertTrue(result.complete)
        assertEquals(3, calls)
        assertEquals(1_000, result.strokeCount)
    }

    @Test fun matchingCountWithDifferentIdsCannotStandInForUndo() = runBlocking {
        val original = setOf(1, 2, 3)
        var current = setOf(1, 2, 99)
        var calls = 0
        val result = restoreProfileErasedStrokeIds(true, original, 2, { current }, {
            calls++
            current = original
        }, { current.intersect(original).size > it.size })
        assertTrue(result.complete)
        assertEquals(1, calls)
    }

    @Test fun noAcceptedDeletionOrAlreadyPresentIdsNeverUndoOlderHistory() = runBlocking {
        val original = setOf(1, 2, 3)
        val rejected = restoreProfileErasedStrokeIds(false, original, 6, { setOf(1) },
            { error("unexpected undo") }, { true })
        val unchanged = restoreProfileErasedStrokeIds(true, original, 6, { original },
            { error("unexpected undo") }, { true })
        assertFalse(rejected.complete)
        assertFalse(unchanged.complete)
        assertEquals(0, rejected.undoSteps)
        assertEquals(0, unchanged.undoSteps)
    }

    @Test fun unrelatedIdsAreNotCommitProgressAndExtraPageIdsFailExactRestoration() = runBlocking {
        val original = setOf(1, 2, 3)
        var current = setOf(1)
        val noProgress = restoreProfileErasedStrokeIds(true, original, 6, { current }, {
            current = setOf(1, 98, 99)
        }, { current.intersect(original).size > it.size })
        assertFalse(noProgress.complete)
        assertEquals(1, noProgress.undoSteps)
        current = setOf(1)
        val overshoot = restoreProfileErasedStrokeIds(true, original, 6, { current }, {
            current = original + 99
        }, { current.intersect(original).size > it.size })
        assertFalse(overshoot.complete)
        assertEquals(1, overshoot.undoSteps)
    }

    @Test fun identityRestorationStillRespectsTheOriginalUndoBound() = runBlocking {
        var current = setOf(1)
        val result = restoreProfileErasedStrokeIds(true, setOf(1, 2, 3, 4), 2, { current }, {
            current = current + (current.size + 1)
        }, { current.size > it.size })
        assertFalse(result.complete)
        assertEquals(2, result.undoSteps)
        assertEquals(3, result.strokeCount)
    }
}
