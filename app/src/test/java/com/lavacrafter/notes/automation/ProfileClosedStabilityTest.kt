// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ProfileClosedStabilityTest {
    private val ms = 1_000_000L
    private val mib = 1_048_576L

    private fun sample(now: Long, native: Long = 100 * mib, pss: Long = 200 * 1024,
        graphics: Long = 100 * 1024, closed: Boolean = true, duration: Long = ms) =
        ProfileClosedStability.Sample(now, now + duration, native, pss, graphics, closed)

    private fun run(
        close: Long = ms, start: Long = 200 * ms,
        values: (Int, Long) -> ProfileClosedStability.Sample = { _, now -> sample(now) },
        delay: (Long) -> Long = { it },
    ): Pair<Map<String, Any?>, List<ProfileClosedStability.Sample>> = runBlocking {
        val samples = mutableListOf<ProfileClosedStability.Sample>()
        var now = start
        val capture = ProfileClosedStability().capture(0, close, { now }, { now = maxOf(now, delay(it)) }, { seq ->
            values(seq, now).also { now = it.endedAtNanos; samples += it }
        })
        capture to samples
    }

    @Test fun waitUntilNeverReturnsBeforeTargetWhenDelaysWakeEarly() = runBlocking {
        var now = 0L
        val requested = mutableListOf<Long>()
        val target = 250 * ms
        // Each delay wakes 0.2 ms early, as observed on device (sample 0.167 ms before its slot).
        ProfileClosedStability.waitUntil(target, { now }) { delayMs -> requested += delayMs; now += delayMs * ms - 200_000L }
        assertTrue(now >= target)
        assertEquals(listOf(250L, 1L), requested)
        ProfileClosedStability.waitUntil(target, { now }) { error("already past target") }
    }

    @Test fun immediateDefaultAndUnknownOrInterferingPolicyRejected() {
        assertNull(ProfileClosedStability.resolve(null, false))
        assertNull(ProfileClosedStability.resolve("immediate", false))
        assertNotNull(ProfileClosedStability.resolve("stable-v1", true))
        for ((policy, allowed) in listOf("stable-v1" to false, "v0" to true, "" to true)) {
            assertThrows(IllegalArgumentException::class.java) { ProfileClosedStability.resolve(policy, allowed) }
        }
    }

    @Test fun firstFullSecondSelectsLastActualReadingNotMinimum() {
        val (capture, samples) = run(values = { seq, now -> sample(now, native = 100 * mib + seq * mib) })
        assertEquals(true, capture["stable"])
        assertEquals(5, samples.size)
        assertEquals(0, capture["windowFirstSequence"])
        assertEquals(4, capture["selectedSequence"])
        assertEquals(104 * mib, samples.last().nativeBytes)
    }

    @Test fun rangeNotJustAdjacentDifferenceAndAllThreeMetricsMustStabilize() {
        for (metric in 0..2) {
            val (capture, samples) = run(values = { seq, now ->
                sample(now, native = 100 * mib + if (metric == 0) seq * 2 * mib else 0,
                    pss = 200 * 1024L + if (metric == 1) seq * 2048L else 0,
                    graphics = 100 * 1024L + if (metric == 2) seq * 2048L else 0)
            })
            assertEquals(false, capture["stable"])
            assertEquals("not-stable-within-5s", capture["failureReason"])
            assertNull(capture["selectedSequence"])
            assertTrue(samples.last().endedAtNanos <= (capture["deadlineAtNanos"] as Long))
            assertTrue(samples.size <= 21)
        }
    }

    @Test fun initialFallRemainsInEvidenceThenFirstStableWindowStopsWithoutExtraRead() {
        val (capture, samples) = run(values = { seq, now -> sample(now, native = if (seq < 4) 200 * mib else 100 * mib) })
        assertEquals(true, capture["stable"])
        assertEquals(9, samples.size)
        assertEquals(4, capture["windowFirstSequence"])
        assertEquals(8, capture["selectedSequence"])
        assertEquals(200 * mib, samples.first().nativeBytes)
    }

    @Test fun elapsedCloseTimeCountsTowardFiveSecondLimit() {
        val (capture, samples) = run(start = 4_500 * ms)
        assertEquals(false, capture["stable"])
        assertTrue(samples.size < 5)
        assertEquals(ms + ProfileClosedStability.MAX_WAIT_NANOS, capture["deadlineAtNanos"])
        val (expired, none) = run(start = 6_000 * ms)
        assertEquals(false, expired["stable"])
        assertTrue(none.isEmpty())
    }

    @Test fun lateReadOverrunResourceChangeAndInvalidMetricsFailImmediately() {
        val late = run(delay = { it + 126 * ms })
        assertEquals("sample-cadence", late.first["failureReason"])
        val slow = run(values = { _, now -> sample(now, duration = 251 * ms) })
        assertEquals("sample-duration", slow.first["failureReason"])
        val reopened = run(values = { _, now -> sample(now, closed = false) })
        assertEquals("closed-resources-changed", reopened.first["failureReason"])
        val invalid = run(values = { _, now -> sample(now, graphics = -1) })
        assertEquals("invalid-memory-reading", invalid.first["failureReason"])
        val overflow = run(values = { _, now -> sample(now).copy(measurementOverflow = true) })
        assertEquals("measurement-overflow", overflow.first["failureReason"])
        assertEquals(false, overflow.first["stable"])
        // An unclosed resource is the stronger fact and keeps its own reason.
        val both = run(values = { _, now -> sample(now, closed = false).copy(measurementOverflow = true) })
        assertEquals("closed-resources-changed", both.first["failureReason"])
        listOf(late, slow, reopened, invalid, overflow, both).forEach { assertEquals(1, it.second.size) }
    }

    @Test fun errorsPropagateWithoutRetryAndDuplicateCycleIsRefused() = runBlocking {
        var now = 200 * ms
        var reads = 0
        try {
            ProfileClosedStability().capture(0, ms, { now }, { now = maxOf(now, it) }, {
                reads++; error("read failure")
            })
            fail("read failure ignored")
        } catch (_: IllegalStateException) { }
        assertEquals(1, reads)
        val policy = ProfileClosedStability()
        policy.capture(-2, ms, { now }, { now = maxOf(now, it) }, { sample(now).also { now = it.endedAtNanos } })
        assertEquals(1, (policy.snapshot()["captures"] as List<*>).size)
        try {
            policy.capture(-2, ms, { now }, { }, { sample(now) })
            fail("duplicate allowed")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun serializationCostCountsTowardDeadline() = runBlocking {
        var now = 4_999 * ms
        var reads = 0
        val capture = ProfileClosedStability().capture(0, ms, { now }, { now = maxOf(now, it) }, {
            reads++
            sample(now).also { now = it.endedAtNanos + 2 * ms }
        })
        assertEquals(1, reads)
        assertEquals(false, capture["stable"])
        assertEquals("not-stable-within-5s", capture["failureReason"])
    }
}
