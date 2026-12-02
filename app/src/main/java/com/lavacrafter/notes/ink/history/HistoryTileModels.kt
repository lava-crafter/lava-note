// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import android.graphics.Bitmap
import android.graphics.RectF
import com.lavacrafter.notes.ink.HistoryRenderRequestClass
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.CanvasViewportTransform
import kotlin.math.max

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
data class HistoryContentIdentity(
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
    val sourceOrder: Long = Long.MAX_VALUE,
) {
    /** Frozen once: vector drawing and ID confirmation must not allocate bounds per stroke/frame. */
    val coverageBounds: HistoryRect? = run {
        val bounds = documentBounds?.takeIf(HistoryRect::isValid)
        val radius = (stroke.brush.size.takeIf { it.isFinite() && it > 0f } ?: 0f) * 0.5f + 2f
        bounds?.let { HistoryRect(it.left - radius, it.top - radius, it.right + radius, it.bottom + radius) }
            ?.takeIf(HistoryRect::isValid)
    }
}

internal data class HistoryPageSnapshot(
    val identity: HistoryPageIdentity,
    val strokes: List<HistoryStrokeSnapshot>,
) {
    // No production reader; built on first use only. PUBLICATION: a raster thread may be first.
    val strokesById: Map<Int, HistoryStrokeSnapshot> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        strokeSequence().associateBy { it.stroke.id }
    }
    internal fun strokeSequence(): Sequence<HistoryStrokeSnapshot> =
        (strokes as? HistoryChunkedStrokeList)?.strokeSequence() ?: strokes.asSequence()

    internal fun chunkedStrokes(): HistoryChunkedStrokeList =
        strokes as? HistoryChunkedStrokeList ?: HistoryChunkedStrokeList.from(strokes)
}

/** Immutable fixed-size chunks let a content revision share every untouched stroke block. */
internal class HistoryChunkedStrokeList private constructor(
    internal val chunks: List<List<HistoryStrokeSnapshot>>,
    previous: HistoryChunkedStrokeList? = null,
) : AbstractList<HistoryStrokeSnapshot>() {
    private data class ChunkRegion(val strokes: List<HistoryStrokeSnapshot>, val bounds: HistoryRect?)
    private val regions: List<ChunkRegion> = run {
        val reusable = java.util.IdentityHashMap<List<HistoryStrokeSnapshot>, ChunkRegion>()
        previous?.regions?.forEach { reusable[it.strokes] = it }
        chunks.map { chunk -> reusable[chunk] ?: ChunkRegion(chunk, run {
            val bounds = chunk.map { it.coverageBounds() }
            if (bounds.any { it == null }) null else HistoryRect(
                bounds.filterNotNull().minOf { it.left }, bounds.filterNotNull().minOf { it.top },
                bounds.filterNotNull().maxOf { it.right }, bounds.filterNotNull().maxOf { it.bottom })
        }) }
    }

    /** Queried during prepare, not draw; chunk and stroke order are never sorted/recomposited. */
    internal fun queryRegions(rects: List<HistoryRect>, ids: Set<Int>? = null): List<HistoryStrokeSnapshot> {
        if (rects.isEmpty() || ids?.isEmpty() == true) return emptyList()
        return regions.asSequence().filter { region ->
            region.bounds == null || rects.any(region.bounds::intersects)
        }.flatMap { it.strokes.asSequence() }.filter { stroke ->
            (ids == null || stroke.stroke.id in ids) &&
                (stroke.coverageBounds()?.let { bounds -> rects.any(bounds::intersects) } != false)
        }.toList()
    }

    /** Same answer as `queryRegions(listOf(rect)).isNotEmpty()`, without building the list. */
    internal fun intersectsAny(rect: HistoryRect): Boolean = regions.any { region ->
        (region.bounds == null || region.bounds.intersects(rect)) &&
            region.strokes.any { stroke -> stroke.coverageBounds()?.intersects(rect) != false }
    }

    private val nonEmptyChunkIndices: IntArray
    private val nonEmptyChunkStarts: IntArray

    override val size: Int

    init {
        val indices = ArrayList<Int>(chunks.size)
        val starts = ArrayList<Int>(chunks.size)
        var total = 0
        chunks.forEachIndexed { index, chunk ->
            if (chunk.isNotEmpty()) {
                indices += index
                starts += total
                total += chunk.size
            }
        }
        size = total
        nonEmptyChunkIndices = indices.toIntArray()
        nonEmptyChunkStarts = starts.toIntArray()
    }

    override fun get(index: Int): HistoryStrokeSnapshot {
        if (index !in 0 until size) throw IndexOutOfBoundsException("index=$index size=$size")
        var low = 0
        var high = nonEmptyChunkStarts.lastIndex
        while (low <= high) {
            val middle = (low + high).ushr(1)
            if (nonEmptyChunkStarts[middle] <= index) low = middle + 1 else high = middle - 1
        }
        val slot = high.coerceAtLeast(0)
        val chunk = chunks[nonEmptyChunkIndices[slot]]
        return chunk[index - nonEmptyChunkStarts[slot]]
    }

    internal fun strokeSequence(): Sequence<HistoryStrokeSnapshot> =
        chunks.asSequence().flatMap { it.asSequence() }

    internal fun findBySourceOrder(sourceOrder: Long): Pair<Int, HistoryStrokeSnapshot>? {
        var low = 0
        var high = chunks.lastIndex
        while (low <= high) {
            val middle = (low + high).ushr(1)
            val chunk = chunks[middle]
            val first = chunk.first().sourceOrder
            val last = chunk.last().sourceOrder
            when {
                sourceOrder < first -> high = middle - 1
                sourceOrder > last -> low = middle + 1
                else -> return chunk.firstOrNull { it.sourceOrder == sourceOrder }?.let { middle to it }
            }
        }
        return null
    }

    companion object {
        internal const val CHUNK_SIZE = 128

        internal fun from(strokes: List<HistoryStrokeSnapshot>): HistoryChunkedStrokeList {
            if (strokes is HistoryChunkedStrokeList) return strokes
            return HistoryChunkedStrokeList(
                strokes.chunked(CHUNK_SIZE).map { it.toList() },
            )
        }

        internal fun fromChunks(chunks: List<List<HistoryStrokeSnapshot>>, previous: HistoryChunkedStrokeList? = null): HistoryChunkedStrokeList =
            HistoryChunkedStrokeList(chunks.filter { it.isNotEmpty() }, previous)
    }
}

internal fun HistoryStrokeSnapshot.coverageBounds(): HistoryRect? {
    return coverageBounds
}

internal data class HistorySceneStrokeMutation(
    val pageId: Long,
    val pageDocumentRect: HistoryRect,
    val stroke: HistoryStrokeSnapshot,
)

internal data class HistorySceneMutation(
    val added: List<HistorySceneStrokeMutation> = emptyList(),
    val removed: List<HistorySceneStrokeMutation> = emptyList(),
)

/** Immutable page/chunk scene plus the exact source mutation position used for the next delta. */
internal data class HistoryInkSceneSnapshot(
    val identity: HistoryContentIdentity,
    val sceneGeneration: Long,
    val invertYAxis: Boolean,
    val pages: List<HistoryPageSnapshot>,
    val sourceMutationVersion: Long = 0L,
    val sourceStrokeCount: Int = 0,
    val mutationFromPrevious: HistorySceneMutation? = null,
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
    /** Journal-proven regional repair, including mixed edits and non-tail-safe additions. */
    MIXED,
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

    val estimatedBytes: Long get() = com.lavacrafter.notes.ink.RenderBitmapAllocation.upperBoundBytes(widthPx, heightPx)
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
    /** A bounded removal may retire its vector repair only at this physical density. */
    val minimumRepairScale: Float = 0f,
    val visibleBase: List<HistoryRasterRequest> = emptyList(),
    val visibleHigh: List<HistoryRasterRequest> = emptyList(),
    val guardHigh: List<HistoryRasterRequest> = emptyList(),
    val nearPageBase: List<HistoryRasterRequest> = emptyList(),
    val budgetBlockedVisibleHighCount: Int = 0,
    /** Current viewport HIGH keys to read from cache, even when motion suppresses new raster. */
    val visiblePresentationHighKeys: Set<HistoryHighKey> = visibleHigh.mapTo(linkedSetOf()) { it.key as HistoryHighKey },
) {
    val requiredRequests: List<HistoryRasterRequest> = visibleBase + visibleHigh + guardHigh + nearPageBase
    val requestsByKey: Map<HistoryRasterKey, HistoryRasterRequest> = requiredRequests.associateBy { it.key }
    val visibleKeys: Set<HistoryRasterKey> = (visibleBase + visibleHigh).mapTo(LinkedHashSet()) { it.key }
    val visibleBaseKeys: Set<HistoryBaseKey> = visibleBase.mapTo(LinkedHashSet()) { it.key as HistoryBaseKey }
    val visibleHighKeys: Set<HistoryHighKey> = visibleHigh.mapTo(LinkedHashSet()) { it.key as HistoryHighKey }
    val guardHighKeys: Set<HistoryHighKey> = guardHigh.mapTo(LinkedHashSet()) { it.key as HistoryHighKey }
    val visibleBaseByPageId: Map<Long, HistoryRasterRequest> = visibleBase.associateBy { it.page.identity.pageId }
    val visibleHighKeysByPageId: Map<Long, Set<HistoryHighKey>> = visibleHigh
        .groupBy { it.page.identity.pageId }
        .mapValues { (_, requests) -> requests.mapTo(linkedSetOf()) { it.key as HistoryHighKey } }
    val visiblePresentationHighKeysByPageId: Map<Long, Set<HistoryHighKey>> = visiblePresentationHighKeys
        .groupBy { it.pageIdentity.pageId }
        .mapValues { (_, keys) -> keys.toSet() }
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

/**
 * Which resident HIGH tile owns a pixel. Without a target the highest density wins. With one
 * (P7-D3), any tile at or above it meets the contract, so the closest bucket wins and finer
 * leftovers of a zoom-out stop being drawn and pinned; below the target the highest density wins.
 */
internal fun historyCoverageOrder(targetScale: Float?): Comparator<HistoryBitmapSnapshot<HistoryHighKey>> {
    if (targetScale == null) return compareByDescending { it.renderScale }
    fun meets(snapshot: HistoryBitmapSnapshot<HistoryHighKey>) =
        snapshot.renderScale + com.lavacrafter.notes.ink.HistoryTileQualityContract.DENSITY_EPSILON >= targetScale
    return compareBy<HistoryBitmapSnapshot<HistoryHighKey>> { if (meets(it)) 0 else 1 }
        .thenBy { if (meets(it)) it.renderScale else -it.renderScale }
}

internal data class HistoryResourceReady(
    val key: HistoryRasterKey,
    val demandRevision: Long,
    val completionStamp: HistoryCompletionStamp,
    val affectsCurrentPresentation: Boolean,
) {
    val requestClass: HistoryRenderRequestClass = HistoryRenderRequestClass.VisibleExact
}

internal enum class HistoryDegradedReason {
    GLOBAL_BUDGET,
    WORKING_SET_EXCEEDS_PROCESS_CAP,
    LOCAL_CACHE_LIMIT,
    CACHE_ADMISSION,
    REPAIR_PEAK_EXCEEDS_LOCAL_LIMIT,
    REPAIR_PEAK_EXCEEDS_PROCESS_CAP,
    RASTER_FAILURE,
}

internal data class HistoryDegradedState(
    val demandRevision: Long,
    val desiredHighBucket: HistoryScaleBucketId,
    val desiredVisibleHighCount: Int,
    val reason: HistoryDegradedReason,
    val recoveryTrigger: String,
    val allocatorGeneration: Long,
)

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
    /** HIGH rasters admitted for [demandRevision], excluding cache hits from prior revisions. */
    val completedHighCount: Int = 0,
    val fallbackHighCount: Int = 0,
    val mutationDirtyPendingCount: Int = 0,
    val mutationTransitionKind: HistoryMutationKind = HistoryMutationKind.NONE,
    val allocatorPlanGeneration: Long = 0L,
    val allocatorGrantedBytes: Long = 0L,
    val allocatorCapBytes: Long = 0L,
    val degradedState: HistoryDegradedState? = null,
)

internal data class HistoryHighPresentation(
    val currentKeys: Set<HistoryHighKey>,
    val fallbackKeys: Set<HistoryHighKey>,
    val mutationKind: HistoryMutationKind,
    val currentKeysByPageId: Map<Long, List<HistoryHighKey>> = currentKeys.groupBy { it.pageIdentity.pageId },
    val fallbackKeysByPageId: Map<Long, List<HistoryHighKey>> = fallbackKeys.groupBy { it.pageIdentity.pageId },
) {
    val mutationTransitionActive: Boolean get() = mutationKind != HistoryMutationKind.NONE

    fun currentKeysFor(pageId: Long): List<HistoryHighKey> = currentKeysByPageId[pageId].orEmpty()
    fun fallbackKeysFor(pageId: Long): List<HistoryHighKey> = fallbackKeysByPageId[pageId].orEmpty()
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
