// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import android.graphics.RectF
import android.os.SystemClock
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.ink.HistoryTileFrameDiagnostics
import com.lavacrafter.notes.ink.InkHistoryRenderState

/**
 * Debug-only, read-only History render evidence for instrumentation convergence tests.
 *
 * Calls are no-ops in release-like variants. Construction is guarded at the renderer call site so
 * release does not allocate diagnostic snapshots, maps, or formatted state.
 */
data class HistoryRenderDebugSnapshot(
    val noteId: Long?,
    val branchId: String?,
    val viewportGeneration: Long,
    val sceneGeneration: Long,
    val contentRevision: Long,
    val frameId: Long,
    val demandRevision: Long,
    val viewportInteraction: String,
    val interacting: Boolean,
    val visibleHighDemandCount: Int,
    val visibleInkTileCount: Int,
    val missingVisibleHighCount: Int,
    val committedVisibleHighCount: Int,
    val completedHighCount: Int,
    val budgetBlockedVisibleHighCount: Int,
    val staleCompletionCount: Long,
    val presentationMode: String,
    val presentationBarrierActive: Boolean,
    val currentCoverageComplete: Boolean,
    val pendingExactComplete: Boolean,
    val observedUptimeMs: Long,
)

/** Opt-in, note-scoped short trace. Only transitions and relevant cache removals are retained. */
data class HistoryRenderTraceTile(
    val pageId: Long,
    val tileX: Int,
    val tileY: Int,
    val bucketPermille: Int,
    val contentIdentity: HistoryContentIdentity,
    val cachePresent: Boolean,
    val inCurrent: Boolean,
    val inFallback: Boolean,
    val drawnSource: String,
    val renderedInkStrokeCount: Int = 0,
)

data class HistoryRenderTraceEvent(
    val kind: String,
    val observedUptimeMs: Long,
    val noteId: Long?,
    val branchId: String?,
    val frameId: Long,
    val viewportGeneration: Long,
    val sceneGeneration: Long,
    val actualViewport: RectF?,
    val plannedViewport: RectF?,
    val demandRevision: Long,
    val motion: String,
    val velocityX: Float,
    val velocityY: Float,
    val velocitySampleAgeMs: Long,
    val tiles: List<HistoryRenderTraceTile>,
)

object HistoryRenderDebugDiagnostics {
    private const val MAX_SNAPSHOTS = 64
    private const val MAX_SNAPSHOT_HISTORY = 512
    private val snapshots = LinkedHashMap<String, HistoryRenderDebugSnapshot>()
    private val history = ArrayDeque<HistoryRenderDebugSnapshot>()
    private const val MAX_TRACE_DURATION_MS = 20_000L
    private const val MAX_TRACE_EVENTS = 128
    private const val MAX_TRACE_TILES = 16

    private class ShortTrace(val noteId: Long, val deadlineMs: Long) {
        val events = ArrayDeque<HistoryRenderTraceEvent>()
        var lastSignature: Pair<String, List<HistoryRenderTraceTile>>? = null
        val recentVisibleKeys = linkedSetOf<HistoryHighKey>()
    }

    @Volatile private var shortTrace: ShortTrace? = null

    /** Arm immediately before the warm → cross-tile → far-hold → UP gesture (and screen recording). */
    @Synchronized
    fun startShortTraceForNote(noteId: Long, durationMs: Long = MAX_TRACE_DURATION_MS) {
        if (!BuildConfig.DEBUG) return
        shortTrace = ShortTrace(noteId, SystemClock.uptimeMillis() + durationMs.coerceIn(1L, MAX_TRACE_DURATION_MS))
    }

    @Synchronized
    fun shortTraceForNote(noteId: Long): List<HistoryRenderTraceEvent> =
        shortTrace?.takeIf { it.noteId == noteId }?.events?.toList().orEmpty()

    internal fun isTracing(noteId: Long?): Boolean = BuildConfig.DEBUG &&
        shortTrace?.let { it.noteId == noteId && SystemClock.uptimeMillis() <= it.deadlineMs } == true

    internal fun recordFrame(
        state: InkHistoryRenderState,
        plannedViewport: HistoryRect?,
        demandRevision: Long,
        presentation: HistoryHighPresentation,
        visibleKeys: Set<HistoryHighKey>,
        drawnSources: Map<HistoryHighKey, String>,
        baseSources: Map<Long, String>,
        getHigh: (HistoryHighKey) -> HistoryBitmapSnapshot<HistoryHighKey>?,
    ) {
        if (!isTracing(state.noteId)) return
        // A cross-page viewport can contain more than 16 keys from its first page alone.
        // Include a representative key from each visible page before filling the bounded
        // sample; otherwise a newly materialized page at the bottom is never observable.
        val sampledKeys = linkedSetOf<HistoryHighKey>()
        val sampledPages = hashSetOf<Long>()
        visibleKeys.forEach { key ->
            if (sampledKeys.size < MAX_TRACE_TILES && sampledPages.add(key.pageIdentity.pageId)) {
                sampledKeys += key
            }
        }
        visibleKeys.forEach { key ->
            if (sampledKeys.size < MAX_TRACE_TILES) sampledKeys += key
        }
        val tiles = sampledKeys.map { key ->
            val cached = getHigh(key)
            val fallback = drawnSources.entries.firstOrNull { (drawnKey, source) ->
                source == "FALLBACK_HIGH" && drawnKey.pageIdentity.pageId == key.pageIdentity.pageId &&
                    drawnKey.coreDocumentRectOrNull()?.intersects(key.coreDocumentRectOrNull() ?: return@firstOrNull false) == true
            }
            HistoryRenderTraceTile(
                pageId = key.pageIdentity.pageId,
                tileX = key.tileX,
                tileY = key.tileY,
                bucketPermille = key.scaleBucket.permille,
                contentIdentity = key.pageIdentity.content,
                cachePresent = cached?.isDrawable == true,
                inCurrent = key in presentation.currentKeys,
                inFallback = key in presentation.fallbackKeys,
                drawnSource = drawnSources[key] ?: fallback?.value ?: baseSources[key.pageIdentity.pageId] ?: "VECTOR",
                renderedInkStrokeCount = cached?.renderedStrokeIds?.size ?: 0,
            )
        }
        val signature = "${state.viewportInteraction}:${plannedViewport != state.viewportRect?.let(HistoryRect::from)}" to tiles
        synchronized(this) {
            val trace = shortTrace?.takeIf { it.noteId == state.noteId && SystemClock.uptimeMillis() <= it.deadlineMs }
                ?: return
            trace.recentVisibleKeys += visibleKeys.take(MAX_TRACE_TILES)
            while (trace.recentVisibleKeys.size > MAX_TRACE_TILES * 4) {
                trace.recentVisibleKeys.remove(trace.recentVisibleKeys.first())
            }
            if (trace.lastSignature == signature) return
            trace.lastSignature = signature
            trace.add(
                HistoryRenderTraceEvent(
                    kind = "FRAME_CHANGE",
                    observedUptimeMs = SystemClock.uptimeMillis(),
                    noteId = state.noteId,
                    branchId = state.activeBranchId,
                    frameId = state.historyFrameId,
                    viewportGeneration = state.viewportGeneration,
                    sceneGeneration = state.sceneGeneration,
                    actualViewport = state.viewportRect?.let(::RectF),
                    plannedViewport = plannedViewport?.toRectF(),
                    demandRevision = demandRevision,
                    motion = state.viewportInteraction.name,
                    velocityX = state.viewportMotion.velocityX,
                    velocityY = state.viewportMotion.velocityY,
                    velocitySampleAgeMs = state.viewportMotion.sampleAgeMs,
                    tiles = tiles,
                ),
            )
        }
    }

    @Synchronized
    internal fun recordHighRemoval(key: HistoryHighKey) {
        if (!BuildConfig.DEBUG) return
        val trace = shortTrace?.takeIf { it.noteId == key.pageIdentity.content.noteId &&
            SystemClock.uptimeMillis() <= it.deadlineMs && key in it.recentVisibleKeys } ?: return
        val previous = trace.events.lastOrNull()
        trace.add(
            HistoryRenderTraceEvent(
                kind = "VISIBLE_HIGH_REMOVED",
                observedUptimeMs = SystemClock.uptimeMillis(),
                noteId = key.pageIdentity.content.noteId,
                branchId = key.pageIdentity.content.branchId,
                frameId = previous?.frameId ?: 0L,
                viewportGeneration = previous?.viewportGeneration ?: 0L,
                sceneGeneration = previous?.sceneGeneration ?: 0L,
                actualViewport = previous?.actualViewport,
                plannedViewport = previous?.plannedViewport,
                demandRevision = previous?.demandRevision ?: 0L,
                motion = previous?.motion.orEmpty(),
                velocityX = previous?.velocityX ?: 0f,
                velocityY = previous?.velocityY ?: 0f,
                velocitySampleAgeMs = previous?.velocitySampleAgeMs ?: Long.MAX_VALUE,
                tiles = listOf(HistoryRenderTraceTile(
                    key.pageIdentity.pageId, key.tileX, key.tileY, key.scaleBucket.permille,
                    key.pageIdentity.content, false, false, false, "EVICTED",
                )),
            ),
        )
    }

    private fun HistoryHighKey.coreDocumentRectOrNull(): HistoryRect? = HistoryTilePlanner.coreRectFor(this)

    private fun ShortTrace.add(event: HistoryRenderTraceEvent) {
        events.addLast(event)
        while (events.size > MAX_TRACE_EVENTS) events.removeFirst()
    }

    internal fun publish(
        state: InkHistoryRenderState,
        frame: HistoryTileFrameDiagnostics,
        coordinator: HistoryCoordinatorSnapshot,
    ) {
        if (!BuildConfig.DEBUG) return
        publish(
            HistoryRenderDebugSnapshot(
                noteId = state.noteId,
                branchId = state.activeBranchId,
                viewportGeneration = state.viewportGeneration,
                sceneGeneration = state.sceneGeneration,
                contentRevision = state.contentRevision,
                frameId = frame.frameId,
                demandRevision = coordinator.demandRevision,
                viewportInteraction = state.viewportInteraction.name,
                interacting = frame.interacting,
                visibleHighDemandCount = frame.targetRequiredTileCount,
                visibleInkTileCount = frame.visibleInkTileCount,
                missingVisibleHighCount = frame.visibleExactMissTileCount,
                committedVisibleHighCount = frame.exactHitCount,
                completedHighCount = coordinator.completedHighCount,
                budgetBlockedVisibleHighCount = coordinator.budgetBlockedVisibleHighCount,
                staleCompletionCount = coordinator.staleCompletionCount,
                presentationMode = frame.presentationMode,
                presentationBarrierActive = frame.presentationBarrierActive,
                currentCoverageComplete = frame.currentCoverageComplete,
                pendingExactComplete = frame.pendingExactComplete,
                observedUptimeMs = SystemClock.elapsedRealtime(),
            ),
        )
    }

    @Synchronized
    fun publish(snapshot: HistoryRenderDebugSnapshot) {
        if (!BuildConfig.DEBUG) return
        val key = "${snapshot.noteId}|${snapshot.branchId}|${snapshot.viewportGeneration}"
        snapshots.remove(key)
        snapshots[key] = snapshot
        history.addLast(snapshot)
        while (history.size > MAX_SNAPSHOT_HISTORY) history.removeFirst()
        while (snapshots.size > MAX_SNAPSHOTS) snapshots.remove(snapshots.keys.first())
    }

    @Synchronized
    fun latestForNote(noteId: Long): HistoryRenderDebugSnapshot? =
        snapshots.values.lastOrNull { it.noteId == noteId }

    @Synchronized
    fun snapshotsForNote(noteId: Long): List<HistoryRenderDebugSnapshot> =
        snapshots.values.filter { it.noteId == noteId }

    @Synchronized
    fun snapshotHistoryForNote(noteId: Long): List<HistoryRenderDebugSnapshot> =
        history.filter { it.noteId == noteId }

    @Synchronized
    fun clear() {
        snapshots.clear()
        history.clear()
        shortTrace = null
    }
}
