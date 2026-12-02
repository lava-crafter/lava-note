// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.pdf

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Pure planner for a fixed, page-anchored high-quality tile grid. */
internal object PdfTilePlanner {
    const val HIGH_TILE_EDGE_PX: Int = 512
    const val DEFAULT_HIGH_TILE_EDGE_PX: Int = HIGH_TILE_EDGE_PX

    fun plan(request: PdfTilePlannerRequest): PdfTilePlannerResult = plan(
        pageRect = request.pageRect,
        visiblePageRect = request.visiblePageRect,
        identity = request.identity,
        sourceRevision = request.sourceRevision,
        scaleBucketId = request.scaleBucketId,
        fixedTileEdgePx = request.fixedTileEdgePx,
        guardPolicy = request.guardPolicy,
        guardDirection = request.guardDirection,
    )

    fun plan(
        pageRect: PdfPageTileRect,
        visiblePageRect: PdfPageTileRect,
        identity: PdfPageIdentity,
        sourceRevision: PdfSourceRevision,
        scaleBucketId: PdfScaleBucketId,
        fixedTileEdgePx: Int = DEFAULT_HIGH_TILE_EDGE_PX,
        guardPolicy: PdfTileGuardPolicy = PdfTileGuardPolicy.NONE,
        guardDirection: PdfTileGuardDirection = PdfTileGuardDirection.NONE,
    ): PdfTilePlannerResult {
        require(fixedTileEdgePx > 0) { "fixedTileEdgePx must be positive" }
        require(guardPolicy.ringCount <= 1) { "Only one guard ring is supported" }
        if (!isValidRect(pageRect) || !isValidRect(visiblePageRect)) {
            return PdfTilePlannerResult(emptyList(), emptyList())
        }
        val grid = gridSize(pageRect, scaleBucketId, fixedTileEdgePx)
        val visible = pageRect.intersection(visiblePageRect)
            ?: return PdfTilePlannerResult(emptyList(), emptyList())
        if (grid.columns == 0 || grid.rows == 0) return PdfTilePlannerResult(emptyList(), emptyList())

        val leftPx = pixelCoordinate(
            visible.left - pageRect.left,
            scaleBucketId.rasterScale,
            grid.pageWidthPx,
            roundUp = false,
        )
        val topPx = pixelCoordinate(
            visible.top - pageRect.top,
            scaleBucketId.rasterScale,
            grid.pageHeightPx,
            roundUp = false,
        )
        val rightPx = pixelCoordinate(
            visible.right - pageRect.left,
            scaleBucketId.rasterScale,
            grid.pageWidthPx,
            roundUp = true,
        )
        val bottomPx = pixelCoordinate(
            visible.bottom - pageRect.top,
            scaleBucketId.rasterScale,
            grid.pageHeightPx,
            roundUp = true,
        )
        if (rightPx <= leftPx || bottomPx <= topPx) return PdfTilePlannerResult(emptyList(), emptyList())

        val firstX = leftPx / fixedTileEdgePx
        val lastX = (rightPx - 1) / fixedTileEdgePx
        val firstY = topPx / fixedTileEdgePx
        val lastY = (bottomPx - 1) / fixedTileEdgePx
        val visibleKeys = keysForRange(
            firstX, lastX, firstY, lastY, identity, sourceRevision, scaleBucketId, fixedTileEdgePx,
        )
        if (guardPolicy == PdfTileGuardPolicy.NONE) return PdfTilePlannerResult(visibleKeys, emptyList())

        val guards = ArrayList<PdfHighTileKey>()
        when (guardPolicy) {
            PdfTileGuardPolicy.NONE -> Unit
            PdfTileGuardPolicy.ONE_RING -> {
                for (tileY in max(0, firstY - 1)..min(grid.rows - 1, lastY + 1)) {
                    for (tileX in max(0, firstX - 1)..min(grid.columns - 1, lastX + 1)) {
                        if (tileX !in firstX..lastX || tileY !in firstY..lastY) {
                            guards += PdfHighTileKey(identity, sourceRevision, scaleBucketId, tileX, tileY, fixedTileEdgePx)
                        }
                    }
                }
            }
            PdfTileGuardPolicy.DIRECTIONAL_ONE_RING -> when (guardDirection) {
                PdfTileGuardDirection.NONE -> Unit
                PdfTileGuardDirection.TOP -> {
                    val tileY = firstY - 1
                    if (tileY >= 0) {
                        for (tileX in firstX..lastX) {
                            guards += PdfHighTileKey(identity, sourceRevision, scaleBucketId, tileX, tileY, fixedTileEdgePx)
                        }
                    }
                }
                PdfTileGuardDirection.BOTTOM -> {
                    val tileY = lastY + 1
                    if (tileY < grid.rows) {
                        for (tileX in firstX..lastX) {
                            guards += PdfHighTileKey(identity, sourceRevision, scaleBucketId, tileX, tileY, fixedTileEdgePx)
                        }
                    }
                }
            }
        }
        return PdfTilePlannerResult(visibleKeys, guards)
    }

    fun gridSize(
        pageRect: PdfPageTileRect,
        scaleBucketId: PdfScaleBucketId,
        fixedTileEdgePx: Int = DEFAULT_HIGH_TILE_EDGE_PX,
    ): PdfTileGridSize {
        require(fixedTileEdgePx > 0) { "fixedTileEdgePx must be positive" }
        if (!isValidRect(pageRect)) return PdfTileGridSize(0, 0, 0, 0)
        val widthPx = pixelDimension(pageRect.width, scaleBucketId.rasterScale)
        val heightPx = pixelDimension(pageRect.height, scaleBucketId.rasterScale)
        return PdfTileGridSize(
            columns = if (widthPx == 0) 0 else 1 + (widthPx - 1) / fixedTileEdgePx,
            rows = if (heightPx == 0) 0 else 1 + (heightPx - 1) / fixedTileEdgePx,
            pageWidthPx = widthPx,
            pageHeightPx = heightPx,
        )
    }

    /** Returns the clipped page-local rect for a key's fixed pixel-grid cell, or null if invalid. */
    fun tileRect(
        pageRect: PdfPageTileRect,
        scaleBucketId: PdfScaleBucketId,
        tileX: Int,
        tileY: Int,
        fixedTileEdgePx: Int = DEFAULT_HIGH_TILE_EDGE_PX,
    ): PdfPageTileRect? {
        if (!isValidRect(pageRect)) return null
        val grid = gridSize(pageRect, scaleBucketId, fixedTileEdgePx)
        if (tileX !in 0 until grid.columns || tileY !in 0 until grid.rows) return null
        val scale = scaleBucketId.rasterScale
        val left = pageRect.left + tileX.toFloat() * fixedTileEdgePx / scale
        val top = pageRect.top + tileY.toFloat() * fixedTileEdgePx / scale
        val rightPx = min((tileX.toLong() + 1L) * fixedTileEdgePx, grid.pageWidthPx.toLong())
        val bottomPx = min((tileY.toLong() + 1L) * fixedTileEdgePx, grid.pageHeightPx.toLong())
        val right = min(pageRect.right, pageRect.left + rightPx.toFloat() / scale)
        val bottom = min(pageRect.bottom, pageRect.top + bottomPx.toFloat() / scale)
        return PdfPageTileRect(left, top, right, bottom).takeIf { it.width > 0f && it.height > 0f }
    }

    fun tileRect(
        pageRect: PdfPageTileRect,
        key: PdfHighTileKey,
        fixedTileEdgePx: Int = key.fixedTileEdgePx,
    ): PdfPageTileRect? = tileRect(pageRect, key.scaleBucketId, key.tileX, key.tileY, fixedTileEdgePx)

    private fun keysForRange(
        firstX: Int,
        lastX: Int,
        firstY: Int,
        lastY: Int,
        identity: PdfPageIdentity,
        sourceRevision: PdfSourceRevision,
        scaleBucketId: PdfScaleBucketId,
        fixedTileEdgePx: Int,
    ): List<PdfHighTileKey> = buildList {
        for (tileY in firstY..lastY) {
            for (tileX in firstX..lastX) {
                add(PdfHighTileKey(identity, sourceRevision, scaleBucketId, tileX, tileY, fixedTileEdgePx))
            }
        }
    }

    private fun pixelDimension(pageDimension: Float, scale: Float): Int {
        if (!pageDimension.isFinite() || pageDimension <= 0f) return 0
        val scaled = pageDimension.toDouble() * scale.toDouble()
        if (!scaled.isFinite() || scaled >= Int.MAX_VALUE.toDouble()) return Int.MAX_VALUE
        return ceil(scaled).toInt().coerceAtLeast(0)
    }

    private fun pixelCoordinate(
        pageLocalCoordinate: Float,
        scale: Float,
        pageDimensionPx: Int,
        roundUp: Boolean,
    ): Int {
        val scaled = pageLocalCoordinate.toDouble() * scale.toDouble()
        if (!scaled.isFinite()) return if (scaled > 0.0) pageDimensionPx else 0
        val rounded = if (roundUp) ceil(scaled) else floor(scaled)
        return rounded.coerceIn(0.0, pageDimensionPx.toDouble()).toInt()
    }

    private fun isValidRect(rect: PdfPageTileRect): Boolean =
        rect.left.isFinite() && rect.top.isFinite() &&
            rect.right.isFinite() && rect.bottom.isFinite() &&
            rect.right > rect.left && rect.bottom > rect.top
}
