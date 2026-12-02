// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.performance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CanvasPerformanceMetricsTest {
    @Test
    fun debugBuildRecordersAreNoOps() {
        CanvasPerformanceMetrics.reset()
        CanvasPerformanceMetrics.recordWorkspaceRouteEntry()
        CanvasPerformanceMetrics.recordCanvasScreenEntry()
        CanvasPerformanceMetrics.recordPersistentLayerHostCreation()
        CanvasPerformanceMetrics.recordSceneFullBuild()
        CanvasPerformanceMetrics.recordSceneFastPath()
        CanvasPerformanceMetrics.recordContentSort()
        CanvasPerformanceMetrics.recordMathRendererEntry()
        CanvasPerformanceMetrics.recordMathOffscreenSkip()
        CanvasPerformanceMetrics.recordImageRendererEntry()
        CanvasPerformanceMetrics.recordPdfSourceFileCheck(drawPhase = true)
        CanvasPerformanceMetrics.recordPdfSourceRevision(drawPhase = true)
        CanvasPerformanceMetrics.recordPdfTilePlan(drawPhase = true)
        CanvasPerformanceMetrics.recordPdfDraw()
        CanvasPerformanceMetrics.recordPdfRasterCompletion(suspended = true)
        CanvasPerformanceMetrics.recordHistoryFullCapture()
        CanvasPerformanceMetrics.recordHistoryDeltaCapture()
        CanvasPerformanceMetrics.recordHistoryRenderFallback()
        CanvasPerformanceMetrics.recordHistoryDemand(visibleHigh = 2, guardHigh = 3)
        CanvasPerformanceMetrics.recordHistoryHighRasterStart()
        CanvasPerformanceMetrics.recordHistoryHighRasterCompletion()
        CanvasPerformanceMetrics.recordSuspendedQueue()
        CanvasPerformanceMetrics.recordSuspendedRetry()
        CanvasPerformanceMetrics.recordPdfQuality(
            noteId = 1L,
            pageIndex = 2,
            targetBucket = 1_000,
            drawnBucket = 1_000,
            visibleTiles = 4,
            drawnTiles = 4,
        )

        val snapshot = CanvasPerformanceMetrics.snapshot()

        assertEquals(CanvasPerformanceSnapshot(), snapshot)
        assertFalse(snapshot.pdfExactHighConverged)
    }
}
