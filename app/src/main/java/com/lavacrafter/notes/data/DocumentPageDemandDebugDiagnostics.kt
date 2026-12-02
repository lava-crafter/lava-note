// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.os.SystemClock
import com.lavacrafter.notes.BuildConfig

/** Short debug-only record of page I/O, not a source of truth for rendering. */
data class DocumentPageDemandDebugSnapshot(
    val noteId: Long,
    val visiblePageIds: Set<Long>,
    val readyPageIds: Set<Long>,
    val motion: DocumentViewportMotion,
    val observedUptimeMs: Long,
)

object DocumentPageDemandDebugDiagnostics {
    private const val MAX_SNAPSHOTS = 128
    private val history = ArrayDeque<DocumentPageDemandDebugSnapshot>()

    @Synchronized
    fun publish(noteId: Long, visiblePageIds: Set<Long>, readyPageIds: Set<Long>, motion: DocumentViewportMotion) {
        if (!BuildConfig.DEBUG) return
        history.addLast(DocumentPageDemandDebugSnapshot(
            noteId, visiblePageIds.toSet(), readyPageIds.toSet(), motion, SystemClock.uptimeMillis(),
        ))
        while (history.size > MAX_SNAPSHOTS) history.removeFirst()
    }

    @Synchronized
    fun snapshotsForNote(noteId: Long): List<DocumentPageDemandDebugSnapshot> =
        if (BuildConfig.DEBUG) history.filter { it.noteId == noteId } else emptyList()

    @Synchronized
    fun clear() = history.clear()
}
