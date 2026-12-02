// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.lavacrafter.notes.canvas.ui.CanvasFastScrollDebugDiagnostics
import com.lavacrafter.notes.canvas.ui.CanvasFastScrollDebugSnapshot
import com.lavacrafter.notes.ink.pdf.PdfRenderDebugDiagnostics
import com.lavacrafter.notes.ink.pdf.PdfRenderDebugSnapshot
import com.lavacrafter.notes.ink.pdf.PdfVisibleHighCompletionEvidence
import com.lavacrafter.notes.ink.image.ImageRenderDebugDiagnostics
import com.lavacrafter.notes.ink.image.ImageRenderDebugSnapshot
import com.lavacrafter.notes.ink.history.HistoryRenderDebugDiagnostics
import com.lavacrafter.notes.ink.history.HistoryRenderDebugSnapshot
import com.lavacrafter.notes.ink.history.HistoryRenderTraceEvent
import com.lavacrafter.notes.data.DocumentPageDemandDebugDiagnostics
import com.lavacrafter.notes.data.DocumentPageDemandDebugSnapshot
import org.json.JSONObject
import java.io.File

/** Debug-only structured event sink. It is absent from release source sets. */
object DebugTestDiagnostics {
    private const val LOG_TAG = "LavaTest"
    private const val FILE_NAME = "events.jsonl"
    private const val PDF_PERFORMANCE_FILE_NAME = "pdf-performance.jsonl"

    @Synchronized
    fun record(
        context: Context,
        runId: String,
        testId: String,
        step: String,
        event: String,
        values: Map<String, Any?> = emptyMap(),
    ) {
        val payload = JSONObject()
            .put("runId", runId)
            .put("testId", testId)
            .put("step", step)
            .put("event", event)
            .put("elapsedRealtimeMs", SystemClock.elapsedRealtime())
            .put("wallTimeUtcMillis", System.currentTimeMillis())
        values.forEach { (key, value) -> payload.put(key, JSONObject.wrap(value)) }
        val line = payload.toString()
        Log.i(LOG_TAG, line)
        eventFile(context).appendText(line + "\n")
    }

    @Synchronized
    fun recordPdfPerformance(
        context: Context,
        runId: String,
        testId: String,
        event: String,
        values: Map<String, Any?> = emptyMap(),
    ) {
        val payload = JSONObject()
            .put("runId", runId)
            .put("testId", testId)
            .put("step", "pdf-tile-raster-benchmark")
            .put("event", event)
            .put("elapsedRealtimeMs", SystemClock.elapsedRealtime())
            .put("wallTimeUtcMillis", System.currentTimeMillis())
        values.forEach { (key, value) -> payload.put(key, JSONObject.wrap(value)) }
        val line = payload.toString()
        Log.i(LOG_TAG, line)
        pdfPerformanceEventFile(context).appendText(line + "\n")
    }

    fun eventFile(context: Context): File = File(
        File(context.filesDir, "test-artifacts").apply { mkdirs() },
        FILE_NAME,
    )

    fun pdfPerformanceEventFile(context: Context): File = File(
        File(context.filesDir, "test-artifacts").apply { mkdirs() },
        PDF_PERFORMANCE_FILE_NAME,
    )

    fun reset() {
        DocumentPageDemandDebugDiagnostics.clear()
        PdfRenderDebugDiagnostics.clear()
        CanvasFastScrollDebugDiagnostics.clear()
        ImageRenderDebugDiagnostics.clear()
        HistoryRenderDebugDiagnostics.clear()
    }

    /** Returns the latest renderer-owned snapshot for the benchmark note. */
    fun latestPdfRenderSnapshot(noteId: Long): PdfRenderDebugSnapshot? =
        PdfRenderDebugDiagnostics.latestForNote(noteId)

    fun pdfRenderSnapshots(noteId: Long): List<PdfRenderDebugSnapshot> =
        PdfRenderDebugDiagnostics.snapshotsForNote(noteId)

    fun pdfRenderSnapshotHistory(noteId: Long): List<PdfRenderDebugSnapshot> =
        PdfRenderDebugDiagnostics.snapshotHistoryForNote(noteId)

    fun pdfVisibleHighCompletionHistory(noteId: Long): List<PdfVisibleHighCompletionEvidence> =
        PdfRenderDebugDiagnostics.visibleHighCompletionHistoryForNote(noteId)

    fun latestCanvasFastScrollSnapshot(noteId: Long): CanvasFastScrollDebugSnapshot? =
        CanvasFastScrollDebugDiagnostics.latestForNote(noteId)

    fun latestImageRenderSnapshot(noteId: Long): ImageRenderDebugSnapshot? =
        ImageRenderDebugDiagnostics.latestForNote(noteId)

    fun imageRenderSnapshots(noteId: Long): List<ImageRenderDebugSnapshot> =
        ImageRenderDebugDiagnostics.snapshotsForNote(noteId)

    fun latestHistoryRenderSnapshot(noteId: Long): HistoryRenderDebugSnapshot? =
        HistoryRenderDebugDiagnostics.latestForNote(noteId)

    fun historyRenderSnapshots(noteId: Long): List<HistoryRenderDebugSnapshot> =
        HistoryRenderDebugDiagnostics.snapshotsForNote(noteId)

    fun historyRenderSnapshotHistory(noteId: Long): List<HistoryRenderDebugSnapshot> =
        HistoryRenderDebugDiagnostics.snapshotHistoryForNote(noteId)

    fun documentPageDemandHistory(noteId: Long): List<DocumentPageDemandDebugSnapshot> =
        DocumentPageDemandDebugDiagnostics.snapshotsForNote(noteId)

    /** Opt-in for a single note; record a 10–20 second gesture/video before exporting. */
    fun armHistoryShortTrace(noteId: Long, durationMs: Long = 20_000L) =
        HistoryRenderDebugDiagnostics.startShortTraceForNote(noteId, durationMs)

    fun historyShortTrace(noteId: Long): List<HistoryRenderTraceEvent> =
        HistoryRenderDebugDiagnostics.shortTraceForNote(noteId)

    /** Export only after the gesture; no per-frame file writes or logcat dumps. */
    fun exportHistoryShortTrace(context: Context, runId: String, testId: String, noteId: Long) {
        historyShortTrace(noteId).forEach { trace ->
            record(context, runId, testId, "history-short-trace", trace.kind, mapOf(
                "noteId" to trace.noteId,
                "branchId" to trace.branchId,
                "frameId" to trace.frameId,
                "viewportGeneration" to trace.viewportGeneration,
                "sceneGeneration" to trace.sceneGeneration,
                "observedUptimeMs" to trace.observedUptimeMs,
                "actualViewport" to trace.actualViewport?.toShortString(),
                "plannedViewport" to trace.plannedViewport?.toShortString(),
                "demandRevision" to trace.demandRevision,
                "motion" to trace.motion,
                "velocityX" to trace.velocityX,
                "velocityY" to trace.velocityY,
                "velocitySampleAgeMs" to trace.velocitySampleAgeMs,
                "tiles" to trace.tiles.map { tile -> mapOf(
                    "pageId" to tile.pageId, "x" to tile.tileX, "y" to tile.tileY,
                    "bucketPermille" to tile.bucketPermille,
                    "contentKey" to tile.contentIdentity.toString(),
                    "cachePresent" to tile.cachePresent,
                    "inCurrent" to tile.inCurrent,
                    "inFallback" to tile.inFallback,
                    "drawnSource" to tile.drawnSource,
                    "renderedInkStrokeCount" to tile.renderedInkStrokeCount,
                ) },
            ))
        }
    }

}
