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
    const val TILE_SIZE_PX: Int = 2048

    fun tilesForVisiblePage(
        visiblePageLocal: PdfPageTileRect,
        pageWidthPoints: Float,
        pageHeightPoints: Float,
        renderScale: Float,
    ): List<PdfPageTile> {
        val scale = renderScale.coerceAtLeast(0.001f)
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
        var tileTop = (topPx / TILE_SIZE_PX) * TILE_SIZE_PX
        while (tileTop < bottomPx) {
            val tileBottom = min(tileTop + TILE_SIZE_PX, pageHeightPx)
            var tileLeft = (leftPx / TILE_SIZE_PX) * TILE_SIZE_PX
            while (tileLeft < rightPx) {
                val tileRight = min(tileLeft + TILE_SIZE_PX, pageWidthPx)
                tiles += PdfPageTile(tileLeft, tileTop, tileRight, tileBottom, scale)
                tileLeft += TILE_SIZE_PX
            }
            tileTop += TILE_SIZE_PX
        }
        return tiles
    }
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
    ): PdfHighQualityCoverage {
        val targetRect = rectFor(target)
        val covered = candidates.asSequence()
            .filter { key ->
                key.identity == target.identity &&
                    key.quality == PdfRenderQuality.HIGH &&
                    !key.isWholePage &&
                    key.scaleBucket >= target.scaleBucket
            }
            .mapNotNull { key -> targetRect.intersection(rectFor(key))?.let { PdfSnapshotCoverage(key, it) } }
            .toList()
        var uncovered = listOf(targetRect)
        covered.forEach { coverage ->
            uncovered = uncovered.flatMap { subtract(it, coverage.region) }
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
