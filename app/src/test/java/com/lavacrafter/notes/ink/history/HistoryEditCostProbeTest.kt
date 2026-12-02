// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import org.junit.Assert.*
import org.junit.Test

class HistoryEditCostProbeTest {
    @Test fun preparesAccumulateOnlyUntilTheNextRenderAndClearDropsSetupCost() {
        val probe = HistoryEditCostProbe()
        probe.prepared(12, 4); probe.prepared(34, 5); probe.planned(8)
        probe.begin(5, 6, true); probe.end()
        assertEquals(46L, probe.latest()!!.prepareNanos)
        assertEquals(2, probe.latest()!!.prepareCallCount)
        assertEquals(8L, probe.latest()!!.candidatePlanNanos)
        assertEquals(1L, probe.latest()!!.prepareFirstSequence)
        assertEquals(2L, probe.latest()!!.prepareLastSequence)
        assertEquals(4L, probe.latest()!!.prepareFirstRevision)
        assertEquals(5L, probe.latest()!!.prepareLastRevision)
        assertEquals(1, probe.latest()!!.prepareRevisionChangeCount)
        probe.begin(5, 6, true); probe.end()
        assertEquals(0L, probe.latest()!!.prepareNanos)
        assertEquals(0, probe.latest()!!.prepareCallCount)
        assertEquals(0L, probe.latest()!!.candidatePlanNanos)
        probe.prepared(99, 6); probe.clear()
        probe.begin(7, 8, true); probe.end()
        assertEquals(0, probe.latest()!!.prepareCallCount)
    }

    @Test fun boundedSamplesKeepIdentityAndOverflowInsteadOfSilentlyDroppingFailures() {
        val probe = HistoryEditCostProbe(2)
        repeat(3) { index ->
            probe.prepared(123, index.toLong())
            probe.begin(index.toLong(), 7, index == 1)
            probe.candidateCount = 5000
            probe.drawnStrokeCount = 4999
            probe.matrixBuildCount = 1
            probe.end()
        }
        val samples = probe.snapshot()
        assertEquals(2, samples.size)
        assertEquals(1, probe.overflowCount)
        assertEquals(listOf(1L, 2L), samples.map { it.token })
        assertEquals(listOf(0L, 1L), samples.map { it.contentRevision })
        assertTrue(samples[1].hardware)
        assertEquals(123L, samples[0].prepareNanos)
        assertEquals(1, samples[0].prepareCallCount)
        assertEquals(5000, samples[0].candidateCount)
        assertEquals(4999, samples[0].drawnStrokeCount)
        assertTrue(samples.all { it.renderNanos >= 0 })
        probe.clear()
        probe.begin(9, 8, false); probe.end()
        assertEquals(0, probe.overflowCount)
        assertEquals(0L, probe.snapshot().single().prepareNanos)
        assertEquals(0, probe.snapshot().single().candidateCount)
    }
}
