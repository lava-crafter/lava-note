// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.performance

import com.lavacrafter.notes.BuildConfig
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong

/**
 * Release-safe numeric evidence for the real Canvas workload.
 *
 * Debug builds deliberately make every recorder a no-op. Release keeps lightweight counters;
 * only profile enables bounded detailed samples. The old PDF gauge is not a completion signal.
 */
object CanvasPerformanceMetrics {
    private val enabled = BuildConfig.ENABLE_CANVAS_PERFORMANCE_METRICS
    internal var measurement: CanvasMeasurementRecorder? = newMeasurementRecorder()
        private set
    internal var editFrames: HistoryEditFrameRecorder? = null
        private set

    internal fun enableEditFrames(enabled: Boolean) {
        if (BuildConfig.ENABLE_CANVAS_MEASUREMENT_DETAILS) {
            check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                "Edit frame evidence must be enabled/disabled on the UI thread"
            }
        }
        editFrames = if (enabled && BuildConfig.ENABLE_CANVAS_MEASUREMENT_DETAILS) HistoryEditFrameRecorder() else null
    }

    private fun newMeasurementRecorder(details: Boolean = true): CanvasMeasurementRecorder? =
        if (BuildConfig.ENABLE_CANVAS_MEASUREMENT_DETAILS && details) CanvasMeasurementRecorder(SystemClock::elapsedRealtimeNanos)
        else null

    private val workspaceRouteEntries = AtomicLong()
    private val canvasScreenEntries = AtomicLong()
    private val persistentLayerHostCreations = AtomicLong()
    private val sceneFullBuilds = AtomicLong()
    private val sceneFastPaths = AtomicLong()
    private val contentSorts = AtomicLong()
    private val mathRendererEntries = AtomicLong()
    private val mathOffscreenSkips = AtomicLong()
    private val imageRendererEntries = AtomicLong()
    private val pdfSourceFileChecks = AtomicLong()
    private val pdfDrawSourceFileChecks = AtomicLong()
    private val pdfSourceRevisions = AtomicLong()
    private val pdfDrawSourceRevisions = AtomicLong()
    private val pdfTilePlans = AtomicLong()
    private val pdfDrawTilePlans = AtomicLong()
    private val pdfDraws = AtomicLong()
    private val pdfRasterCompletions = AtomicLong()
    private val historyFullCaptures = AtomicLong()
    private val historyDeltaCaptures = AtomicLong()
    private val historyRenderFallbacks = AtomicLong()
    private val historyDemandPublications = AtomicLong()
    private val historyVisibleHighRequests = AtomicLong()
    private val historyGuardHighRequests = AtomicLong()
    private val historyHighRasterStarts = AtomicLong()
    private val historyHighRasterCompletions = AtomicLong()
    private val suspendedQueueEvents = AtomicLong()
    private val suspendedRasterEvents = AtomicLong()
    private val suspendedRetryEvents = AtomicLong()

    private val pdfQualityNoteId = AtomicLong(-1L)
    private val pdfQualityPageIndex = AtomicLong(-1L)
    private val pdfQualityTargetBucket = AtomicLong(-1L)
    private val pdfQualityDrawnBucket = AtomicLong(-1L)
    private val pdfQualityVisibleTiles = AtomicLong()
    private val pdfQualityDrawnTiles = AtomicLong()
    private val pdfExactHighNoteId = AtomicLong(-1L)
    private val pdfExactHighPageIndex = AtomicLong(-1L)

    fun reset(measurementDetails: Boolean = true) {
        if (!enabled) return
        measurement = newMeasurementRecorder(measurementDetails)
        counters().forEach { it.set(0L) }
        pdfQualityNoteId.set(-1L)
        pdfQualityPageIndex.set(-1L)
        pdfQualityTargetBucket.set(-1L)
        pdfQualityDrawnBucket.set(-1L)
        pdfExactHighNoteId.set(-1L)
        pdfExactHighPageIndex.set(-1L)
    }

    fun snapshot(): CanvasPerformanceSnapshot = if (!enabled) {
        CanvasPerformanceSnapshot()
    } else {
        CanvasPerformanceSnapshot(
            workspaceRouteEntries = workspaceRouteEntries.get(),
            canvasScreenEntries = canvasScreenEntries.get(),
            persistentLayerHostCreations = persistentLayerHostCreations.get(),
            sceneFullBuilds = sceneFullBuilds.get(),
            sceneFastPaths = sceneFastPaths.get(),
            contentSorts = contentSorts.get(),
            mathRendererEntries = mathRendererEntries.get(),
            mathOffscreenSkips = mathOffscreenSkips.get(),
            imageRendererEntries = imageRendererEntries.get(),
            pdfSourceFileChecks = pdfSourceFileChecks.get(),
            pdfDrawSourceFileChecks = pdfDrawSourceFileChecks.get(),
            pdfSourceRevisions = pdfSourceRevisions.get(),
            pdfDrawSourceRevisions = pdfDrawSourceRevisions.get(),
            pdfTilePlans = pdfTilePlans.get(),
            pdfDrawTilePlans = pdfDrawTilePlans.get(),
            pdfDraws = pdfDraws.get(),
            pdfRasterCompletions = pdfRasterCompletions.get(),
            historyFullCaptures = historyFullCaptures.get(),
            historyDeltaCaptures = historyDeltaCaptures.get(),
            historyRenderFallbacks = historyRenderFallbacks.get(),
            historyDemandPublications = historyDemandPublications.get(),
            historyVisibleHighRequests = historyVisibleHighRequests.get(),
            historyGuardHighRequests = historyGuardHighRequests.get(),
            historyHighRasterStarts = historyHighRasterStarts.get(),
            historyHighRasterCompletions = historyHighRasterCompletions.get(),
            suspendedQueueEvents = suspendedQueueEvents.get(),
            suspendedRasterEvents = suspendedRasterEvents.get(),
            suspendedRetryEvents = suspendedRetryEvents.get(),
            pdfQualityNoteId = pdfQualityNoteId.get(),
            pdfQualityPageIndex = pdfQualityPageIndex.get(),
            pdfQualityTargetBucket = pdfQualityTargetBucket.get(),
            pdfQualityDrawnBucket = pdfQualityDrawnBucket.get(),
            pdfQualityVisibleTiles = pdfQualityVisibleTiles.get(),
            pdfQualityDrawnTiles = pdfQualityDrawnTiles.get(),
            pdfExactHighNoteId = pdfExactHighNoteId.get(),
            pdfExactHighPageIndex = pdfExactHighPageIndex.get(),
        )
    }

    fun recordWorkspaceRouteEntry() = increment(workspaceRouteEntries)
    fun recordCanvasScreenEntry() = increment(canvasScreenEntries)
    fun recordPersistentLayerHostCreation() = increment(persistentLayerHostCreations)
    fun recordSceneFullBuild() = increment(sceneFullBuilds)
    fun recordSceneFastPath() = increment(sceneFastPaths)
    fun recordContentSort() = increment(contentSorts)
    fun recordMathRendererEntry() = increment(mathRendererEntries)
    fun recordMathOffscreenSkip() = increment(mathOffscreenSkips)
    fun recordImageRendererEntry() = increment(imageRendererEntries)

    fun recordPdfSourceFileCheck(drawPhase: Boolean = false) {
        increment(pdfSourceFileChecks)
        if (drawPhase) increment(pdfDrawSourceFileChecks)
    }

    fun recordPdfSourceRevision(drawPhase: Boolean = false) {
        increment(pdfSourceRevisions)
        if (drawPhase) increment(pdfDrawSourceRevisions)
    }

    fun recordPdfTilePlan(drawPhase: Boolean = false) {
        increment(pdfTilePlans)
        if (drawPhase) increment(pdfDrawTilePlans)
    }

    fun recordPdfDraw() = increment(pdfDraws)
    fun recordPdfRasterCompletion(suspended: Boolean) {
        increment(pdfRasterCompletions)
        if (suspended) increment(suspendedRasterEvents)
    }

    fun recordHistoryFullCapture() = increment(historyFullCaptures)
    fun recordHistoryDeltaCapture() = increment(historyDeltaCaptures)
    internal fun historyCaptureCounts(): Pair<Long, Long> = historyFullCaptures.get() to historyDeltaCaptures.get()
    fun recordHistoryRenderFallback() = increment(historyRenderFallbacks)
    /** Counts accepted plans (including cache hits) and their requested HIGH tile slots. */
    fun recordHistoryDemand(visibleHigh: Int, guardHigh: Int) {
        if (!enabled) return
        historyDemandPublications.incrementAndGet()
        historyVisibleHighRequests.addAndGet(visibleHigh.toLong())
        historyGuardHighRequests.addAndGet(guardHigh.toLong())
    }
    fun recordHistoryHighRasterStart() = increment(historyHighRasterStarts)
    /** Includes empty HIGH tiles and stale successful results, before cache admission. */
    fun recordHistoryHighRasterCompletion() = increment(historyHighRasterCompletions)
    fun recordSuspendedQueue() = increment(suspendedQueueEvents)
    fun recordSuspendedRetry() = increment(suspendedRetryEvents)

    fun recordPdfQuality(
        noteId: Long,
        pageIndex: Int,
        targetBucket: Int,
        drawnBucket: Int?,
        visibleTiles: Int,
        drawnTiles: Int,
    ) {
        if (!enabled) return
        pdfQualityNoteId.set(noteId)
        pdfQualityPageIndex.set(pageIndex.toLong())
        pdfQualityTargetBucket.set(targetBucket.toLong())
        pdfQualityDrawnBucket.set(drawnBucket?.toLong() ?: -1L)
        pdfQualityVisibleTiles.set(visibleTiles.toLong())
        pdfQualityDrawnTiles.set(drawnTiles.toLong())
        if (visibleTiles > 0 && drawnTiles == visibleTiles && drawnBucket == targetBucket) {
            pdfExactHighNoteId.set(noteId)
            pdfExactHighPageIndex.set(pageIndex.toLong())
        }
    }

    private fun increment(counter: AtomicLong) {
        if (enabled) counter.incrementAndGet()
    }

    private fun counters(): List<AtomicLong> = listOf(
        workspaceRouteEntries,
        canvasScreenEntries,
        persistentLayerHostCreations,
        sceneFullBuilds,
        sceneFastPaths,
        contentSorts,
        mathRendererEntries,
        mathOffscreenSkips,
        imageRendererEntries,
        pdfSourceFileChecks,
        pdfDrawSourceFileChecks,
        pdfSourceRevisions,
        pdfDrawSourceRevisions,
        pdfTilePlans,
        pdfDrawTilePlans,
        pdfDraws,
        pdfRasterCompletions,
        historyFullCaptures,
        historyDeltaCaptures,
        historyRenderFallbacks,
        historyDemandPublications,
        historyVisibleHighRequests,
        historyGuardHighRequests,
        historyHighRasterStarts,
        historyHighRasterCompletions,
        suspendedQueueEvents,
        suspendedRasterEvents,
        suspendedRetryEvents,
        pdfQualityVisibleTiles,
        pdfQualityDrawnTiles,
    )

}

data class CanvasPerformanceSnapshot(
    val workspaceRouteEntries: Long = 0L,
    val canvasScreenEntries: Long = 0L,
    val persistentLayerHostCreations: Long = 0L,
    val sceneFullBuilds: Long = 0L,
    val sceneFastPaths: Long = 0L,
    val contentSorts: Long = 0L,
    val mathRendererEntries: Long = 0L,
    val mathOffscreenSkips: Long = 0L,
    val imageRendererEntries: Long = 0L,
    val pdfSourceFileChecks: Long = 0L,
    val pdfDrawSourceFileChecks: Long = 0L,
    val pdfSourceRevisions: Long = 0L,
    val pdfDrawSourceRevisions: Long = 0L,
    val pdfTilePlans: Long = 0L,
    val pdfDrawTilePlans: Long = 0L,
    val pdfDraws: Long = 0L,
    val pdfRasterCompletions: Long = 0L,
    val historyFullCaptures: Long = 0L,
    val historyDeltaCaptures: Long = 0L,
    val historyRenderFallbacks: Long = 0L,
    val historyDemandPublications: Long = 0L,
    val historyVisibleHighRequests: Long = 0L,
    val historyGuardHighRequests: Long = 0L,
    val historyHighRasterStarts: Long = 0L,
    val historyHighRasterCompletions: Long = 0L,
    val suspendedQueueEvents: Long = 0L,
    val suspendedRasterEvents: Long = 0L,
    val suspendedRetryEvents: Long = 0L,
    val pdfQualityNoteId: Long = -1L,
    val pdfQualityPageIndex: Long = -1L,
    val pdfQualityTargetBucket: Long = -1L,
    val pdfQualityDrawnBucket: Long = -1L,
    val pdfQualityVisibleTiles: Long = 0L,
    val pdfQualityDrawnTiles: Long = 0L,
    val pdfExactHighNoteId: Long = -1L,
    val pdfExactHighPageIndex: Long = -1L,
) {
    val pdfExactHighConverged: Boolean
        get() = pdfQualityVisibleTiles > 0L &&
            pdfQualityDrawnTiles == pdfQualityVisibleTiles &&
            pdfQualityDrawnBucket == pdfQualityTargetBucket

    fun asMap(): Map<String, Any> = linkedMapOf(
        "workspaceRouteEntries" to workspaceRouteEntries,
        "canvasScreenEntries" to canvasScreenEntries,
        "persistentLayerHostCreations" to persistentLayerHostCreations,
        "sceneFullBuilds" to sceneFullBuilds,
        "sceneFastPaths" to sceneFastPaths,
        "contentSorts" to contentSorts,
        "mathRendererEntries" to mathRendererEntries,
        "mathOffscreenSkips" to mathOffscreenSkips,
        "imageRendererEntries" to imageRendererEntries,
        "pdfSourceFileChecks" to pdfSourceFileChecks,
        "pdfDrawSourceFileChecks" to pdfDrawSourceFileChecks,
        "pdfSourceRevisions" to pdfSourceRevisions,
        "pdfDrawSourceRevisions" to pdfDrawSourceRevisions,
        "pdfTilePlans" to pdfTilePlans,
        "pdfDrawTilePlans" to pdfDrawTilePlans,
        "pdfDraws" to pdfDraws,
        "pdfRasterCompletions" to pdfRasterCompletions,
        "historyFullCaptures" to historyFullCaptures,
        "historyDeltaCaptures" to historyDeltaCaptures,
        "historyRenderFallbacks" to historyRenderFallbacks,
        "historyDemandPublications" to historyDemandPublications,
        "historyVisibleHighRequests" to historyVisibleHighRequests,
        "historyGuardHighRequests" to historyGuardHighRequests,
        "historyHighRasterStarts" to historyHighRasterStarts,
        "historyHighRasterCompletions" to historyHighRasterCompletions,
        "suspendedQueueEvents" to suspendedQueueEvents,
        "suspendedRasterEvents" to suspendedRasterEvents,
        "suspendedRetryEvents" to suspendedRetryEvents,
        "pdfQualityNoteId" to pdfQualityNoteId,
        "pdfQualityPageIndex" to pdfQualityPageIndex,
        "pdfQualityTargetBucket" to pdfQualityTargetBucket,
        "pdfQualityDrawnBucket" to pdfQualityDrawnBucket,
        "pdfQualityVisibleTiles" to pdfQualityVisibleTiles,
        "pdfQualityDrawnTiles" to pdfQualityDrawnTiles,
        "pdfExactHighNoteId" to pdfExactHighNoteId,
        "pdfExactHighPageIndex" to pdfExactHighPageIndex,
        "pdfExactHighConverged" to pdfExactHighConverged,
    )
}
