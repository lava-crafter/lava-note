package com.lavacrafter.notes.ink.pdf

import java.util.PriorityQueue
import java.util.concurrent.atomic.AtomicLong

internal data class PdfRasterQueueJob(
    val request: PdfSimpleRasterRequest,
    val priority: PdfSimpleRasterPriority,
    val demandRevision: Long,
    val sequence: Long,
) {
    val key: PdfRasterKey get() = request.key
}

/** One deduplicating priority queue. A key can have at most one queued job. */
internal class PdfRasterQueue {
    private val sequence = AtomicLong(0L)
    private val byKey = LinkedHashMap<PdfRasterKey, PdfRasterQueueJob>()
    private val jobs = PriorityQueue<PdfRasterQueueJob>(
        compareBy<PdfRasterQueueJob> { it.priority.order }
            .thenByDescending { it.demandRevision }
            .thenBy { it.sequence },
    )

    fun offer(
        request: PdfSimpleRasterRequest,
        priority: PdfSimpleRasterPriority,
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

    fun contains(key: PdfRasterKey): Boolean = key in byKey

    fun remove(key: PdfRasterKey): PdfRasterQueueJob? {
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
    fun keys(): Set<PdfRasterKey> = byKey.keys.toSet()
    fun size(): Int = byKey.size

    fun clear() {
        byKey.clear()
        jobs.clear()
    }
}

internal object PdfSimpleDemandScheduler {
    fun missing(
        required: Set<PdfRasterKey>,
        cached: Set<PdfRasterKey>,
        queued: Set<PdfRasterKey>,
        rendering: Set<PdfRasterKey>,
    ): Set<PdfRasterKey> = required - cached - queued - rendering
}
