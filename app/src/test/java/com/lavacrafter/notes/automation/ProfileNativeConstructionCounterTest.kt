// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.junit.Assert.*
import org.junit.Test

class ProfileNativeConstructionCounterTest {
    private fun reader() = ProfileNativeConstructionMemory(100, 2, 10)

    @Test fun emptySnapshotHasNoEventsOrObserverSamples() {
        var calls = 0
        val counter = ProfileNativeConstructionCounter({ calls++; reader() })
        assertEquals(0, calls)
        assertEquals(0L, counter.snapshot()["pageStarts"])
        assertFalse(counter.snapshot().containsKey("events"))
    }

    @Test fun repeatedPageLoadsCountStrokesAndBracketMemoryWithoutExclusiveClaim() {
        val values = ArrayDeque(listOf(reader(), reader().copy(nativeBytes = 150, gcCount = 3, atNanos = 20), reader(), reader()))
        val counter = ProfileNativeConstructionCounter({ values.removeFirst() })
        counter.enter(1, "load")
        repeat(2) { val ticket = counter.pageStarted(7, "main", 9); counter.pageFinished(ticket, 12, false) }
        assertEquals(24L, counter.snapshot()["rebuiltStrokes"])
        val events = counter.snapshot(true)["events"] as List<*>
        assertEquals(50L, (events[0] as Map<*, *>)["nativeBytesDelta"])
        assertEquals(false, (events[0] as Map<*, *>)["byteAttributionExclusive"])
    }

    @Test fun rendererKindsTrackMultiplePanes() {
        val c = ProfileNativeConstructionCounter(::reader)
        val a = c.rendererCreated("canvas"); val b = c.rendererCreated("canvas"); val d = c.rendererCreated("thumbnail")
        c.rendererClosed(a); c.rendererClosed(b); c.rendererClosed(d)
        assertEquals(emptyMap<String, Long>(), c.snapshot()["liveRenderers"])
        assertEquals(mapOf("canvas" to 2L, "thumbnail" to 1L), c.snapshot()["rendererCreates"])
    }

    @Test fun readerFailureLeavesEvidenceUnknown() {
        val c = ProfileNativeConstructionCounter({ throw IllegalStateException() })
        val t = c.pageStarted(1, "b", 2); c.pageFinished(t, 1, false)
        assertEquals(2L, c.snapshot()["readerErrors"])
        assertEquals(false, c.snapshot()["countsEvidenceSufficient"])
        assertNull(((c.snapshot(true)["events"] as List<*>)[0] as Map<*, *>)["nativeBytesDelta"])
    }

    @Test fun failedPageDoesNotInventZeroStrokes() {
        val c = ProfileNativeConstructionCounter(::reader); val t = c.pageStarted(1, "b", 2)
        c.pageFinished(t, -1, true)
        assertEquals(1L, c.snapshot()["failedPages"]); assertEquals(0L, c.snapshot()["rebuiltStrokes"])
        assertEquals(-1, ((c.snapshot(true)["events"] as List<*>)[0] as Map<*, *>)["rebuiltStrokes"])
        assertEquals(false, c.snapshot()["countsEvidenceSufficient"])
    }

    @Test fun eventOverflowIsExplicitAndSticky() {
        val c = ProfileNativeConstructionCounter(::reader, 1)
        repeat(2) { val t = c.pageStarted(1, "b", it.toLong()); c.pageFinished(t, 1, false) }
        assertEquals(1L, c.snapshot()["overflow"]); assertFalse(c.snapshot()["countsEvidenceSufficient"] as Boolean)
        assertEquals(1, (c.snapshot(true)["events"] as List<*>).size)
    }

    @Test fun duplicateCloseIsProtocolErrorNotThrown() {
        val c = ProfileNativeConstructionCounter(::reader); val t = c.rendererCreated("r")
        c.rendererClosed(t); c.rendererClosed(t)
        assertEquals(1L, c.snapshot()["protocolErrors"])
    }

    @Test fun overlappingPagesRemainIndependent() {
        val c = ProfileNativeConstructionCounter(::reader)
        val a = c.pageStarted(1, "x", 1); val b = c.pageStarted(1, "x", 2)
        assertEquals(2, c.snapshot()["activePageTickets"])
        c.pageFinished(b, 2, false); c.pageFinished(a, 3, false)
        assertEquals(5L, c.snapshot()["rebuiltStrokes"])
    }

    @Test fun unknownPageFinishIsRecorded() {
        val c = ProfileNativeConstructionCounter(::reader); c.pageFinished(999, 4, false)
        assertEquals(1L, c.snapshot()["protocolErrors"])
    }

    @Test fun garbageCollectionDeltaIsReportedWithoutExclusiveAttribution() {
        val values = ArrayDeque(listOf(reader(), reader().copy(gcCount = 5)))
        val c = ProfileNativeConstructionCounter({ values.removeFirst() })
        val t = c.pageStarted(1, "b", 1); c.pageFinished(t, 0, false)
        val e = (c.snapshot(true)["events"] as List<*>)[0] as Map<*, *>
        assertEquals(3L, e["gcCountDelta"]); assertEquals(false, e["byteAttributionExclusive"])
    }

    @Test fun rendererEventsKeepStageAndClockWithoutSamplingMemory() {
        var reads = 0
        val c = ProfileNativeConstructionCounter({ reads++; reader() }, clockNanos = { 123L })
        c.enter(4, "cold")
        val t = c.rendererCreated("worker-path")
        c.enter(4, "closed"); c.rendererClosed(t)
        val events = c.snapshot(true)["events"] as List<*>
        assertEquals("cold", (events[0] as Map<*, *>)["stage"])
        assertEquals("closed", (events[1] as Map<*, *>)["stage"])
        assertEquals(123L, (events[1] as Map<*, *>)["atNanos"])
        assertEquals(0, reads)
    }

    @Test fun regressingGcOrTimeIsNotSilentlyValid() {
        val values = ArrayDeque(listOf(reader(), reader().copy(gcCount = 1, atNanos = 9)))
        val c = ProfileNativeConstructionCounter({ values.removeFirst() })
        val t = c.pageStarted(1, "b", 1); c.pageFinished(t, 5000, false)
        assertEquals(false, c.snapshot()["countsEvidenceSufficient"])
        assertEquals(1L, c.snapshot()["protocolErrors"])
    }

    @Test fun cooperativeCancellationKeepsActualPartialWorkAndIsNotAReadFailure() {
        val c = ProfileNativeConstructionCounter(::reader)
        val t = c.pageStarted(1, "main", 1)
        c.pageFinished(t, 32, failed = false, cancelled = true)
        val value = c.snapshot(true)
        assertEquals(1L, value["cancelledPages"])
        assertEquals(32L, value["rebuiltStrokes"])
        assertEquals(0L, value["failedPages"])
        assertEquals(true, value["countsEvidenceSufficient"])
        assertEquals(true, ((value["events"] as List<*>)[0] as Map<*, *>)["cancelled"])
    }
}
