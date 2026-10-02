package com.lavacrafter.notes.ink.history

import org.junit.Assert.*
import org.junit.Test

class HistoryEditCostProbeTest {
    @Test fun boundedSamplesKeepIdentityAndOverflowInsteadOfSilentlyDroppingFailures() {
        val probe = HistoryEditCostProbe(2)
        repeat(3) { index ->
            probe.prepared(123)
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
