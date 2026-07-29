/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

package com.lavacrafter.notes.ink.pdf

import org.junit.Assert.assertEquals
import org.junit.Test

class PdfPerformanceDiagnosticsTest {
    @Test
    fun timingTrackerEmitsPercentilesAtWindowBoundary() {
        val tracker = PdfDrawPerformanceTracker(windowSize = 4)

        assertEquals(null, tracker.record(1f))
        assertEquals(null, tracker.record(20f))
        assertEquals(null, tracker.record(40f))
        val summary = requireNotNull(tracker.record(10f))

        assertEquals(4, summary.sampleCount)
        assertEquals(10f, summary.p50Ms)
        assertEquals(40f, summary.p95Ms)
        assertEquals(40f, summary.maxMs)
        assertEquals(2, summary.over16MsCount)
        assertEquals(1, summary.over32MsCount)
    }

    @Test
    fun timingTrackerStartsANewWindowAfterEmission() {
        val tracker = PdfDrawPerformanceTracker(windowSize = 2)

        assertEquals(null, tracker.record(3f))
        requireNotNull(tracker.record(5f))
        assertEquals(null, tracker.record(7f))
        val second = requireNotNull(tracker.record(9f))

        assertEquals(7f, second.p50Ms)
        assertEquals(9f, second.p95Ms)
        assertEquals(0, second.over16MsCount)
    }

    @Test
    fun timingTrackerIgnoresNonFiniteDurations() {
        val tracker = PdfDrawPerformanceTracker(windowSize = 1)

        assertEquals(null, tracker.record(Float.NaN))
        assertEquals(null, tracker.record(Float.POSITIVE_INFINITY))
        val summary = requireNotNull(tracker.record(-5f))

        assertEquals(0f, summary.maxMs)
    }

    @Test
    fun tileScheduleSignatureChangesWithMeaningfulStats() {
        val base = PdfTileScheduleDiagnostics.signature(
            requestClass = PdfRenderRequestClass.IDLE_GUARD_BAND,
            quality = PdfRenderQuality.NEAR_HIGH,
            pageCount = 2,
            stats = PdfTileScheduleStats(attempted = 4, enqueued = 2),
        )
        val same = PdfTileScheduleDiagnostics.signature(
            requestClass = PdfRenderRequestClass.IDLE_GUARD_BAND,
            quality = PdfRenderQuality.NEAR_HIGH,
            pageCount = 2,
            stats = PdfTileScheduleStats(attempted = 4, enqueued = 2),
        )
        val rejected = PdfTileScheduleDiagnostics.signature(
            requestClass = PdfRenderRequestClass.IDLE_GUARD_BAND,
            quality = PdfRenderQuality.NEAR_HIGH,
            pageCount = 2,
            stats = PdfTileScheduleStats(attempted = 4, enqueued = 2, rejected = 1),
        )

        assertEquals(base, same)
        assertEquals(false, base == rejected)
    }
}
