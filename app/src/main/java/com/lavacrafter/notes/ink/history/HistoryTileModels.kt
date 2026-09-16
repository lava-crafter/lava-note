package com.lavacrafter.notes.ink.history

import android.graphics.Bitmap
import android.graphics.RectF
import com.lavacrafter.notes.ink.HistoryRenderRequestClass
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.CanvasViewportTransform
import kotlin.math.max
import kotlin.math.floor

internal const val HISTORY_BASE_RASTER_SCALE: Float = 0.75f
internal const val HISTORY_HIGH_TILE_EDGE_PX: Int = 512

internal data class HistoryRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
    val isValid: Boolean get() = left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite() &&
        right > left && bottom > top

    fun intersects(other: HistoryRect): Boolean =
        left < other.right && right > other.left && top < other.bottom && bottom > other.top

    fun intersection(other: HistoryRect): HistoryRect? {
        val clipped = HistoryRect(
            left = maxOf(left, other.left),
            top = maxOf(top, other.top),
            right = minOf(right, other.right),
            bottom = minOf(bottom, other.bottom),
        )
        return clipped.takeIf(HistoryRect::isValid)
    }

    fun toRectF(): RectF = RectF(left, top, right, bottom)

    companion object {
        fun from(rect: RectF): HistoryRect = HistoryRect(rect.left, rect.top, rect.right, rect.bottom)
    }
}

/** Integer bitmap-space geometry. Tile crop bounds must not be reconstructed from floats. */
internal data class HistoryPixelRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    init {
        require(left >= 0 && top >= 0 && right > left && bottom > top) {
            "History pixel rect must be non-empty and non-negative"
        }
    }

    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/** Viewport-independent identity for one immutable committed-ink appearance. */
internal data class HistoryContentIdentity(
    val noteId: Long?,
    val branchId: String?,
    val sourceInstanceId: Int,
    val contentRevision: Long,
    val hiddenStrokeIds: List<Int>,
    val geometrySignature: Int,
)

internal data class HistoryPageIdentity(
    val content: HistoryContentIdentity,
    val pageId: Long,
    val pageIndex: Int,
    val documentRect: HistoryRect,
)

/** The SDK stroke is immutable; bounds are frozen and raw persistence points stay out of render snapshots. */
internal data class HistoryStrokeSnapshot(
    val stroke: Stroke,
    val documentBounds: HistoryRect?,
    val sourceInstanceId: Int = System.identityHashCode(stroke),
)

internal data class HistoryPageSnapshot(
    val identity: HistoryPageIdentity,
    val strokes: List<HistoryStrokeSnapshot>,
) {
    private val spatialIndex by lazy(LazyThreadSafetyMode.PUBLICATION) {
        HistoryStrokeSpatialIndex(strokes)
    }

    fun strokesIntersecting(rect: HistoryRect): List<HistoryStrokeSnapshot> = spatialIndex.query(rect)
}

internal data class HistoryAppendedStroke(
    val pageId: Long,
    val stroke: HistoryStrokeSnapshot,
)

internal data class HistorySceneAppendDelta(
    val sourceIdentity: HistoryContentIdentity,
    val appendedStrokes: List<HistoryAppendedStroke>,
)

/** Immutable per-scene candidate index shared by every raster request for a page. */
private class HistoryStrokeSpatialIndex(
    private val strokes: List<HistoryStrokeSnapshot>,
) {
    private val cells = HashMap<Long, MutableList<Int>>()
    private val unindexed = ArrayList<Int>()

    init {
        strokes.forEachIndexed { index, stroke ->
            val bounds = stroke.documentBounds
            val keys = bounds?.takeIf(HistoryRect::isValid)?.let { cellKeys(it, MAX_CELLS_PER_STROKE) }
            if (keys == null || keys.isEmpty()) {
                unindexed += index
            } else {
                keys.forEach { key -> cells.getOrPut(key, ::mutableListOf) += index }
            }
        }
    }

    fun query(rect: HistoryRect): List<HistoryStrokeSnapshot> {
        if (!rect.isValid) return strokes
        val keys = cellKeys(rect, MAX_QUERY_CELLS) ?: return strokes
        val indices = HashSet<Int>(unindexed.size + keys.size * 2)
        indices.addAll(unindexed)
        keys.forEach { key -> cells[key]?.let(indices::addAll) }
        if (indices.isEmpty()) return emptyList()
        return indices.sorted().map(strokes::get)
    }

    private fun cellKeys(bounds: HistoryRect, maximumCells: Int): List<Long>? {
        val left = floor(bounds.left / CELL_SIZE).toInt()
        val top = floor(bounds.top / CELL_SIZE).toInt()
        val right = floor((bounds.right - EDGE_EPSILON) / CELL_SIZE).toInt()
        val bottom = floor((bounds.bottom - EDGE_EPSILON) / CELL_SIZE).toInt()
        if (right < left || bottom < top) return emptyList()
        val width = right.toLong() - left.toLong() + 1L
        val height = bottom.toLong() - top.toLong() + 1L
        if (width <= 0L || height <= 0L || width * height > maximumCells.toLong()) return null
        return buildList((width * height).toInt()) {
            for (cellX in left..right) {
                for (cellY in top..bottom) {
                    add((cellX.toLong() shl 32) xor (cellY.toLong() and 0xffffffffL))
                }
            }
        }
    }

    private companion object {
        const val CELL_SIZE = 256f
        const val EDGE_EPSILON = 0.0001f
        const val MAX_CELLS_PER_STROKE = 256
        const val MAX_QUERY_CELLS = 4096
    }
}

internal data class HistoryInkSceneSnapshot(
    val identity: HistoryContentIdentity,
    val sceneGeneration: Long,
    val invertYAxis: Boolean,
    val pages: List<HistoryPageSnapshot>,
    val appendDelta: HistorySceneAppendDelta? = null,
) {
    val pagesById: Map<Long, HistoryPageSnapshot> = pages.associateBy { it.identity.pageId }
}

internal data class HistoryScaleBucketId(val permille: Int) : Comparable<HistoryScaleBucketId> {
    init {
        require(permille > 0) { "History scale bucket must be positive" }
    }

    val rasterScale: Float get() = permille / 1_000f

    override fun compareTo(other: HistoryScaleBucketId): Int = permille.compareTo(other.permille)
}

internal sealed interface HistoryRasterKey {
    val pageIdentity: HistoryPageIdentity
}

internal data class HistoryBaseKey(
    override val pageIdentity: HistoryPageIdentity,
    val rasterScale: HistoryScaleBucketId,
) : HistoryRasterKey

internal data class HistoryHighKey(
    override val pageIdentity: HistoryPageIdentity,
    val scaleBucket: HistoryScaleBucketId,
    val tileX: Int,
    val tileY: Int,
) : HistoryRasterKey

internal enum class HistoryRasterPriority(val order: Int) {
    VISIBLE_BASE(0),
    VISIBLE_HIGH(1),
    GUARD_HIGH(2),
    NEAR_PAGE_BASE(3),
}

internal data class HistoryCompletionStamp(
    val anchorGeneration: Long,
    val sceneGeneration: Long,
    val contentRevision: Long,
    val noteId: Long?,
    val branchId: String?,
    val reuseContextSignature: String?,
)

internal enum class HistoryMutationKind {
    NONE,
    APPEND,
    REMOVE,
    DESTRUCTIVE,
}

internal data class HistoryRasterRequest(
    val key: HistoryRasterKey,
    val page: HistoryPageSnapshot,
    val renderDocumentRect: HistoryRect,
    val coreDocumentRect: HistoryRect,
    val widthPx: Int,
    val heightPx: Int,
    /** Exact core bounds in this raster bitmap's pixel grid. */
    val coreBitmapRect: HistoryPixelRect,
    val renderScale: Float,
    val priority: HistoryRasterPriority,
    val completionStamp: HistoryCompletionStamp,
    val invertYAxis: Boolean = false,
) {
    init {
        require(key.pageIdentity == page.identity) { "History request page must match its key" }
        require(renderDocumentRect.isValid && coreDocumentRect.isValid) { "History raster rects must be valid" }
        require(widthPx > 0 && heightPx > 0) { "History raster dimensions must be positive" }
        require(coreBitmapRect.right <= widthPx && coreBitmapRect.bottom <= heightPx) {
            "History core bitmap rect must fit inside the raster"
        }
        require(renderScale.isFinite() && renderScale > 0f) { "History raster scale must be positive" }
    }

    val estimatedBytes: Long get() = widthPx.toLong() * heightPx.toLong() * 4L
}

internal data class HistoryTileDemand(
    val revision: Long,
    val sceneGeneration: Long,
    val contentIdentity: HistoryContentIdentity,
    val targetHighBucket: HistoryScaleBucketId,
    val mutationKind: HistoryMutationKind = HistoryMutationKind.NONE,
    /** Conservative bounds of every pixel that can differ from the retained source scene. */
    val mutationDirtyBoundsByPageId: Map<Long, List<HistoryRect>> = emptyMap(),
    val appendStrokeIds: Set<Int> = emptySet(),
    val visibleBase: List<HistoryRasterRequest> = emptyList(),
    val visibleHigh: List<HistoryRasterRequest> = emptyList(),
    val guardHigh: List<HistoryRasterRequest> = emptyList(),
    val nearPageBase: List<HistoryRasterRequest> = emptyList(),
    val budgetBlockedVisibleHighCount: Int = 0,
) {
    val requiredRequests: List<HistoryRasterRequest> = visibleBase + visibleHigh + guardHigh + nearPageBase
    val requestsByKey: Map<HistoryRasterKey, HistoryRasterRequest> = requiredRequests.associateBy { it.key }
    val visibleKeys: Set<HistoryRasterKey> = (visibleBase + visibleHigh).mapTo(LinkedHashSet()) { it.key }
    val visibleBaseKeys: Set<HistoryBaseKey> = visibleBase.mapTo(LinkedHashSet()) { it.key as HistoryBaseKey }
    val visibleHighKeys: Set<HistoryHighKey> = visibleHigh.mapTo(LinkedHashSet()) { it.key as HistoryHighKey }
    val guardHighKeys: Set<HistoryHighKey> = guardHigh.mapTo(LinkedHashSet()) { it.key as HistoryHighKey }
    val mutationDirtyVisibleHighKeys: Set<HistoryHighKey> = visibleHigh.asSequence()
        .filter { request ->
            mutationDirtyBoundsByPageId[request.page.identity.pageId].orEmpty()
                .any(request.renderDocumentRect::intersects)
        }
        .mapTo(LinkedHashSet()) { it.key as HistoryHighKey }

    companion object {
        fun empty(revision: Long, identity: HistoryContentIdentity): HistoryTileDemand = HistoryTileDemand(
            revision = revision,
            sceneGeneration = 0L,
            contentIdentity = identity,
            targetHighBucket = HistoryScaleBucketId(1_000),
        )
    }
}

internal sealed interface HistoryRasterResult {
    data class Success(
        val bitmap: Bitmap?,
        val renderedStrokeIds: Set<Int>,
    ) : HistoryRasterResult

    data object Failure : HistoryRasterResult
    data object StaleOrCanceled : HistoryRasterResult
}

internal data class HistoryBitmapSnapshot<K : HistoryRasterKey>(
    val key: K,
    val bitmap: Bitmap?,
    val renderDocumentRect: HistoryRect,
    val coreDocumentRect: HistoryRect,
    val coreBitmapRect: HistoryPixelRect,
    val renderScale: Float,
    val renderedStrokeIds: Set<Int>,
) {
    val allocationBytes: Long = bitmap?.let {
        max(it.allocationByteCount.toLong(), it.byteCount.toLong())
    } ?: 0L

    val isDrawable: Boolean get() = bitmap?.isRecycled == false
}

internal data class HistoryResourceReady(
    val key: HistoryRasterKey,
    val demandRevision: Long,
    val completionStamp: HistoryCompletionStamp,
    val affectsCurrentPresentation: Boolean,
) {
    val requestClass: HistoryRenderRequestClass = HistoryRenderRequestClass.VisibleExact
}

internal data class HistoryCoordinatorSnapshot(
    val demandRevision: Long,
    val queuedCount: Int,
    val renderingKey: HistoryRasterKey?,
    val missingVisibleBaseCount: Int,
    val missingVisibleHighCount: Int,
    val committedHighCount: Int,
    val presentationGeneration: Long,
    val baseCacheBytes: Long,
    val highCacheBytes: Long,
    val committedHighBytes: Long,
    val highCacheBudgetBytes: Long,
    val failedRequestCount: Int,
    val staleCompletionCount: Long,
    val admissionFailureCount: Long,
    val continuityBaseCount: Int,
    val budgetBlockedVisibleHighCount: Int,
    val fallbackHighCount: Int = 0,
    val mutationDirtyPendingCount: Int = 0,
    val mutationTransitionKind: HistoryMutationKind = HistoryMutationKind.NONE,
)

internal data class HistoryHighPresentation(
    val currentKeys: Set<HistoryHighKey>,
    val fallbackKeys: Set<HistoryHighKey>,
    val mutationKind: HistoryMutationKind,
) {
    val mutationTransitionActive: Boolean get() = mutationKind != HistoryMutationKind.NONE
}

internal data class HistoryDisplayPlan(
    val scene: HistoryInkSceneSnapshot,
    val viewport: HistoryRect,
    val viewportTransform: CanvasViewportTransform,
    val visiblePages: List<HistoryPageSnapshot>,
    val baseSnapshots: Map<Long, HistoryBitmapSnapshot<HistoryBaseKey>>,
    val highSnapshots: List<HistoryBitmapSnapshot<HistoryHighKey>>,
    val missingBasePageIds: Set<Long>,
    val presentationGeneration: Long,
)
