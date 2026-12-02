// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

class ProfileSdkNativePointerProbeTest {
    @Test fun lateCleanupIsAttributedToOriginalSample() {
        val p = ProfileSdkNativePointerProbe(); p.enter(1, "a")
        val t = p.onAlloc(11)!!; p.labelSample(t, "mesh"); p.enter(2, "b"); p.onCleanup(11)
        val s = p.snapshot()
        assertEquals(1L, s["matchedSampleCleanupCount"]); assertEquals(0, s["liveSampleCount"])
        val cycles = s["byCycle"] as Map<*, *>
        assertEquals(1L, (cycles["1"] as Map<*, *>)["matchedSampleCleanups"])
        assertEquals(1L, (cycles["2"] as Map<*, *>)["cleanupCallbacks"])
        assertEquals(0L, (cycles["2"] as Map<*, *>)["matchedSampleCleanups"])
    }

    @Test fun recycledAddressTicketCannotRelabelReplacement() {
        val p = ProfileSdkNativePointerProbe(sampleStride = 1)
        val old = p.onAlloc(7)!!; p.onCleanup(7); val fresh = p.onAlloc(7)!!
        p.labelSample(old, "stale"); p.labelSample(fresh, "new")
        val types = p.snapshot()["types"] as Map<*, *>
        assertFalse("stale" in types)
        assertEquals(1, (types["new"] as Map<*, *>)["liveSamples"])
    }

    @Test fun strideAndCapacityBoundSampling() {
        val p = ProfileSdkNativePointerProbe(capacity = 2)
        repeat(130) { p.onAlloc(it.toLong() + 1) }
        val s = p.snapshot(); assertEquals(130L, s["allocCallbacks"]); assertEquals(2, s["liveSampleCount"])
        assertEquals(1L, s["droppedSamples"])
    }

    @Test fun zeroAndDuplicateAddressDoNotOverwrite() {
        val p = ProfileSdkNativePointerProbe(sampleStride = 1)
        p.onAlloc(0); p.onAlloc(4); p.onAlloc(4)
        val s = p.snapshot(); assertEquals(1L, s["invalidZeroPointers"]); assertEquals(1L, s["duplicateSampledPointers"])
        assertEquals(1, s["liveSampleCount"])
    }

    @Test fun windowsAndTypesAreBounded() {
        val p = ProfileSdkNativePointerProbe(sampleStride = 1)
        repeat(70) { i -> p.enter(i, "stage"); p.labelSample(p.onAlloc((i + 1).toLong()), "type-$i") }
        val s = p.snapshot(); assertEquals(64, (s["byCycle"] as Map<*, *>).size); assertEquals(true, s["windowOverflow"])
        assertEquals(64, (s["types"] as Map<*, *>).size)
        assertEquals(false, s["pairingEvidenceComplete"])
    }

    @Test fun countsConcurrentCallbacks() {
        val p = ProfileSdkNativePointerProbe(capacity = 0)
        val start = CountDownLatch(1)
        val workers = (0 until 8).map { worker -> thread { start.await(); repeat(1000) { p.onAlloc((worker * 1000L + it + 1)); p.onCleanup(-1) } } }
        start.countDown(); workers.forEach { it.join() }
        val s = p.snapshot(); assertEquals(8000L, s["allocCallbacks"]); assertEquals(8000L, s["cleanupCallbacks"])
        assertEquals(8000L, s["unmatchedCleanupCallbacks"])
    }

    @Test fun snapshotUsesStringKeysAndIsDetached() {
        val p = ProfileSdkNativePointerProbe(); p.onAlloc(1)
        val first = p.snapshot()
        fun checkKeys(value: Any?) {
            if (value is Map<*, *>) value.forEach { (key, nested) -> assertTrue(key is String); checkKeys(nested) }
        }
        checkKeys(first)
        p.onCleanup(1)
        assertEquals(1, first["liveSampleCount"])
        assertEquals(0, p.snapshot()["liveSampleCount"])
        p.onAlloc(2)
        assertFalse(first.containsKey("liveSamples"))
    }

    @Test fun unrelatedCleanupIsUnmatched() {
        val p = ProfileSdkNativePointerProbe(); p.onCleanup(987)
        assertEquals(1L, p.snapshot()["unmatchedCleanupCallbacks"])
        assertEquals(0L, p.snapshot()["matchedSampleCleanupCount"])
    }

    @Test fun thirtyTwoCyclesAndTenStagesDoNotOverflowCycleBound() {
        val p = ProfileSdkNativePointerProbe(sampleStride = 1)
        for (cycle in -2 until 30) repeat(10) { stage ->
            p.enter(cycle, "stage-$stage")
            p.onAlloc(1)
            p.onCleanup(1)
        }
        val s = p.snapshot()
        assertEquals(32, (s["byCycle"] as Map<*, *>).size)
        assertEquals(false, s["windowOverflow"])
        assertEquals(true, s["pairingEvidenceComplete"])
    }

    @Test fun unsampledPointerReuseIsMarkedAndLabelsAreSingleAssignment() {
        val p = ProfileSdkNativePointerProbe(sampleStride = 2)
        val ticket = p.onAlloc(1)!!
        p.labelSample(ticket, "first")
        p.labelSample(ticket, "second")
        assertNull(p.onAlloc(1))
        val s = p.snapshot()
        assertEquals(1L, s["duplicateSampledPointers"])
        assertFalse("second" in (s["types"] as Map<*, *>))
        assertEquals(false, s["pairingEvidenceComplete"])
    }
}
