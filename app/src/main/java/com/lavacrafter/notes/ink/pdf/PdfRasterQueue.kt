// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.pdf

import java.util.PriorityQueue
import java.util.concurrent.atomic.AtomicLong

internal data class PdfRasterQueueJob(
    val request: PdfRasterRequest,
    val priority: PdfRasterPriority,
    val demandRevision: Long,
    val sequence: Long,
) {
    val key: PdfHighTileKey get() = request.key
}

/** One deduplicating priority queue. A key can have at most one queued job. */
internal class PdfRasterQueue {
    private val sequence = AtomicLong(0L)
    private val byKey = LinkedHashMap<PdfHighTileKey, PdfRasterQueueJob>()
    private val jobs = PriorityQueue<PdfRasterQueueJob>(
        compareBy<PdfRasterQueueJob> { it.priority.order }
            .thenByDescending { it.demandRevision }
            .thenBy { it.sequence },
    )

    fun offer(
        request: PdfRasterRequest,
        priority: PdfRasterPriority,
        demandRevision: Long,
    ): Boolean {
        val existing = byKey[request.key]
        if (existing != null &&
            existing.priority.order <= priority.order &&
            existing.demandRevision >= demandRevision &&
            existing.request == request
        ) {
            return false
        }
        if (existing != null) jobs.remove(existing)
        val job = PdfRasterQueueJob(request, priority, demandRevision, sequence.incrementAndGet())
        byKey[request.key] = job
        jobs += job
        return true
    }

    fun poll(): PdfRasterQueueJob? {
        while (jobs.isNotEmpty()) {
            val job = jobs.poll() ?: return null
            if (byKey.remove(job.key, job)) return job
        }
        return null
    }

    fun contains(key: PdfHighTileKey): Boolean = key in byKey

    fun remove(key: PdfHighTileKey): PdfRasterQueueJob? {
        val removed = byKey.remove(key) ?: return null
        jobs.remove(removed)
        return removed
    }

    fun removeIf(predicate: (PdfRasterQueueJob) -> Boolean): Int {
        val removed = byKey.values.filter(predicate)
        removed.forEach {
            byKey.remove(it.key)
            jobs.remove(it)
        }
        return removed.size
    }

    fun any(predicate: (PdfRasterQueueJob) -> Boolean): Boolean = byKey.values.any(predicate)
    fun keys(): Set<PdfHighTileKey> = byKey.keys.toSet()
    fun size(): Int = byKey.size

    fun clear() {
        byKey.clear()
        jobs.clear()
    }
}

internal object PdfDemandScheduler {
    fun missing(
        required: Set<PdfHighTileKey>,
        cached: Set<PdfHighTileKey>,
        queued: Set<PdfHighTileKey>,
        rendering: Set<PdfHighTileKey>,
    ): Set<PdfHighTileKey> = required - cached - queued - rendering
}
