package com.lavacrafter.notes.ink.history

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

object HistoryRenderDebugDiagnostics {
    private const val MAX_SNAPSHOTS = 64
    private const val MAX_SNAPSHOT_HISTORY = 512
    private val snapshots = LinkedHashMap<String, HistoryRenderDebugSnapshot>()
    private val history = ArrayDeque<HistoryRenderDebugSnapshot>()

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
    }
}
