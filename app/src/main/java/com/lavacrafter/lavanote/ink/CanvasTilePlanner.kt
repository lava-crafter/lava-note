package com.lavacrafter.notes.ink

import android.graphics.RectF
import com.lavacrafter.notes.model.CanvasSurfaceModel
import com.lavacrafter.notes.model.CanvasViewportTransform
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

data class RenderTile(
    val tileX: Int,
    val tileY: Int,
    val documentRect: RectF,
    val screenRect: RectF,
    val scaleBucket: Float,
)

interface CanvasTilePlanner {
    fun planTiles(
        surface: CanvasSurfaceModel,
        viewportRect: RectF,
        viewportTransform: CanvasViewportTransform,
        scaleBucket: Float,
        tileSizePx: Int,
    ): List<RenderTile>
}

class DefaultCanvasTilePlanner : CanvasTilePlanner {
    override fun planTiles(
        surface: CanvasSurfaceModel,
        viewportRect: RectF,
        viewportTransform: CanvasViewportTransform,
        scaleBucket: Float,
        tileSizePx: Int,
    ): List<RenderTile> {
        if (tileSizePx <= 0) {
            return emptyList()
        }

        val effectiveViewport = when (surface) {
            is CanvasSurfaceModel.Paged -> intersectRects(viewportRect, surface.documentBounds)
            is CanvasSurfaceModel.Infinite -> copyRect(viewportRect)
        } ?: return emptyList()

        if (rectWidth(effectiveViewport) <= 0f || rectHeight(effectiveViewport) <= 0f) {
            return emptyList()
        }

        val effectiveScaleBucket = scaleBucket.coerceAtLeast(0.001f)
        val tileDocumentSize = tileSizePx / effectiveScaleBucket
        val startTileX = floor(effectiveViewport.left / tileDocumentSize).toInt()
        val endTileX = floor((effectiveViewport.right - 0.0001f) / tileDocumentSize).toInt()
        val startTileY = floor(effectiveViewport.top / tileDocumentSize).toInt()
        val endTileY = floor((effectiveViewport.bottom - 0.0001f) / tileDocumentSize).toInt()
        val tiles = ArrayList<RenderTile>((endTileX - startTileX + 1) * (endTileY - startTileY + 1))

        for (tileX in startTileX..endTileX) {
            val tileLeft = tileX * tileDocumentSize
            val tileRight = tileLeft + tileDocumentSize
            for (tileY in startTileY..endTileY) {
                val tileTop = tileY * tileDocumentSize
                val tileBottom = tileTop + tileDocumentSize
                val tileDocumentRect = clipTileToSurface(
                    surface = surface,
                    tileLeft = tileLeft,
                    tileTop = tileTop,
                    tileRight = tileRight,
                    tileBottom = tileBottom,
                ) ?: continue

                val tileScreenRect = mapDocumentRectToScreen(tileDocumentRect, viewportTransform)
                if (rectWidth(tileScreenRect) <= 0f || rectHeight(tileScreenRect) <= 0f) {
                    continue
                }

                tiles += RenderTile(
                    tileX = tileX,
                    tileY = tileY,
                    documentRect = tileDocumentRect,
                    screenRect = tileScreenRect,
                    scaleBucket = effectiveScaleBucket,
                )
            }
        }

        return tiles
    }

    private fun clipTileToSurface(
        surface: CanvasSurfaceModel,
        tileLeft: Float,
        tileTop: Float,
        tileRight: Float,
        tileBottom: Float,
    ): RectF? {
        return when (surface) {
            is CanvasSurfaceModel.Paged -> {
                if (tileRight <= surface.documentBounds.left || tileBottom <= surface.documentBounds.top) {
                    return null
                }
                RectF(
                    max(tileLeft, surface.documentBounds.left),
                    max(tileTop, surface.documentBounds.top),
                    min(tileRight, surface.documentBounds.right),
                    min(tileBottom, surface.documentBounds.bottom),
                ).takeIf { rectWidth(it) > 0f && rectHeight(it) > 0f }
            }

            is CanvasSurfaceModel.Infinite -> RectF(
                tileLeft,
                tileTop,
                tileRight,
                tileBottom,
            )
        }
    }

    private fun copyRect(rect: RectF): RectF {
        return RectF(rect.left, rect.top, rect.right, rect.bottom)
    }

    private fun intersectRects(left: RectF, right: RectF): RectF? {
        val intersectedLeft = max(left.left, right.left)
        val intersectedTop = max(left.top, right.top)
        val intersectedRight = min(left.right, right.right)
        val intersectedBottom = min(left.bottom, right.bottom)
        if (intersectedRight <= intersectedLeft || intersectedBottom <= intersectedTop) {
            return null
        }
        return RectF(intersectedLeft, intersectedTop, intersectedRight, intersectedBottom)
    }

    private fun mapDocumentRectToScreen(rect: RectF, viewportTransform: CanvasViewportTransform): RectF {
        val scale = viewportTransform.safeScale
        return if (viewportTransform.invertYAxis) {
            RectF(
                rect.left * scale + viewportTransform.offsetX,
                viewportTransform.offsetY - rect.bottom * scale,
                rect.right * scale + viewportTransform.offsetX,
                viewportTransform.offsetY - rect.top * scale,
            )
        } else {
            RectF(
                rect.left * scale + viewportTransform.offsetX,
                rect.top * scale + viewportTransform.offsetY,
                rect.right * scale + viewportTransform.offsetX,
                rect.bottom * scale + viewportTransform.offsetY,
            )
        }
    }

    private fun rectWidth(rect: RectF): Float = rect.right - rect.left

    private fun rectHeight(rect: RectF): Float = rect.bottom - rect.top
}
