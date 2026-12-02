// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.image

import android.os.SystemClock

/** Read-only image renderer state for debug and instrumentation correctness checks. */
data class ImageRenderDebugSnapshot(
    val noteId: Long,
    val branchId: String,
    val motionState: String,
    val anchorGeneration: Long,
    val demandRevision: Long,
    val visibleImageCount: Int,
    val missingVisibleImageCount: Int,
    val belowQualityFloorVisibleCount: Int,
    val minimumVisibleEffectiveDensity: Float?,
    val maximumTargetDimensionPx: Int?,
    val minimumPresentedDimensionPx: Int?,
    val queuedCount: Int,
    val renderingKeyPresent: Boolean,
    val observedUptimeMs: Long = SystemClock.elapsedRealtime(),
)

/** Bounded publication history; snapshots never influence renderer decisions. */
object ImageRenderDebugDiagnostics {
    const val MIN_VISIBLE_EFFECTIVE_DENSITY = 0.85f
    private const val MAX_SNAPSHOT_HISTORY = 512
    private val lock = Any()
    private val latest = LinkedHashMap<String, ImageRenderDebugSnapshot>()
    private val history = ArrayDeque<ImageRenderDebugSnapshot>()

    fun publish(snapshot: ImageRenderDebugSnapshot) = synchronized(lock) {
        latest["${snapshot.noteId}:${snapshot.branchId}"] = snapshot
        history.addLast(snapshot)
        while (history.size > MAX_SNAPSHOT_HISTORY) history.removeFirst()
    }

    fun latestForNote(noteId: Long): ImageRenderDebugSnapshot? = synchronized(lock) {
        latest.values.filter { it.noteId == noteId }.maxByOrNull(ImageRenderDebugSnapshot::observedUptimeMs)
    }

    fun snapshotsForNote(noteId: Long): List<ImageRenderDebugSnapshot> = synchronized(lock) {
        history.filter { it.noteId == noteId }
    }

    fun clear() = synchronized(lock) {
        latest.clear()
        history.clear()
    }
}
