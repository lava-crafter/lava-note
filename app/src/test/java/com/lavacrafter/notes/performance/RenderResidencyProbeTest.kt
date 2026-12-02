// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.performance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RenderResidencyProbeTest {
    @Suppress("UNCHECKED_CAST")
    private fun events(value: Map<String, Any?>) = value["residencyEvents"] as List<Map<String, Any?>>

    @Test
    fun removalCarriesTheLabelOfTheEntryPointOnItsThreadAndTheKeyRemembersIt() {
        val recorder = CanvasMeasurementRecorder(clock = { 0L })
        var now = 10L
        val probe = RenderResidencyProbe("ink", { "pane-a" }, { recorder }, { now })

        probe.cause("admit")
        probe.admitted("tile-1")
        now = 20L
        probe.cause(RenderResidencyProbe.reclaimCause("pdf-2", "VISIBLE_EXACT_HIGH"))
        probe.reclaimRequested("pdf-2", "visible-tile", "VISIBLE_EXACT_HIGH", 4096L, 1, 1)
        probe.removed("tile-1", 4096L)

        val described = probe.describe("tile-1")
        assertEquals(true, described["seen"])
        assertEquals(10L, described["admittedAtNanos"])
        assertEquals(20L, described["removedAtNanos"])
        assertEquals("reclaim:pdf-2:VISIBLE_EXACT_HIGH", described["removalCause"])
        assertEquals(false, probe.describe("tile-2")["seen"])
        assertEquals(listOf("admitted", "reclaim-requested", "removed"), events(recorder.snapshot()).map { it["event"] })
        assertEquals("unknown:String", events(recorder.snapshot()).last()["tile"])
    }

    @Test
    fun withCauseRestoresTheOuterLabelAndAnUnlabelledRemovalSaysSo() {
        val recorder = CanvasMeasurementRecorder(clock = { 0L })
        val probe = RenderResidencyProbe("pdf", { "pane-a" }, { recorder }, { 1L })
        probe.removed("a", 1L)
        probe.cause("demand")
        probe.withCause("trim") { probe.removed("b", 1L) }
        probe.removed("c", 1L)
        assertEquals(listOf("unattributed", "trim", "demand"), events(recorder.snapshot()).map { it["cause"] })
    }

    @Test
    fun withoutARecorderNothingIsKeptAndBlocksStillRun() {
        val probe = RenderResidencyProbe("ink", { "pane-a" }, { null }, { 1L })
        probe.cause("demand")
        probe.admitted("tile")
        probe.removed("tile", 1L)
        assertEquals(false, probe.describe("tile")["seen"])
        assertEquals(7, probe.withCause("trim") { 7 })
    }

    @Test
    fun eventsAreBoundedAndClearedByEachExport() {
        val recorder = CanvasMeasurementRecorder(clock = { 0L })
        val probe = RenderResidencyProbe("ink", { "pane-a" }, { recorder }, { 1L })
        repeat(16_390) { probe.admitted("tile-$it") }
        val first = recorder.exportSegment()
        assertEquals(16_384, events(first).size)
        assertEquals(6L, first["residencyOverflowCount"])
        assertTrue(events(recorder.snapshot()).isEmpty())
        // Remembered keys are bounded too; the eldest are forgotten, the newest kept.
        assertEquals(false, probe.describe("tile-0")["seen"])
        assertEquals(true, probe.describe("tile-16389")["seen"])
    }

    @Test
    fun lazyRequiredAreaIsComputedWhenQualityIsFinishedNotWhenItIsDeclared() {
        val full = QualityRect(0.0, 0.0, 10.0, 10.0)
        val collector = LayerQualityCollector("ink", full, 1.0)
        var evaluated = 0
        collector.requiredLazy { evaluated++; listOf(full) }
        collector.draw(full, 1.0)
        assertEquals(0, evaluated)
        val quality = collector.finish()
        assertEquals(1, evaluated)
        assertEquals(100.0, quality.requiredArea, 0.0)
        assertTrue(quality.complete)
        // A later direct declaration replaces a pending lazy one.
        val replaced = LayerQualityCollector("ink", full, 1.0)
        replaced.requiredLazy { evaluated++; listOf(full) }
        replaced.required(null)
        replaced.draw(full, 1.0)
        assertEquals("unknown", replaced.finish().applicability)
        assertEquals(1, evaluated)
    }

    @Test
    fun finishCountsMeasurementCostOnceAndLeavesTheLazyProviderToReportItsOwn() {
        val full = QualityRect(0.0, 0.0, 10.0, 10.0)
        val collector = LayerQualityCollector("ink", full, 1.0)
        // The provider reports its own cost (scene-content-bounds); it must not also land in draw-measurement.
        collector.requiredLazy {
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(20))
            listOf(full)
        }
        collector.draw(full, 1.0)
        val quality = collector.finish()
        assertEquals(100.0, quality.requiredArea, 0.0)
        assertTrue("collector cost ${collector.measurementNanos} includes the provider",
            collector.measurementNanos < 20_000_000L)
    }

    @Test
    fun aFrameCollectorKeepsABoundedListButCountsEveryMissingTarget() {
        val collector = LayerQualityCollector("pdf", QualityRect(0.0, 0.0, 10.0, 10.0), 1.0)
        collector.required(listOf(QualityRect(0.0, 0.0, 10.0, 10.0)))
        collector.missingTargets(List(20) { mapOf("tile" to "a$it") }, 20)
        collector.missingTargets(List(20) { mapOf("tile" to "b$it") }, 25)
        val capacity = collector.finish().capacity
        assertEquals(45, capacity["missingTargetCount"])
        assertEquals(RenderResidencyProbe.MAX_DESCRIBED_KEYS, (capacity["missingTargets"] as List<*>).size)
    }
}
