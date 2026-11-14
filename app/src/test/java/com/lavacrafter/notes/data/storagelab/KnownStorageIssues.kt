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
        // P1, one entry per entry point: the mirror rewrites every page's shards.
        "P1-insert",
        "P1-move",
        "P1-delete",
        "P1-copy",
        "P1-import", // PDF import
        "P1-image", // image import
        "P1-math", // whole-branch and multi-page math saves, math workspace deletes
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
