// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.pdf

import com.lavacrafter.notes.BuildConfig

/**
 * Read-only PDF renderer state exported for debug/instrumentation correctness checks.
 *
 * The renderer publishes a snapshot after a draw pass; callers cannot use this type to
 * change scheduling, motion, generation, or cache state.
 */
data class PdfRenderDebugSnapshot(
    val noteId: Long?,
    val sourcePath: String?,
    val pageIndex: Int?,
    val viewportId: Long?,
    val viewportGeneration: Long?,
    /** Viewport generation that produced [demandRevision], for rejecting pre-plan draw snapshots. */
    val demandViewportGeneration: Long? = null,
    val motionState: String?,
    /** Motion state captured by the demand, which can differ from an intervening draw state. */
    val demandMotionState: String? = null,
    val demandRevision: Long?,
    val coordinatorDemandRevision: Long? = null,
    /** Target HIGH bucket selected by quality policy, before any draw fallback. */
    val targetHighBucketPermille: Int? = null,
    /** Bucket actually used for this demand after effective pressure policy. */
    val effectiveHighBucketPermille: Int? = null,
    /** Target-bucket HIGH tiles actually drawn during this frame, or null when none were drawn. */
    val drawnHighBucketPermille: Int? = null,
    val effectiveScale: Float?,
    val visibleTileCount: Int,
    val cachedVisibleTileCount: Int,
    val missingVisibleTileCount: Int,
    val drawnExactHighTileCount: Int = 0,
    val visibleExactWorkingSetBytes: Long = 0L,
    val observedUptimeMs: Long,
    val coordinatorVisibleRequiredCount: Int? = null,
    val coordinatorMissingVisibleCount: Int? = null,
    val coordinatorGuardRequiredCount: Int? = null,
    val coordinatorQueuedCount: Int? = null,
    val coordinatorQueuedHighCount: Int? = null,
    val coordinatorRenderingKeyPresent: Boolean? = null,
    val coordinatorRenderingHighCount: Int? = null,
    val coordinatorCompletedHighCount: Int? = null,
    val coordinatorCompletedVisibleHighCount: Int? = null,
    val coordinatorStaleHighCompletionCount: Long? = null,
    val coordinatorAdmissionFailureCount: Long? = null,
    val coordinatorLastAdmissionFailureReason: String? = null,
    val highCacheEntries: Int? = null,
    val highCacheBytes: Long? = null,
    val highCacheBudgetBytes: Long? = null,
    val pressureReplanCount: Int,
    val protectedEvictionAttemptCount: Long? = null,
    val pressureReplanAwaitingRepublish: Boolean,
    val qualityDegraded: Boolean = false,
    val degradedReason: String? = null,
    val recoveryCondition: String? = null,
    val pressureFailedBucketPermille: Int? = null,
    val pressureSuggestedBucketPermille: Int? = null,
    val terminalVisibleFailureCount: Int? = null,
    val allocatorPlanGeneration: Long? = null,
    val allocatorGrantedBytes: Long? = null,
    val allocatorCapBytes: Long? = null,
)

/** One admitted visible HIGH raster; separate from a later cache-hit draw snapshot. */
data class PdfVisibleHighCompletionEvidence(
    val noteId: Long,
    val sourcePath: String,
    val pageIndex: Int,
    val demandRevision: Long,
    val viewportId: Long,
    val viewportGeneration: Long,
    val observedUptimeMs: Long,
)

/** Debug-only state export. It does not participate in renderer decisions. */
object PdfRenderDebugDiagnostics {
    private const val MAX_SNAPSHOTS = 64
    private const val MAX_SNAPSHOT_HISTORY = 512
    private const val MAX_VISIBLE_HIGH_COMPLETIONS = 512

    private val snapshots = LinkedHashMap<String, PdfRenderDebugSnapshot>()
    private val snapshotHistory = ArrayDeque<PdfRenderDebugSnapshot>()
    private val visibleHighCompletions = ArrayDeque<PdfVisibleHighCompletionEvidence>()

    @Synchronized
    fun publish(snapshot: PdfRenderDebugSnapshot) {
        if (!BuildConfig.DEBUG) return
        val key = "${snapshot.noteId}|${snapshot.viewportId}|${snapshot.pageIndex}"
        snapshots.remove(key)
        snapshots[key] = snapshot
        snapshotHistory.addLast(snapshot)
        while (snapshotHistory.size > MAX_SNAPSHOT_HISTORY) {
            snapshotHistory.removeFirst()
        }
        while (snapshots.size > MAX_SNAPSHOTS) {
            snapshots.remove(snapshots.keys.first())
        }
    }

    @Synchronized
    fun publishVisibleHighCompletion(evidence: PdfVisibleHighCompletionEvidence) {
        if (!BuildConfig.DEBUG) return
        visibleHighCompletions.addLast(evidence)
        while (visibleHighCompletions.size > MAX_VISIBLE_HIGH_COMPLETIONS) {
            visibleHighCompletions.removeFirst()
        }
    }

    @Synchronized
    fun latestForNote(noteId: Long): PdfRenderDebugSnapshot? {
        if (!BuildConfig.DEBUG) return null
        return snapshots.values
            .asSequence()
            .filter { it.noteId == noteId }
            .maxByOrNull(PdfRenderDebugSnapshot::observedUptimeMs)
    }

    /** Read-only page snapshots for a note; useful when multiple canvas layers draw it. */
    @Synchronized
    fun snapshotsForNote(noteId: Long): List<PdfRenderDebugSnapshot> =
        if (BuildConfig.DEBUG) snapshots.values.filter { it.noteId == noteId } else emptyList()

    /** Bounded publication history for debug tests that must observe transient motion states. */
    @Synchronized
    fun snapshotHistoryForNote(noteId: Long): List<PdfRenderDebugSnapshot> =
        if (BuildConfig.DEBUG) snapshotHistory.filter { it.noteId == noteId } else emptyList()

    @Synchronized
    fun visibleHighCompletionHistoryForNote(noteId: Long): List<PdfVisibleHighCompletionEvidence> =
        if (BuildConfig.DEBUG) visibleHighCompletions.filter { it.noteId == noteId } else emptyList()

    @Synchronized
    fun clear() {
        if (!BuildConfig.DEBUG) return
        snapshots.clear()
        snapshotHistory.clear()
        visibleHighCompletions.clear()
    }
}
