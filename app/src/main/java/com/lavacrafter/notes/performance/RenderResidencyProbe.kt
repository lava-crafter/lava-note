package com.lavacrafter.notes.performance

import android.os.SystemClock

/**
 * Observational only (Phase 7 §17.51, per-key attribution). Remembers, per raster key, when it was
 * last admitted to and removed from this layer's caches and why, so a frame missing a target tile
 * can say whether the tile was never made, is still pending, or was resident and then evicted, and
 * whose allocation caused that. Never alters a cache, queue or budget; inert without the profile
 * measurement recorder.
 */
internal class RenderResidencyProbe(
    private val layer: String,
    private val ownerId: () -> String,
    private val recorderProvider: () -> CanvasMeasurementRecorder? = { CanvasPerformanceMetrics.measurement },
    private val clock: () -> Long = { SystemClock.elapsedRealtimeNanos() },
) {
    private data class Residency(val admittedAtNanos: Long?, val removedAtNanos: Long?, val removalCause: String?)

    // Cache callbacks run synchronously on the thread that called the cache, so the caller's
    // label reaches them without threading it through every cache API.
    private val cause = ThreadLocal<String?>()
    private val byKey = object : LinkedHashMap<Any, Residency>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Any, Residency>?) = size > MAX_KEYS
    }

    val active: Boolean get() = recorderProvider() != null

    fun <T> withCause(label: String, block: () -> T): T {
        if (recorderProvider() == null) return block()
        val previous = cause.get()
        cause.set(label)
        try {
            return block()
        } finally {
            if (previous == null) cause.remove() else cause.set(previous)
        }
    }

    /** Labels removals that follow on this thread until the next label; entry points call it first. */
    fun cause(label: String) {
        if (recorderProvider() != null) cause.set(label)
    }

    fun admitted(key: Any) {
        val recorder = recorderProvider() ?: return
        val at = clock()
        synchronized(byKey) { byKey[key] = Residency(at, null, null) }
        recorder.residency(mapOf("layer" to layer, "ownerId" to ownerId(), "event" to "admitted",
            "tile" to rasterKeyLabel(key), "atNanos" to at))
    }

    fun removed(key: Any, bytes: Long) {
        val recorder = recorderProvider() ?: return
        val at = clock()
        val label = cause.get() ?: "unattributed"
        synchronized(byKey) { byKey[key] = Residency(byKey[key]?.admittedAtNanos, at, label) }
        recorder.residency(mapOf("layer" to layer, "ownerId" to ownerId(), "event" to "removed",
            "tile" to rasterKeyLabel(key), "cause" to label, "bytes" to bytes, "atNanos" to at))
    }

    /** One allocator reclaim this owner was asked to serve, before it decides what to drop. */
    fun reclaimRequested(incomingOwnerId: String?, incomingTag: String?, incomingPriority: String,
                         targetBytes: Long, leaseCount: Int, droppable: Int) {
        val recorder = recorderProvider() ?: return
        recorder.residency(mapOf("layer" to layer, "ownerId" to ownerId(), "event" to "reclaim-requested",
            "incomingOwnerId" to incomingOwnerId, "incomingTag" to incomingTag, "incomingPriority" to incomingPriority,
            "targetBytes" to targetBytes, "leaseCount" to leaseCount, "droppableKeyCount" to droppable, "atNanos" to clock()))
    }

    fun describe(key: Any): Map<String, Any?> {
        val residency = synchronized(byKey) { byKey[key] } ?: return mapOf("tile" to rasterKeyLabel(key), "seen" to false)
        return mapOf("tile" to rasterKeyLabel(key), "seen" to true, "admittedAtNanos" to residency.admittedAtNanos,
            "removedAtNanos" to residency.removedAtNanos, "removalCause" to residency.removalCause)
    }

    companion object {
        const val MAX_KEYS = 4096
        /** Missing target keys described per frame and layer; the rest are only counted. */
        const val MAX_DESCRIBED_KEYS = 32

        fun reclaimCause(incomingOwnerId: String?, incomingPriority: String) =
            "reclaim:${incomingOwnerId ?: "unknown"}:$incomingPriority"
    }
}

/** Compact, stable label of a raster key for joining tasks, residency events and frames. */
internal fun rasterKeyLabel(key: Any): String = when (key) {
    is com.lavacrafter.notes.ink.pdf.PdfHighTileKey ->
        "pdf:n${key.identity.noteId}:p${key.identity.pageIndex}:s${key.scaleBucketId.rasterScale}:${key.tileX},${key.tileY}"
    is com.lavacrafter.notes.ink.pdf.PdfRasterKey -> "pdf:n${key.identity.noteId}:p${key.identity.pageIndex}:base"
    is com.lavacrafter.notes.ink.history.HistoryHighKey -> key.pageIdentity.let { page ->
        "ink:n${page.content.noteId}:p${page.pageId}:c${page.content.contentRevision}:s${key.scaleBucket.rasterScale}:${key.tileX},${key.tileY}"
    }
    is com.lavacrafter.notes.ink.history.HistoryBaseKey -> key.pageIdentity.let { page ->
        "ink:n${page.content.noteId}:p${page.pageId}:c${page.content.contentRevision}:base:s${key.rasterScale.rasterScale}"
    }
    else -> "unknown:${key.javaClass.simpleName}"
}
