// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Test

class ProfilePersistenceOutcomeProbeTest {
    @Test fun realJobCompletionPublishesOutcomeBeforePendingDecrement() {
        val probe = ProfilePersistenceOutcomeProbe()
        var pending = 3
        val success = kotlinx.coroutines.Job()
        val failed = kotlinx.coroutines.Job()
        val cancelled = kotlinx.coroutines.Job()
        listOf(success, failed, cancelled).forEach { job ->
            probe.observe(job) { pending-- }
        }
        success.complete()
        failed.completeExceptionally(IllegalStateException("disk"))
        cancelled.cancel(CancellationException("shutdown"))
        assertEquals(0, pending)
        assertEquals(mapOf("persistenceFailureEvents" to 1L, "persistenceCancellationEvents" to 1L), probe.snapshot())
        var immediate = false
        probe.observe(failed) {
            assertEquals(2L, probe.snapshot()["persistenceFailureEvents"])
            immediate = true
        }
        assertEquals(true, immediate)
    }
    @Test fun successDoesNotMaskEarlierSwallowedFailure() {
        val probe = ProfilePersistenceOutcomeProbe()
        probe.failed()
        repeat(32) { probe.completed(null) }
        assertEquals(mapOf("persistenceFailureEvents" to 1L, "persistenceCancellationEvents" to 0L), probe.snapshot())
    }
    @Test fun exceptionalAndCancelledCompletionRemainDistinctFromSuccess() {
        val probe = ProfilePersistenceOutcomeProbe()
        probe.completed(IllegalStateException("write"))
        probe.completed(CancellationException("cancelled"))
        probe.completed(null)
        assertEquals(mapOf("persistenceFailureEvents" to 1L, "persistenceCancellationEvents" to 1L), probe.snapshot())
    }
    @Test fun returnedSnapshotCannotAlterLaterEvidence() {
        val probe = ProfilePersistenceOutcomeProbe()
        val old = probe.snapshot()
        probe.failed()
        assertEquals(0L, old["persistenceFailureEvents"])
        assertEquals(1L, probe.snapshot()["persistenceFailureEvents"])
    }
}
