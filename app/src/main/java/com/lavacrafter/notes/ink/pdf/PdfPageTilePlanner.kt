package com.lavacrafter.notes.ink.pdf

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Page-local geometry used for PDF tiles and cache coverage. */
internal data class PdfPageTileRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    fun intersection(other: PdfPageTileRect): PdfPageTileRect? {
        val result = PdfPageTileRect(
            left = max(left, other.left),
            top = max(top, other.top),
            right = min(right, other.right),
            bottom = min(bottom, other.bottom),
        )
        return result.takeIf { it.width > 0f && it.height > 0f }
    }
}

/** A fixed pixel-grid tile. Its identity does not depend on the viewport edge. */
internal data class PdfPageTile(
    val leftPx: Int,
    val topPx: Int,
    val rightPx: Int,
    val bottomPx: Int,
    val renderScale: Float,
) {
    val widthPx: Int get() = rightPx - leftPx
    val heightPx: Int get() = bottomPx - topPx

    fun pageLocalRect(): PdfPageTileRect = PdfPageTileRect(
        left = leftPx / renderScale,
        top = topPx / renderScale,
        right = rightPx / renderScale,
        bottom = bottomPx / renderScale,
    )
}

/**
 * Creates a page-anchored grid rather than slicing at the moving viewport edge.
 * Keeping the grid below the bitmap dimension ceiling also keeps each cache key stable.
 */
internal object PdfPageTilePlanner {
    const val DEFAULT_TILE_SIZE_PX: Int = 1024
    const val MIN_TILE_SIZE_PX: Int = 128

    fun tilesForVisiblePage(
        visiblePageLocal: PdfPageTileRect,
        pageWidthPoints: Float,
        pageHeightPoints: Float,
        renderScale: Float,
        tileSizePx: Int = DEFAULT_TILE_SIZE_PX,
    ): List<PdfPageTile> {
        val scale = renderScale.coerceAtLeast(0.001f)
        val tileEdge = tileSizePx.coerceAtLeast(MIN_TILE_SIZE_PX)
        val pageWidthPx = ceil(pageWidthPoints.coerceAtLeast(0f) * scale).toInt()
        val pageHeightPx = ceil(pageHeightPoints.coerceAtLeast(0f) * scale).toInt()
        if (pageWidthPx <= 0 || pageHeightPx <= 0) return emptyList()

        val pageBounds = PdfPageTileRect(0f, 0f, pageWidthPoints, pageHeightPoints)
        val visible = visiblePageLocal.intersection(pageBounds) ?: return emptyList()
        val leftPx = floor(visible.left * scale).toInt().coerceIn(0, pageWidthPx)
        val topPx = floor(visible.top * scale).toInt().coerceIn(0, pageHeightPx)
        val rightPx = ceil(visible.right * scale).toInt().coerceIn(0, pageWidthPx)
        val bottomPx = ceil(visible.bottom * scale).toInt().coerceIn(0, pageHeightPx)
        if (rightPx <= leftPx || bottomPx <= topPx) return emptyList()

        val tiles = ArrayList<PdfPageTile>()
        var tileTop = (topPx / tileEdge) * tileEdge
        while (tileTop < bottomPx) {
            val tileBottom = min(tileTop + tileEdge, pageHeightPx)
            var tileLeft = (leftPx / tileEdge) * tileEdge
            while (tileLeft < rightPx) {
                val tileRight = min(tileLeft + tileEdge, pageWidthPx)
                tiles += PdfPageTile(tileLeft, tileTop, tileRight, tileBottom, scale)
                tileLeft += tileEdge
            }
            tileTop += tileEdge
        }
        return tiles
    }
}

internal data class PdfViewportWorkingSet(
    val requiredScale: Float,
    val actualScale: Float,
    val tileSizePx: Int,
    val estimatedBytes: Long,
    val exceedsBudgetShare: Boolean,
    val maxTileSubmissionsPerPass: Int,
)

internal object PdfViewportWorkingSetPolicy {
    // Preserve the established sizes first, then progressively reduce allocation size.
    private val candidateTileSizes = intArrayOf(1024, 768, 512, 384, 256, 192, 128)
    private const val TARGET_BUDGET_RATIO = 0.95f
    private const val BYTES_PER_PIXEL = 4L
    private const val DEFAULT_MAX_TILE_SUBMISSIONS_PER_PASS = 6

    fun resolve(
        visiblePageLocal: PdfPageTileRect,
        pageWidthPoints: Float,
        pageHeightPoints: Float,
        requestedRenderScale: Float,
        highQualityBudgetBytes: Int,
        visiblePageCount: Int,
        activeViewportCount: Int,
    ): PdfViewportWorkingSet {
        val viewportShare = highQualityBudgetBytes.toLong() /
            visiblePageCount.coerceAtLeast(1) /
            activeViewportCount.coerceAtLeast(1)
        val targetBytes = (viewportShare * TARGET_BUDGET_RATIO).toLong().coerceAtLeast(256L * 256L * BYTES_PER_PIXEL)
        val requestedScale = requestedRenderScale.coerceAtLeast(0.001f)
        candidateTileSizes.forEach { edge ->
            val bytes = estimateBytes(visiblePageLocal, pageWidthPoints, pageHeightPoints, requestedScale, edge)
            if (bytes <= targetBytes) {
                return PdfViewportWorkingSet(
                    requiredScale = requestedScale,
                    actualScale = requestedScale,
                    tileSizePx = edge,
                    estimatedBytes = bytes,
                    exceedsBudgetShare = false,
                    maxTileSubmissionsPerPass = DEFAULT_MAX_TILE_SUBMISSIONS_PER_PASS,
                )
            }
        }

        // Splitting a fixed viewport into smaller tiles does not materially reduce its raster
        // footprint. Once none of the candidate grids fits the target share, choosing the
        // absolute smallest estimate can still pick 128px at a grid boundary and turn a
        // modestly over-budget viewport into hundreds of tiles. Accept up to 25% raster
        // overhead to select the largest comparably efficient grid, then bound submissions.
        val estimatedBytesByEdge = candidateTileSizes.associateWith { edge ->
            estimateBytes(
                visiblePageLocal, pageWidthPoints, pageHeightPoints, requestedScale, edge,
            )
        }
        val minimumEstimatedBytes = estimatedBytesByEdge.values.minOrNull() ?: 0L
        val selectedEdge = candidateTileSizes.firstOrNull { edge ->
            estimatedBytesByEdge.getValue(edge) <= minimumEstimatedBytes * 5L / 4L
        } ?: candidateTileSizes.first()
        val requiredBytes = estimateBytes(
            visiblePageLocal, pageWidthPoints, pageHeightPoints, requestedScale, selectedEdge,
        )
        val submissionRatio = targetBytes.toDouble() / requiredBytes.coerceAtLeast(1L).toDouble()
        val largestTileBytes = estimateLargestTileBytes(
            visiblePageLocal, pageWidthPoints, pageHeightPoints, requestedScale, selectedEdge,
        ).coerceAtLeast(1L)
        val submissionsThatFitShare = (targetBytes / largestTileBytes).toInt().coerceAtLeast(1)
        return PdfViewportWorkingSet(
            requiredScale = requestedScale,
            actualScale = requestedScale,
            tileSizePx = selectedEdge,
            estimatedBytes = requiredBytes,
            exceedsBudgetShare = requiredBytes > targetBytes,
            maxTileSubmissionsPerPass = minOf(
                floor(DEFAULT_MAX_TILE_SUBMISSIONS_PER_PASS * submissionRatio)
                    .toInt()
                    .coerceIn(1, DEFAULT_MAX_TILE_SUBMISSIONS_PER_PASS),
                submissionsThatFitShare,
            ),
        )
    }

    private fun estimateBytes(
        visiblePageLocal: PdfPageTileRect,
        pageWidthPoints: Float,
        pageHeightPoints: Float,
        renderScale: Float,
        tileSizePx: Int,
    ): Long = PdfPageTilePlanner.tilesForVisiblePage(
        visiblePageLocal = visiblePageLocal,
        pageWidthPoints = pageWidthPoints,
        pageHeightPoints = pageHeightPoints,
        renderScale = renderScale,
        tileSizePx = tileSizePx,
    ).sumOf { tile -> tile.widthPx.toLong() * tile.heightPx.toLong() * BYTES_PER_PIXEL }

    private fun estimateLargestTileBytes(
        visiblePageLocal: PdfPageTileRect,
        pageWidthPoints: Float,
        pageHeightPoints: Float,
        renderScale: Float,
        tileSizePx: Int,
    ): Long = PdfPageTilePlanner.tilesForVisiblePage(
        visiblePageLocal = visiblePageLocal,
        pageWidthPoints = pageWidthPoints,
        pageHeightPoints = pageHeightPoints,
        renderScale = renderScale,
        tileSizePx = tileSizePx,
    ).maxOfOrNull { tile -> tile.widthPx.toLong() * tile.heightPx.toLong() * BYTES_PER_PIXEL } ?: 0L
}

internal data class PdfHighQualityCoverage(
    val coveredRegions: List<PdfSnapshotCoverage>,
    val uncoveredRegions: List<PdfPageTileRect>,
) {
    val isComplete: Boolean get() = uncoveredRegions.isEmpty()
}

internal data class PdfSnapshotCoverage(
    val cacheKey: PdfBitmapCacheKey,
    val region: PdfPageTileRect,
)

/** Pure union/subtraction resolver for composing cached high-quality tiles. */
internal object PdfPageTileCoverageResolver {
    fun resolve(
        target: PdfBitmapCacheKey,
        candidates: Collection<PdfBitmapCacheKey>,
        requiredScaleBucket: Float = target.actualScaleBucket,
        requireHighQualityRaster: Boolean = target.quality.usesHighQualityRaster,
    ): PdfHighQualityCoverage {
        val targetRect = rectFor(target)
        val eligibleCandidates = candidates.asSequence()
            .filter { key ->
                key.identity == target.identity &&
                    key.sourceRevision == target.sourceRevision &&
                    key.quality.rank >= target.quality.rank &&
                    (!requireHighQualityRaster || key.quality.usesHighQualityRaster) &&
                    !key.isWholePage &&
                    key.actualScaleBucket >= requiredScaleBucket
            }
            .toList()
        var uncovered = listOf(targetRect)
        val covered = ArrayList<PdfSnapshotCoverage>()
        eligibleCandidates
            .sortedWith(
                compareByDescending<PdfBitmapCacheKey> { it.actualScaleBucket }
                    .thenBy { it.offsetY }
                    .thenBy { it.offsetX }
                    .thenBy { it.widthPx }
                    .thenBy { it.heightPx },
            )
            .forEach { key ->
                val candidateRect = rectFor(key)
                val newlyCovered = uncovered.mapNotNull { region ->
                    region.intersection(candidateRect)?.let { PdfSnapshotCoverage(key, it) }
                }
                if (newlyCovered.isEmpty()) return@forEach
                covered += newlyCovered
                uncovered = uncovered.flatMap { subtract(it, candidateRect) }
            }
        return PdfHighQualityCoverage(covered, uncovered)
    }

    internal fun resolveCandidates(
        targetRegion: PdfPageTileRect,
        candidates: List<PdfCoverageCandidate>,
    ): PdfHighQualityCoverage {
        var uncovered = listOf(targetRegion)
        val covered = ArrayList<PdfSnapshotCoverage>()
        for (candidate in candidates) {
            if (uncovered.isEmpty()) break
            val key = candidate.snapshot.cacheKey
            val newlyCovered = uncovered.mapNotNull { region ->
                region.intersection(candidate.pageRegion)?.let { PdfSnapshotCoverage(key, it) }
            }
            if (newlyCovered.isEmpty()) continue
            covered += newlyCovered
            uncovered = uncovered.flatMap { subtract(it, candidate.pageRegion) }
        }
        return PdfHighQualityCoverage(covered, uncovered)
    }

    fun resolveAnyScale(
        targetRegion: PdfPageTileRect,
        candidates: Collection<PdfBitmapCacheKey>,
    ): PdfHighQualityCoverage {
        var uncovered = listOf(targetRegion)
        val covered = ArrayList<PdfSnapshotCoverage>()
        candidates.asSequence()
            .filter { it.quality == PdfRenderQuality.HIGH && !it.isWholePage }
            .sortedByDescending { it.scaleBucket }
            .forEach { key ->
                val candidateRect = rectFor(key)
                val newlyCovered = uncovered.mapNotNull { region ->
                    region.intersection(candidateRect)?.let { PdfSnapshotCoverage(key, it) }
                }
                if (newlyCovered.isEmpty()) return@forEach
                covered += newlyCovered
                uncovered = uncovered.flatMap { subtract(it, candidateRect) }
            }
        return PdfHighQualityCoverage(covered, uncovered)
    }

    /** Display-only composition: HIGH wins over NEAR_HIGH, both win over fallback. */
    fun resolvePresentedQuality(
        targetRegion: PdfPageTileRect,
        candidates: Collection<PdfBitmapCacheKey>,
    ): PdfHighQualityCoverage {
        var uncovered = listOf(targetRegion)
        val covered = ArrayList<PdfSnapshotCoverage>()
        candidates.asSequence()
            .filter { it.quality == PdfRenderQuality.HIGH || it.quality == PdfRenderQuality.NEAR_HIGH }
            .filterNot { it.isWholePage }
            .sortedWith(compareByDescending<PdfBitmapCacheKey> { it.quality.rank }.thenByDescending { it.actualScaleBucket })
            .forEach { key ->
                val newlyCovered = uncovered.mapNotNull { region ->
                    region.intersection(rectFor(key))?.let { PdfSnapshotCoverage(key, it) }
                }
                if (newlyCovered.isEmpty()) return@forEach
                covered += newlyCovered
                uncovered = uncovered.flatMap { subtract(it, rectFor(key)) }
            }
        return PdfHighQualityCoverage(covered, uncovered)
    }

    fun rectFor(key: PdfBitmapCacheKey): PdfPageTileRect {
        val scale = key.scaleBucket.coerceAtLeast(0.001f)
        return PdfPageTileRect(
            left = -key.offsetX / scale,
            top = -key.offsetY / scale,
            right = (key.widthPx - key.offsetX) / scale,
            bottom = (key.heightPx - key.offsetY) / scale,
        )
    }

    private fun subtract(source: PdfPageTileRect, coverage: PdfPageTileRect): List<PdfPageTileRect> {
        val overlap = source.intersection(coverage) ?: return listOf(source)
        return listOf(
            PdfPageTileRect(source.left, source.top, source.right, overlap.top),
            PdfPageTileRect(source.left, overlap.bottom, source.right, source.bottom),
            PdfPageTileRect(source.left, overlap.top, overlap.left, overlap.bottom),
            PdfPageTileRect(overlap.right, overlap.top, source.right, overlap.bottom),
        ).filter { it.width > 0f && it.height > 0f }
    }
}

internal val PdfRenderQuality.rank: Int
    get() = when (this) {
        PdfRenderQuality.LOW -> 0
        PdfRenderQuality.MEDIUM -> 1
        PdfRenderQuality.NEAR_HIGH -> 2
        PdfRenderQuality.HIGH -> 3
    }
