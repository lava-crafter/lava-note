package com.lavacrafter.notes.ink.pdf

/**
 * Read-only PDF renderer state exported for debug/instrumentation correctness checks.
 *
 * The renderer publishes a snapshot after a draw pass; callers cannot use this type to
 * change scheduling, motion, generation, or cache state.
 */
data class PdfRenderDebugSnapshot(
    val noteId: Long?,
    val pageIndex: Int?,
    val viewportId: Long?,
    val viewportGeneration: Long?,
    val motionState: String?,
    val demandRevision: Long?,
    val effectiveScale: Float?,
    val visibleTileCount: Int,
    val cachedVisibleTileCount: Int,
    val missingVisibleTileCount: Int,
    val observedUptimeMs: Long,
)

/** Debug-only state export. It does not participate in renderer decisions. */
object PdfRenderDebugDiagnostics {
    private const val MAX_SNAPSHOTS = 64

    private val snapshots = LinkedHashMap<String, PdfRenderDebugSnapshot>()

    @Synchronized
    fun publish(snapshot: PdfRenderDebugSnapshot) {
        val key = "${snapshot.noteId}|${snapshot.viewportId}|${snapshot.pageIndex}"
        snapshots.remove(key)
        snapshots[key] = snapshot
        while (snapshots.size > MAX_SNAPSHOTS) {
            snapshots.remove(snapshots.keys.first())
        }
    }

    @Synchronized
    fun latestForNote(noteId: Long): PdfRenderDebugSnapshot? {
        return snapshots.values
            .asSequence()
            .filter { it.noteId == noteId }
            .maxByOrNull(PdfRenderDebugSnapshot::observedUptimeMs)
    }

    @Synchronized
    fun clear() {
        snapshots.clear()
    }
}
