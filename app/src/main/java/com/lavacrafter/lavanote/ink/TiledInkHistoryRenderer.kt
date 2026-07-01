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
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.content.ComponentCallbacks2
import android.util.Log
import android.util.LruCache
import com.lavacrafter.notes.BuildConfig
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG
import com.lavacrafter.notes.canvas.geometry.StrokeSpaceHelper
import com.lavacrafter.notes.data.PageContentType
import com.lavacrafter.notes.manager.Stroke
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

class TiledInkHistoryRenderer(
    private val delegate: InkHistoryRenderer,
    private val tileSizePx: Int,
    maxCacheSizeKb: Int,
    private val scaleBucketStep: Float = 0.125f
) : InkHistoryRenderer {
    internal data class VisibleTileDrawParams(
        val destinationRect: RectF,
        val filtered: Boolean,
    )

    private val bitmapPool = BitmapPool(maxCacheSizeKb * 1024 * 2) // Pool size 2x cache size
    private val imageObjectRenderer = ImageObjectRenderer()

    private companion object {
        private const val TILE_RENDER_PADDING_PX = 32
        private const val TILE_SOURCE_EDGE_GUARD_PX = 4
        private const val MAX_PRIORITY_SYNCHRONOUS_TILES = 4
    }
    private data class TileKey(
        val fallbackKey: TileFallbackKey,
    )

    private data class TileFallbackKey(
        val backgroundRendererType: String,
        val backgroundRevision: Long,
        val pageContentsSignature: Int,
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
        val pageLayoutSignature: Int,
        val invertYAxis: Boolean,
        val noteIdHash: Int,
        val drawingDataIdentityHash: Int,
    )

    private data class TileSnapshot(
        val renderBitmap: Bitmap,
        val displayBitmap: Bitmap,
        val renderedStrokeIds: Set<Int>,
        val contentRevision: Long,
    )

    private data class ObtainedTileSnapshot(
        val snapshot: TileSnapshot,
        val currentForRequestedKey: Boolean,
    )

    private data class TileSnapshotUpdate(
        val snapshot: TileSnapshot,
        val mode: String,
    )

    private data class RenderPassDiagnostics(
        var exactHitCount: Int = 0,
        var renderedCurrentCount: Int = 0,
        var cacheMissSkipCount: Int = 0,
        var staleResultCount: Int = 0,
    )

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        isFilterBitmap = true
        isAntiAlias = true
    }
    private val clippedBitmapPaint = Paint(bitmapPaint).apply {
        isFilterBitmap = false
    }
    private val latestTileKeyByFallbackKey = LinkedHashMap<TileFallbackKey, TileKey>()
    private val cache = object : LruCache<TileKey, TileSnapshot>(maxCacheSizeKb) {
        override fun sizeOf(key: TileKey, value: TileSnapshot): Int {
            return (value.renderBitmap.allocationByteCount + value.displayBitmap.allocationByteCount) / 1024
        }

        override fun entryRemoved(evicted: Boolean, key: TileKey, oldValue: TileSnapshot, newValue: TileSnapshot?) {
            if (latestTileKeyByFallbackKey[key.fallbackKey] == key) {
                latestTileKeyByFallbackKey.remove(key.fallbackKey)
            }
            recycleSnapshotBitmap(oldValue.renderBitmap, newValue)
            recycleSnapshotBitmap(oldValue.displayBitmap, newValue)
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

        val documentBounds = state.resolveHistoryDocumentBounds() ?: run {
            delegate.render(canvas, state, strokeDrawer)
            return
        }

        val clippedVisibleDocumentRect = RectF(visibleDocumentRect)
        if (!clippedVisibleDocumentRect.intersect(documentBounds)) {
            return
        }

        val scaleBucket = bucketScale(state.renderScaleBucket ?: state.viewportTransform.safeScale)
        val useCachedTilesOnly = state.shouldUseCachedHistoryTilesOnly()
        val settled = !(state.isInteracting || state.viewportScaleUnsettled || state.deferCacheMisses)
        val visibleTiles = HistoryTileGeometry.planVisibleTiles(
            visibleDocumentRect = clippedVisibleDocumentRect,
            documentBounds = documentBounds,
            viewportTransform = state.viewportTransform,
            scaleBucket = scaleBucket,
            tileSizePx = tileSizePx,
            snapToPixels = settled,
        )
        debugHistoryTileLog {
            "historyTileRenderPass: frame=${state.historyFrameId} visible=${visibleTiles.size} range=${visibleTiles.tileRangeSummary()} interacting=${state.isInteracting} fastScroll=${state.isFastScrolling} zoomOut=${state.pdfZoomingOutActive} scaleUnsettled=${state.viewportScaleUnsettled} useCachedTilesOnly=$useCachedTilesOnly settled=$settled renderScaleBucket=$scaleBucket viewportRect=$clippedVisibleDocumentRect"
        }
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
        val skippedTiles = ArrayList<HistoryRenderTile>()
        val staleTiles = ArrayList<HistoryRenderTile>()
        val visibleBounds = RectF(0f, 0f, canvas.width.toFloat(), canvas.height.toFloat())
        val diagnostics = RenderPassDiagnostics()
        var prioritySynchronousTiles = 0

        for (tile in visibleTiles) {
            val tileStrokeIds = renderableStrokeIdsForTile(renderState, tile.documentRect)
            tileStrokeIds.forEach { strokeId ->
                requiredVisibleTileCountByStrokeId[strokeId] = (requiredVisibleTileCountByStrokeId[strokeId] ?: 0) + 1
            }
            val priorityTile = useCachedTilesOnly &&
                prioritySynchronousTiles < MAX_PRIORITY_SYNCHRONOUS_TILES &&
                shouldRenderPriorityTile(renderState, tileStrokeIds)
            debugHistoryTileLog {
                "historyTilePlan: frame=${state.historyFrameId} ${tileSummary(tile)} strokeIds=${tileStrokeIds.size} priorityTile=$priorityTile useCachedTilesOnly=$useCachedTilesOnly settled=$settled"
            }
            val obtained = obtainTileBitmap(
                state = renderState,
                tile = tile,
                documentBounds = documentBounds,
                scaleBucket = scaleBucket,
                strokeDrawer = strokeDrawer,
                allowSynchronousRender = !useCachedTilesOnly || priorityTile,
                diagnostics = diagnostics,
            )
            if (priorityTile && obtained?.currentForRequestedKey == true) {
                prioritySynchronousTiles += 1
            }
            if (obtained == null) {
                debugHistoryTileLog {
                    "historyTileDrawSkip: frame=${state.historyFrameId} ${tileSummary(tile)} reason=cacheMissSkip useCachedTilesOnly=$useCachedTilesOnly priorityTile=$priorityTile"
                }
                skippedTiles += tile
                continue
            }
            val renderDocumentRect = paddedRenderDocumentRect(tile.documentRect, documentBounds, scaleBucket)
            val coreSourceRect = coreSourceRect(tile.documentRect, renderDocumentRect, obtained.snapshot.renderBitmap)
            val displaySourceRect = guardedBitmapSourceRect(obtained.snapshot.renderBitmap, coreSourceRect)
            val drawParams = visibleTileDrawParams(
                destinationRect = guardedDestinationRect(
                    coreDestinationRect = tile.screenRect,
                    coreSourceRect = coreSourceRect,
                    displaySourceRect = displaySourceRect,
                ),
                visibleBounds = visibleBounds,
            ) ?: continue
            drawVisibleTileBitmap(
                canvas = canvas,
                bitmap = obtained.snapshot.displayBitmap,
                destinationRect = drawParams.destinationRect,
                visibleBounds = visibleBounds,
                filtered = drawParams.filtered,
            )
            debugHistoryTileLog {
                "historyTileDraw: frame=${state.historyFrameId} ${tileSummary(tile)} current=${obtained.currentForRequestedKey} renderedStrokeCount=${obtained.snapshot.renderedStrokeIds.size} renderBitmap=${obtained.snapshot.renderBitmap.width}x${obtained.snapshot.renderBitmap.height} displayBitmap=${obtained.snapshot.displayBitmap.width}x${obtained.snapshot.displayBitmap.height} destinationRect=${drawParams.destinationRect} filtered=${drawParams.filtered} visibleBounds=$visibleBounds"
            }
            if (!obtained.currentForRequestedKey) {
                staleTiles += tile
            }
            if (obtained.currentForRequestedKey) {
                obtained.snapshot.renderedStrokeIds.forEach { strokeId ->
                    if (strokeId in tileStrokeIds) {
                        renderedVisibleTileCountByStrokeId[strokeId] = (renderedVisibleTileCountByStrokeId[strokeId] ?: 0) + 1
                    }
                }
            }
        }
        logViewportTileAnomalies(
            canvas = canvas,
            state = renderState,
            visibleTiles = visibleTiles,
            skippedTiles = skippedTiles,
            staleTiles = staleTiles,
            useCachedTilesOnly = useCachedTilesOnly,
            scaleBucket = scaleBucket,
        )
        state.onHistoryTileFrameDiagnostics?.invoke(
            HistoryTileFrameDiagnostics(
                frameId = state.historyFrameId,
                visibleTileCount = visibleTiles.size,
                visibleTileRange = visibleTiles.tileRangeSummary(),
                renderedCurrentCount = diagnostics.renderedCurrentCount,
                exactHitCount = diagnostics.exactHitCount,
                cacheMissSkipCount = diagnostics.cacheMissSkipCount,
                staleResultCount = diagnostics.staleResultCount,
                skippedTileCount = skippedTiles.size,
                staleTileCount = staleTiles.size,
                interacting = state.isInteracting,
                scaleUnsettled = state.viewportScaleUnsettled,
                zoomOut = state.pdfZoomingOutActive,
                viewportRect = RectF(state.viewportRect),
            )
        )
        logHistoryTileFrameSummary(
            state = renderState,
            visibleTiles = visibleTiles,
            skippedTiles = skippedTiles,
            staleTiles = staleTiles,
            diagnostics = diagnostics,
        )
        val fullyRenderedStrokeIds = renderedVisibleTileCountByStrokeId
            .filter { (strokeId, renderedTileCount) -> renderedTileCount >= (requiredVisibleTileCountByStrokeId[strokeId] ?: Int.MAX_VALUE) }
            .keys
        if (fullyRenderedStrokeIds.isNotEmpty()) {
            logHistoryTile(
                "frame=${renderState.historyFrameId} historyRenderedIds: currentOnly count=${fullyRenderedStrokeIds.size} requiredStrokeCount=${requiredVisibleTileCountByStrokeId.size} visibleTileCount=${visibleTiles.size} revision=${renderState.contentRevision}"
            )
            state.onRenderedStrokeIds?.invoke(fullyRenderedStrokeIds)
        }
    }

    private fun drawVisiblePageBackgrounds(
        canvas: Canvas,
        state: InkHistoryRenderState,
        visibleDocumentRect: RectF,
    ) {
        val pageLayout = state.pageLayout
        if (pageLayout != null) {
            pageLayout.visiblePageSpecs(visibleDocumentRect).forEach { pageSpec ->
                val pageRect = pageLayout.pageRect(pageSpec)
                renderPageLocal(canvas, state, pageRect, visibleDocumentRect) { pageRectLocal, visibleRectLocal ->
                    state.pageBackgroundRenderer.renderPage(
                        canvas = canvas,
                        pageIndex = pageSpec.index,
                        pageRect = pageRectLocal,
                        viewportRect = visibleRectLocal,
                        state = state,
                    )
                }
            }
            return
        }

        val documentBounds = state.resolveHistoryDocumentBounds() ?: return
        renderPageLocal(canvas, state, documentBounds, visibleDocumentRect) { pageRectLocal, visibleRectLocal ->
            state.pageBackgroundRenderer.renderPage(
                canvas = canvas,
                pageIndex = 0,
                pageRect = pageRectLocal,
                viewportRect = visibleRectLocal,
                state = state,
            )
        }
    }

    private fun drawVisibleImageObjects(
        canvas: Canvas,
        state: InkHistoryRenderState,
        visibleDocumentRect: RectF,
    ) {
        val pageLayout = state.pageLayout
        if (pageLayout != null) {
            pageLayout.visiblePageSpecs(visibleDocumentRect).forEach { pageSpec ->
                val pageRect = pageLayout.pageRect(pageSpec)
                renderPageLocal(canvas, state, pageRect, visibleDocumentRect) { pageRectLocal, visibleRectLocal ->
                    val saveCount = canvas.save()
                    try {
                        canvas.clipRect(pageRectLocal)
                        imageObjectRenderer.renderPageImages(
                            canvas = canvas,
                            pageIndex = pageSpec.index,
                            pageTopPx = 0f,
                            pageLeftPx = 0f,
                            viewportRect = visibleRectLocal,
                            state = state,
                        )
                    } finally {
                        canvas.restoreToCount(saveCount)
                    }
                }
            }
            return
        }

        val documentBounds = state.resolveHistoryDocumentBounds() ?: return
        renderPageLocal(canvas, state, documentBounds, visibleDocumentRect) { pageRectLocal, visibleRectLocal ->
            val saveCount = canvas.save()
            try {
                canvas.clipRect(pageRectLocal)
                imageObjectRenderer.renderPageImages(
                    canvas = canvas,
                    pageIndex = 0,
                    pageTopPx = 0f,
                    pageLeftPx = 0f,
                    viewportRect = visibleRectLocal,
                    state = state,
                )
            } finally {
                canvas.restoreToCount(saveCount)
            }
        }
    }

    private inline fun renderPageLocal(
        canvas: Canvas,
        state: InkHistoryRenderState,
        pageRectDocument: RectF,
        visibleDocumentRect: RectF,
        block: (pageRectLocal: RectF, visibleRectLocal: RectF) -> Unit,
    ) {
        val visibleRectDocument = RectF(pageRectDocument)
        if (!visibleRectDocument.intersect(visibleDocumentRect)) {
            return
        }
        val pageRectLocal = RectF(0f, 0f, pageRectDocument.width(), pageRectDocument.height())
        val visibleRectLocal = RectF(
            visibleRectDocument.left - pageRectDocument.left,
            visibleRectDocument.top - pageRectDocument.top,
            visibleRectDocument.right - pageRectDocument.left,
            visibleRectDocument.bottom - pageRectDocument.top,
        )
        val saveCount = canvas.save()
        try {
            canvas.concat(
                state.viewportTransform.documentToScreenMatrix(
                    documentOriginX = pageRectDocument.left.toDouble(),
                    documentOriginY = pageRectDocument.top.toDouble(),
                )
            )
            block(pageRectLocal, visibleRectLocal)
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }

    private fun InkHistoryRenderState.hasPdfBackground(): Boolean {
        return pageLayout?.hasPdfContent ?: pageContents.any { it.type == PageContentType.PDF }
    }

    private fun intersects(left: RectF, right: RectF): Boolean {
        return left.left < right.right && left.right > right.left && left.top < right.bottom && left.bottom > right.top
    }

    override fun prefetch(state: InkHistoryRenderState) {
        val visibleDocumentRect = state.viewportRect ?: return
        val documentBounds = state.resolveHistoryDocumentBounds() ?: return

        val clippedVisibleDocumentRect = RectF(visibleDocumentRect)
        if (!clippedVisibleDocumentRect.intersect(documentBounds)) {
            return
        }

        val scaleBucket = bucketScale(state.renderScaleBucket ?: state.viewportTransform.safeScale)
        val visibleTiles = HistoryTileGeometry.planVisibleTiles(
            visibleDocumentRect = clippedVisibleDocumentRect,
            documentBounds = documentBounds,
            viewportTransform = state.viewportTransform,
            scaleBucket = scaleBucket,
            tileSizePx = tileSizePx,
            snapToPixels = false,
        )
        debugHistoryTileLog {
            "historyTilePrefetchPass: frame=${state.historyFrameId} visible=${visibleTiles.size} range=${visibleTiles.tileRangeSummary()} renderScaleBucket=$scaleBucket viewportRect=$clippedVisibleDocumentRect"
        }

        for (tile in visibleTiles) {
            debugHistoryTileLog {
                "historyTilePrefetch: frame=${state.historyFrameId} ${tileSummary(tile)}"
            }
            obtainTileBitmap(
                state = state,
                tile = tile,
                documentBounds = documentBounds,
                scaleBucket = scaleBucket,
                strokeDrawer = null,
                allowSynchronousRender = true,
                diagnostics = RenderPassDiagnostics(),
            )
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
        tile: HistoryRenderTile,
        documentBounds: RectF,
        scaleBucket: Float,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?,
        allowSynchronousRender: Boolean,
        diagnostics: RenderPassDiagnostics,
    ): ObtainedTileSnapshot? {
        val renderDocumentRect = paddedRenderDocumentRect(tile.documentRect, documentBounds, scaleBucket)
        val key = buildTileKey(state, renderDocumentRect, scaleBucket, tile.tileX, tile.tileY)
        var staleExactSnapshot: TileSnapshot? = null
        synchronized(cache) {
            cache.get(key)?.let {
                if (isSnapshotCurrentForTile(state, tile, scaleBucket, it)) {
                    diagnostics.exactHitCount += 1
                    logHistoryTile("frame=${state.historyFrameId} historyTile: exactHit ${tileSummary(tile)} revision=${it.contentRevision}")
                    return ObtainedTileSnapshot(snapshot = it, currentForRequestedKey = true)
                }
                staleExactSnapshot = it
            }
        }
        if (!allowSynchronousRender) {
            if (state.deferCacheMisses) {
                state.onCacheMissDeferred?.invoke()
            }
            synchronized(cache) {
                cache.get(key)?.let { staleSnapshot ->
                    diagnostics.staleResultCount += 1
                    logHistoryTile(
                        "frame=${state.historyFrameId} historyTile: dirtyFallback ${tileSummary(tile)} stateRevision=${state.contentRevision} staleRevision=${staleSnapshot.contentRevision}"
                    )
                    return ObtainedTileSnapshot(snapshot = staleSnapshot, currentForRequestedKey = false)
                }
                latestTileKeyByFallbackKey[key.fallbackKey]?.let { latestTileKey ->
                    cache.get(latestTileKey)?.let { staleSnapshot ->
                        diagnostics.staleResultCount += 1
                        logHistoryTile(
                            "frame=${state.historyFrameId} historyTile: staleFallback ${tileSummary(tile)} stateRevision=${state.contentRevision} staleRevision=${staleSnapshot.contentRevision}"
                        )
                        return ObtainedTileSnapshot(snapshot = staleSnapshot, currentForRequestedKey = false)
                    }
                }
            }
            diagnostics.cacheMissSkipCount += 1
            logHistoryTile(
                "frame=${state.historyFrameId} historyTile: cacheMissSkip ${tileSummary(tile)} stateRevision=${state.contentRevision} renderScaleBucket=$scaleBucket interacting=${state.isInteracting} fastScroll=${state.isFastScrolling} zoomOut=${state.pdfZoomingOutActive} scaleUnsettled=${state.viewportScaleUnsettled} deferCacheMisses=${state.deferCacheMisses} allowSync=$allowSynchronousRender"
            )
            return null
        }

        staleExactSnapshot?.let { snapshot ->
            tryAppendToSnapshot(
                state = state,
                tile = tile,
                renderDocumentRect = renderDocumentRect,
                scaleBucket = scaleBucket,
                snapshot = snapshot,
            )?.let { updatedSnapshot ->
                synchronized(cache) {
                    cache.put(key, updatedSnapshot.snapshot)
                    latestTileKeyByFallbackKey[key.fallbackKey] = key
                }
                state.historyTileInvalidation?.onTileRendered(
                    tileX = tile.tileX,
                    tileY = tile.tileY,
                    tileDocumentRect = tile.documentRect,
                    scaleBucket = scaleBucket,
                    renderedContentRevision = state.contentRevision,
                )
                logHistoryTile(
                    "frame=${state.historyFrameId} historyTile: ${updatedSnapshot.mode} ${tileSummary(tile)} revision=${updatedSnapshot.snapshot.contentRevision} renderedStrokeCount=${updatedSnapshot.snapshot.renderedStrokeIds.size}"
                )
                return ObtainedTileSnapshot(snapshot = updatedSnapshot.snapshot, currentForRequestedKey = true)
            }
        }

        val tileSnapshot = renderTileBitmap(state, tile, renderDocumentRect, scaleBucket, key, strokeDrawer)
        synchronized(cache) {
            cache.put(key, tileSnapshot)
            latestTileKeyByFallbackKey[key.fallbackKey] = key
        }
        state.historyTileInvalidation?.onTileRendered(
            tileX = tile.tileX,
            tileY = tile.tileY,
            tileDocumentRect = tile.documentRect,
            scaleBucket = scaleBucket,
            renderedContentRevision = state.contentRevision,
        )
        logHistoryTile(
            "frame=${state.historyFrameId} historyTile: renderedCurrent ${tileSummary(tile)} revision=${tileSnapshot.contentRevision} renderedStrokeCount=${tileSnapshot.renderedStrokeIds.size}"
        )
        diagnostics.renderedCurrentCount += 1
        return ObtainedTileSnapshot(snapshot = tileSnapshot, currentForRequestedKey = true)
    }

    private fun tryAppendToSnapshot(
        state: InkHistoryRenderState,
        tile: HistoryRenderTile,
        renderDocumentRect: RectF,
        scaleBucket: Float,
        snapshot: TileSnapshot,
    ): TileSnapshotUpdate? {
        val appendMutation = state.historyTileAppendMutation ?: return null
        if (appendMutation.contentRevision != state.contentRevision) {
            return null
        }
        if (snapshot.contentRevision >= appendMutation.contentRevision) {
            return null
        }
        val tileStrokeAppender = delegate as? TileLocalStrokeAppender ?: return null
        val candidateStrokes = appendMutation.addedStrokes.filterTo(ArrayList()) { stroke ->
            stroke.id !in snapshot.renderedStrokeIds && strokeIntersectsTile(stroke, renderDocumentRect, resolvePageRect(state, stroke))
        }
        if (candidateStrokes.isEmpty()) {
            return TileSnapshotUpdate(
                snapshot = snapshot.copy(contentRevision = state.contentRevision),
                mode = "appendAdvanceRevision",
            )
        }
        val coreSourceRect = coreSourceRect(tile.documentRect, renderDocumentRect, snapshot.renderBitmap)
        val snapshotCanvas = Canvas(snapshot.renderBitmap)
        val renderedStrokeIds = tileStrokeAppender.appendTileLocalStrokes(
            canvas = snapshotCanvas,
            state = state.copy(
                renderPageBackgrounds = false,
                renderImageObjects = false,
                onCacheMissDeferred = null,
                onRenderedStrokeIds = null,
            ),
            renderDocumentRect = renderDocumentRect,
            tileOriginDocumentX = renderDocumentRect.left.toDouble(),
            tileOriginDocumentY = renderDocumentRect.top.toDouble(),
            scaleBucket = scaleBucket,
            strokes = candidateStrokes,
        )
        clearBitmapOutsideCoreSourceRect(
            canvas = snapshotCanvas,
            bitmap = snapshot.renderBitmap,
            coreSourceRect = coreSourceRect,
        )
        val displayBitmap = syncDisplayBitmap(
            renderBitmap = snapshot.renderBitmap,
            coreSourceRect = coreSourceRect,
            existingDisplayBitmap = snapshot.displayBitmap,
        )
        return TileSnapshotUpdate(
            snapshot = snapshot.copy(
                displayBitmap = displayBitmap,
                renderedStrokeIds = snapshot.renderedStrokeIds + renderedStrokeIds,
                contentRevision = state.contentRevision,
            ),
            mode = if (renderedStrokeIds.isEmpty()) "appendNoVisibleStroke" else "appendApplied",
        )
    }

    private fun isSnapshotCurrentForTile(
        state: InkHistoryRenderState,
        tile: HistoryRenderTile,
        scaleBucket: Float,
        snapshot: TileSnapshot,
    ): Boolean {
        val invalidation = state.historyTileInvalidation
        return if (invalidation != null) {
            !invalidation.isTileDirty(
                tileX = tile.tileX,
                tileY = tile.tileY,
                tileDocumentRect = tile.documentRect,
                scaleBucket = scaleBucket,
                snapshotContentRevision = snapshot.contentRevision,
            )
        } else {
            snapshot.contentRevision == state.contentRevision
        }
    }

    private fun shouldRenderPriorityTile(state: InkHistoryRenderState, tileStrokeIds: Set<Int>): Boolean {
        val appendMutation = state.historyTileAppendMutation ?: return false
        if (state.isInteracting || state.isFastScrolling || state.pdfZoomingOutActive || state.viewportScaleUnsettled) {
            return false
        }
        return appendMutation.addedStrokes.any { it.id in tileStrokeIds }
    }

    private fun paddedRenderDocumentRect(coreDocumentRect: RectF, documentBounds: RectF, scaleBucket: Float): RectF {
        val paddingDocument = TILE_RENDER_PADDING_PX / scaleBucket.coerceAtLeast(0.001f)
        return RectF(
            (coreDocumentRect.left - paddingDocument).coerceAtLeast(documentBounds.left),
            (coreDocumentRect.top - paddingDocument).coerceAtLeast(documentBounds.top),
            (coreDocumentRect.right + paddingDocument).coerceAtMost(documentBounds.right),
            (coreDocumentRect.bottom + paddingDocument).coerceAtMost(documentBounds.bottom),
        )
    }

    private fun coreSourceRect(coreDocumentRect: RectF, renderDocumentRect: RectF, bitmap: Bitmap): Rect {
        val scaleX = bitmap.width / renderDocumentRect.width().coerceAtLeast(0.001f)
        val scaleY = bitmap.height / renderDocumentRect.height().coerceAtLeast(0.001f)
        val left = ((coreDocumentRect.left - renderDocumentRect.left) * scaleX).roundToInt().coerceIn(0, bitmap.width - 1)
        val top = ((coreDocumentRect.top - renderDocumentRect.top) * scaleY).roundToInt().coerceIn(0, bitmap.height - 1)
        val right = ((coreDocumentRect.right - renderDocumentRect.left) * scaleX).roundToInt().coerceIn(left + 1, bitmap.width)
        val bottom = ((coreDocumentRect.bottom - renderDocumentRect.top) * scaleY).roundToInt().coerceIn(top + 1, bitmap.height)
        return Rect(left, top, right, bottom)
    }

    private fun clearBitmapOutsideCoreSourceRect(canvas: Canvas, bitmap: Bitmap, coreSourceRect: Rect) {
        if (bitmap.width <= 0 || bitmap.height <= 0) {
            return
        }
        val keepRect = guardedBitmapSourceRect(bitmap, coreSourceRect)

        if (keepRect.left > 0) {
            clearBitmapBand(canvas, 0, 0, keepRect.left, bitmap.height)
        }
        if (keepRect.top > 0) {
            clearBitmapBand(canvas, 0, 0, bitmap.width, keepRect.top)
        }
        if (keepRect.right < bitmap.width) {
            clearBitmapBand(canvas, keepRect.right, 0, bitmap.width, bitmap.height)
        }
        if (keepRect.bottom < bitmap.height) {
            clearBitmapBand(canvas, 0, keepRect.bottom, bitmap.width, bitmap.height)
        }
    }

    private fun guardedBitmapSourceRect(bitmap: Bitmap, coreSourceRect: Rect): Rect {
        val keepRect = Rect(
            (coreSourceRect.left - TILE_SOURCE_EDGE_GUARD_PX).coerceIn(0, bitmap.width),
            (coreSourceRect.top - TILE_SOURCE_EDGE_GUARD_PX).coerceIn(0, bitmap.height),
            (coreSourceRect.right + TILE_SOURCE_EDGE_GUARD_PX).coerceIn(0, bitmap.width),
            (coreSourceRect.bottom + TILE_SOURCE_EDGE_GUARD_PX).coerceIn(0, bitmap.height),
        )
        if (keepRect.right < keepRect.left) {
            keepRect.right = keepRect.left
        }
        if (keepRect.bottom < keepRect.top) {
            keepRect.bottom = keepRect.top
        }
        return keepRect
    }

    private fun guardedDestinationRect(
        coreDestinationRect: RectF,
        coreSourceRect: Rect,
        displaySourceRect: Rect,
    ): RectF {
        if (coreSourceRect.isEmpty || coreDestinationRect.width() <= 0f || coreDestinationRect.height() <= 0f) {
            return RectF(coreDestinationRect)
        }
        val scaleX = coreDestinationRect.width() / coreSourceRect.width().coerceAtLeast(1).toFloat()
        val scaleY = coreDestinationRect.height() / coreSourceRect.height().coerceAtLeast(1).toFloat()
        return RectF(
            coreDestinationRect.left - (coreSourceRect.left - displaySourceRect.left) * scaleX,
            coreDestinationRect.top - (coreSourceRect.top - displaySourceRect.top) * scaleY,
            coreDestinationRect.right + (displaySourceRect.right - coreSourceRect.right) * scaleX,
            coreDestinationRect.bottom + (displaySourceRect.bottom - coreSourceRect.bottom) * scaleY,
        )
    }

    private fun clearBitmapBand(canvas: Canvas, left: Int, top: Int, right: Int, bottom: Int) {
        if (left >= right || top >= bottom) {
            return
        }
        val saveCount = canvas.save()
        try {
            canvas.clipRect(left, top, right, bottom)
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }

    internal fun visibleTileDrawParams(
        destinationRect: RectF,
        visibleBounds: RectF,
    ): VisibleTileDrawParams? {
        if (destinationRect.width() <= 0f || destinationRect.height() <= 0f) {
            return null
        }

        val intersectsVisibleBounds = RectF(destinationRect).intersect(visibleBounds)
        if (!intersectsVisibleBounds) {
            return null
        }
        val fullyVisible = destinationRect.left >= visibleBounds.left &&
            destinationRect.top >= visibleBounds.top &&
            destinationRect.right <= visibleBounds.right &&
            destinationRect.bottom <= visibleBounds.bottom

        return VisibleTileDrawParams(
            destinationRect = RectF(destinationRect),
            filtered = fullyVisible,
        )
    }

    private fun drawVisibleTileBitmap(
        canvas: Canvas,
        bitmap: Bitmap,
        destinationRect: RectF,
        visibleBounds: RectF,
        filtered: Boolean,
    ) {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0 || destinationRect.width() <= 0f || destinationRect.height() <= 0f) {
            return
        }

        val clippedDestinationRect = RectF(destinationRect)
        if (!clippedDestinationRect.intersect(visibleBounds) ||
            clippedDestinationRect.width() <= 0f ||
            clippedDestinationRect.height() <= 0f
        ) {
            return
        }

        val scaleX = destinationRect.width() / bitmap.width.toFloat().coerceAtLeast(1f)
        val scaleY = destinationRect.height() / bitmap.height.toFloat().coerceAtLeast(1f)
        val directPlacement = kotlin.math.abs(scaleX - 1f) < 0.0001f && kotlin.math.abs(scaleY - 1f) < 0.0001f
        val saveCount = canvas.save()
        try {
            canvas.clipRect(clippedDestinationRect)
            if (directPlacement) {
                canvas.drawBitmap(bitmap, destinationRect.left, destinationRect.top, if (filtered) bitmapPaint else clippedBitmapPaint)
            } else {
                canvas.translate(destinationRect.left, destinationRect.top)
                canvas.scale(scaleX, scaleY)
                canvas.drawBitmap(bitmap, 0f, 0f, if (filtered) bitmapPaint else clippedBitmapPaint)
            }
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }

    private fun renderTileBitmap(
        state: InkHistoryRenderState,
        tile: HistoryRenderTile,
        renderDocumentRect: RectF,
        scaleBucket: Float,
        key: TileKey,
        strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?
    ): TileSnapshot {
        val renderWidthPx = max(1, (renderDocumentRect.width() * scaleBucket).roundToInt())
        val renderHeightPx = max(1, (renderDocumentRect.height() * scaleBucket).roundToInt())
        val renderBitmap = bitmapPool.obtain(renderWidthPx, renderHeightPx, Bitmap.Config.ARGB_8888)
        val tileCanvas = Canvas(renderBitmap)
        val tileLocalRenderer = delegate as? TileLocalInkHistoryRenderer
        val renderedStrokeIds = if (tileLocalRenderer != null) {
            tileLocalRenderer.renderTileLocal(
                canvas = tileCanvas,
                state = state.copy(
                    onCacheMissDeferred = null,
                    onRenderedStrokeIds = null,
                ),
                renderDocumentRect = renderDocumentRect,
                tileOriginDocumentX = renderDocumentRect.left.toDouble(),
                tileOriginDocumentY = renderDocumentRect.top.toDouble(),
                scaleBucket = scaleBucket,
                strokeDrawer = strokeDrawer,
            )
        } else {
            val renderedIds = linkedSetOf<Int>()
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
                    onRenderedStrokeIds = { renderedIds += it },
                ),
                strokeDrawer
            )
            renderedIds
        }
        val coreSourceRect = coreSourceRect(tile.documentRect, renderDocumentRect, renderBitmap)
        clearBitmapOutsideCoreSourceRect(
            canvas = tileCanvas,
            bitmap = renderBitmap,
            coreSourceRect = coreSourceRect,
        )
        val displayBitmap = syncDisplayBitmap(
            renderBitmap = renderBitmap,
            coreSourceRect = coreSourceRect,
        )

        return TileSnapshot(
            renderBitmap = renderBitmap,
            displayBitmap = displayBitmap,
            renderedStrokeIds = renderedStrokeIds,
            contentRevision = state.contentRevision,
        )
    }

    private fun recycleSnapshotBitmap(bitmap: Bitmap, newValue: TileSnapshot?) {
        if (bitmap === newValue?.renderBitmap || bitmap === newValue?.displayBitmap || bitmap.isRecycled) {
            return
        }
        bitmapPool.recycle(bitmap)
    }

    private fun syncDisplayBitmap(
        renderBitmap: Bitmap,
        coreSourceRect: Rect,
        existingDisplayBitmap: Bitmap? = null,
    ): Bitmap {
        val displaySourceRect = guardedBitmapSourceRect(renderBitmap, coreSourceRect)
        val displayWidth = displaySourceRect.width().coerceAtLeast(1)
        val displayHeight = displaySourceRect.height().coerceAtLeast(1)
        val displayBitmap = if (
            existingDisplayBitmap != null &&
            !existingDisplayBitmap.isRecycled &&
            existingDisplayBitmap.width == displayWidth &&
            existingDisplayBitmap.height == displayHeight
        ) {
            existingDisplayBitmap.eraseColor(Color.TRANSPARENT)
            existingDisplayBitmap
        } else {
            if (
                existingDisplayBitmap != null &&
                existingDisplayBitmap !== renderBitmap &&
                !existingDisplayBitmap.isRecycled
            ) {
                bitmapPool.recycle(existingDisplayBitmap)
            }
            bitmapPool.obtain(displayWidth, displayHeight, Bitmap.Config.ARGB_8888)
        }
        val displayCanvas = Canvas(displayBitmap)
        val saveCount = displayCanvas.save()
        try {
            displayCanvas.clipRect(0, 0, displayWidth, displayHeight)
            displayCanvas.drawBitmap(
                renderBitmap,
                -displaySourceRect.left.toFloat(),
                -displaySourceRect.top.toFloat(),
                clippedBitmapPaint,
            )
        } finally {
            displayCanvas.restoreToCount(saveCount)
        }
        return displayBitmap
    }

    private fun logHistoryTile(message: String) {
        if (BuildConfig.DEBUG) {
            Log.d("LongNoteInk", message)
        }
    }

    private fun logStrokeQueryMetrics(message: String) {
        if (BuildConfig.DEBUG) {
            Log.d(LONG_NOTE_INK_EXPERIMENT_TAG, message)
        }
    }

    private inline fun debugHistoryTileLog(crossinline message: () -> String) {
        if (BuildConfig.DEBUG) {
            Log.d(LONG_NOTE_INK_EXPERIMENT_TAG, message())
        }
    }

    private fun logViewportTileAnomalies(
        canvas: Canvas,
        state: InkHistoryRenderState,
        visibleTiles: List<HistoryRenderTile>,
        skippedTiles: List<HistoryRenderTile>,
        staleTiles: List<HistoryRenderTile>,
        useCachedTilesOnly: Boolean,
        scaleBucket: Float,
    ) {
        if (skippedTiles.isEmpty() && staleTiles.isEmpty()) {
            return
        }
        val leftEdgeSkipped = skippedTiles.filter { it.screenRect.intersectsVerticalEdge(0f) }
        val rightEdgeSkipped = skippedTiles.filter { it.screenRect.intersectsVerticalEdge(canvas.width.toFloat()) }
        val leftEdgeStale = staleTiles.filter { it.screenRect.intersectsVerticalEdge(0f) }
        val rightEdgeStale = staleTiles.filter { it.screenRect.intersectsVerticalEdge(canvas.width.toFloat()) }
        val visibleRangeSummary = visibleTiles.tileRangeSummary()
        val skippedSummary = skippedTiles.take(4).joinToString(" | ") { tileSummary(it) }
        val staleSummary = staleTiles.take(4).joinToString(" | ") { tileSummary(it) }
        logHistoryTile(
            "frame=${state.historyFrameId} historyViewportTiles: visible=${visibleTiles.size} range=$visibleRangeSummary skipped=${skippedTiles.size} stale=${staleTiles.size} leftSkipped=${leftEdgeSkipped.size} rightSkipped=${rightEdgeSkipped.size} leftStale=${leftEdgeStale.size} rightStale=${rightEdgeStale.size} cacheOnly=$useCachedTilesOnly interacting=${state.isInteracting} fastScroll=${state.isFastScrolling} zoomOut=${state.pdfZoomingOutActive} scaleUnsettled=${state.viewportScaleUnsettled} deferCacheMisses=${state.deferCacheMisses} renderScaleBucket=$scaleBucket viewportRect=${state.viewportRect} skippedTiles=$skippedSummary staleTiles=$staleSummary"
        )
    }

    private fun logHistoryTileFrameSummary(
        state: InkHistoryRenderState,
        visibleTiles: List<HistoryRenderTile>,
        skippedTiles: List<HistoryRenderTile>,
        staleTiles: List<HistoryRenderTile>,
        diagnostics: RenderPassDiagnostics,
    ) {
        logHistoryTile(
            "historyFrameSummary: frame=${state.historyFrameId} visible=${visibleTiles.size} range=${visibleTiles.tileRangeSummary()} renderedCurrent=${diagnostics.renderedCurrentCount} exactHit=${diagnostics.exactHitCount} cacheMissSkip=${diagnostics.cacheMissSkipCount} staleResults=${diagnostics.staleResultCount} skipped=${skippedTiles.size} stale=${staleTiles.size} interacting=${state.isInteracting} fastScroll=${state.isFastScrolling} zoomOut=${state.pdfZoomingOutActive} scaleUnsettled=${state.viewportScaleUnsettled} renderScaleBucket=${state.renderScaleBucket ?: state.viewportTransform.safeScale} viewportRect=${state.viewportRect}"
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
            fallbackKey = TileFallbackKey(
            backgroundRendererType = backgroundRenderer::class.qualifiedName ?: backgroundRenderer::class.java.name,
            backgroundRevision = if (state.renderPageBackgrounds) backgroundRenderer.cacheRevision else 0L,
            pageContentsSignature = pageLayout?.renderSignature ?: if (state.renderPageBackgrounds) state.pageContents.hashCode() else 0,
            imageObjectsHash = if (state.renderImageObjects && state.imageObjects.isNotEmpty()) state.imageObjects.hashCode() else 0,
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
            pageLayoutSignature = pageLayout?.renderSignature ?: 0,
            invertYAxis = state.viewportTransform.invertYAxis,
            noteIdHash = state.noteId?.hashCode() ?: 0,
            drawingDataIdentityHash = state.drawingData?.let { System.identityHashCode(it) } ?: 0,
            )
        )
    }

    private fun bucketScale(scale: Float): Float {
        val stepped = ceil(scale / scaleBucketStep).toInt().coerceAtLeast(1) * scaleBucketStep
        return stepped.coerceAtLeast(scaleBucketStep)
    }

    private fun resolvePageRect(state: InkHistoryRenderState, stroke: Stroke): RectF? {
        return StrokeSpaceHelper.resolvePageRect(
            stroke = stroke,
            pageLayout = state.pageLayout,
            canvasDimensions = state.canvasDimensions,
            canvasConfig = state.canvasConfig,
        )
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
                var candidateStrokeCount = 0
                // Long notes should avoid scanning every page for each visible tile.
                pageLayout.visiblePageSpecs(renderDocumentRect).forEach { pageSpec ->
                    val pageRect = pageLayout.pageRect(pageSpec)
                    if (!intersects(pageRect, renderDocumentRect)) {
                        return@forEach
                    }
                    val pageStrokeViewport = RectF(renderDocumentRect).apply { intersect(pageRect) }
                    val pageCandidates = drawingData.strokesInPage(
                        pageIndex = pageSpec.index,
                        viewportRect = pageStrokeViewport,
                        pageRect = pageRect,
                    )
                    candidateStrokeCount += pageCandidates.size
                    pageCandidates.forEach { stroke ->
                        if (stroke.id !in state.hiddenStrokeIds && strokeIntersectsTile(stroke, renderDocumentRect, pageRect)) {
                            strokes += stroke
                        }
                    }
                }
                logStrokeQueryMetrics(
                    "historyStrokeQuery tileRect=$renderDocumentRect candidateCount=$candidateStrokeCount renderableCount=${strokes.size}"
                )
                return strokes
            }

            val pageRect = StrokeSpaceHelper.resolvePageRect(
                pageIndex = 0,
                pageLayout = null,
                canvasDimensions = state.canvasDimensions,
                canvasConfig = state.canvasConfig,
            )
            val pageCandidates = drawingData.strokesInPage(
                pageIndex = 0,
                viewportRect = renderDocumentRect,
                pageRect = pageRect,
            )
            val renderable = pageCandidates
                .filter { stroke -> stroke.id !in state.hiddenStrokeIds && strokeIntersectsTile(stroke, renderDocumentRect, pageRect) }
            logStrokeQueryMetrics(
                "historyStrokeQuery tileRect=$renderDocumentRect candidateCount=${pageCandidates.size} renderableCount=${renderable.size}"
            )
            return renderable
        } finally {
            readLock.unlock()
        }
    }

    private fun strokeIntersectsTile(stroke: Stroke, renderDocumentRect: RectF, pageRect: RectF?): Boolean {
        val bounds = StrokeSpaceHelper.inflatedStrokeBoundsInDocument(stroke, pageRect) ?: return false
        return intersects(bounds, renderDocumentRect)
    }

    private fun tileSummary(tile: HistoryRenderTile): String {
        return "tile=(${tile.tileX},${tile.tileY}) docRect=${tile.documentRect} screenRect=${tile.screenRect} origin=(${tile.tileOriginDocumentX},${tile.tileOriginDocumentY})"
    }

    private fun RectF.intersectsVerticalEdge(edgeX: Float): Boolean {
        return left <= edgeX && right >= edgeX
    }

    private fun List<HistoryRenderTile>.tileRangeSummary(): String {
        if (isEmpty()) {
            return "empty"
        }
        val minTileX = minOf { it.tileX }
        val maxTileX = maxOf { it.tileX }
        val minTileY = minOf { it.tileY }
        val maxTileY = maxOf { it.tileY }
        return "x=$minTileX..$maxTileX,y=$minTileY..$maxTileY"
    }
}
