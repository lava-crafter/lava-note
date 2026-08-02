package com.lavacrafter.notes.ink

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class HistoryViewportMotion(
    val velocityX: Float,
    val velocityY: Float,
    val sampleAgeMs: Long,
) {
    val isReliable: Boolean
        get() = velocityX.isFinite() && velocityY.isFinite() &&
            sampleAgeMs in 0..MAX_RELIABLE_SAMPLE_AGE_MS &&
            hypot(velocityX.toDouble(), velocityY.toDouble()) >= MIN_RELIABLE_SPEED

    val directionBucket: Int
        get() {
            if (!isReliable) return 0
            val radians = atan2(velocityY.toDouble(), velocityX.toDouble())
            return ((radians / (Math.PI / 4.0)).roundToInt() + 8) % 8 + 1
        }

    companion object {
        val Unreliable = HistoryViewportMotion(0f, 0f, Long.MAX_VALUE)
        private const val MAX_RELIABLE_SAMPLE_AGE_MS = 250L
        private const val MIN_RELIABLE_SPEED = 1.0
    }
}

internal data class HistoryPrefetchRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f

    fun intersectionArea(other: HistoryPrefetchRect): Float {
        val overlapWidth = (min(right, other.right) - max(left, other.left)).coerceAtLeast(0f)
        val overlapHeight = (min(bottom, other.bottom) - max(top, other.top)).coerceAtLeast(0f)
        return overlapWidth * overlapHeight
    }

    /** True when this rectangle owns any positive-area region outside [inner]. */
    internal fun hasAreaOutside(inner: HistoryPrefetchRect): Boolean {
        val intersection = intersectionArea(inner)
        return width * height - intersection > 0.0001f
    }
}

internal data class HistoryPrefetchPage(
    val pageId: Long,
    val rect: HistoryPrefetchRect,
)

internal data class HistoryPrefetchCandidate<T>(
    val value: T,
    val id: HistoryPrefetchTileId,
    val centerX: Float,
    val centerY: Float,
    val hasInk: Boolean,
    val exactCurrent: Boolean,
)

internal data class HistoryPrefetchTileId(
    val pageId: Long,
    val scaleBucketBits: Int,
    val tileX: Int,
    val tileY: Int,
)

internal enum class HistoryPrefetchPriority {
    VisibleExact,
    ZoomOutNearCoverage,
    ZoomOutMinimumOverview,
    ZoomOutProgressiveCoverage,
    CurrentScaleCoverage,
    DirectionalHigh,
    ZoomSafetyVisible,
    CurrentPageHigh,
    SamePageFallback,
    FarLow,
}

enum class HistoryPrefetchInteractionHint {
    PostPanOrFling,
    PostZoom,
    Idle,
}

enum class HistoryPrefetchThermalLevel {
    Normal,
    Moderate,
    Severe,
}

data class HistoryPrefetchEnvironment(
    val runtimeActive: Boolean = true,
    val powerSaveMode: Boolean = false,
    val thermalLevel: HistoryPrefetchThermalLevel = HistoryPrefetchThermalLevel.Normal,
)

internal object HistoryPrefetchExecutionPolicy {
    fun allowedPriorities(environment: HistoryPrefetchEnvironment): Set<HistoryPrefetchPriority> {
        if (!environment.runtimeActive) return emptySet()
        if (environment.thermalLevel == HistoryPrefetchThermalLevel.Severe) {
            return setOf(HistoryPrefetchPriority.VisibleExact)
        }
        if (environment.powerSaveMode) {
            return setOf(
                HistoryPrefetchPriority.VisibleExact,
                HistoryPrefetchPriority.DirectionalHigh,
            )
        }
        if (environment.thermalLevel == HistoryPrefetchThermalLevel.Moderate) {
            return setOf(
                HistoryPrefetchPriority.VisibleExact,
                HistoryPrefetchPriority.DirectionalHigh,
            )
        }
        return HistoryPrefetchPriority.entries.toSet()
    }
}

internal object HistoryTilePrefetchPlanner {
    fun directionalPrefetchRect(
        viewport: HistoryPrefetchRect,
        documentBounds: HistoryPrefetchRect,
        motion: HistoryViewportMotion,
    ): HistoryPrefetchRect {
        if (!motion.isReliable) {
            return clamp(
                HistoryPrefetchRect(
                    viewport.left - viewport.width * 0.5f,
                    viewport.top - viewport.height * 0.5f,
                    viewport.right + viewport.width * 0.5f,
                    viewport.bottom + viewport.height * 0.5f,
                ),
                documentBounds,
            )
        }
        val magnitude = hypot(motion.velocityX.toDouble(), motion.velocityY.toDouble()).coerceAtLeast(0.001)
        val directionX = (motion.velocityX / magnitude).toFloat()
        val directionY = (motion.velocityY / magnitude).toFloat()
        val forwardX = directionX * viewport.width
        val forwardY = directionY * viewport.height
        val backwardX = -directionX * viewport.width * 0.25f
        val backwardY = -directionY * viewport.height * 0.25f
        return clamp(
            HistoryPrefetchRect(
                left = min(viewport.left, min(viewport.left + forwardX, viewport.left + backwardX)),
                top = min(viewport.top, min(viewport.top + forwardY, viewport.top + backwardY)),
                right = max(viewport.right, max(viewport.right + forwardX, viewport.right + backwardX)),
                bottom = max(viewport.bottom, max(viewport.bottom + forwardY, viewport.bottom + backwardY)),
            ),
            documentBounds,
        )
    }

    fun <T> filterAndRankDirectional(
        candidates: Collection<HistoryPrefetchCandidate<T>>,
        viewport: HistoryPrefetchRect,
        motion: HistoryViewportMotion,
        targetLimit: Int,
    ): List<HistoryPrefetchCandidate<T>> {
        val filtered = candidates.asSequence()
            .filter { it.hasInk }
            .filterNot { it.exactCurrent }
            .toList()
        val ranked = if (motion.isReliable) {
            val magnitude = hypot(motion.velocityX.toDouble(), motion.velocityY.toDouble()).coerceAtLeast(0.001)
            val directionX = motion.velocityX / magnitude
            val directionY = motion.velocityY / magnitude
            filtered.sortedWith(
                compareByDescending<HistoryPrefetchCandidate<T>> { candidate ->
                    (candidate.centerX - viewport.centerX) * directionX +
                        (candidate.centerY - viewport.centerY) * directionY
                }.thenBy { candidate ->
                    squaredDistance(candidate.centerX, candidate.centerY, viewport.centerX, viewport.centerY)
                }
            )
        } else {
            filtered.sortedBy { candidate ->
                squaredDistance(candidate.centerX, candidate.centerY, viewport.centerX, viewport.centerY)
            }
        }
        return ranked.take(targetLimit.coerceAtLeast(0))
    }

    fun selectCurrentPage(
        pages: Collection<HistoryPrefetchPage>,
        viewport: HistoryPrefetchRect,
    ): Long? {
        return pages.minWithOrNull(
            compareByDescending<HistoryPrefetchPage> { it.rect.intersectionArea(viewport) }
                .thenBy { squaredDistance(it.rect.centerX, it.rect.centerY, viewport.centerX, viewport.centerY) }
        )?.pageId
    }

    fun <T> filterMissingBeforeLimit(
        candidates: Collection<HistoryPrefetchCandidate<T>>,
        targetLimit: Int,
    ): List<HistoryPrefetchCandidate<T>> {
        return candidates.asSequence()
            .filter { it.hasInk }
            .filterNot { it.exactCurrent }
            .take(targetLimit.coerceAtLeast(0))
            .toList()
    }

    private fun clamp(rect: HistoryPrefetchRect, bounds: HistoryPrefetchRect): HistoryPrefetchRect {
        return HistoryPrefetchRect(
            left = rect.left.coerceIn(bounds.left, bounds.right),
            top = rect.top.coerceIn(bounds.top, bounds.bottom),
            right = rect.right.coerceIn(bounds.left, bounds.right),
            bottom = rect.bottom.coerceIn(bounds.top, bounds.bottom),
        )
    }

    private fun squaredDistance(x1: Float, y1: Float, x2: Float, y2: Float): Double {
        val dx = (x1 - x2).toDouble()
        val dy = (y1 - y2).toDouble()
        return dx * dx + dy * dy
    }
}

internal data class HistoryPrefetchSessionKey(
    val viewportGeneration: Long,
    val contentRevision: Long,
    val settledScaleBucketBits: Int,
    val minimumReachableScaleBits: Int,
    val currentPageId: Long?,
    val sceneGeneration: Long = 0L,
)

internal data class HistoryPrefetchSliceResult(
    val selectedCount: Int,
    val renderedCount: Int,
    val exactCoverageAdded: Int,
    val sameOrHigherTierEvictedCount: Int,
    val missingBefore: Int,
    val missingAfter: Int,
    val timeExpired: Boolean,
    val blockedByCacheProtection: Boolean,
    val hasMoreCandidates: Boolean,
) {
    val netProgress: Int get() = exactCoverageAdded - sameOrHigherTierEvictedCount
}

internal class HistoryTilePrefetchSession<T>(
    val key: HistoryPrefetchSessionKey,
    candidatesByPriority: Map<HistoryPrefetchPriority, List<T>>,
    private val idOf: (T) -> HistoryPrefetchTileId,
    val startedUptimeMs: Long,
    totalWorkLimit: Int? = null,
) {
    private val candidates = HistoryPrefetchPriority.entries.associateWith { priority ->
        candidatesByPriority[priority].orEmpty()
    }
    private val cursors = HistoryPrefetchPriority.entries.associateWith { 0 }.toMutableMap()
    private val visited = linkedSetOf<HistoryPrefetchTileId>()
    private val stoppedPriorities = linkedSetOf<HistoryPrefetchPriority>()
    private val consecutiveNoProgressBatchCounts = HistoryPrefetchPriority.entries
        .associateWith { 0 }
        .toMutableMap()
    private val effectiveTotalWorkLimit = totalWorkLimit
        ?: candidates.values.sumOf { it.size }.coerceAtLeast(1)
    private var lastServedP1Priority: HistoryPrefetchPriority? = null
    var totalRenderedTileCount: Int = 0
        private set
    var stopped: Boolean = false
        private set
    var stopReason: String? = null
        private set

    fun nextCandidate(
        priority: HistoryPrefetchPriority,
        isStillMissing: (T) -> Boolean,
    ): T? {
        if (stopped || priority in stoppedPriorities || visited.size >= effectiveTotalWorkLimit) {
            if (visited.size >= effectiveTotalWorkLimit) {
                stopped = true
                stopReason = "total-work-limit"
            }
            return null
        }
        val priorityCandidates = candidates.getValue(priority)
        var cursor = cursors.getValue(priority)
        while (cursor < priorityCandidates.size) {
            val candidate = priorityCandidates[cursor]
            cursor += 1
            cursors[priority] = cursor
            if (!visited.add(idOf(candidate))) continue
            if (isStillMissing(candidate)) return candidate
        }
        return null
    }

    /**
     * Returns a candidate to this session after a transient admission failure.
     *
     * A cache admission decision happens after [nextCandidate] because it needs the fully
     * resolved tile bitmap size. Do not let that temporary pressure make required coverage look
     * complete for the lifetime of this otherwise-stable session.
     */
    fun retryCandidate(priority: HistoryPrefetchPriority, candidate: T) {
        val priorityCandidates = candidates.getValue(priority)
        val cursor = cursors.getValue(priority)
        if (cursor == 0 || idOf(priorityCandidates[cursor - 1]) != idOf(candidate)) return
        cursors[priority] = cursor - 1
        visited.remove(idOf(candidate))
    }

    fun hasRemaining(priority: HistoryPrefetchPriority): Boolean {
        return !stopped && priority !in stoppedPriorities &&
            cursors.getValue(priority) < candidates.getValue(priority).size
    }

    fun remainingCount(priority: HistoryPrefetchPriority): Int {
        if (stopped || priority in stoppedPriorities) return 0
        return (candidates.getValue(priority).size - cursors.getValue(priority)).coerceAtLeast(0)
    }

    fun stopPriority(
        priority: HistoryPrefetchPriority,
        stopSession: Boolean = false,
        reason: String = "priority-stopped",
    ) {
        stoppedPriorities += priority
        stopReason = "$reason:$priority"
        if (stopSession) {
            stopped = true
        }
    }

    fun recordSlice(priority: HistoryPrefetchPriority, result: HistoryPrefetchSliceResult) {
        totalRenderedTileCount += result.renderedCount
        if (priority == HistoryPrefetchPriority.DirectionalHigh ||
            priority == HistoryPrefetchPriority.ZoomSafetyVisible
        ) {
            lastServedP1Priority = priority
        }
        val previousNoProgressCount = consecutiveNoProgressBatchCounts.getValue(priority)
        val noProgressCount = if (result.blockedByCacheProtection) {
            previousNoProgressCount
        } else if (result.selectedCount > 0 && result.netProgress <= 0) {
            previousNoProgressCount + 1
        } else if (result.netProgress > 0) {
            0
        } else {
            previousNoProgressCount
        }
        consecutiveNoProgressBatchCounts[priority] = noProgressCount
        if (noProgressCount >= MAX_CONSECUTIVE_NO_PROGRESS_BATCHES) {
            stopPriority(priority, reason = "no-progress")
        }
        if (visited.size >= effectiveTotalWorkLimit) {
            stopped = true
            stopReason = "total-work-limit"
        }
    }

    fun consecutiveNoProgressBatchCount(priority: HistoryPrefetchPriority): Int =
        consecutiveNoProgressBatchCounts.getValue(priority)

    fun isPriorityStopped(priority: HistoryPrefetchPriority): Boolean = priority in stoppedPriorities

    fun hasPendingWork(allowedPriorities: Set<HistoryPrefetchPriority>): Boolean =
        !stopped && allowedPriorities.any(::hasRemaining)

    fun stopIfNoRemainingWork() {
        if (!HistoryPrefetchPriority.entries.any(::hasRemaining)) {
            if (!stopped && stopReason == null) stopReason = "complete"
            stopped = true
        }
    }

    /** Environment policy may temporarily exclude work; do not treat that as session completion. */
    fun stopIfNoPendingWork(@Suppress("UNUSED_PARAMETER") allowedPriorities: Set<HistoryPrefetchPriority>) {
        stopIfNoRemainingWork()
    }

    fun orderedNonVisiblePriorities(preferredP1Priority: HistoryPrefetchPriority): List<HistoryPrefetchPriority> {
        require(
            preferredP1Priority == HistoryPrefetchPriority.DirectionalHigh ||
                preferredP1Priority == HistoryPrefetchPriority.ZoomSafetyVisible
        )
        val otherP1Priority = if (preferredP1Priority == HistoryPrefetchPriority.DirectionalHigh) {
            HistoryPrefetchPriority.ZoomSafetyVisible
        } else {
            HistoryPrefetchPriority.DirectionalHigh
        }
        val p1Priorities = if (lastServedP1Priority == preferredP1Priority) {
            listOf(otherP1Priority, preferredP1Priority)
        } else {
            listOf(preferredP1Priority, otherP1Priority)
        }
        val coveragePriorities = listOf(
            HistoryPrefetchPriority.ZoomOutNearCoverage,
            HistoryPrefetchPriority.ZoomOutMinimumOverview,
            HistoryPrefetchPriority.ZoomOutProgressiveCoverage,
            HistoryPrefetchPriority.CurrentScaleCoverage,
        ).filter(::hasRemaining)
        return coveragePriorities + p1Priorities + listOf(
            HistoryPrefetchPriority.SamePageFallback,
            HistoryPrefetchPriority.CurrentPageHigh,
            HistoryPrefetchPriority.FarLow,
        )
    }

    fun visitedCount(): Int = visited.size

    private companion object {
        private const val MAX_CONSECUTIVE_NO_PROGRESS_BATCHES = 3
    }
}
