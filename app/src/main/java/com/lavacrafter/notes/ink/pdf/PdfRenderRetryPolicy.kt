package com.lavacrafter.notes.ink.pdf

import android.graphics.Bitmap
import kotlin.math.min

internal sealed interface PdfRenderRetryDirective {
    data object DoNotRetry : PdfRenderRetryDirective
    data class RetryAfter(val delayMs: Long) : PdfRenderRetryDirective
    data object RetryWithSmallerTilesNow : PdfRenderRetryDirective
    data object RecomputeWorkingSetNow : PdfRenderRetryDirective
}

/** Pure retry decisions. The coordinator owns timers and current-viewport validation. */
internal object PdfRenderRetryPolicy {
    private const val BASE_DELAY_MS = 2_000L
    private const val MAX_DELAY_MS = 30_000L
    private val tileSizeSteps = intArrayOf(1024, 768, 512, 384, 256, 192, 128)
    private const val MAX_RETRY_ATTEMPTS = 5

    fun isExhausted(attempt: Int): Boolean = attempt >= MAX_RETRY_ATTEMPTS

    fun directive(reason: PdfRenderFailureReason, attempt: Int): PdfRenderRetryDirective {
        return when (reason) {
            PdfRenderFailureReason.OUT_OF_MEMORY -> PdfRenderRetryDirective.RetryWithSmallerTilesNow
            PdfRenderFailureReason.CACHE_PROTECTED_BUDGET -> PdfRenderRetryDirective.RecomputeWorkingSetNow
            PdfRenderFailureReason.RENDER_ERROR,
            PdfRenderFailureReason.CACHE_HARD_CEILING,
            PdfRenderFailureReason.CACHE_NO_SPACE,
            PdfRenderFailureReason.CACHE_TOO_LARGE -> PdfRenderRetryDirective.RetryAfter(backoffDelayMs(attempt))
            PdfRenderFailureReason.INVALID_SOURCE_OR_PAGE,
            PdfRenderFailureReason.STALE_OR_CANCELED,
            PdfRenderFailureReason.CACHE_SPECULATIVE_NO_SPACE -> PdfRenderRetryDirective.DoNotRetry
        }
    }

    fun directive(
        reason: PdfSnapshotRejectionReason,
        attempt: Int,
    ): PdfRenderRetryDirective = when (reason) {
        PdfSnapshotRejectionReason.CACHE_BUDGET,
        PdfSnapshotRejectionReason.HARD_CEILING -> if (attempt >= MAX_RETRY_ATTEMPTS) {
            PdfRenderRetryDirective.DoNotRetry
        } else {
            PdfRenderRetryDirective.RetryAfter(backoffDelayMs(attempt))
        }

        // Queue pruning is backpressure, not a render failure.  The next completion/UI planning
        // pass will retry the still-missing visible demand; scheduling a timer for every pruned
        // candidate only recreates the same queue storm.
        PdfSnapshotRejectionReason.QUEUE_PRUNED -> PdfRenderRetryDirective.DoNotRetry

        PdfSnapshotRejectionReason.BITMAP_TOO_LARGE -> PdfRenderRetryDirective.DoNotRetry
        PdfSnapshotRejectionReason.BACKEND_DISABLED,
        PdfSnapshotRejectionReason.SOURCE_MISSING,
        PdfSnapshotRejectionReason.SOURCE_REVISION_CHANGED,
        PdfSnapshotRejectionReason.STALE_GENERATION,
        PdfSnapshotRejectionReason.SOURCE_INVALID -> PdfRenderRetryDirective.DoNotRetry
    }

    fun backoffDelayMs(attempt: Int): Long {
        val shift = attempt.coerceIn(0, 4)
        return min(MAX_DELAY_MS, BASE_DELAY_MS shl shift)
    }

    fun splitForRetry(request: PdfRenderRequest, minimumEdgePx: Int = 128): List<PdfRenderRequest> {
        if (request.isWholePage || (request.widthPx <= minimumEdgePx && request.heightPx <= minimumEdgePx)) {
            return emptyList()
        }
        val xCuts = cuts(request.widthPx, minimumEdgePx)
        val yCuts = cuts(request.heightPx, minimumEdgePx)
        if (xCuts.size == 1 && yCuts.size == 1) return emptyList()
        val scale = request.actualScaleBucket.coerceAtLeast(0.001f)
        return buildList {
            var top = 0
            yCuts.forEach { height ->
                var left = 0
                xCuts.forEach { width ->
                    add(
                        request.copy(
                            widthPx = width,
                            heightPx = height,
                            offsetX = request.offsetX - left,
                            offsetY = request.offsetY - top,
                            pageLocalLeft = request.pageLocalLeft + left / scale,
                            pageLocalTop = request.pageLocalTop + top / scale,
                            // The final viewport demand is unchanged by allocation-sized splitting.
                            requiredScaleBucket = request.requiredScaleBucket,
                        ),
                    )
                    left += width
                }
                top += height
            }
        }
    }

    fun tileSizeCeilingFor(children: Collection<PdfRenderRequest>): Int {
        val largestChildEdge = children.maxOfOrNull { maxOf(it.widthPx, it.heightPx) } ?: return tileSizeSteps.last()
        return tileSizeSteps.firstOrNull { it <= largestChildEdge } ?: tileSizeSteps.last()
    }

    private fun cuts(size: Int, minimumEdgePx: Int): List<Int> {
        if (size <= minimumEdgePx) return listOf(size)
        val first = size / 2
        return listOf(first, size - first)
    }
}

internal object PdfRenderRetryDemandPolicy {
    fun isCurrentVisibleDemand(
        request: PdfRenderRequest,
        generation: Long,
        context: PdfViewportContext?,
    ): Boolean = request.visible && request.viewportId != 0L && context != null &&
        context.generation == generation && context.noteId == request.identity.noteId
}

internal object PdfBackendRenderResultPolicy {
    fun discardIfStale(
        result: PdfBackendRenderResult,
        isCurrent: Boolean,
    ): PdfBackendRenderResult {
        if (isCurrent) return result
        (result as? PdfBackendRenderResult.Success)?.bitmap?.recycleIfNeeded()
        return PdfBackendRenderResult.StaleOrCanceled
    }

    private fun Bitmap.recycleIfNeeded() {
        if (!isRecycled) recycle()
    }
}
