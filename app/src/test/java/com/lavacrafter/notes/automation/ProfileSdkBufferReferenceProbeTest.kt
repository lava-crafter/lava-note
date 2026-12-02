// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import java.lang.ref.WeakReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class ProfileSdkBufferReferenceProbeTest {
    @Test fun countsControlledWeakPairStates() {
        val refs = mutableListOf<WeakReference<Any>>()
        val probe = ProfileSdkBufferReferenceProbe(makeWeak = { WeakReference(it).also(refs::add) })
        val retained = mutableListOf<Any>()
        probe.recordPairs(7, (0 until 16).map { index ->
            val key = Any(); val value = Any(); retained += key; retained += value
            java.util.AbstractMap.SimpleEntry(key, value)
        })
        refs[2].clear() // buffer dead, mesh alive
        refs[5].clear() // buffer alive, mesh dead
        refs[6].clear(); refs[7].clear()
        val byCycle = probe.snapshot()["byCycle"] as Map<*, *>
        val counts = byCycle["7"] as Map<*, *>
        assertEquals(1L, counts["bothAlive"])
        assertEquals(1L, counts["bufferDeadMeshAlive"])
        assertEquals(1L, counts["bufferAliveMeshDead"])
        assertEquals(1L, counts["bothDead"])
    }

    @Test fun takesEveryFourthEntryInBoundedPrefixAndTracksCapacity() {
        val probe = ProfileSdkBufferReferenceProbe(capacity = 2)
        val entries = (0 until 256).map { java.util.AbstractMap.SimpleEntry(Any(), Any()) }
        probe.recordPairs(1, entries)
        val result = probe.snapshot()
        assertEquals(2, result["capacity"])
        assertEquals(30L, result["droppedSamples"])
        assertEquals(listOf(1), result["sampleWindowCycles"])
    }

    @Test fun disabledAndNonTargetSnapshotsDoNotResolveSdk() {
        var calls = 0
        val sdk = { calls++; emptyMap<Any, Any>() }
        assertNull(ProfileSdkBufferReferenceProbe.capture(null, 0, "scale10", sdk))
        val probe = ProfileSdkBufferReferenceProbe()
        for (stage in listOf("open", "cold", "warm", "scale675", "edit", "trim", "closed")) {
            ProfileSdkBufferReferenceProbe.capture(probe, 0, stage, sdk)
        }
        assertEquals(0, calls)
    }

    @Test fun visibleReadsOncePerMonotonicCycleAndClosedNeverRevisitsMap() {
        val probe = ProfileSdkBufferReferenceProbe()
        var calls = 0
        val sdk = { calls++; mapOf(Any() to Any()) }
        for (cycle in -2..2) {
            repeat(2) { ProfileSdkBufferReferenceProbe.capture(probe, cycle, "scale10", sdk) }
            ProfileSdkBufferReferenceProbe.capture(probe, cycle, "closed", sdk)
        }
        ProfileSdkBufferReferenceProbe.capture(probe, 1, "scale10", sdk)
        assertEquals(5, calls)
        probe.clear()
        ProfileSdkBufferReferenceProbe.capture(probe, -2, "scale10", sdk)
        assertEquals(6, calls)
    }

    @Test fun readsAtMost128EntriesAndReadsEachKeyOnlyOnce() {
        var readEntries = 0
        val entries = Iterable {
            object : Iterator<Map.Entry<Any, Any>> {
                override fun hasNext() = true
                override fun next(): Map.Entry<Any, Any> {
                    readEntries++
                    return object : Map.Entry<Any, Any> {
                        var keyReads = 0
                        override val key: Any get() {
                            check(++keyReads == 1) { "weak key read again" }
                            return Any()
                        }
                        override val value = Any()
                    }
                }
            }
        }
        val probe = ProfileSdkBufferReferenceProbe()
        probe.recordPairs(0, entries)
        assertEquals(128, readEntries)
        val byCycle = probe.snapshot()["byCycle"] as Map<*, *>
        assertEquals(32, (byCycle["0"] as Map<*, *>)["sampledPairs"])
    }

    @Test fun getterFailurePropagatesInsteadOfFakingEmptyMap() {
        val probe = ProfileSdkBufferReferenceProbe()
        val failure = IllegalStateException("SDK getter missing")
        assertSame(failure, assertThrows(IllegalStateException::class.java) {
            ProfileSdkBufferReferenceProbe.capture(probe, 0, "scale10") { throw failure }
        })
        var calls = 0
        ProfileSdkBufferReferenceProbe.capture(probe, 0, "scale10") { calls++; emptyMap<Any, Any>() }
        assertEquals(1, calls)
    }

    @Test fun emptyMapIsAnExplicitSuccessfulSamplingWindowNotMissingEvidence() {
        val probe = ProfileSdkBufferReferenceProbe()
        val result = requireNotNull(ProfileSdkBufferReferenceProbe.capture(probe, -1, "scale10") { emptyMap<Any, Any>() })
        assertEquals(1L, result["sampledWindows"])
        assertEquals(-1, result["lastSampledCycle"])
        assertEquals(0, result["lastVisitedEntries"])
        assertEquals("scale10", result["samplingStage"])
        assertEquals(emptyMap<String, Any>(), result["byCycle"])
        probe.clear()
        assertEquals(0L, probe.snapshot()["sampledWindows"])
        assertEquals("none", probe.snapshot()["lastSampledCycle"])
    }
}
