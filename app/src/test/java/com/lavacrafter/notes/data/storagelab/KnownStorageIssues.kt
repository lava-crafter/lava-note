package com.lavacrafter.notes.data.storagelab

import org.junit.Assert.assertEquals
import org.junit.Assert.fail

/**
 * Registry of problems from issue #141 that still exist in the code.
 *
 * The storage tests state the invariant that must hold once an issue is fixed. While an issue is
 * listed in [OPEN] the assertion is inverted: the test passes only if the defect is still
 * observable. When a fix lands the inverted assertion fails with "now fixed", and the fix PR
 * removes the ID from [OPEN]. That keeps `main` green, makes every fix flip a specific test, and
 * keeps stale entries from lingering.
 */
internal object KnownStorageIssues {
    /** Plan IDs (A1, P1, ...) whose defect is still present. Fix PRs delete entries. */
    val OPEN: Set<String> = linkedSetOf(
        "A1", // torn log tail is not truncated; later appends are unreadable
        "A2", // aborted transaction sequence is reused and its records come back
        "A6", // operation records are appended without fsync, commit marker is fsynced
        "A3", // one bad shard makes the whole note fail to open
        "P1", // page list changes rewrite every page's shards
    )

    fun isOpen(id: String): Boolean = id in OPEN

    /**
     * Asserts [holds] is the desired invariant for [issue]. While the issue is open it must be
     * violated, otherwise the test says the fix has arrived and the ID must leave [OPEN].
     */
    fun expectInvariant(issue: String, holds: Boolean, detail: () -> String) {
        if (isOpen(issue)) {
            if (holds) fail("$issue is listed as open but the invariant now holds — remove it from KnownStorageIssues.OPEN. ${detail()}")
        } else if (!holds) {
            fail("$issue regressed: ${detail()}")
        }
    }

    /**
     * Same, for a set of divergences found by a crash/model run, each tagged with its issue. Pair it
     * with [expectAllReproduced] so an open issue the run stops hitting is noticed too.
     */
    fun expectOnly(observed: Map<String, List<String>>, context: String) {
        val unexpected = observed.filterKeys { it !in OPEN }
        if (unexpected.isNotEmpty()) {
            fail(
                "$context: divergences not covered by an open issue:\n" +
                    unexpected.entries.joinToString("\n") { (issue, samples) ->
                        "  $issue (${samples.size}x): ${samples.take(3).joinToString(" | ")}"
                    },
            )
        }
    }

    /** Fails if an issue listed as open for a run was never reproduced by it. */
    fun expectAllReproduced(issues: Set<String>, observed: Set<String>, context: String) {
        val missing = issues - observed
        assertEquals("$context: open issues never reproduced (fixed? remove from OPEN)", emptySet<String>(), missing)
    }
}
