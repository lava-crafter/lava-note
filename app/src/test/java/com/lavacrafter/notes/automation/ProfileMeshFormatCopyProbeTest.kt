// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.junit.Assert.*
import org.junit.Test

class ProfileMeshFormatCopyProbeTest {
    private data class Format(val key: Int)
    private val pool get() = List(5000) { Format(it) }

    private fun run(
        gc: () -> Long? = { 0L }, native: () -> Long = { 0L }, clock: () -> Long = { 100L },
        copy: (Int, List<Format>) -> Format = { i, _ -> Format(i % 5000) },
    ): Pair<ProfileMeshFormatCopyProbe.Held<Format>, () -> Int> {
        val formats = pool; var reads = 0; var calls = 0
        val held = ProfileMeshFormatCopyProbe.capture(formats, { i -> calls++; copy(i, formats) },
            { a, b -> a.key == b.key }, { reads++; ProfileMeshFormatCopyProbe.Point(clock() + reads, native(), gc()) })
        return held to { calls }
    }

    @Test fun fullCohortMeasuresReuseBeforeFreshAndReportsFacts() {
        val (held, calls) = run()
        val report = held.describe()
        assertEquals(8192, report["requestedCount"])
        assertEquals(8192, report["controlRetainedCount"])
        assertEquals(8192, held.phases[0].retainedCount)
        assertEquals(8192, calls())
        assertTrue(report["allFreshObjectsNew"] as Boolean)
        assertTrue(report["formatSemanticsEquivalent"] as Boolean)
        assertTrue(report["observationCompleted"] as Boolean)
        assertEquals(8192, report["freshRetainedCount"])
        assertEquals(false, report["nativeOwnerBytesKnown"])
        assertEquals(false, report["nativePhysicalReleaseKnown"])
        held.close()
    }

    @Test fun nativeRiseStopsAfterBatchAndKeepsPartial() {
        var bytes = 0L
        val (held, calls) = run(native = { bytes += 32L * 1024 * 1024; bytes })
        assertEquals("native-rise-limit", held.phases[0].stop)
        assertEquals(256, held.phases[0].retainedCount)
        assertEquals(0, calls())
        assertFalse(held.describe()["observationCompleted"] as Boolean)
    }

    @Test fun gcInControlPreventsFreshPhase() {
        var n = 0
        val (held, calls) = run(gc = { if (++n > 1) 1L else 0L })
        assertEquals("gc-changed", held.phases[0].stop)
        assertEquals(256, held.phases[0].retainedCount)
        assertEquals(0, calls())
    }

    @Test fun gcBetweenPhasesPreventsFreshAllocation() {
        var n = 0
        val (held, calls) = run(gc = { if (++n <= 33) 0L else 1L })
        assertEquals("gc-between-phases", held.phases[1].stop)
        assertEquals(0, held.phases[1].retainedCount)
        assertEquals(0, calls())
    }

    @Test fun invalidInitialObservationsStopBeforeAllocation() {
        listOf<() -> Pair<ProfileMeshFormatCopyProbe.Held<Format>, () -> Int>>(
            { run(gc = { null }) }, { run(gc = { -1 }) }, { run(native = { -1 }) }, { run(clock = { -100 }) },
        ).forEach { scenario ->
            val (held, calls) = scenario()
            assertEquals(0, held.phases[0].retainedCount)
            assertEquals(0, calls())
        }
    }

    @Test fun aliasedCopiesAreNotReportedAsFreshAndFactoryExceptionPropagates() {
        val (aliased, _) = run(copy = { i, formats -> formats[i % 5000] })
        val report = aliased.describe()
        assertFalse(report["allFreshObjectsNew"] as Boolean)
        assertEquals(5000, report["freshIdentityCount"])
        assertFalse(report["observationCompleted"] as Boolean)
        var called = 0
        try {
            ProfileMeshFormatCopyProbe.capture(pool, { throw IllegalStateException("original") }, { a, b -> a == b },
                { called++; ProfileMeshFormatCopyProbe.Point(100L + called, 0, 0) })
            fail("expected original callback exception")
        } catch (e: IllegalStateException) { assertEquals("original", e.message) }
    }

    @Test fun closeClearsReferencesAndIsIdempotent() {
        val (held, _) = run()
        held.close(); held.close()
        assertFalse(held.retainsPayload())
        try { held.describe(); fail("describe after close") } catch (_: IllegalStateException) { }
    }

    @Test fun fixedTwoSecondLimitStopsAtBatchBoundary() {
        var time = 0L
        val (held, calls) = run(clock = { time.also { time += 2_000_000_000L } })
        assertEquals("phase-time-limit", held.phases[0].stop)
        assertEquals(256, held.phases[0].retainedCount)
        assertEquals(0, calls())
    }

    @Test fun reuseObservationsPrecedeEveryFreshFactoryCall() {
        val formats = pool
        var reads = 0
        var freshCalls = 0
        val held = ProfileMeshFormatCopyProbe.capture(formats,
            freshCopy = { i -> assertTrue(reads >= 34); freshCalls++; Format(i % 5000) },
            equivalent = { a, b -> a.key == b.key }, read = {
                reads++
                if (reads <= 33) assertEquals(0, freshCalls)
                ProfileMeshFormatCopyProbe.Point(reads.toLong(), freshCalls * 1024L, 0)
            })
        try {
            assertEquals(33, held.phases[0].points.size)
            assertEquals(33, held.phases[1].points.size)
            assertEquals(0L, held.phases[0].points.last().nativeBytes)
            assertEquals(8192L * 1024, held.phases[1].points.last().nativeBytes)
            assertTrue(held.describe()["observationCompleted"] as Boolean)
        } finally { held.close() }
    }

    @Test fun stoppedProbeDoesNotRunSemanticJniChecks() {
        val held = ProfileMeshFormatCopyProbe.capture(pool,
            freshCopy = { error("must not allocate") }, equivalent = { _, _ -> error("must not enter JNI after stop") },
            read = { ProfileMeshFormatCopyProbe.Point(1, 0, null) })
        try {
            assertNull(held.describe()["formatSemanticsEquivalent"])
            assertFalse(held.describe()["observationCompleted"] as Boolean)
        } finally { held.close() }
    }
}
