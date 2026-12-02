// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import java.util.PriorityQueue
import java.util.concurrent.atomic.AtomicLong

internal data class HistoryRasterQueueJob(
    val request: HistoryRasterRequest,
    val demandRevision: Long,
    val sequence: Long,
) {
    val key: HistoryRasterKey get() = request.key
}

/** One deduplicating queue; a guard request can be promoted without duplicating raster work. */
internal class HistoryRasterQueue {
    private val sequence = AtomicLong(0L)
    private val byKey = LinkedHashMap<HistoryRasterKey, HistoryRasterQueueJob>()
    private val jobs = PriorityQueue<HistoryRasterQueueJob>(
        compareBy<HistoryRasterQueueJob> { it.request.priority.order }
            .thenByDescending { it.demandRevision }
            .thenBy { it.sequence },
    )

    fun offer(request: HistoryRasterRequest, demandRevision: Long): Boolean {
        val existing = byKey[request.key]
        if (existing != null && existing.request.priority.order <= request.priority.order &&
            existing.demandRevision >= demandRevision
        ) return false
        if (existing != null) jobs.remove(existing)
        val job = HistoryRasterQueueJob(request, demandRevision, sequence.incrementAndGet())
        byKey[request.key] = job
        jobs += job
        return true
    }

    fun poll(): HistoryRasterQueueJob? {
        while (jobs.isNotEmpty()) {
            val job = jobs.poll() ?: return null
            if (byKey.remove(job.key, job)) return job
        }
        return null
    }

    fun contains(key: HistoryRasterKey): Boolean = key in byKey

    fun removeIf(predicate: (HistoryRasterQueueJob) -> Boolean) {
        byKey.values.filter(predicate).forEach { job ->
            byKey.remove(job.key)
            jobs.remove(job)
        }
    }

    fun clear() {
        byKey.clear()
        jobs.clear()
    }

    fun size(): Int = byKey.size
}
