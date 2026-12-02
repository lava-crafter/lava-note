// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.performance

import org.junit.Assert.assertEquals
import org.junit.Test

class PageDemandProbeTest {
    @Suppress("UNCHECKED_CAST")
    private fun passes(value: Map<String, Any?>) = value["pageDemands"] as List<Map<String, Any?>>

    @Test
    fun firstOutcomeWinsSoTheFinallyLabelNeverOverwritesIt() {
        val recorder = CanvasMeasurementRecorder(clock = { 0L })
        var now = 100L
        val probe = PageDemandProbe(recorder, mapOf("motion" to "FastFling"), clock = { now })
        now = 220L
        probe.stage("fling-delay-ended")
        now = 230L
        probe.finish("cancelled")
        probe.finish("failed")

        val pass = passes(recorder.snapshot()).single()
        assertEquals("cancelled", pass["outcome"])
        assertEquals("FastFling", pass["motion"])
        assertEquals(100L, pass["startedAtNanos"])
        assertEquals(230L, pass["finishedAtNanos"])
        assertEquals(listOf(mapOf("stage" to "fling-delay-ended", "atNanos" to 220L)), pass["stages"])
    }

    @Test
    fun stagesAndPageLoadsAreBoundedAndCountedAsDropped() {
        val recorder = CanvasMeasurementRecorder(clock = { 0L })
        val probe = PageDemandProbe(recorder, emptyMap(), clock = { 1L })
        repeat(40) { probe.stage("flushed") }
        repeat(20) { probe.pageLoaded(it.toLong(), 0L, "storage", 512L) }
        probe.finish("applied")

        val pass = passes(recorder.snapshot()).single()
        assertEquals(32, (pass["stages"] as List<*>).size)
        assertEquals(16, (pass["pageLoads"] as List<*>).size)
        assertEquals(12, pass["droppedCount"])
    }

    @Test
    fun recorderKeepsTheNewestPassesWithItsOwnOverflowCountAndExportReleasesThem() {
        val recorder = CanvasMeasurementRecorder(clock = { 0L })
        repeat(1030) { recorder.pageDemand(mapOf("index" to it)) }

        val snapshot = recorder.snapshot()
        assertEquals(1024, passes(snapshot).size)
        assertEquals(6, passes(snapshot).first()["index"])
        assertEquals(6L, snapshot["pageDemandOverflowCount"])
        // The contract requires the shared overflow count to stay zero.
        assertEquals(0L, snapshot["overflowCount"])

        assertEquals(1024, passes(recorder.exportSegment()).size)
        assertEquals(0, passes(recorder.snapshot()).size)
    }
}
