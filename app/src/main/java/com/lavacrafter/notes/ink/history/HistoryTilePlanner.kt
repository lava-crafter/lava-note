// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal enum class HistoryHighGuardPolicy {
    NONE,
    ONE_RING,
}

/** Pure page-anchored planner. BASE and HIGH are the only runtime quality resources. */
internal object HistoryTilePlanner {
    internal const val HIGH_RENDER_PADDING_PX = 32
    private const val MAX_BASE_DIMENSION_PX = 2_048
    private const val MAX_REUSE_LINEAR_OVERSAMPLING = 2f

    fun plan(
        scene: HistoryInkSceneSnapshot,
        viewport: HistoryRect,
        targetHighBucket: HistoryScaleBucketId,
        includeVisibleHigh: Boolean,
        guardPolicy: HistoryHighGuardPolicy,
        includeAdjacentBase: Boolean,
        completionStamp: HistoryCompletionStamp,
        demandRevision: Long,
        mutationKind: HistoryMutationKind = HistoryMutationKind.NONE,
        mutationDirtyBoundsByPageId: Map<Long, List<HistoryRect>> = emptyMap(),
        appendStrokeIds: Set<Int> = emptySet(),
        /** The band the motion enters next (P7-G, Phase 7 §17.36); its pages need not be visible yet. */
        lookaheadBand: HistoryRect? = null,
    ): HistoryTileDemand {
        val visiblePages = scene.pages.filter { it.identity.documentRect.intersects(viewport) }
        val visibleBase = visiblePages.map { page ->
            baseRequest(page, HistoryRasterPriority.VISIBLE_BASE, completionStamp, scene.invertYAxis)
        }
        val visibleHigh = if (includeVisibleHigh) {
            visiblePages.flatMap { page ->
                highRequests(
                    page,
                    viewport,
                    targetHighBucket,
                    HistoryRasterPriority.VISIBLE_HIGH,
                    completionStamp,
                    scene.invertYAxis,
                )
            }
        } else {
            emptyList()
        }
        val presentationHighKeys = if (includeVisibleHigh) {
            visibleHigh.mapTo(linkedSetOf()) { it.key as HistoryHighKey }
        } else {
            visiblePages.flatMapTo(linkedSetOf()) { page ->
                highKeys(page, viewport, targetHighBucket)
            }
        }
        val guardHigh = if (includeVisibleHigh && guardPolicy == HistoryHighGuardPolicy.ONE_RING) {
            visiblePages.flatMap { page ->
                highGuardRequests(
                    page,
                    viewport,
                    targetHighBucket,
                    presentationHighKeys,
                    completionStamp,
                    scene.invertYAxis,
                )
            }
        } else {
            emptyList()
        } + if (includeVisibleHigh && lookaheadBand != null) {
            // Guard HIGH at the target bucket after every visible request; no BASE for the band.
            val demanded = linkedSetOf<HistoryHighKey>()
            scene.pages.filter { it.identity.documentRect.intersects(lookaheadBand) }.flatMap { page ->
                highRequests(page, lookaheadBand, targetHighBucket, HistoryRasterPriority.GUARD_HIGH,
                    completionStamp, scene.invertYAxis)
            }.filter { request ->
                val key = request.key as HistoryHighKey
                key !in presentationHighKeys && demanded.add(key)
            }
        } else {
            emptyList()
        }
        val nearPageBase = if (includeAdjacentBase && visiblePages.isNotEmpty()) {
            val visibleIndices = visiblePages.map { it.identity.pageIndex }.toSet()
            val first = visibleIndices.minOrNull()
            val last = visibleIndices.maxOrNull()
            listOfNotNull(first?.minus(1), last?.plus(1))
                .distinct()
                .filterNot { it in visibleIndices }
                .mapNotNull { index -> scene.pages.firstOrNull { it.identity.pageIndex == index } }
                .map { page ->
                    baseRequest(page, HistoryRasterPriority.NEAR_PAGE_BASE, completionStamp, scene.invertYAxis)
                }
        } else {
            emptyList()
        }
        return HistoryTileDemand(
            revision = demandRevision,
            sceneGeneration = scene.sceneGeneration,
            contentIdentity = scene.identity,
            targetHighBucket = targetHighBucket,
            mutationKind = mutationKind,
            mutationDirtyBoundsByPageId = mutationDirtyBoundsByPageId,
            appendStrokeIds = appendStrokeIds,
            visibleBase = visibleBase,
            visibleHigh = visibleHigh,
            visiblePresentationHighKeys = presentationHighKeys,
            guardHigh = guardHigh,
            nearPageBase = nearPageBase,
        )
    }

    fun visiblePages(scene: HistoryInkSceneSnapshot, viewport: HistoryRect): List<HistoryPageSnapshot> =
        scene.pages.filter { it.identity.documentRect.intersects(viewport) }

    /**
     * A warm zoom must not allocate an intermediate grid over already sufficient resident ink.
     * Put the contributing keys in demand, not a second protection pool: reset/settle can replace
     * them normally (P7-D3). Partial, stale or excessively fine coverage keeps the original request.
     * Off in production: no device benefit (§17.47); see BaseHighInkHistoryRenderer.reuseResidentHighWhileZooming.
     */
    fun reuseResidentHigh(
        demand: HistoryTileDemand,
        viewport: HistoryRect,
        requiredScale: Float,
        maxVisibleBytes: Long,
        isResident: (HistoryHighKey) -> Boolean,
        residentIntersecting: (HistoryPageIdentity, HistoryRect) -> List<HistoryHighKey>,
    ): HistoryTileDemand {
        if (demand.mutationKind != HistoryMutationKind.NONE || demand.visibleHigh.isEmpty()) return demand
        val requests = linkedMapOf<HistoryRasterKey, HistoryRasterRequest>()
        demand.visibleHigh.forEach { request ->
            val key = request.key as HistoryHighKey
            val visible = request.coreDocumentRect.intersection(viewport)
            if (visible == null || isResident(key)) {
                requests[key] = request
                return@forEach
            }
            var remaining = listOf(visible)
            val covering = mutableListOf<HistoryHighKey>()
            for (candidate in residentIntersecting(key.pageIdentity, visible).distinct().filter {
                it.pageIdentity == key.pageIdentity && it.scaleBucket >= demand.targetHighBucket &&
                    it.scaleBucket.rasterScale <= requiredScale * MAX_REUSE_LINEAR_OVERSAMPLING
            }.sortedBy { it.scaleBucket }) {
                val core = coreRectFor(candidate) ?: continue
                if (remaining.none(core::intersects)) continue
                val next = remainingHistoryRects(remaining, listOf(core))
                if (!next.exact) break
                covering += candidate
                remaining = next.rects
                if (remaining.isEmpty()) break
            }
            if (remaining.isNotEmpty()) {
                requests[key] = request
            } else {
                covering.forEach { resident ->
                    requests.getOrPut(resident) {
                        requestsForRange(request.page, resident.scaleBucket,
                            TileRange(resident.tileX, resident.tileX, resident.tileY, resident.tileY),
                            HistoryRasterPriority.VISIBLE_HIGH, request.completionStamp, request.invertYAxis).single()
                    }
                }
            }
        }
        // Do not trade a feasible target for an oversized finer working set or lower the target.
        if (requests.values.sumOf { it.estimatedBytes } > maxVisibleBytes) return demand
        val keys = requests.keys.filterIsInstance<HistoryHighKey>().toSet()
        return demand.copy(visibleHigh = requests.values.toList(), visiblePresentationHighKeys = keys,
            guardHigh = demand.guardHigh.filter { it.key !in keys })
    }

    /** Draw-time key lookup only: never create raster requests or enumerate an unbounded grid. */
    fun visibleHighKeys(
        page: HistoryPageSnapshot,
        viewport: HistoryRect,
        bucket: HistoryScaleBucketId,
        maxKeys: Int,
    ): List<HistoryHighKey>? {
        val clipped = page.identity.documentRect.intersection(viewport) ?: return emptyList()
        val range = tileRange(page.identity.documentRect, clipped, bucket) ?: return emptyList()
        val count = (range.lastX - range.firstX + 1).toLong() * (range.lastY - range.firstY + 1)
        if (count > maxKeys) return null
        return buildList {
            for (y in range.firstY..range.lastY) for (x in range.firstX..range.lastX) {
                add(HistoryHighKey(page.identity, bucket, x, y))
            }
        }
    }

    fun coreRectFor(key: HistoryHighKey): HistoryRect? {
        val page = key.pageIdentity.documentRect
        val scale = key.scaleBucket.rasterScale
        val pageWidthPx = pixelDimension(page.width, scale)
        val pageHeightPx = pixelDimension(page.height, scale)
        val columns = if (pageWidthPx == 0) 0 else 1 + (pageWidthPx - 1) / HISTORY_HIGH_TILE_EDGE_PX
        val rows = if (pageHeightPx == 0) 0 else 1 + (pageHeightPx - 1) / HISTORY_HIGH_TILE_EDGE_PX
        if (key.tileX !in 0 until columns || key.tileY !in 0 until rows) return null
        val left = page.left + key.tileX * HISTORY_HIGH_TILE_EDGE_PX / scale
        val top = page.top + key.tileY * HISTORY_HIGH_TILE_EDGE_PX / scale
        val rightPx = min((key.tileX.toLong() + 1L) * HISTORY_HIGH_TILE_EDGE_PX, pageWidthPx.toLong())
        val bottomPx = min((key.tileY.toLong() + 1L) * HISTORY_HIGH_TILE_EDGE_PX, pageHeightPx.toLong())
        return HistoryRect(
            left,
            top,
            min(page.right, page.left + rightPx / scale),
            min(page.bottom, page.top + bottomPx / scale),
        ).takeIf(HistoryRect::isValid)
    }

    private fun baseRequest(
        page: HistoryPageSnapshot,
        priority: HistoryRasterPriority,
        completionStamp: HistoryCompletionStamp,
        invertYAxis: Boolean,
    ): HistoryRasterRequest {
        val pageRect = page.identity.documentRect
        val dimensionScale = min(
            1f,
            MAX_BASE_DIMENSION_PX / max(pageRect.width, pageRect.height).coerceAtLeast(1f),
        )
        val renderScale = min(HISTORY_BASE_RASTER_SCALE, dimensionScale).coerceAtLeast(0.001f)
        val bucket = HistoryScaleBucketId((renderScale * 1_000f).roundToInt().coerceAtLeast(1))
        val widthPx = pixelDimension(pageRect.width, renderScale).coerceAtLeast(1)
        val heightPx = pixelDimension(pageRect.height, renderScale).coerceAtLeast(1)
        return HistoryRasterRequest(
            key = HistoryBaseKey(page.identity, bucket),
            page = page,
            renderDocumentRect = pageRect,
            coreDocumentRect = pageRect,
            widthPx = widthPx,
            heightPx = heightPx,
            coreBitmapRect = HistoryPixelRect(0, 0, widthPx, heightPx),
            renderScale = renderScale,
            priority = priority,
            completionStamp = completionStamp,
            invertYAxis = invertYAxis,
        )
    }

    private fun highRequests(
        page: HistoryPageSnapshot,
        viewport: HistoryRect,
        bucket: HistoryScaleBucketId,
        priority: HistoryRasterPriority,
        completionStamp: HistoryCompletionStamp,
        invertYAxis: Boolean,
    ): List<HistoryRasterRequest> {
        val clipped = page.identity.documentRect.intersection(viewport) ?: return emptyList()
        val range = tileRange(page.identity.documentRect, clipped, bucket) ?: return emptyList()
        return requestsForRange(page, bucket, range, priority, completionStamp, invertYAxis)
    }

    /** Fixed-grid keys are cheap to look up on a fast move; no raster requests are created. */
    private fun highKeys(
        page: HistoryPageSnapshot,
        viewport: HistoryRect,
        bucket: HistoryScaleBucketId,
    ): List<HistoryHighKey> {
        val clipped = page.identity.documentRect.intersection(viewport) ?: return emptyList()
        val range = tileRange(page.identity.documentRect, clipped, bucket) ?: return emptyList()
        return buildList {
            for (tileY in range.firstY..range.lastY) for (tileX in range.firstX..range.lastX) {
                add(HistoryHighKey(page.identity, bucket, tileX, tileY))
            }
        }
    }

    private fun highGuardRequests(
        page: HistoryPageSnapshot,
        viewport: HistoryRect,
        bucket: HistoryScaleBucketId,
        visibleKeys: Set<HistoryHighKey>,
        completionStamp: HistoryCompletionStamp,
        invertYAxis: Boolean,
    ): List<HistoryRasterRequest> {
        val clipped = page.identity.documentRect.intersection(viewport) ?: return emptyList()
        val visibleRange = tileRange(page.identity.documentRect, clipped, bucket) ?: return emptyList()
        val grid = grid(page.identity.documentRect, bucket)
        val expanded = TileRange(
            firstX = max(0, visibleRange.firstX - 1),
            lastX = min(grid.first - 1, visibleRange.lastX + 1),
            firstY = max(0, visibleRange.firstY - 1),
            lastY = min(grid.second - 1, visibleRange.lastY + 1),
        )
        return requestsForRange(
            page,
            bucket,
            expanded,
            HistoryRasterPriority.GUARD_HIGH,
            completionStamp,
            invertYAxis,
            excludedKeys = visibleKeys,
        )
    }

    private fun requestsForRange(
        page: HistoryPageSnapshot,
        bucket: HistoryScaleBucketId,
        range: TileRange,
        priority: HistoryRasterPriority,
        completionStamp: HistoryCompletionStamp,
        invertYAxis: Boolean,
        excludedKeys: Set<HistoryHighKey> = emptySet(),
    ): List<HistoryRasterRequest> = buildList {
        val pageRect = page.identity.documentRect
        val scale = bucket.rasterScale
        val pageWidthPx = pixelDimension(pageRect.width, scale)
        val pageHeightPx = pixelDimension(pageRect.height, scale)
        for (tileY in range.firstY..range.lastY) for (tileX in range.firstX..range.lastX) {
            val key = HistoryHighKey(page.identity, bucket, tileX, tileY)
            // ONE_RING surrounds visible HIGH. Do not allocate padded raster requests for
            // visible keys only to discard them after planning the expanded grid.
            if (key in excludedKeys) continue
            val coreLeftPx = tileX * HISTORY_HIGH_TILE_EDGE_PX
            val coreTopPx = tileY * HISTORY_HIGH_TILE_EDGE_PX
            val coreRightPx = min(
                coreLeftPx.toLong() + HISTORY_HIGH_TILE_EDGE_PX,
                pageWidthPx.toLong(),
            ).toInt()
            val coreBottomPx = min(
                coreTopPx.toLong() + HISTORY_HIGH_TILE_EDGE_PX,
                pageHeightPx.toLong(),
            ).toInt()
            val renderLeftPx = max(0, coreLeftPx - HIGH_RENDER_PADDING_PX)
            val renderTopPx = max(0, coreTopPx - HIGH_RENDER_PADDING_PX)
            val renderRightPx = min(
                pageWidthPx.toLong(),
                coreRightPx.toLong() + HIGH_RENDER_PADDING_PX,
            ).toInt()
            val renderBottomPx = min(
                pageHeightPx.toLong(),
                coreBottomPx.toLong() + HIGH_RENDER_PADDING_PX,
            ).toInt()
            val core = documentRectForPixels(
                pageRect, scale, pageWidthPx, pageHeightPx,
                coreLeftPx, coreTopPx, coreRightPx, coreBottomPx,
            ) ?: continue
            val renderRect = documentRectForPixels(
                pageRect, scale, pageWidthPx, pageHeightPx,
                renderLeftPx, renderTopPx, renderRightPx, renderBottomPx,
            ) ?: continue
            add(
                HistoryRasterRequest(
                    key = key,
                    page = page,
                    renderDocumentRect = renderRect,
                    coreDocumentRect = core,
                    widthPx = renderRightPx - renderLeftPx,
                    heightPx = renderBottomPx - renderTopPx,
                    coreBitmapRect = HistoryPixelRect(
                        left = coreLeftPx - renderLeftPx,
                        top = coreTopPx - renderTopPx,
                        right = coreRightPx - renderLeftPx,
                        bottom = coreBottomPx - renderTopPx,
                    ),
                    renderScale = scale,
                    priority = priority,
                    completionStamp = completionStamp,
                    invertYAxis = invertYAxis,
                ),
            )
        }
    }

    private fun tileRange(page: HistoryRect, visible: HistoryRect, bucket: HistoryScaleBucketId): TileRange? {
        val scale = bucket.rasterScale
        val grid = grid(page, bucket)
        if (grid.first == 0 || grid.second == 0) return null
        val leftPx = floor((visible.left - page.left) * scale).toInt().coerceIn(0, grid.first * HISTORY_HIGH_TILE_EDGE_PX)
        val topPx = floor((visible.top - page.top) * scale).toInt().coerceIn(0, grid.second * HISTORY_HIGH_TILE_EDGE_PX)
        val rightPx = ceil((visible.right - page.left) * scale).toInt().coerceAtLeast(leftPx + 1)
        val bottomPx = ceil((visible.bottom - page.top) * scale).toInt().coerceAtLeast(topPx + 1)
        return TileRange(
            firstX = (leftPx / HISTORY_HIGH_TILE_EDGE_PX).coerceIn(0, grid.first - 1),
            lastX = ((rightPx - 1) / HISTORY_HIGH_TILE_EDGE_PX).coerceIn(0, grid.first - 1),
            firstY = (topPx / HISTORY_HIGH_TILE_EDGE_PX).coerceIn(0, grid.second - 1),
            lastY = ((bottomPx - 1) / HISTORY_HIGH_TILE_EDGE_PX).coerceIn(0, grid.second - 1),
        )
    }

    private fun grid(page: HistoryRect, bucket: HistoryScaleBucketId): Pair<Int, Int> {
        val width = pixelDimension(page.width, bucket.rasterScale)
        val height = pixelDimension(page.height, bucket.rasterScale)
        val columns = if (width == 0) 0 else 1 + (width - 1) / HISTORY_HIGH_TILE_EDGE_PX
        val rows = if (height == 0) 0 else 1 + (height - 1) / HISTORY_HIGH_TILE_EDGE_PX
        return columns to rows
    }

    private fun documentRectForPixels(
        page: HistoryRect,
        scale: Float,
        pageWidthPx: Int,
        pageHeightPx: Int,
        leftPx: Int,
        topPx: Int,
        rightPx: Int,
        bottomPx: Int,
    ): HistoryRect? = HistoryRect(
        left = documentCoordinate(page.left, page.right, leftPx, pageWidthPx, scale),
        top = documentCoordinate(page.top, page.bottom, topPx, pageHeightPx, scale),
        right = documentCoordinate(page.left, page.right, rightPx, pageWidthPx, scale),
        bottom = documentCoordinate(page.top, page.bottom, bottomPx, pageHeightPx, scale),
    ).takeIf(HistoryRect::isValid)

    private fun documentCoordinate(
        start: Float,
        end: Float,
        pixel: Int,
        dimensionPx: Int,
        scale: Float,
    ): Float = when {
        pixel <= 0 -> start
        pixel >= dimensionPx -> end
        else -> start + pixel / scale
    }

    private fun pixelDimension(value: Float, scale: Float): Int {
        if (!value.isFinite() || value <= 0f || !scale.isFinite() || scale <= 0f) return 0
        val result = ceil(value.toDouble() * scale.toDouble())
        return if (!result.isFinite() || result >= Int.MAX_VALUE) Int.MAX_VALUE else result.toInt()
    }

    private data class TileRange(
        val firstX: Int,
        val lastX: Int,
        val firstY: Int,
        val lastY: Int,
    )
}
