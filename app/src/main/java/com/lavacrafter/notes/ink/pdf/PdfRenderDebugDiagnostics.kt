package com.lavacrafter.notes.ink.pdf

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
    val motionState: String?,
    val demandRevision: Long?,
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
    val baseCacheEntries: Int? = null,
    val baseCacheBytes: Long? = null,
    val highCacheEntries: Int? = null,
    val highCacheBytes: Long? = null,
    val highCacheBudgetBytes: Long? = null,
    val pressureReplanCount: Int,
    val protectedEvictionAttemptCount: Long? = null,
    val pressureReplanAwaitingRepublish: Boolean,
    val terminalVisibleFailureCount: Int? = null,
)

/** One admitted visible HIGH raster; separate from a later cache-hit draw snapshot. */
data class PdfVisibleHighCompletionEvidence(
    val noteId: Long,
    val sourcePath: String,
    val pageIndex: Int,
    val demandRevision: Long,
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
        visibleHighCompletions.addLast(evidence)
        while (visibleHighCompletions.size > MAX_VISIBLE_HIGH_COMPLETIONS) {
            visibleHighCompletions.removeFirst()
        }
    }

    @Synchronized
    fun latestForNote(noteId: Long): PdfRenderDebugSnapshot? {
        return snapshots.values
            .asSequence()
            .filter { it.noteId == noteId }
            .maxByOrNull(PdfRenderDebugSnapshot::observedUptimeMs)
    }

    /** Read-only page snapshots for a note; useful when multiple canvas layers draw it. */
    @Synchronized
    fun snapshotsForNote(noteId: Long): List<PdfRenderDebugSnapshot> =
        snapshots.values.filter { it.noteId == noteId }

    /** Bounded publication history for debug tests that must observe transient motion states. */
    @Synchronized
    fun snapshotHistoryForNote(noteId: Long): List<PdfRenderDebugSnapshot> =
        snapshotHistory.filter { it.noteId == noteId }

    @Synchronized
    fun visibleHighCompletionHistoryForNote(noteId: Long): List<PdfVisibleHighCompletionEvidence> =
        visibleHighCompletions.filter { it.noteId == noteId }

    @Synchronized
    fun clear() {
        snapshots.clear()
        snapshotHistory.clear()
        visibleHighCompletions.clear()
    }
}
