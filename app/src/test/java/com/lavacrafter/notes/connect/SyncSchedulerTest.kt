// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.connect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SyncSchedulerTest {
    private val scheduler = SyncScheduler()

    private fun due() = scheduler.next()?.at

    private fun ready(id: String = "b", now: Long = 0) = scheduler.setReady(id, true, now)

    /** Ready and in sync at time 0. */
    private fun settled(id: String = "b") {
        ready(id)
        scheduler.started(id)
        scheduler.succeeded(id, hasUnsentChanges = false, now = 0)
    }

    @Test fun aDeviceSyncsWhenItBecomesReadyAndNotAgain() {
        scheduler.setReady("b", false, 0)
        assertNull(due())
        ready(now = 10)
        assertEquals(10L, due())
        scheduler.started("b")
        assertNull(due())
        ready(now = 20)
        assertNull("still ready is no news", due())
    }

    @Test fun changesWaitForAQuietMomentButNotForever() {
        settled()
        scheduler.changed(100)
        assertEquals(3_100L, due())
        scheduler.changed(2_000)
        assertEquals(5_000L, due())
        for (time in 3_000L..60_000L step 1_000) scheduler.changed(time)
        assertEquals("30 s after the first", 30_100L, due())
    }

    @Test fun aChangeGoesToEveryDeviceButTheOneThatHasIt() {
        settled("b")
        settled("c")
        scheduler.changed(0, except = "b")
        assertEquals("c", scheduler.next()?.deviceId)
        scheduler.started("c")
        assertNull(due())
    }

    @Test fun failuresWaitLongerEachTimeAndAChangeDoesNotShortenIt() {
        ready()
        val delays = List(6) { round ->
            scheduler.started("b")
            scheduler.failed("b", 0)
            scheduler.changed(0)
            due().also { if (round == 5) scheduler.setReady("b", false, 0) }
        }
        assertEquals(listOf(5_000L, 30_000L, 120_000L, 600_000L, 600_000L, 600_000L), delays)
        assertNull("not ready", due())
        ready(now = 7)
        assertEquals("ready again starts over", 7L, due())
        scheduler.started("b")
        scheduler.failed("b", 7)
        assertEquals(5_007L, due())
    }

    @Test fun successClearsTheFailures() {
        ready()
        repeat(3) { scheduler.failed("b", 0) }
        scheduler.started("b")
        scheduler.succeeded("b", hasUnsentChanges = false, now = 0)
        assertNull(due())
        scheduler.failed("b", 0)
        assertEquals(5_000L, due())
    }

    @Test fun unsentChangesFollowSoonButDoNotSpin() {
        ready()
        val delays = List(6) {
            scheduler.started("b")
            scheduler.succeeded("b", hasUnsentChanges = true, now = 0)
            due()
        }
        assertEquals(listOf(1_000L, 1_000L, 1_000L, 5_000L, 30_000L, 120_000L), delays)
    }

    @Test fun theEarliestDeviceComesFirstAndARemovedOneNever() {
        settled("b")
        settled("c")
        scheduler.failed("b", 0)
        scheduler.wantAll(1)
        assertEquals("c", scheduler.next()?.deviceId)
        scheduler.remove("c")
        assertEquals("b", scheduler.next()?.deviceId)
        scheduler.remove("b")
        scheduler.failed("b", 0)
        assertNull(due())
    }
}
