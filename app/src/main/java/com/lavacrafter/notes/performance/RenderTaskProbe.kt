package com.lavacrafter.notes.performance

import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong

/** Observational only. This never alters a queue, retries work, invalidates UI, or reserves memory. */
internal class RenderTaskProbe(private val layer: String, initialOwner: String,
    private val recorderProvider: () -> CanvasMeasurementRecorder? = { CanvasPerformanceMetrics.measurement },
    private val clock: () -> Long = { SystemClock.elapsedRealtimeNanos() }) {
    @Volatile var ownerId = initialOwner
    private data class Attempt(val id: Long, val revision: Long, val owner: String, val estimatedBytes: Long = 0L, val workClass: String? = null)
    private val attempts = linkedMapOf<Any, Attempt>()
    @Volatile var runningEstimatedBytes: Long = 0L
        private set
    @Volatile var demandPublishedAtNanos: Long? = null
        private set
    companion object { private val sequence = AtomicLong() }

    @Synchronized fun demand(revision: Long) {
        val recorder = recorderProvider() ?: return
        val publishedAt = clock()
        recorder.task(layer, ownerId, revision, 0, "demand", timestampNanos = publishedAt)
        demandPublishedAtNanos = publishedAt
    }
    /** True while a measurement recorder is installed (Profile builds only); diagnostics are computed only then. */
    val isRecording: Boolean get() = recorderProvider() != null

    private val lastPendingEvidence = HashMap<Any, Map<String, Any?>>()

    /**
     * Phase 8B §15 diagnostic: a bounded mutation is still waiting after a presentation of [pageKey] was acknowledged.
     * Recorded only when that page's evidence changes, so a stuck transition costs a handful of records per page,
     * not one per frame. The comparison is per page: with two visible pages a single "last evidence" alternates
     * between them, never matches and records every frame.
     */
    @Synchronized fun transitionPending(pageKey: Any, revision: Long, mutationKind: String, evidence: Map<String, Any?>) {
        val recorder = recorderProvider() ?: return
        if (lastPendingEvidence[pageKey] == evidence) return
        lastPendingEvidence[pageKey] = evidence
        recorder.task(layer, ownerId, revision, 0, "transition-pending", timestampNanos = clock(),
            evidence = evidence + mapOf("mutationKind" to mutationKind))
    }

    /** A bounded mutation's repair ended: the fallbacks are retired and every visible HIGH tile of the new content is displayed. */
    @Synchronized fun transitionFinished(revision: Long, mutationKind: String) {
        val recorder = recorderProvider() ?: return
        lastPendingEvidence.clear()
        recorder.task(layer, ownerId, revision, 0, "transition-finished", timestampNanos = clock(),
            evidence = mapOf("mutationKind" to mutationKind))
    }
    @Synchronized fun queued(key: Any, revision: Long, bytes: Long, workClass: String? = null) {
        val recorder = recorderProvider() ?: return
        if (key in attempts) return
        if (attempts.size >= 4096) { recorder.noteOverflow(); return }
        val attempt = Attempt(sequence.incrementAndGet(), revision, ownerId, bytes, workClass)
        attempts[key] = attempt
        recorder.task(layer, ownerId, revision, attempt.id, "queued", bytes = bytes, workClass = workClass,
            evidence = mapOf("tile" to rasterKeyLabel(key)))
    }
    @Synchronized fun event(key: Any, revision: Long, stage: String, failureReason: String? = null, bytes: Long? = null,
                            evidence: Map<String, Any?> = emptyMap()) {
        val recorder = recorderProvider() ?: return
        val attempt = attempts[key] ?: Attempt(sequence.incrementAndGet(), revision, ownerId).also { attempts[key] = it }
        if (stage == "raster-start") runningEstimatedBytes = bytes ?: attempt.estimatedBytes
        if (stage == "raster-end") runningEstimatedBytes = 0L
        recorder.task(layer, attempt.owner, revision, attempt.id, stage, clock(), failureReason, bytes, attempt.workClass,
            evidence + mapOf("queuedDemandRevision" to attempt.revision))
    }
    @Synchronized fun notificationToken(key: Any, revision: Long): RenderNotificationToken? =
        attempts[key]?.let { RenderNotificationToken(layer, it.owner, revision, it.id) }
    @Synchronized fun finish(key: Any, revision: Long, stage: String, failureReason: String? = null, bytes: Long? = null) {
        event(key, revision, stage, failureReason, bytes)
        attempts.remove(key)
    }
    @Synchronized fun retain(keys: Set<*>, revision: Long) {
        val discarded = attempts.keys.filter { it !in keys }
        discarded.forEach { finish(it, revision, "stale", "removed-before-start-or-in-flight") }
    }
    @Synchronized fun closeAttempt(key: Any) { attempts.remove(key) }
}

internal data class RenderNotificationToken(val layer: String, val owner: String, val revision: Long, val taskId: Long) {
    fun record(stage: String) { CanvasPerformanceMetrics.measurement?.task(layer, owner, revision, taskId, stage) }
}

/** Synchronous resource-ready callbacks only. The bridge captures the token before async dispatch. */
internal object RenderNotificationProbe {
    private val active = ThreadLocal<RenderNotificationToken?>()
    fun current(): RenderNotificationToken? = active.get()
    fun <T> trace(token: RenderNotificationToken?, block: () -> T): T {
        if (token == null) return block()
        val previous = active.get()
        active.set(token)
        try { return block() } finally { if (previous == null) active.remove() else active.set(previous) }
    }
}

internal object NativeRasterProbe {
    private val callback = ThreadLocal<((String, Map<String, Any?>) -> Unit)?>()
    private val owner = ThreadLocal<String?>()
    fun ownerId(): String? = owner.get()
    fun <T> trace(probe: RenderTaskProbe, key: Any, revision: Long, block: () -> T): T {
        if (CanvasPerformanceMetrics.measurement == null) return block()
        callback.set { stage, evidence -> probe.event(key, revision, stage,
            evidence = if (stage == "output-allocated") evidence + mapOf("region" to rasterRegion(key)) else evidence) }
        owner.set(probe.notificationToken(key, revision)?.owner ?: probe.ownerId)
        try { return block() } finally { callback.remove(); owner.remove() }
    }
    fun event(stage: String, evidence: Map<String, Any?> = emptyMap()) { callback.get()?.invoke(stage, evidence) }

    private fun rasterRegion(key: Any): Map<String, Any?> {
        return when (key) {
            is com.lavacrafter.notes.ink.pdf.PdfRasterKey -> {
                val high = key as? com.lavacrafter.notes.ink.pdf.PdfHighTileKey
                mapOf("kind" to if (high == null) "page-base" else "high-tile", "noteId" to key.identity.noteId,
                    "pageIndex" to key.identity.pageIndex, "sourcePath" to key.sourceRevision.canonicalPath,
                    "sourceLength" to key.sourceRevision.fileLength, "sourceModified" to key.sourceRevision.lastModified,
                    "tileX" to high?.tileX, "tileY" to high?.tileY, "rasterScale" to high?.scaleBucketId?.rasterScale)
            }
            is com.lavacrafter.notes.ink.history.HistoryRasterKey -> {
                val page = key.pageIdentity
                val high = key as? com.lavacrafter.notes.ink.history.HistoryHighKey
                val base = key as? com.lavacrafter.notes.ink.history.HistoryBaseKey
                mapOf("kind" to if (high == null) "page-base" else "high-tile", "noteId" to page.content.noteId,
                    "pageId" to page.pageId, "pageIndex" to page.pageIndex, "contentRevision" to page.content.contentRevision,
                    "geometryRevision" to page.content.geometrySignature,
                    "tileX" to high?.tileX, "tileY" to high?.tileY,
                    "rasterScale" to (high?.scaleBucket ?: base?.rasterScale)?.rasterScale)
            }
            else -> mapOf("kind" to "unknown")
        }
    }
}
