package com.lavacrafter.notes.ink.pdf

import com.lavacrafter.notes.ink.ScrollDirection
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal data class PdfViewportContext(
    val noteId: Long,
    val currentCanvasPageIndex: Int,
    val scrollDirection: ScrollDirection,
    val isFastScrolling: Boolean,
    val isInteracting: Boolean,
    val stableRenderScale: Float,
    val generation: Long,
    val lastUpdatedUptimeMs: Long,
)

internal data class PdfCacheBudgetConfig(
    val totalBudgetBytes: Int,
    val lowQualityBudgetBytes: Int,
    val mediumQualityBudgetBytes: Int,
    val nearHighQualityBudgetBytes: Int,
    val highQualityBudgetBytes: Int,
    val isHighMemoryDevice: Boolean,
)

internal data class PdfCachedSnapshotMetadata(
    val requestClass: PdfRenderRequestClass,
    val visible: Boolean,
    val nearVisible: Boolean,
    val viewportId: Long = 0L,
    val generation: Long = 0L,
) {
    val speculative: Boolean
        get() = requestClass == PdfRenderRequestClass.NEARBY_PREFETCH
}

internal data class PdfProcessMemoryUsage(
    val pdfResidentBytes: Long,
    val inFlightBytes: Long,
    val retiredPdfBytes: Long,
    val historyBytes: Long,
) {
    val totalBytes: Long
        get() = listOf(pdfResidentBytes, inFlightBytes, retiredPdfBytes, historyBytes)
            .fold(0L) { total, bytes ->
                if (bytes < 0L || total > Long.MAX_VALUE - bytes) Long.MAX_VALUE else total + bytes
            }
}

/** Pure retention, hard-ceiling, and pressure-concurrency decisions. */
internal object PdfRenderMemoryPolicy {
    private const val PRESSURE_CONCURRENCY_RATIO = 0.75

    fun retentionRank(metadata: PdfCachedSnapshotMetadata?, visibleLease: Boolean): Int = when {
        visibleLease -> 4
        metadata?.visible == true -> 3
        metadata?.requestClass == PdfRenderRequestClass.IDLE_GUARD_BAND -> 1
        metadata?.speculative == true -> 0
        else -> 2
    }

    fun canReserve(
        usage: PdfProcessMemoryUsage,
        incomingBytes: Long,
        hardCeilingBytes: Long,
    ): Boolean {
        if (incomingBytes < 0L || hardCeilingBytes < 0L) return false
        val current = usage.totalBytes
        return current <= hardCeilingBytes && incomingBytes <= hardCeilingBytes - current
    }

    fun canAdmitVisibleHighOverSoftBudget(
        currentHighBytes: Long,
        incomingBytes: Long,
        highSoftBudgetBytes: Long,
        usageBeforeIncoming: PdfProcessMemoryUsage,
        hardCeilingBytes: Long,
    ): Boolean {
        if (currentHighBytes < 0L || incomingBytes < 0L || highSoftBudgetBytes < 0L) return false
        val exceedsSoftBudget = currentHighBytes > highSoftBudgetBytes ||
            incomingBytes > highSoftBudgetBytes - currentHighBytes.coerceAtMost(highSoftBudgetBytes)
        return exceedsSoftBudget && canReserve(usageBeforeIncoming, incomingBytes, hardCeilingBytes)
    }

    fun maxActiveRenders(usage: PdfProcessMemoryUsage, hardCeilingBytes: Long): Int {
        if (hardCeilingBytes <= 0L) return 1
        return if (usage.totalBytes.toDouble() / hardCeilingBytes >= PRESSURE_CONCURRENCY_RATIO) 1 else 2
    }
}

/** Pure cache-budget and queue decisions; Pdfium execution remains in the coordinator. */
internal object PdfRenderQueuePolicy {
    private const val DEFAULT_CACHE_BUDGET_DIVISOR = 4
    private const val HIGH_MEMORY_CACHE_BUDGET_DIVISOR = 3
    private const val DEFAULT_MAX_CACHE_MB = 256L
    private const val HIGH_MEMORY_MAX_CACHE_MB = 384L
    private const val HIGH_MEMORY_THRESHOLD_MB = 256
    private const val MIN_CACHE_MB = 32L

    val comparator: Comparator<PdfRenderJob> = compareByDescending<PdfRenderJob> { it.priority }
        .thenByDescending { it.generation }
        .thenBy { it.distanceToViewport }
        .thenByDescending { it.directionBias }
        .thenBy { it.enqueuedAtUptimeMs }

    fun shouldReplaceQueuedJob(existing: PdfRenderJob, incoming: PdfRenderJob): Boolean {
        if (incoming.request.visible && !existing.request.visible && incoming.generation >= existing.generation) {
            return true
        }
        return existing.priority < incoming.priority || existing.generation < incoming.generation
    }

    fun canLaunch(requestClass: PdfRenderRequestClass, activePrefetchCount: Int): Boolean {
        return requestClass != PdfRenderRequestClass.NEARBY_PREFETCH || activePrefetchCount == 0
    }

    /** A bitmap that cannot fit in its own cache bucket must never be rendered. */
    fun canAdmitSnapshot(widthPx: Int, heightPx: Int, bucketMaxSizeBytes: Int): Boolean {
        if (widthPx <= 0 || heightPx <= 0 || bucketMaxSizeBytes <= 0) return false
        return estimatedBitmapBytes(widthPx, heightPx) <= bucketMaxSizeBytes.toLong()
    }

    /** Final admission check for decoded bitmaps whose allocation may differ from the request estimate. */
    fun canAdmitSnapshot(byteCount: Int, bucketMaxSizeBytes: Int): Boolean {
        return byteCount >= 0 && byteCount <= bucketMaxSizeBytes
    }

    /**
     * Nearby prefetch must not evict an already-present fallback just to warm a less
     * certain page. Existing bytes are discounted because a replacement is not an
     * additional resident bitmap.
     */
    fun canInsertWithoutEviction(
        currentBytes: Long,
        existingBytes: Long,
        incomingBytes: Long,
        maxBytes: Long,
    ): Boolean {
        if (currentBytes < 0L || existingBytes < 0L || incomingBytes < 0L || maxBytes < 0L) {
            return false
        }
        if (existingBytes > currentBytes) return false
        val retainedBytes = currentBytes - existingBytes
        if (retainedBytes > maxBytes) return false
        // Subtraction avoids overflowing retainedBytes + incomingBytes.
        return incomingBytes <= maxBytes - retainedBytes
    }

    fun shouldFallbackToLow(status: PdfSnapshotRequestStatus): Boolean {
        return status == PdfSnapshotRequestStatus.REJECTED || status == PdfSnapshotRequestStatus.COOLDOWN
    }

    private fun estimatedBitmapBytes(widthPx: Int, heightPx: Int): Long {
        return widthPx.toLong() * heightPx.toLong() * 4L
    }

    /**
     * A MEDIUM whole-page fallback is only useful if it is likely to finish while
     * the current page remains visible.  This is deliberately pure so the deadline
     * stays testable independently of the coordinator's queue implementation.
     */
    fun shouldAdmitMediumMotionFallback(
        estimatedRenderMs: Double,
        queuedAndActiveCount: Int,
        pagesPerSecond: Float,
    ): Boolean {
        val dwellDeadlineMs = if (pagesPerSecond > 0.05f) {
            (750.0 / pagesPerSecond).coerceIn(75.0, 450.0)
        } else {
            450.0
        }
        val estimatedCompletionMs = estimatedRenderMs.coerceAtLeast(0.0) *
            (queuedAndActiveCount.coerceAtLeast(0) + 1)
        return estimatedCompletionMs <= dwellDeadlineMs
    }

    fun matchesViewportCancellation(
        job: PdfRenderJob,
        noteId: Long?,
        viewportId: Long?,
        includeForeground: Boolean,
    ): Boolean {
        val request = job.request
        if (request.quality != PdfRenderQuality.HIGH || request.isWholePage) return false
        if (noteId != null && request.identity.noteId != noteId) return false
        if (viewportId != null && request.viewportId != viewportId) return false
        return includeForeground || request.requestClass == PdfRenderRequestClass.NEARBY_PREFETCH
    }

    fun resolveCacheBudgetConfig(memoryClassMb: Int, totalBudgetOverrideBytes: Int? = null): PdfCacheBudgetConfig {
        val normalizedMemoryClassMb = memoryClassMb.coerceAtLeast(MIN_CACHE_MB.toInt())
        val highMemoryDevice = normalizedMemoryClassMb >= HIGH_MEMORY_THRESHOLD_MB
        val divisor = if (highMemoryDevice) HIGH_MEMORY_CACHE_BUDGET_DIVISOR else DEFAULT_CACHE_BUDGET_DIVISOR
        val maxCacheMb = if (highMemoryDevice) HIGH_MEMORY_MAX_CACHE_MB else DEFAULT_MAX_CACHE_MB
        val computedTotalBudgetBytes = max(
            MIN_CACHE_MB * 1024L * 1024L,
            min(maxCacheMb * 1024L * 1024L, (normalizedMemoryClassMb.toLong() * 1024L * 1024L) / divisor),
        ).toInt()
        val totalBudgetBytes = totalBudgetOverrideBytes?.coerceAtLeast(16 * 1024 * 1024) ?: computedTotalBudgetBytes
        val minimumBucketBytes = min(8 * 1024 * 1024, totalBudgetBytes / 8)
        val lowBudgetBytes = max(minimumBucketBytes, (totalBudgetBytes * 0.15f).roundToInt())
        val mediumBudgetBytes = max(minimumBucketBytes, (totalBudgetBytes * 0.15f).roundToInt())
        val nearHighBudgetBytes = max(minimumBucketBytes, (totalBudgetBytes * 0.15f).roundToInt())
        val highBudgetBytes = max(minimumBucketBytes, totalBudgetBytes - lowBudgetBytes - mediumBudgetBytes - nearHighBudgetBytes)
        return PdfCacheBudgetConfig(
            totalBudgetBytes,
            lowBudgetBytes,
            mediumBudgetBytes,
            nearHighBudgetBytes,
            highBudgetBytes,
            highMemoryDevice,
        )
    }

    fun dropReason(job: PdfRenderJob, context: PdfViewportContext?): String? {
        context ?: return null
        if (job.request.quality == PdfRenderQuality.HIGH && !job.request.isWholePage) {
            return when {
                job.generation < context.generation &&
                    PdfHighQualityMotionCancellationPolicy.shouldCancelForNewViewportGeneration(job) ->
                    "stale_generation"
                job.request.requestClass == PdfRenderRequestClass.NEARBY_PREFETCH && job.distanceToViewport > 1f ->
                    "high_prefetch_too_far(distance=${job.distanceToViewport},max=1.0)"
                else -> null
            }
        }
        if (job.request.quality == PdfRenderQuality.NEAR_HIGH && !job.request.isWholePage) {
            return when {
                context.isFastScrolling -> "near_high_too_fast"
                job.distanceToViewport > 3f -> "near_high_too_far(distance=${job.distanceToViewport},max=3.0)"
                else -> null
            }
        }
        if (job.request.quality == PdfRenderQuality.MEDIUM) {
            if (job.request.isWholePage && job.request.visible) {
                return null
            }
            val maxDistance = if (context.isFastScrolling) 8f else 4f
            return if (job.distanceToViewport > maxDistance) "medium_too_far(distance=${job.distanceToViewport},max=$maxDistance)" else null
        }
        if (job.request.quality == PdfRenderQuality.LOW) {
            if (job.request.isWholePage && job.request.visible) {
                return null
            }
            if (job.distanceToViewport > 8f) {
                return "low_too_far(distance=${job.distanceToViewport},max=8.0)"
            }
        }
        return null
    }

    fun jobsToDrop(jobs: Collection<PdfRenderJob>, maximumRetained: Int): List<PdfRenderJob> {
        if (jobs.size <= maximumRetained) return emptyList()
        return jobs.sortedWith(comparator).drop(maximumRetained.coerceAtLeast(0))
    }
}

/**
 * A pan may invalidate the exact viewport generation several times per second.
 * Visible HIGH work that was already admitted is still useful for the overlapping
 * portion of the new viewport, so moving cancels speculative work only.  Zoom has
 * separate scale-unsettled handling and is not routed through this policy.
 */
internal object PdfHighQualityMotionCancellationPolicy {
    fun shouldCancelForNewViewportGeneration(job: PdfRenderJob): Boolean {
        if (job.request.quality != PdfRenderQuality.HIGH || job.request.isWholePage) return false
        return !job.request.visible || job.request.requestClass != PdfRenderRequestClass.VISIBLE_FOREGROUND
    }
}
