// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import android.graphics.RectF
import com.lavacrafter.notes.model.CanvasViewportTransform
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

internal data class HistoryRenderTile(
    val pageId: Long,
    val tileX: Int,
    val tileY: Int,
    val documentRect: RectF,
    val pageLocalRect: RectF,
    val screenRect: RectF,
    val tileOriginDocumentX: Double,
    val tileOriginDocumentY: Double,
)

internal object HistoryTileGeometry {
    fun planVisibleTiles(
        visibleDocumentRect: RectF,
        documentBounds: RectF,
        viewportTransform: CanvasViewportTransform,
        scaleBucket: Float,
        tileSizePx: Int,
        snapToPixels: Boolean,
    ): List<HistoryRenderTile> {
        if (tileSizePx <= 0) {
            return emptyList()
        }

        val effectiveScaleBucket = scaleBucket.coerceAtLeast(0.001f).toDouble()
        val tileDocumentSize = tileSizePx.toDouble() / effectiveScaleBucket
        val clippedLeft = max(visibleDocumentRect.left.toDouble(), documentBounds.left.toDouble())
        val clippedTop = max(visibleDocumentRect.top.toDouble(), documentBounds.top.toDouble())
        val clippedRight = min(visibleDocumentRect.right.toDouble(), documentBounds.right.toDouble())
        val clippedBottom = min(visibleDocumentRect.bottom.toDouble(), documentBounds.bottom.toDouble())
        if (clippedRight <= clippedLeft || clippedBottom <= clippedTop) {
            return emptyList()
        }

        val startTileX = floor(clippedLeft / tileDocumentSize).toInt()
        val endTileX = floor((clippedRight - 0.0001) / tileDocumentSize).toInt()
        val startTileY = floor(clippedTop / tileDocumentSize).toInt()
        val endTileY = floor((clippedBottom - 0.0001) / tileDocumentSize).toInt()
        val tiles = ArrayList<HistoryRenderTile>((endTileX - startTileX + 1) * (endTileY - startTileY + 1))

        for (tileX in startTileX..endTileX) {
            val tileLeft = tileX * tileDocumentSize
            val tileRight = tileLeft + tileDocumentSize
            val documentLeft = max(tileLeft, documentBounds.left.toDouble())
            val documentRight = min(tileRight, documentBounds.right.toDouble())
            if (documentRight <= documentLeft) {
                continue
            }

            for (tileY in startTileY..endTileY) {
                val tileTop = tileY * tileDocumentSize
                val tileBottom = tileTop + tileDocumentSize
                val documentTop = max(tileTop, documentBounds.top.toDouble())
                val documentBottom = min(tileBottom, documentBounds.bottom.toDouble())
                if (documentBottom <= documentTop) {
                    continue
                }

                val documentRect = RectF(
                    documentLeft.toFloat(),
                    documentTop.toFloat(),
                    documentRight.toFloat(),
                    documentBottom.toFloat(),
                )
                val screenRect = screenRectForDocumentRect(
                    left = documentLeft,
                    top = documentTop,
                    right = documentRight,
                    bottom = documentBottom,
                    viewportTransform = viewportTransform,
                    snapToPixels = snapToPixels,
                )
                if (screenRect.width() <= 0f || screenRect.height() <= 0f) {
                    continue
                }

                tiles += HistoryRenderTile(
                    pageId = 0L,
                    tileX = tileX,
                    tileY = tileY,
                    documentRect = documentRect,
                    pageLocalRect = RectF(documentRect),
                    screenRect = screenRect,
                    tileOriginDocumentX = documentLeft,
                    tileOriginDocumentY = documentTop,
                )
            }
        }

        return tiles
    }

    /** Plans coordinates relative to one physical page, never over document gaps or side space. */
    fun planVisiblePageTiles(
        pageId: Long,
        pageDocumentRect: RectF,
        visibleDocumentRect: RectF,
        viewportTransform: CanvasViewportTransform,
        scaleBucket: Float,
        tileSizePx: Int,
        snapToPixels: Boolean,
    ): List<HistoryRenderTile> {
        val clipped = RectF(pageDocumentRect)
        if (tileSizePx <= 0 || !clipped.intersect(visibleDocumentRect)) return emptyList()
        val scale = scaleBucket.coerceAtLeast(0.001f).toDouble()
        val size = tileSizePx / scale
        val localLeft = clipped.left - pageDocumentRect.left
        val localTop = clipped.top - pageDocumentRect.top
        val localRight = clipped.right - pageDocumentRect.left
        val localBottom = clipped.bottom - pageDocumentRect.top
        val startX = floor(localLeft / size).toInt()
        val endX = floor((localRight - 0.0001f) / size).toInt()
        val startY = floor(localTop / size).toInt()
        val endY = floor((localBottom - 0.0001f) / size).toInt()
        val tiles = ArrayList<HistoryRenderTile>()
        for (tileX in startX..endX) for (tileY in startY..endY) {
            val left = max(0.0, tileX * size)
            val top = max(0.0, tileY * size)
            val right = min(pageDocumentRect.width().toDouble(), left + size)
            val bottom = min(pageDocumentRect.height().toDouble(), top + size)
            if (right <= left || bottom <= top) continue
            val pageLocalRect = RectF(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
            val documentRect = RectF(
                pageDocumentRect.left + pageLocalRect.left,
                pageDocumentRect.top + pageLocalRect.top,
                pageDocumentRect.left + pageLocalRect.right,
                pageDocumentRect.top + pageLocalRect.bottom,
            )
            val screenRect = screenRectForDocumentRect(
                documentRect.left.toDouble(), documentRect.top.toDouble(), documentRect.right.toDouble(), documentRect.bottom.toDouble(),
                viewportTransform, snapToPixels,
            )
            if (screenRect.width() > 0f && screenRect.height() > 0f) {
                tiles += HistoryRenderTile(pageId, tileX, tileY, documentRect, pageLocalRect, screenRect,
                    documentRect.left.toDouble(), documentRect.top.toDouble())
            }
        }
        return tiles
    }

    fun tileLocalRect(
        documentRect: RectF,
        tileOriginDocumentX: Double,
        tileOriginDocumentY: Double,
    ): RectF {
        return RectF(
            (documentRect.left.toDouble() - tileOriginDocumentX).toFloat(),
            (documentRect.top.toDouble() - tileOriginDocumentY).toFloat(),
            (documentRect.right.toDouble() - tileOriginDocumentX).toFloat(),
            (documentRect.bottom.toDouble() - tileOriginDocumentY).toFloat(),
        )
    }

    fun tileLocalViewport(renderDocumentRect: RectF): RectF {
        return RectF(0f, 0f, renderDocumentRect.width(), renderDocumentRect.height())
    }

    private fun screenRectForDocumentRect(
        left: Double,
        top: Double,
        right: Double,
        bottom: Double,
        viewportTransform: CanvasViewportTransform,
        snapToPixels: Boolean,
    ): RectF {
        val scale = viewportTransform.safeScale.toDouble()
        val screenLeft = (left - viewportTransform.screenOriginDocumentX) * scale
        val screenRight = (right - viewportTransform.screenOriginDocumentX) * scale
        val (screenTop, screenBottom) = if (viewportTransform.invertYAxis) {
            Pair(
                (viewportTransform.screenOriginDocumentY - bottom) * scale,
                (viewportTransform.screenOriginDocumentY - top) * scale,
            )
        } else {
            Pair(
                (top - viewportTransform.screenOriginDocumentY) * scale,
                (bottom - viewportTransform.screenOriginDocumentY) * scale,
            )
        }
        return if (snapToPixels) {
            RectF(
                round(screenLeft).toFloat(),
                round(screenTop).toFloat(),
                round(screenRight).toFloat(),
                round(screenBottom).toFloat(),
            )
        } else {
            RectF(
                screenLeft.toFloat(),
                screenTop.toFloat(),
                screenRight.toFloat(),
                screenBottom.toFloat(),
            )
        }
    }
}
