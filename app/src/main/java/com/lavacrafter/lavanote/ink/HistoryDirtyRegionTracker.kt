package com.lavacrafter.notes.ink

import android.graphics.RectF
import android.util.Size
import com.lavacrafter.notes.canvas.geometry.StrokeSpaceHelper
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import kotlin.math.max

interface HistoryTileInvalidation {
    fun isTileDirty(
        tileX: Int,
        tileY: Int,
        tileDocumentRect: RectF,
        scaleBucket: Float,
        snapshotContentRevision: Long,
    ): Boolean

    fun onTileRendered(
        tileX: Int,
        tileY: Int,
        tileDocumentRect: RectF,
        scaleBucket: Float,
        renderedContentRevision: Long,
    )
}

data class HistoryDirtyTileKey(
    val scaleBucketBits: Int,
    val tileX: Int,
    val tileY: Int,
)

class HistoryDirtyRegionTracker : HistoryTileInvalidation {
    private data class DirtyRegion(
        val rect: RectF,
        val contentRevision: Long,
    )

    private val dirtyRegions = ArrayList<DirtyRegion>()
    private val dirtyTileContentRevisionByKey = LinkedHashMap<HistoryDirtyTileKey, Long>()
    private var fullDirtyContentRevision: Long = Long.MIN_VALUE

    fun recordInvalidation(
        scope: HistoryInvalidationScope,
        contentRevision: Long,
        pageLayout: PageLayout?,
        canvasDimensions: Size?,
        canvasConfig: CanvasConfig,
    ) {
        synchronized(this) {
            when (scope) {
                HistoryInvalidationScope.None -> Unit
                HistoryInvalidationScope.Full -> markFullDirtyLocked(contentRevision)
                is HistoryInvalidationScope.StrokeMutation -> recordStrokeMutationLocked(
                    scope = scope,
                    contentRevision = contentRevision,
                    pageLayout = pageLayout,
                    canvasDimensions = canvasDimensions,
                    canvasConfig = canvasConfig,
                )
            }
        }
    }

    fun clear() {
        synchronized(this) {
            dirtyRegions.clear()
            dirtyTileContentRevisionByKey.clear()
            fullDirtyContentRevision = Long.MIN_VALUE
        }
    }

    internal fun recordDirtyRects(
        dirtyRects: List<RectF>,
        contentRevision: Long,
    ) {
        if (dirtyRects.isEmpty()) {
            return
        }
        synchronized(this) {
            recordDirtyRectsLocked(dirtyRects, contentRevision)
        }
    }

    override fun isTileDirty(
        tileX: Int,
        tileY: Int,
        tileDocumentRect: RectF,
        scaleBucket: Float,
        snapshotContentRevision: Long,
    ): Boolean {
        synchronized(this) {
            if (fullDirtyContentRevision > snapshotContentRevision) {
                return true
            }
            val tileKey = HistoryDirtyTileKey(
                scaleBucketBits = scaleBucket.toBits(),
                tileX = tileX,
                tileY = tileY,
            )
            val tileDirtyRevision = dirtyTileContentRevisionByKey[tileKey]
            if (tileDirtyRevision != null && tileDirtyRevision > snapshotContentRevision) {
                return true
            }
            val dirtyRevision = dirtyRegions
                .asSequence()
                .filter { dirtyRegion ->
                    dirtyRegion.contentRevision > snapshotContentRevision && intersects(dirtyRegion.rect, tileDocumentRect)
                }
                .maxOfOrNull { it.contentRevision }
                ?: return false
            dirtyTileContentRevisionByKey[tileKey] = max(
                dirtyTileContentRevisionByKey[tileKey] ?: Long.MIN_VALUE,
                dirtyRevision,
            )
            if (dirtyTileContentRevisionByKey.size > MAX_DIRTY_TILE_KEY_COUNT) {
                markFullDirtyLocked(dirtyRevision)
                return true
            }
            return true
        }
    }

    override fun onTileRendered(
        tileX: Int,
        tileY: Int,
        tileDocumentRect: RectF,
        scaleBucket: Float,
        renderedContentRevision: Long,
    ) {
        synchronized(this) {
            val tileKey = HistoryDirtyTileKey(
                scaleBucketBits = scaleBucket.toBits(),
                tileX = tileX,
                tileY = tileY,
            )
            val dirtyRevision = dirtyTileContentRevisionByKey[tileKey] ?: return
            if (dirtyRevision <= renderedContentRevision) {
                dirtyTileContentRevisionByKey.remove(tileKey)
            }
        }
    }

    private fun recordStrokeMutationLocked(
        scope: HistoryInvalidationScope.StrokeMutation,
        contentRevision: Long,
        pageLayout: PageLayout?,
        canvasDimensions: Size?,
        canvasConfig: CanvasConfig,
    ) {
        val mutatedStrokes = scope.addedStrokes + scope.removedStrokes
        val dirtyRects = mutatedStrokes.mapNotNull { stroke ->
            dirtyRectForStroke(
                stroke = stroke,
                pageLayout = pageLayout,
                canvasDimensions = canvasDimensions,
                canvasConfig = canvasConfig,
            )
        }
        if (dirtyRects.size != mutatedStrokes.size) {
            markFullDirtyLocked(contentRevision)
            return
        }

        recordDirtyRectsLocked(dirtyRects, contentRevision)
    }

    private fun recordDirtyRectsLocked(dirtyRects: List<RectF>, contentRevision: Long) {
        dirtyRects.forEach { dirtyRect ->
            dirtyRegions += DirtyRegion(RectF(dirtyRect), contentRevision)
        }
        if (dirtyRegions.size > MAX_DIRTY_REGION_COUNT) {
            markFullDirtyLocked(contentRevision)
        }
    }

    private fun markFullDirtyLocked(contentRevision: Long) {
        fullDirtyContentRevision = max(fullDirtyContentRevision, contentRevision)
        dirtyRegions.clear()
        dirtyTileContentRevisionByKey.clear()
    }

    private fun dirtyRectForStroke(
        stroke: Stroke,
        pageLayout: PageLayout?,
        canvasDimensions: Size?,
        canvasConfig: CanvasConfig,
    ): RectF? {
        val pageRect = StrokeSpaceHelper.resolvePageRect(
            stroke = stroke,
            pageLayout = pageLayout,
            canvasDimensions = canvasDimensions,
            canvasConfig = canvasConfig,
        )
        val bounds = StrokeSpaceHelper.strokeBoundsInDocument(stroke, pageRect) ?: return null
        val inflation = max(stroke.brush.size * 2f, MIN_DIRTY_INFLATION_PX)
        return RectF(bounds).apply { inset(-inflation, -inflation) }
    }

    private fun intersects(left: RectF, right: RectF): Boolean {
        return left.left < right.right && left.right > right.left && left.top < right.bottom && left.bottom > right.top
    }

    companion object {
        private const val MAX_DIRTY_REGION_COUNT = 512
        private const val MAX_DIRTY_TILE_KEY_COUNT = 4096
        private const val MIN_DIRTY_INFLATION_PX = 2f

        fun dirtyTileKeysForRect(
            documentRect: RectF,
            documentBounds: RectF,
            scaleBucket: Float,
            tileSizePx: Int,
        ): Set<HistoryDirtyTileKey> {
            val clippedRect = RectF(documentRect)
            if (!clippedRect.intersect(documentBounds)) {
                return emptySet()
            }
            return HistoryTileGeometry.planVisibleTiles(
                visibleDocumentRect = clippedRect,
                documentBounds = documentBounds,
                viewportTransform = CanvasViewportTransform(scale = scaleBucket, offsetX = 0f, offsetY = 0f),
                scaleBucket = scaleBucket,
                tileSizePx = tileSizePx,
                snapToPixels = false,
            ).mapTo(linkedSetOf()) { tile ->
                HistoryDirtyTileKey(
                    scaleBucketBits = scaleBucket.toBits(),
                    tileX = tile.tileX,
                    tileY = tile.tileY,
                )
            }
        }
    }
}
