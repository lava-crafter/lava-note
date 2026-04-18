package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.util.Log
import android.util.LruCache
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class TiledInkHistoryRenderer(
    private val delegate: InkHistoryRenderer,
    private val tileSizePx: Int,
    maxCacheSizeKb: Int,
    private val tileOverlapPx: Int = 24,
    private val scaleBucketStep: Float = 0.125f
) : InkHistoryRenderer {
    private data class TileKey(
        val contentRevision: Long,
        val backgroundRendererType: String,
        val backgroundRevision: Long,
        val hiddenStrokeIdsHash: Int,
        val scaleBucketBits: Int,
        val tileX: Int,
        val tileY: Int,
        val tileDocWidthBits: Int,
        val tileDocHeightBits: Int,
        val documentWidthBits: Int,
        val documentHeightBits: Int,
        val pageGapBits: Int,
        val pageSizeWidthBits: Int,
        val pageSizeHeightBits: Int,
        val invertYAxis: Boolean
    )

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
                oldValue.recycle()
            }
        }
    }

    override fun render(canvas: Canvas, state: InkHistoryRenderState) {
        val visibleDocumentRect = state.viewportRect
        if (visibleDocumentRect == null) {
            Log.d(
                "TiledInkHistoryRenderer",
                "render bypass visibleRect=null revision=${state.contentRevision} pageSize=${state.pageSize?.width}x${state.pageSize?.height} documentHeightPx=${state.documentHeightPx} scale=${state.viewportTransform.safeScale}"
            )
            delegate.render(canvas, state)
            return
        }

        val documentBounds = resolveDocumentBounds(state) ?: run {
            Log.d(
                "TiledInkHistoryRenderer",
                "render bypass documentBounds=null revision=${state.contentRevision} visibleRect=$visibleDocumentRect scale=${state.viewportTransform.safeScale}"
            )
            delegate.render(canvas, state)
            return
        }

        val clippedVisibleDocumentRect = RectF(visibleDocumentRect)
        if (!clippedVisibleDocumentRect.intersect(documentBounds)) {
            return
        }

        val scaleBucket = bucketScale(state.viewportTransform.safeScale)
        val tileDocumentSize = tileSizePx / scaleBucket
        val startTileX = floor(clippedVisibleDocumentRect.left / tileDocumentSize).toInt()
        val endTileX = floor((clippedVisibleDocumentRect.right - 0.0001f) / tileDocumentSize).toInt()
        val startTileY = floor(clippedVisibleDocumentRect.top / tileDocumentSize).toInt()
        val endTileY = floor((clippedVisibleDocumentRect.bottom - 0.0001f) / tileDocumentSize).toInt()
        val documentToScreenMatrix = state.viewportTransform.documentToScreenMatrix()
        val tileCount = (endTileX - startTileX + 1).coerceAtLeast(0) * (endTileY - startTileY + 1).coerceAtLeast(0)
        Log.d(
            "TiledInkHistoryRenderer",
            "render revision=${state.contentRevision} visibleRect=$visibleDocumentRect documentBounds=$documentBounds scale=${state.viewportTransform.safeScale} bucket=$scaleBucket tileSizePx=$tileSizePx tileDocumentSize=$tileDocumentSize tiles=$tileCount hidden=${state.hiddenStrokeIds.size}"
        )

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

                val renderDocumentRect = expandRenderRect(tileDocumentRect, documentBounds, scaleBucket)
                val bitmap = obtainTileBitmap(state, renderDocumentRect, scaleBucket, tileX, tileY)
                val renderScreenRect = RectF(renderDocumentRect).apply {
                    documentToScreenMatrix.mapRect(this)
                }
                val tileScreenRect = RectF(tileDocumentRect).apply {
                    documentToScreenMatrix.mapRect(this)
                }
                if (renderScreenRect.width() <= 0f || renderScreenRect.height() <= 0f) {
                    continue
                }

                canvas.save()
                try {
                    canvas.clipRect(tileScreenRect)
                    canvas.drawBitmap(bitmap, null, renderScreenRect, bitmapPaint)
                } finally {
                    canvas.restore()
                }
            }
        }
    }

    private fun obtainTileBitmap(
        state: InkHistoryRenderState,
        renderDocumentRect: RectF,
        scaleBucket: Float,
        tileX: Int,
        tileY: Int
    ): Bitmap {
        val key = buildTileKey(state, renderDocumentRect, scaleBucket, tileX, tileY)
        synchronized(cache) {
            cache.get(key)?.let {
                Log.d("TiledInkHistoryRenderer", "tile hit x=$tileX y=$tileY rev=${state.contentRevision} rect=$renderDocumentRect")
                return it
            }
        }

        val bitmap = renderTileBitmap(state, renderDocumentRect, scaleBucket)
        synchronized(cache) {
            cache.put(key, bitmap)
        }
        Log.d("TiledInkHistoryRenderer", "tile miss x=$tileX y=$tileY rev=${state.contentRevision} rect=$renderDocumentRect")
        return bitmap
    }

    private fun renderTileBitmap(
        state: InkHistoryRenderState,
        renderDocumentRect: RectF,
        scaleBucket: Float
    ): Bitmap {
        val renderWidthPx = max(1, ceil(renderDocumentRect.width() * scaleBucket).toInt())
        val renderHeightPx = max(1, ceil(renderDocumentRect.height() * scaleBucket).toInt())
        val bitmap = Bitmap.createBitmap(renderWidthPx, renderHeightPx, Bitmap.Config.ARGB_8888)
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
            )
        )
        return bitmap
    }

    private fun buildTileKey(
        state: InkHistoryRenderState,
        renderDocumentRect: RectF,
        scaleBucket: Float,
        tileX: Int,
        tileY: Int
    ): TileKey {
        val pageSize = state.pageSize
        val documentWidthPx = pageSize?.width?.toFloat() ?: state.canvasConfig.dimensions?.width?.toFloat() ?: renderDocumentRect.right
        val documentHeightPx = state.documentHeightPx ?: pageSize?.height?.toFloat() ?: state.canvasConfig.dimensions?.height?.toFloat() ?: renderDocumentRect.bottom
        val backgroundRenderer = state.pageBackgroundRenderer
        return TileKey(
            contentRevision = state.contentRevision,
            backgroundRendererType = backgroundRenderer::class.qualifiedName ?: backgroundRenderer::class.java.name,
            backgroundRevision = backgroundRenderer.cacheRevision,
            hiddenStrokeIdsHash = state.hiddenStrokeIds.hashCode(),
            scaleBucketBits = scaleBucket.toBits(),
            tileX = tileX,
            tileY = tileY,
            tileDocWidthBits = renderDocumentRect.width().toBits(),
            tileDocHeightBits = renderDocumentRect.height().toBits(),
            documentWidthBits = documentWidthPx.toBits(),
            documentHeightBits = documentHeightPx.toBits(),
            pageGapBits = state.pageGapPx.toBits(),
            pageSizeWidthBits = pageSize?.width?.toFloat()?.toBits() ?: 0,
            pageSizeHeightBits = pageSize?.height?.toFloat()?.toBits() ?: 0,
            invertYAxis = state.viewportTransform.invertYAxis
        )
    }

    private fun expandRenderRect(renderRect: RectF, documentBounds: RectF, scaleBucket: Float): RectF {
        val overlapDocumentPx = tileOverlapPx / scaleBucket
        return RectF(
            max(documentBounds.left, renderRect.left - overlapDocumentPx),
            max(documentBounds.top, renderRect.top - overlapDocumentPx),
            min(documentBounds.right, renderRect.right + overlapDocumentPx),
            min(documentBounds.bottom, renderRect.bottom + overlapDocumentPx)
        )
    }

    private fun bucketScale(scale: Float): Float {
        val stepped = (scale / scaleBucketStep).roundToInt().coerceAtLeast(1) * scaleBucketStep
        return stepped.coerceAtLeast(scaleBucketStep)
    }

    private fun resolveDocumentBounds(state: InkHistoryRenderState): RectF? {
        val pageSize = state.pageSize
        if (pageSize != null) {
            val heightPx = (state.documentHeightPx ?: pageSize.height.toFloat()).coerceAtLeast(pageSize.height.toFloat())
            return RectF(0f, 0f, pageSize.width.toFloat(), heightPx)
        }

        val dimensions = state.canvasConfig.dimensions ?: return null
        return RectF(0f, 0f, dimensions.width.toFloat(), dimensions.height.toFloat())
    }
}