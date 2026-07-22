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
        return existing.priority < incoming.priority || existing.generation < incoming.generation
    }

    fun canLaunch(requestClass: PdfRenderRequestClass, activePrefetchCount: Int): Boolean {
        return requestClass != PdfRenderRequestClass.NEARBY_PREFETCH || activePrefetchCount == 0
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
        val minimumBucketBytes = min(1024 * 1024, totalBudgetBytes / 32)
        val lowBudgetBytes = max(8 * 1024 * 1024, (totalBudgetBytes * 0.20f).roundToInt())
        val mediumBudgetBytes = max(8 * 1024 * 1024, (totalBudgetBytes * 0.35f).roundToInt())
        // NEAR_HIGH is retained only as a compatibility bucket while callers are
        // migrated; the 3587f7d render path never schedules it.
        val nearHighBudgetBytes = minimumBucketBytes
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
                job.generation < context.generation -> "stale_generation"
                context.isFastScrolling -> "fast_scrolling"
                context.isInteracting -> "interacting"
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
            val maxDistance = if (context.isFastScrolling) 8f else 4f
            return if (job.distanceToViewport > maxDistance) "medium_too_far(distance=${job.distanceToViewport},max=$maxDistance)" else null
        }
        if (job.request.quality == PdfRenderQuality.LOW) {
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
