package com.lavacrafter.notes.ink
/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/


import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.LruCache
import com.lavacrafter.notes.data.PageContentType
import com.lavacrafter.notes.model.CanvasSurfaceModel
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

class TiledInkHistoryRenderer(
    private val delegate: InkHistoryRenderer,
    private val tileSizePx: Int,
    maxCacheSizeKb: Int,
    private val scaleBucketStep: Float = 0.125f,
    private val tilePlanner: CanvasTilePlanner = DefaultCanvasTilePlanner(),
) : InkHistoryRenderer {
    private val bitmapPool = BitmapPool(maxCacheSizeKb * 1024 * 2) // Pool size 2x cache size
    private val imageObjectRenderer = ImageObjectRenderer()
    private sealed interface TileKey {
        data class Paged(
            val contentRevision: Long,
            val backgroundRendererType: String,
            val backgroundRevision: Long,
            val pageContentsHash: Int,
            val imageObjectsHash: Int,
            val hiddenStrokeIdsHash: Int,
            val canvasWidthBits: Int,
            val canvasHeightBits: Int,
            val scaleBucketBits: Int,
            val tileX: Int,
            val tileY: Int,
            val tileDocWidthBits: Int,
            val tileDocHeightBits: Int,
            val documentWidthBits: Int,
            val documentHeightBits: Int,
            val pageGapBits: Int,
            val pageLayoutHash: Int,
            val invertYAxis: Boolean,
        ) : TileKey

        data class Infinite(
            val contentRevision: Long,
            val imageObjectsHash: Int,
            val hiddenStrokeIdsHash: Int,
            val gridRevision: Long,
            val gridSizeBits: Int,
            val scaleBucketBits: Int,
            val tileX: Int,
            val tileY: Int,
            val tileDocWidthBits: Int,
            val tileDocHeightBits: Int,
            val invertYAxis: Boolean,
        ) : TileKey
    }

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        isFilterBitmap = true
        isAntiAlias = true
    }
    private val cache = object : LruCache<TileKey, Bitmap>(maxCacheSizeKb) {
        override fun sizeOf(key: TileKey, value: Bitmap): Int {
            return value.allocationByteCount / 1024
        }

        override fun entryRemoved(evicted: Boolean, key: TileKey, oldValue: Bitmap, newValue: Bitmap?) {
            if (oldValue !== newValue && !oldValue.isRecycled) {
                bitmapPool.recycle(oldValue)
            }
        }
    }

    override fun render(
        canvas: Canvas,
        state: InkHistoryRenderState,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?
    ) {
        val visibleDocumentRect = state.viewportRect
        if (visibleDocumentRect == null) {
            delegate.render(canvas, state, strokeDrawer)
            return
        }

        val surfaceModel = state.surfaceModel ?: run {
            delegate.render(canvas, state, strokeDrawer)
            return
        }

        if (surfaceModel is CanvasSurfaceModel.Infinite) {
            delegate.render(canvas, state, strokeDrawer)
            return
        }

        val scaleBucket = bucketScale(state.renderScaleBucket ?: state.viewportTransform.safeScale)
        val tiles = tilePlanner.planTiles(
            surface = surfaceModel,
            viewportRect = visibleDocumentRect,
            viewportTransform = state.viewportTransform,
            scaleBucket = scaleBucket,
            tileSizePx = tileSizePx,
        )
        if (tiles.isEmpty()) {
            return
        }

        val drawBackgroundOutsideTiles = surfaceModel is CanvasSurfaceModel.Paged &&
            (state.hasPdfBackground() || state.imageObjects.isNotEmpty())
        val backgroundRenderState = if (drawBackgroundOutsideTiles) {
            drawVisiblePageBackgrounds(canvas, state, visibleDocumentRect)
            state.copy(renderPageBackgrounds = false)
        } else {
            state
        }
        val renderState = if (
            surfaceModel is CanvasSurfaceModel.Paged &&
            backgroundRenderState.renderImageObjects &&
            backgroundRenderState.imageObjects.isNotEmpty()
        ) {
            drawVisibleImageObjects(canvas, backgroundRenderState, visibleDocumentRect)
            backgroundRenderState.copy(renderImageObjects = false)
        } else {
            backgroundRenderState
        }

        tiles.forEach { tile ->
            // Round to integer pixels to eliminate sub-pixel offset blur.
            val roundedRect = RectF(
                Math.round(tile.screenRect.left).toFloat(),
                Math.round(tile.screenRect.top).toFloat(),
                Math.round(tile.screenRect.right).toFloat(),
                Math.round(tile.screenRect.bottom).toFloat(),
            )
            val bitmap = obtainTileBitmap(
                state = renderState,
                surfaceModel = surfaceModel,
                renderDocumentRect = tile.documentRect,
                scaleBucket = tile.scaleBucket,
                tileX = tile.tileX,
                tileY = tile.tileY,
                strokeDrawer = strokeDrawer,
            )
            canvas.drawBitmap(bitmap, null, roundedRect, bitmapPaint)
        }
    }

    private fun drawVisiblePageBackgrounds(
        canvas: Canvas,
        state: InkHistoryRenderState,
        visibleDocumentRect: RectF,
    ) {
        val pageLayout = state.pageLayout
        val documentToScreenMatrix = state.viewportTransform.documentToScreenMatrix()
        canvas.save()
        try {
            canvas.concat(documentToScreenMatrix)
            if (pageLayout != null) {
                pageLayout.orderedPageSpecs().forEach { pageSpec ->
                    val pageRect = RectF(0f, pageSpec.topPx, pageSpec.widthPx, pageSpec.bottomPx)
                    if (!intersects(pageRect, visibleDocumentRect)) {
                        return@forEach
                    }
                    state.pageBackgroundRenderer.renderPage(
                        canvas = canvas,
                        pageIndex = pageSpec.index,
                        pageRect = pageRect,
                        viewportRect = visibleDocumentRect,
                        state = state,
                    )
                }
                return
            }

            val documentBounds = (state.surfaceModel as? CanvasSurfaceModel.Paged)?.documentBounds ?: return
            if (intersects(documentBounds, visibleDocumentRect)) {
                state.pageBackgroundRenderer.renderPage(
                    canvas = canvas,
                    pageIndex = 0,
                    pageRect = documentBounds,
                    viewportRect = visibleDocumentRect,
                    state = state,
                )
            }
        } finally {
            canvas.restore()
        }
    }

    private fun drawVisibleImageObjects(
        canvas: Canvas,
        state: InkHistoryRenderState,
        visibleDocumentRect: RectF,
    ) {
        val documentToScreenMatrix = state.viewportTransform.documentToScreenMatrix()
        canvas.save()
        try {
            canvas.concat(documentToScreenMatrix)
            val pageLayout = state.pageLayout
            if (pageLayout != null) {
                pageLayout.orderedPageSpecs().forEach { pageSpec ->
                    val pageRect = RectF(0f, pageSpec.topPx, pageSpec.widthPx, pageSpec.bottomPx)
                    if (!intersects(pageRect, visibleDocumentRect)) {
                        return@forEach
                    }
                    val saveCount = canvas.save()
                    try {
                        canvas.clipRect(pageRect)
                        imageObjectRenderer.renderPageImages(
                            canvas = canvas,
                            pageIndex = pageSpec.index,
                            pageTopPx = pageSpec.topPx,
                            viewportRect = visibleDocumentRect,
                            state = state,
                        )
                    } finally {
                        canvas.restoreToCount(saveCount)
                    }
                }
                return
            }

            val documentBounds = (state.surfaceModel as? CanvasSurfaceModel.Paged)?.documentBounds ?: return
            val saveCount = canvas.save()
            try {
                canvas.clipRect(documentBounds)
                imageObjectRenderer.renderPageImages(
                    canvas = canvas,
                    pageIndex = 0,
                    pageTopPx = 0f,
                    viewportRect = visibleDocumentRect,
                    state = state,
                )
            } finally {
                canvas.restoreToCount(saveCount)
            }
        } finally {
            canvas.restore()
        }
    }

    private fun InkHistoryRenderState.hasPdfBackground(): Boolean {
        return pageContents.any { it.type == PageContentType.PDF }
    }

    private fun intersects(left: RectF, right: RectF): Boolean {
        return left.left < right.right && left.right > right.left && left.top < right.bottom && left.bottom > right.top
    }

    override fun prefetch(state: InkHistoryRenderState) {
        val visibleDocumentRect = state.viewportRect ?: return
        val surfaceModel = state.surfaceModel ?: return

        if (surfaceModel is CanvasSurfaceModel.Infinite) {
            return
        }

        val prefetchState = if (
            surfaceModel is CanvasSurfaceModel.Paged &&
            (state.hasPdfBackground() || state.imageObjects.isNotEmpty())
        ) {
            state.copy(
                renderPageBackgrounds = false,
                renderImageObjects = false,
            )
        } else {
            state
        }

        val scaleBucket = bucketScale(prefetchState.renderScaleBucket ?: prefetchState.viewportTransform.safeScale)
        tilePlanner.planTiles(
            surface = surfaceModel,
            viewportRect = visibleDocumentRect,
            viewportTransform = prefetchState.viewportTransform,
            scaleBucket = scaleBucket,
            tileSizePx = tileSizePx,
        ).forEach { tile ->
            obtainTileBitmap(
                state = prefetchState,
                surfaceModel = surfaceModel,
                renderDocumentRect = tile.documentRect,
                scaleBucket = tile.scaleBucket,
                tileX = tile.tileX,
                tileY = tile.tileY,
                strokeDrawer = null,
            )
        }
    }

    override fun clearCache() {
        cache.evictAll()
        bitmapPool.clear()
    }

    private fun obtainTileBitmap(
        state: InkHistoryRenderState,
        surfaceModel: CanvasSurfaceModel,
        renderDocumentRect: RectF,
        scaleBucket: Float,
        tileX: Int,
        tileY: Int,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?
    ): Bitmap {
        val key = buildTileKey(state, surfaceModel, renderDocumentRect, scaleBucket, tileX, tileY)
        synchronized(cache) {
            cache.get(key)?.let {
                return it
            }
        }

        val bitmap = renderTileBitmap(state, renderDocumentRect, scaleBucket, strokeDrawer)
        synchronized(cache) {
            cache.put(key, bitmap)
        }
        return bitmap
    }

    private fun renderTileBitmap(
        state: InkHistoryRenderState,
        renderDocumentRect: RectF,
        scaleBucket: Float,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?
    ): Bitmap {
        val renderWidthPx = max(1, (renderDocumentRect.width() * scaleBucket).roundToInt())
        val renderHeightPx = max(1, (renderDocumentRect.height() * scaleBucket).roundToInt())
        val bitmap = bitmapPool.obtain(renderWidthPx, renderHeightPx, Bitmap.Config.ARGB_8888)
        val tileCanvas = Canvas(bitmap)
        val tileTransform = state.viewportTransform.copy(
            scale = scaleBucket,
            offsetX = -renderDocumentRect.left * scaleBucket,
            offsetY = if (state.viewportTransform.invertYAxis) {
                renderDocumentRect.bottom * scaleBucket
            } else {
                -renderDocumentRect.top * scaleBucket
            }
        )

        delegate.render(
            tileCanvas,
            state.copy(
                viewportTransform = tileTransform,
                viewportRect = RectF(renderDocumentRect)
            ),
            strokeDrawer
        )
        return bitmap
    }

    private fun buildTileKey(
        state: InkHistoryRenderState,
        surfaceModel: CanvasSurfaceModel,
        renderDocumentRect: RectF,
        scaleBucket: Float,
        tileX: Int,
        tileY: Int
    ): TileKey {
        val canvasDimensions = state.canvasDimensions
        return when (surfaceModel) {
            is CanvasSurfaceModel.Paged -> {
                val backgroundRenderer = state.pageBackgroundRenderer
                TileKey.Paged(
                    contentRevision = state.contentRevision,
                    backgroundRendererType = backgroundRenderer::class.qualifiedName ?: backgroundRenderer::class.java.name,
                    backgroundRevision = if (state.renderPageBackgrounds) backgroundRenderer.cacheRevision else 0L,
                    pageContentsHash = state.pageContents.hashCode(),
                    imageObjectsHash = if (state.renderImageObjects) state.imageObjects.hashCode() else 0,
                    hiddenStrokeIdsHash = state.hiddenStrokeIds.hashCode(),
                    canvasWidthBits = canvasDimensions?.width?.toFloat()?.toBits() ?: 0,
                    canvasHeightBits = canvasDimensions?.height?.toFloat()?.toBits() ?: 0,
                    scaleBucketBits = scaleBucket.toBits(),
                    tileX = tileX,
                    tileY = tileY,
                    tileDocWidthBits = renderDocumentRect.width().toBits(),
                    tileDocHeightBits = renderDocumentRect.height().toBits(),
                    documentWidthBits = surfaceModel.documentBounds.width().toBits(),
                    documentHeightBits = surfaceModel.documentBounds.height().toBits(),
                    pageGapBits = state.pageGapPx.toBits(),
                    pageLayoutHash = surfaceModel.pageLayout.hashCode(),
                    invertYAxis = state.viewportTransform.invertYAxis,
                )
            }

            is CanvasSurfaceModel.Infinite -> TileKey.Infinite(
                contentRevision = state.contentRevision,
                imageObjectsHash = if (state.renderImageObjects) state.imageObjects.hashCode() else 0,
                hiddenStrokeIdsHash = state.hiddenStrokeIds.hashCode(),
                gridRevision = surfaceModel.gridSizePx.toBits().toLong(),
                gridSizeBits = surfaceModel.gridSizePx.toBits(),
                scaleBucketBits = scaleBucket.toBits(),
                tileX = tileX,
                tileY = tileY,
                tileDocWidthBits = renderDocumentRect.width().toBits(),
                tileDocHeightBits = renderDocumentRect.height().toBits(),
                invertYAxis = state.viewportTransform.invertYAxis,
            )
        }
    }

    private fun bucketScale(scale: Float): Float {
        val stepped = ceil(scale / scaleBucketStep).toInt().coerceAtLeast(1) * scaleBucketStep
        return stepped.coerceAtLeast(scaleBucketStep)
    }
}
