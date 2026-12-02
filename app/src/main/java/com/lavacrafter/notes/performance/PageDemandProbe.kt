// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.performance

import android.os.SystemClock
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Record-only timeline of one CanvasScreen page-demand pass (Phase 7 §14): the fling delay, the
 * persistence flush, the session lock, manifest and page loads, and the apply. It rides the
 * coroutine context into the document session and never changes what is loaded or when.
 */
internal class PageDemandProbe(
    private val recorder: CanvasMeasurementRecorder,
    evidence: Map<String, Any?>,
    private val clock: () -> Long = { SystemClock.elapsedRealtimeNanos() },
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PageDemandProbe> {
        private const val MAX_STAGES = 32
        private const val MAX_PAGE_LOADS = 16

        fun start(evidence: Map<String, Any?>): PageDemandProbe? =
            CanvasPerformanceMetrics.measurement?.let { PageDemandProbe(it, evidence) }
    }

    private val startedAtNanos = clock()
    private val evidence = evidence.toMap()
    private val stages = ArrayList<Map<String, Any?>>()
    private val pageLoads = ArrayList<Map<String, Any?>>()
    private var retention: Map<String, Any?>? = null
    private var droppedCount = 0
    private var finished = false

    fun now(): Long = clock()

    @Synchronized fun stage(name: String) {
        if (stages.size < MAX_STAGES) stages += mapOf("stage" to name, "atNanos" to clock()) else droppedCount++
    }

    /** [source] is `storage`, `reused-strokes` or `warm` (kept by the session, no storage read). */
    @Synchronized fun pageLoaded(pageId: Long, startedAtNanos: Long, source: String, estimatedBytes: Long) {
        if (pageLoads.size >= MAX_PAGE_LOADS) { droppedCount++; return }
        pageLoads += mapOf("pageId" to pageId, "startedAtNanos" to startedAtNanos,
            "durationNanos" to clock() - startedAtNanos, "source" to source, "estimatedBytes" to estimatedBytes)
    }

    /** What the session keeps after this pass; a stale retry's later materialization replaces it. */
    @Synchronized fun retained(warmPageIds: List<Long>, warmBytes: Long, readyBytes: Long) {
        retention = mapOf("warmPageIds" to warmPageIds, "warmBytes" to warmBytes, "readyBytes" to readyBytes)
    }

    /** The first outcome wins, so a caller's `finally` can name the abandoned case. */
    @Synchronized fun finish(outcome: String, result: Map<String, Any?> = emptyMap()) {
        if (finished) return
        finished = true
        recorder.pageDemand(evidence + result + mapOf("outcome" to outcome, "startedAtNanos" to startedAtNanos,
            "finishedAtNanos" to clock(), "stages" to stages.toList(), "pageLoads" to pageLoads.toList(),
            "droppedCount" to droppedCount) + retention?.let { mapOf("retention" to it) }.orEmpty())
    }
}
