// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

/** Bounded, read-only bootstrap timing. Only the Profile bridge instantiates this probe. */
internal class ProfileBranchLoadProbe(private val clock: () -> Long, private val capacity: Int = 16) {
    private val rows = linkedMapOf<Long, Map<String, Any?>>()
    private var nextId = 0L
    private var evicted = 0L

    init { require(capacity > 0) }

    @Synchronized fun begin(noteId: Long): Long {
        if (rows.size == capacity) {
            rows.remove(rows.keys.first())
            evicted++
        }
        val id = ++nextId
        rows[id] = mapOf("operationId" to id, "noteId" to noteId, "startedAtNanos" to clock(),
            "stage" to "queued-io")
        return id
    }

    @Synchronized fun stage(id: Long, stage: String) {
        val before = rows[id] ?: return
        rows[id] = before + mapOf("stage" to stage, "stageAtNanos" to clock())
    }

    @Synchronized fun finish(id: Long, failed: Boolean) {
        val before = rows[id] ?: return
        rows[id] = before + mapOf("stage" to if (failed) "failed-or-cancelled" else "completed",
            "finishedAtNanos" to clock())
    }

    @Synchronized fun snapshot(noteId: Long): Map<String, Any?> = mapOf(
        "observedAtNanos" to clock(), "evictedCount" to evicted,
        "operations" to rows.values.filter { it["noteId"] == noteId }.map { it.toMap() })

    @Synchronized fun clear() { rows.clear(); evicted = 0L }
}
