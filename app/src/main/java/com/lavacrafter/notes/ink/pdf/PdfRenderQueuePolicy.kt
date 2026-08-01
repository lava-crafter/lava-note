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
    /** Identifies the viewport that supplied this context; 0 is the legacy global viewport. */
    val viewportId: Long = 0L,
)

/**
 * Admits queued or completed work across viewport generations only while its page-anchored cache
 * key remains useful near the current viewport. Source revision validation remains separate and
 * mandatory at coordinator admission points.
 */
internal object PdfGenerationRelevancePolicy {
    private const val VISIBLE_NEIGHBORHOOD_PAGES = 4
    private const val IDLE_GUARD_BAND_PAGES = 1

    fun accepts(
        request: PdfRenderRequest,
        jobGeneration: Long,
        currentViewport: PdfViewportContext?,
    ): Boolean = accepts(
        noteId = request.identity.noteId,
        canvasPageIndex = request.canvasPageIndex,
        viewportId = request.viewportId,
        quality = request.quality,
        requestClass = request.requestClass,
        jobGeneration = jobGeneration,
        currentViewport = currentViewport,
    )

    fun accepts(
        noteId: Long,
        canvasPageIndex: Int,
        viewportId: Long,
        quality: PdfRenderQuality,
        requestClass: PdfRenderRequestClass,
        jobGeneration: Long,
        currentViewport: PdfViewportContext?,
    ): Boolean {
        // Legacy/non-viewport requests are stable cache work, not viewport-bound work.
        if (viewportId == 0L) return true
        val viewport = currentViewport ?: return false
        if (viewport.viewportId != viewportId || viewport.noteId != noteId) return false
        if (jobGeneration == viewport.generation) return true
        if (jobGeneration > viewport.generation) return false
        return kotlin.math.abs(canvasPageIndex - viewport.currentCanvasPageIndex) <=
            maxDistance(quality, requestClass, viewport)
    }

    private fun maxDistance(
        quality: PdfRenderQuality,
        requestClass: PdfRenderRequestClass,
        viewport: PdfViewportContext,
    ): Int = when (requestClass) {
        PdfRenderRequestClass.VISIBLE_FOREGROUND,
        PdfRenderRequestClass.VISIBLE_FALLBACK,
        PdfRenderRequestClass.MOTION_REFINEMENT -> VISIBLE_NEIGHBORHOOD_PAGES
        PdfRenderRequestClass.IDLE_GUARD_BAND -> IDLE_GUARD_BAND_PAGES
        PdfRenderRequestClass.NEARBY_PREFETCH -> when (quality) {
            PdfRenderQuality.HIGH -> 1
            PdfRenderQuality.NEAR_HIGH -> 3
            PdfRenderQuality.MEDIUM -> if (viewport.isFastScrolling) 8 else 4
            PdfRenderQuality.LOW -> 8
        }
    }
}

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
    val canvasPageIndex: Int = 0,
) {
    val speculative: Boolean
        get() = requestClass.isSpeculative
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

    fun canAdmitVisibleNearHighOverSoftBudget(
        currentNearHighBytes: Long,
        incomingBytes: Long,
        nearHighSoftBudgetBytes: Long,
        hasPresentedVisibleCoverage: Boolean,
        usageBeforeIncoming: PdfProcessMemoryUsage,
        hardCeilingBytes: Long,
    ): Boolean {
        if (!hasPresentedVisibleCoverage) return false
        return canAdmitVisibleHighOverSoftBudget(
            currentHighBytes = currentNearHighBytes,
            incomingBytes = incomingBytes,
            highSoftBudgetBytes = nearHighSoftBudgetBytes,
            usageBeforeIncoming = usageBeforeIncoming,
            hardCeilingBytes = hardCeilingBytes,
        )
    }

    fun maxActiveRenders(usage: PdfProcessMemoryUsage, hardCeilingBytes: Long): Int {
        if (hardCeilingBytes <= 0L) return 1
        return if (usage.totalBytes.toDouble() / hardCeilingBytes >= PRESSURE_CONCURRENCY_RATIO) 1 else 2
    }
}

/** Pure victim selection for NEAR_HIGH's soft-budget working set. */
internal object PdfNearHighAdmissionPolicy {
    fun isExactCurrentGenerationBootstrap(
        metadataVisible: Boolean,
        cachedGeneration: Long,
        currentGeneration: Long?,
        hasPublishedCurrentHighDemand: Boolean,
    ): Boolean = metadataVisible && currentGeneration == cachedGeneration && !hasPublishedCurrentHighDemand

    fun isCurrentSpatialDemand(
        key: PdfBitmapCacheKey,
        currentHighRequestKeys: Collection<PdfBitmapCacheKey>,
    ): Boolean {
        if (key.isWholePage) return false
        val keyRect = PdfPageTileCoverageResolver.rectFor(key)
        return currentHighRequestKeys.any { requestKey ->
            requestKey.quality == PdfRenderQuality.HIGH &&
                !requestKey.isWholePage &&
                requestKey.identity == key.identity &&
                requestKey.sourceRevision == key.sourceRevision &&
                PdfPageTileCoverageResolver.rectFor(requestKey).intersection(keyRect) != null
        }
    }

    fun ordinaryVictims(
        cachedKeys: Collection<PdfBitmapCacheKey>,
        protectedKeys: Set<PdfBitmapCacheKey>,
        isCurrentSpatialDemand: (PdfBitmapCacheKey) -> Boolean,
        isExactCurrentGenerationBootstrap: (PdfBitmapCacheKey) -> Boolean,
    ): List<PdfBitmapCacheKey> = cachedKeys.filter { key ->
        key !in protectedKeys &&
            !isCurrentSpatialDemand(key) &&
            !isExactCurrentGenerationBootstrap(key)
    }

    fun permitsVisibleOverSoftGrowth(
        incomingIsCurrentSpatialDemand: Boolean,
        incomingIsExactCurrentGenerationBootstrap: Boolean,
        hasCurrentOrPresentedCoverage: Boolean,
    ): Boolean = (incomingIsCurrentSpatialDemand || incomingIsExactCurrentGenerationBootstrap) &&
        (hasCurrentOrPresentedCoverage || incomingIsExactCurrentGenerationBootstrap)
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

    /** A visible demand must not inherit speculative cache admission from the same raster key. */
    fun shouldSupersedeInFlightJob(existing: PdfRenderJob, incoming: PdfRenderJob): Boolean {
        return incoming.request.visible &&
            !existing.request.visible &&
            existing.request.requestClass in setOf(
                PdfRenderRequestClass.NEARBY_PREFETCH,
                PdfRenderRequestClass.IDLE_GUARD_BAND,
            )
    }

    fun canLaunch(requestClass: PdfRenderRequestClass, activeSpeculativeCount: Int): Boolean {
        return !requestClass.isSpeculative || activeSpeculativeCount == 0
    }

    /**
     * HIGH's soft cache budget is an admission target, not a raster concurrency limit.  Visible
     * HIGH admission can evict an older tile, while the hard process ceiling and in-flight bitmap
     * budget still protect allocations.  Only an already-over-budget cache keeps the emergency
     * single-render fallback.
     */
    fun maxActiveRendersForHighBudget(
        processLimit: Int,
        highCacheBytes: Long,
        highBudgetBytes: Int,
    ): Int = if (highCacheBytes > highBudgetBytes) {
        1
    } else {
        processLimit.coerceAtLeast(1)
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

    /** Speculative work is constrained by its quality's soft budget, not cache capacity. */
    fun speculativeLimitBytes(quality: PdfRenderQuality, softBudgetBytes: Int, physicalMaxBytes: Int): Long {
        if (softBudgetBytes < 0 || physicalMaxBytes < 0) return 0L
        return when (quality) {
            PdfRenderQuality.LOW,
            PdfRenderQuality.MEDIUM,
            PdfRenderQuality.NEAR_HIGH,
            PdfRenderQuality.HIGH -> minOf(softBudgetBytes, physicalMaxBytes).toLong()
        }
    }

    /** Overflow-safe ARGB_8888 estimate used for pre-render cache admission. */
    fun estimatedBitmapBytes(widthPx: Int, heightPx: Int): Long {
        if (widthPx <= 0 || heightPx <= 0) return Long.MAX_VALUE
        val width = widthPx.toLong()
        val height = heightPx.toLong()
        if (width > Long.MAX_VALUE / height) return Long.MAX_VALUE
        val pixels = width * height
        return if (pixels > Long.MAX_VALUE / 4L) Long.MAX_VALUE else pixels * 4L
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
        return includeForeground || request.requestClass.isSpeculative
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
        if (!PdfGenerationRelevancePolicy.accepts(job.request, job.generation, context)) {
            return "stale_generation"
        }
        // A retained stale job was measured against its former viewport. Re-score its
        // distance against the current viewport so work that became nearby can finish.
        val distance = if (job.request.viewportId != 0L && job.generation < context.generation) {
            kotlin.math.abs(job.request.canvasPageIndex - context.currentCanvasPageIndex).toFloat()
        } else {
            job.distanceToViewport
        }
        if (job.request.quality == PdfRenderQuality.HIGH && !job.request.isWholePage) {
            return when {
                job.request.requestClass == PdfRenderRequestClass.NEARBY_PREFETCH && distance > 1f ->
                    "high_prefetch_too_far(distance=$distance,max=1.0)"
                else -> null
            }
        }
        if (job.request.quality == PdfRenderQuality.NEAR_HIGH && !job.request.isWholePage) {
            return when {
                context.isFastScrolling -> "near_high_too_fast"
                distance > 3f -> "near_high_too_far(distance=$distance,max=3.0)"
                else -> null
            }
        }
        if (job.request.quality == PdfRenderQuality.MEDIUM) {
            if (job.request.isWholePage && job.request.visible) {
                return null
            }
            val maxDistance = if (context.isFastScrolling) 8f else 4f
            return if (distance > maxDistance) "medium_too_far(distance=$distance,max=$maxDistance)" else null
        }
        if (job.request.quality == PdfRenderQuality.LOW) {
            if (job.request.isWholePage && job.request.visible) {
                return null
            }
            if (distance > 8f) {
                return "low_too_far(distance=$distance,max=8.0)"
            }
        }
        return null
    }

    fun jobsToDrop(jobs: Collection<PdfRenderJob>, maximumRetained: Int): List<PdfRenderJob> {
        if (jobs.size <= maximumRetained) return emptyList()
        val protectedForegroundFirst = Comparator<PdfRenderJob> { first, second ->
            val firstRank = if (first.request.visible &&
                first.request.quality == PdfRenderQuality.HIGH &&
                !first.request.isWholePage &&
                first.request.requestClass == PdfRenderRequestClass.VISIBLE_FOREGROUND
            ) 1 else 0
            val secondRank = if (second.request.visible &&
                second.request.quality == PdfRenderQuality.HIGH &&
                !second.request.isWholePage &&
                second.request.requestClass == PdfRenderRequestClass.VISIBLE_FOREGROUND
            ) 1 else 0
            if (firstRank != secondRank) secondRank - firstRank else comparator.compare(first, second)
        }
        return jobs.sortedWith(protectedForegroundFirst).drop(maximumRetained.coerceAtLeast(0))
    }
}
