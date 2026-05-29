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
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.content.ComponentCallbacks2
import android.util.LruCache
import com.lavacrafter.notes.data.PageContentType
import com.lavacrafter.notes.manager.Stroke
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class TiledInkHistoryRenderer(
    private val delegate: InkHistoryRenderer,
    private val tileSizePx: Int,
    maxCacheSizeKb: Int,
    private val scaleBucketStep: Float = 0.125f
) : InkHistoryRenderer {
    private val bitmapPool = BitmapPool(maxCacheSizeKb * 1024 * 2) // Pool size 2x cache size
    private val imageObjectRenderer = ImageObjectRenderer()
    private data class TileKey(
        val strokeSignature: Long,
        val fallbackKey: TileFallbackKey,
    )

    private data class TileFallbackKey(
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
        val invertYAxis: Boolean
    )

    private data class TileSnapshot(
        val bitmap: Bitmap,
        val renderedStrokeIds: Set<Int>,
    )

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        isFilterBitmap = true
        isAntiAlias = true
    }
    private val latestTileKeyByFallbackKey = LinkedHashMap<TileFallbackKey, TileKey>()
    private val cache = object : LruCache<TileKey, TileSnapshot>(maxCacheSizeKb) {
        override fun sizeOf(key: TileKey, value: TileSnapshot): Int {
            return value.bitmap.allocationByteCount / 1024
        }

        override fun entryRemoved(evicted: Boolean, key: TileKey, oldValue: TileSnapshot, newValue: TileSnapshot?) {
            if (latestTileKeyByFallbackKey[key.fallbackKey] == key) {
                latestTileKeyByFallbackKey.remove(key.fallbackKey)
            }
            if (oldValue.bitmap !== newValue?.bitmap && !oldValue.bitmap.isRecycled) {
                bitmapPool.recycle(oldValue.bitmap)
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

        val documentBounds = resolveDocumentBounds(state) ?: run {
            delegate.render(canvas, state, strokeDrawer)
            return
        }

        val clippedVisibleDocumentRect = RectF(visibleDocumentRect)
        if (!clippedVisibleDocumentRect.intersect(documentBounds)) {
            return
        }

        val scaleBucket = bucketScale(state.renderScaleBucket ?: state.viewportTransform.safeScale)
        val useCachedTilesOnly = shouldUseCachedTilesOnly(state)
        val tileDocumentSize = tileSizePx / scaleBucket
        val startTileX = floor(clippedVisibleDocumentRect.left / tileDocumentSize).toInt()
        val endTileX = floor((clippedVisibleDocumentRect.right - 0.0001f) / tileDocumentSize).toInt()
        val startTileY = floor(clippedVisibleDocumentRect.top / tileDocumentSize).toInt()
        val endTileY = floor((clippedVisibleDocumentRect.bottom - 0.0001f) / tileDocumentSize).toInt()
        val documentToScreenMatrix = state.viewportTransform.documentToScreenMatrix()
        val drawBackgroundOutsideTiles = state.hasPdfBackground() || state.imageObjects.isNotEmpty()
        val backgroundRenderState = if (drawBackgroundOutsideTiles) {
            drawVisiblePageBackgrounds(canvas, state, clippedVisibleDocumentRect)
            state.copy(renderPageBackgrounds = false)
        } else {
            state
        }
        val renderState = if (backgroundRenderState.renderImageObjects && backgroundRenderState.imageObjects.isNotEmpty()) {
            drawVisibleImageObjects(canvas, backgroundRenderState, clippedVisibleDocumentRect)
            backgroundRenderState.copy(renderImageObjects = false)
        } else {
            backgroundRenderState
        }
        val requiredVisibleTileCountByStrokeId = linkedMapOf<Int, Int>()
        val renderedVisibleTileCountByStrokeId = linkedMapOf<Int, Int>()

        for (tileX in startTileX..endTileX) {
            val tileLeft = tileX * tileDocumentSize
            val tileRight = min(tileLeft + tileDocumentSize, documentBounds.right)
            if (tileRight <= documentBounds.left) {
                continue
            }
            for (tileY in startTileY..endTileY) {
                val tileTop = tileY * tileDocumentSize
                val tileBottom = min(tileTop + tileDocumentSize, documentBounds.bottom)
                if (tileBottom <= documentBounds.top) {
                    continue
                }

                val tileDocumentRect = RectF(
                    max(tileLeft, documentBounds.left),
                    max(tileTop, documentBounds.top),
                    tileRight,
                    tileBottom
                )
                if (tileDocumentRect.width() <= 0f || tileDocumentRect.height() <= 0f) {
                    continue
                }

                val tileScreenRect = RectF(tileDocumentRect).apply {
                    documentToScreenMatrix.mapRect(this)
                }
                if (tileScreenRect.width() <= 0f || tileScreenRect.height() <= 0f) {
                    continue
                }
                // Round to integer pixels to eliminate sub-pixel offset blur
                val roundedRect = RectF(
                    Math.round(tileScreenRect.left).toFloat(),
                    Math.round(tileScreenRect.top).toFloat(),
                    Math.round(tileScreenRect.right).toFloat(),
                    Math.round(tileScreenRect.bottom).toFloat()
                )
                val tileStrokeIds = renderableStrokeIdsForTile(renderState, tileDocumentRect)
                tileStrokeIds.forEach { strokeId ->
                    requiredVisibleTileCountByStrokeId[strokeId] = (requiredVisibleTileCountByStrokeId[strokeId] ?: 0) + 1
                }
                val tileSnapshot = obtainTileBitmap(
                    state = renderState,
                    renderDocumentRect = tileDocumentRect,
                    scaleBucket = scaleBucket,
                    tileX = tileX,
                    tileY = tileY,
                    strokeDrawer = strokeDrawer,
                    allowSynchronousRender = !useCachedTilesOnly,
                )
                if (tileSnapshot == null) {
                    if (renderState.deferCacheMisses) {
                        drawDeferredTilePlaceholder(canvas, renderState, tileDocumentRect)
                    }
                    continue
                }
                canvas.drawBitmap(tileSnapshot.bitmap, null, roundedRect, bitmapPaint)
                tileSnapshot.renderedStrokeIds.forEach { strokeId ->
                    renderedVisibleTileCountByStrokeId[strokeId] = (renderedVisibleTileCountByStrokeId[strokeId] ?: 0) + 1
                }
            }
        }
        val fullyRenderedStrokeIds = renderedVisibleTileCountByStrokeId
            .filter { (strokeId, renderedTileCount) -> renderedTileCount >= (requiredVisibleTileCountByStrokeId[strokeId] ?: Int.MAX_VALUE) }
            .keys
        if (fullyRenderedStrokeIds.isNotEmpty()) {
            state.onRenderedStrokeIds?.invoke(fullyRenderedStrokeIds)
        }
    }

    private fun drawDeferredTilePlaceholder(
        canvas: Canvas,
        state: InkHistoryRenderState,
        tileDocumentRect: RectF,
    ) {
        if (!state.renderPageBackgrounds) {
            return
        }
        val documentToScreenMatrix = state.viewportTransform.documentToScreenMatrix()
        val saveCount = canvas.save()
        try {
            canvas.concat(documentToScreenMatrix)
            val pageLayout = state.pageLayout
            if (pageLayout != null) {
                pageLayout.orderedPageSpecs().forEach { pageSpec ->
                    val pageRect = pageLayout.pageRect(pageSpec)
                    if (!intersects(pageRect, tileDocumentRect)) {
                        return@forEach
                    }
                    val pageSaveCount = canvas.save()
                    try {
                        canvas.clipRect(tileDocumentRect)
                        state.pageBackgroundRenderer.renderPage(
                            canvas = canvas,
                            pageIndex = pageSpec.index,
                            pageRect = pageRect,
                            viewportRect = tileDocumentRect,
                            state = state,
                        )
                    } finally {
                        canvas.restoreToCount(pageSaveCount)
                    }
                }
                return
            }

            val documentBounds = resolveDocumentBounds(state) ?: return
            if (!intersects(documentBounds, tileDocumentRect)) {
                return
            }
            val pageSaveCount = canvas.save()
            try {
                canvas.clipRect(tileDocumentRect)
                state.pageBackgroundRenderer.renderPage(
                    canvas = canvas,
                    pageIndex = 0,
                    pageRect = documentBounds,
                    viewportRect = tileDocumentRect,
                    state = state,
                )
            } finally {
                canvas.restoreToCount(pageSaveCount)
            }
        } finally {
            canvas.restoreToCount(saveCount)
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
                    val pageRect = pageLayout.pageRect(pageSpec)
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

            val documentBounds = resolveDocumentBounds(state) ?: return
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
                    val pageRect = pageLayout.pageRect(pageSpec)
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

            val documentBounds = resolveDocumentBounds(state) ?: return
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
        val documentBounds = resolveDocumentBounds(state) ?: return

        val clippedVisibleDocumentRect = RectF(visibleDocumentRect)
        if (!clippedVisibleDocumentRect.intersect(documentBounds)) {
            return
        }

        val scaleBucket = bucketScale(state.renderScaleBucket ?: state.viewportTransform.safeScale)
        val tileDocumentSize = tileSizePx / scaleBucket
        val startTileX = floor(clippedVisibleDocumentRect.left / tileDocumentSize).toInt()
        val endTileX = floor((clippedVisibleDocumentRect.right - 0.0001f) / tileDocumentSize).toInt()
        val startTileY = floor(clippedVisibleDocumentRect.top / tileDocumentSize).toInt()
        val endTileY = floor((clippedVisibleDocumentRect.bottom - 0.0001f) / tileDocumentSize).toInt()

        for (tileX in startTileX..endTileX) {
            val tileLeft = tileX * tileDocumentSize
            val tileRight = min(tileLeft + tileDocumentSize, documentBounds.right)
            if (tileRight <= documentBounds.left) {
                continue
            }
            for (tileY in startTileY..endTileY) {
                val tileTop = tileY * tileDocumentSize
                val tileBottom = min(tileTop + tileDocumentSize, documentBounds.bottom)
                if (tileBottom <= documentBounds.top) {
                    continue
                }

                val tileDocumentRect = RectF(
                    max(tileLeft, documentBounds.left),
                    max(tileTop, documentBounds.top),
                    tileRight,
                    tileBottom
                )
                if (tileDocumentRect.width() <= 0f || tileDocumentRect.height() <= 0f) {
                    continue
                }

                obtainTileBitmap(
                    state = state,
                    renderDocumentRect = tileDocumentRect,
                    scaleBucket = scaleBucket,
                    tileX = tileX,
                    tileY = tileY,
                    strokeDrawer = null,
                    allowSynchronousRender = true,
                )
            }
        }
    }

    override fun clearCache() {
        cache.evictAll()
        latestTileKeyByFallbackKey.clear()
        bitmapPool.clear()
        imageObjectRenderer.clearCache()
    }

    @Suppress("DEPRECATION")
    override fun trimMemory(level: Int) {
        when (level) {
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
            ComponentCallbacks2.TRIM_MEMORY_MODERATE,
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                cache.evictAll()
                latestTileKeyByFallbackKey.clear()
                bitmapPool.clear()
                imageObjectRenderer.clearCache()
            }

            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                cache.trimToSize((cache.maxSize() / 2).coerceAtLeast(1))
                bitmapPool.trimToHalf()
                imageObjectRenderer.trimToHalf()
            }
        }
    }

    private fun obtainTileBitmap(
        state: InkHistoryRenderState,
        renderDocumentRect: RectF,
        scaleBucket: Float,
        tileX: Int,
        tileY: Int,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
        allowSynchronousRender: Boolean,
    ): TileSnapshot? {
        val key = buildTileKey(state, renderDocumentRect, scaleBucket, tileX, tileY)
        synchronized(cache) {
            cache.get(key)?.let {
                return it
            }
        }
        if (!allowSynchronousRender) {
            if (state.deferCacheMisses) {
                state.onCacheMissDeferred?.invoke()
            }
            synchronized(cache) {
                latestTileKeyByFallbackKey[key.fallbackKey]?.let { latestTileKey ->
                    cache.get(latestTileKey)?.let { staleSnapshot ->
                        return staleSnapshot
                    }
                }
            }
            return null
        }

        val tileSnapshot = renderTileBitmap(state, renderDocumentRect, scaleBucket, strokeDrawer)
        synchronized(cache) {
            cache.put(key, tileSnapshot)
            latestTileKeyByFallbackKey[key.fallbackKey] = key
        }
        return tileSnapshot
    }

    private fun shouldUseCachedTilesOnly(state: InkHistoryRenderState): Boolean {
        return state.deferCacheMisses || state.isInteracting || state.isFastScrolling || state.pdfZoomingOutActive || state.viewportScaleUnsettled
    }

    private fun renderTileBitmap(
        state: InkHistoryRenderState,
        renderDocumentRect: RectF,
        scaleBucket: Float,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?
    ): TileSnapshot {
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
                viewportRect = RectF(renderDocumentRect),
                onCacheMissDeferred = null,
                onRenderedStrokeIds = null,
            ),
            strokeDrawer
        )
        return TileSnapshot(
            bitmap = bitmap,
            renderedStrokeIds = renderableStrokeIdsForTile(state, renderDocumentRect),
        )
    }

    private fun buildTileKey(
        state: InkHistoryRenderState,
        renderDocumentRect: RectF,
        scaleBucket: Float,
        tileX: Int,
        tileY: Int
    ): TileKey {
        val pageLayout = state.pageLayout
        val canvasDimensions = state.canvasDimensions
        val documentWidthPx = pageLayout?.documentWidthPx
            ?: canvasDimensions?.width?.toFloat()
            ?: state.canvasConfig.dimensions?.width?.toFloat()
            ?: renderDocumentRect.right
        val documentHeightPx = pageLayout?.documentHeightPx
            ?: canvasDimensions?.height?.toFloat()
            ?: state.canvasConfig.dimensions?.height?.toFloat()
            ?: renderDocumentRect.bottom
        val backgroundRenderer = state.pageBackgroundRenderer
        return TileKey(
            strokeSignature = strokeSignatureForTile(state, renderDocumentRect),
            fallbackKey = TileFallbackKey(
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
            documentWidthBits = documentWidthPx.toBits(),
            documentHeightBits = documentHeightPx.toBits(),
            pageGapBits = state.pageGapPx.toBits(),
            pageLayoutHash = pageLayout.hashCode(),
            invertYAxis = state.viewportTransform.invertYAxis
            )
        )
    }

    private fun bucketScale(scale: Float): Float {
        val stepped = ceil(scale / scaleBucketStep).toInt().coerceAtLeast(1) * scaleBucketStep
        return stepped.coerceAtLeast(scaleBucketStep)
    }

    private fun resolveDocumentBounds(state: InkHistoryRenderState): RectF? {
        val pageLayout = state.pageLayout
        if (pageLayout != null) {
            return RectF(0f, 0f, pageLayout.documentWidthPx, pageLayout.documentHeightPx)
        }

        val dimensions = state.canvasDimensions ?: state.canvasConfig.dimensions ?: return null
        return RectF(0f, 0f, dimensions.width.toFloat(), dimensions.height.toFloat())
    }

    private fun strokeSignatureForTile(state: InkHistoryRenderState, renderDocumentRect: RectF): Long {
        val strokes = renderableStrokesForTile(state, renderDocumentRect)
        var signature = 1125899906842597L
        strokes.forEach { stroke ->
            signature = signature * 31L + stroke.id.toLong()
            signature = signature * 31L + stroke.pageIndex.toLong()
            signature = signature * 31L + stroke.brush.hashCode().toLong()
            signature = signature * 31L + stroke.points.hashCode().toLong()
            signature = signature * 31L + stroke.inkStroke.hashCode().toLong()
            signature = signature * 31L + stroke.strokeUnitLengthCm.toBits().toLong()
            stroke.bounds?.let { bounds ->
                signature = signature * 31L + bounds.left.toBits().toLong()
                signature = signature * 31L + bounds.top.toBits().toLong()
                signature = signature * 31L + bounds.right.toBits().toLong()
                signature = signature * 31L + bounds.bottom.toBits().toLong()
            }
        }
        return signature
    }

    private fun renderableStrokeIdsForTile(state: InkHistoryRenderState, renderDocumentRect: RectF): Set<Int> {
        return renderableStrokesForTile(state, renderDocumentRect).mapTo(linkedSetOf()) { it.id }
    }

    private fun renderableStrokesForTile(state: InkHistoryRenderState, renderDocumentRect: RectF): List<Stroke> {
        val drawingData = state.drawingData ?: return emptyList()
        val readLock = drawingData.lock.readLock()
        readLock.lock()
        try {
            val pageLayout = state.pageLayout
            if (pageLayout != null) {
                val strokes = ArrayList<Stroke>()
                pageLayout.orderedPageSpecs().forEach { pageSpec ->
                    val pageRect = pageLayout.pageRect(pageSpec)
                    if (!intersects(pageRect, renderDocumentRect)) {
                        return@forEach
                    }
                    val pageStrokeViewport = RectF(renderDocumentRect).apply { intersect(pageRect) }
                    drawingData.strokesInPage(pageSpec.index, pageStrokeViewport).forEach { stroke ->
                        if (stroke.id !in state.hiddenStrokeIds && strokeIntersectsTile(stroke, renderDocumentRect)) {
                            strokes += stroke
                        }
                    }
                }
                return strokes
            }

            return drawingData.strokesInPage(0, renderDocumentRect)
                .filter { stroke -> stroke.id !in state.hiddenStrokeIds && strokeIntersectsTile(stroke, renderDocumentRect) }
        } finally {
            readLock.unlock()
        }
    }

    private fun strokeIntersectsTile(stroke: Stroke, renderDocumentRect: RectF): Boolean {
        val bounds = stroke.bounds ?: return true
        return intersects(bounds, renderDocumentRect)
    }
}
