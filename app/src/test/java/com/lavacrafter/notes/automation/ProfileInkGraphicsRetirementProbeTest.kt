// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import org.junit.Assert.*
import org.junit.Test

class ProfileInkGraphicsRetirementProbeTest {
    private class Resource(var closed: Boolean = false)
    private fun rows(value: Map<String, Any?>) = value["byCycle"] as List<Map<String, Any?>>

    @Test fun observesClosureWithoutInvokingCloseOrRetainingResources() {
        val refs = mutableListOf<WeakReference<Any>>()
        val probe = ProfileInkGraphicsRetirementProbe(weak = { WeakReference(it).also(refs::add) }, closed = { (it as Resource).closed })
        val resource = Resource()
        probe.observe(-2, listOf(resource, resource))
        assertEquals(1, refs.size)
        assertEquals(1, rows(probe.snapshot(-2)).single()["reachableOpenCount"])
        resource.closed = true
        assertEquals(1, rows(probe.snapshot(-1)).single()["closeObservedCount"])
        refs.single().clear()
        assertEquals(1, rows(probe.snapshot(0)).single()["closeObservedCount"])
    }

    @Test fun garbageCollectionIsUnknownNotClosureEvidence() {
        val ref = WeakReference<Any>(Resource())
        val probe = ProfileInkGraphicsRetirementProbe(weak = { ref }, closed = { error("must not read cleared resource") })
        probe.observe(0, listOf(Resource()))
        ref.clear()
        val row = rows(probe.snapshot(1)).single()
        assertEquals(0, row["closeObservedCount"])
        assertEquals(1, row["clearedWithoutCloseObservationCount"])
    }

    @Test fun boundedCapacityAndReaderFailureRemainExplicit() {
        val probe = ProfileInkGraphicsRetirementProbe(capacity = 1, closed = { throw IllegalStateException("unsupported") })
        val first = Resource()
        val second = Resource()
        probe.observe(0, listOf(first, second))
        val result = probe.snapshot(0)
        assertEquals(true, result["overflow"])
        assertEquals(1, result["readErrorCount"])
        assertEquals(0, rows(result).single()["closeObservedCount"])
    }

    @Test fun incompatibleSdkOrMissingViewCaptureCannotClaimSupported() {
        val probe = ProfileInkGraphicsRetirementProbe()
        probe.capture(0, listOf(Any()), expectedViews = 1, traversalComplete = true)
        val capture = (probe.snapshot(0)["captures"] as List<Map<String, Any?>>).single()
        assertEquals(false, capture["supported"])
        assertEquals(0, capture["observedRendererCount"])
        probe.capture(1, emptyList(), expectedViews = 1, traversalComplete = false)
        assertEquals(false, (probe.snapshot(1)["captures"] as List<Map<String, Any?>>).last()["supported"])
    }

    @Test fun closedCycleZeroRetainsItsOriginInsteadOfBeingRelabelled() {
        val resource = Resource()
        val probe = ProfileInkGraphicsRetirementProbe(closed = { (it as Resource).closed })
        probe.observe(0, listOf(resource))
        probe.observe(1, listOf(resource))
        assertEquals(0, rows(probe.snapshot(1)).single()["allocatedCycle"])
        assertEquals(1, rows(probe.snapshot(1)).single()["reachableOpenCount"])
    }

    @Test fun captureOnlyWeaklyStoresExistingPairAndDoesNotReadClosedEarly() {
        var reads = 0
        val resources = listOf(Resource(), Resource())
        val probe = ProfileInkGraphicsRetirementProbe(closed = { reads++; (it as Resource).closed },
            rendererReader = { resources })
        probe.capture(0, listOf(Any()), expectedViews = 1, traversalComplete = true)
        assertEquals(0, reads)
        val before = probe.snapshot(0)
        assertEquals(2, reads)
        assertEquals(true, (before["capture"] as Map<*, *>)["supported"])
        resources.forEach { it.closed = true }
        assertEquals(2, probe.snapshot(0)["totalCloseObservedCount"])
    }

    @Test fun busySdkLockDoesNotInvokeGetterOrWaitForItsOwner() {
        val lock = ReentrantLock()
        val acquired = CountDownLatch(1)
        val release = CountDownLatch(1)
        val owner = Thread {
            lock.lock()
            try { acquired.countDown(); release.await(5, TimeUnit.SECONDS) } finally { lock.unlock() }
        }
        owner.start()
        try {
            assertTrue(acquired.await(2, TimeUnit.SECONDS))
            var reads = 0
            try {
                ProfileInkGraphicsRetirementProbe.readWithNoWait(lock) { reads++; true }
                fail("Busy SDK state must remain unknown")
            } catch (_: IllegalStateException) { }
            assertEquals(0, reads)
        } finally { release.countDown(); owner.join(2000) }
        assertFalse(owner.isAlive)
    }

    @Test fun reentrantGetterReadReleasesOnlyItsOwnLockHold() {
        val lock = ReentrantLock()
        lock.lock()
        try {
            assertTrue(ProfileInkGraphicsRetirementProbe.readWithNoWait(lock) {
                assertEquals(2, lock.holdCount)
                true
            })
            assertEquals(1, lock.holdCount)
        } finally { lock.unlock() }
        try {
            ProfileInkGraphicsRetirementProbe.readWithNoWait(lock) { throw IllegalArgumentException("getter") }
        } catch (_: IllegalArgumentException) { }
        assertFalse(lock.isLocked)
    }
}
