package com.lavacrafter.notes.data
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


import android.graphics.RectF
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.math.floor

internal data class StrokeMutationToken(
    val id: Int,
    val sourceInstanceId: Int,
    val sourceOrder: Long,
)

internal sealed interface PageIndexedStrokeMutation {
    val version: Long

    data class Appended(
        override val version: Long,
        val strokes: List<StrokeMutationToken>,
    ) : PageIndexedStrokeMutation

    data class Removed(
        override val version: Long,
        val strokes: List<StrokeMutationToken>,
    ) : PageIndexedStrokeMutation

    data class Full(override val version: Long) : PageIndexedStrokeMutation
}

internal data class PageIndexedStrokeMutationSnapshot(
    val version: Long,
    val strokeCount: Int,
    val mutations: List<PageIndexedStrokeMutation>,
)

class PageIndexedStrokeList(
    private val onChanged: () -> Unit,
    private val cellSizePx: Float = 256f
) : AbstractMutableList<Stroke>() {
    private companion object {
        /** Bounds removed-stroke retention while allowing normal frame-coalesced writes to stay incremental. */
        const val HISTORY_MUTATION_JOURNAL_CAPACITY = 4_096
    }

    private data class StrokeSpatialIndexEntry(
        val pageIndex: Int,
        val coordinateSpace: StrokeCoordinateSpace,
        val cellKeys: List<Long>,
    )

    private val backing = mutableListOf<Stroke>()
    // Stable page IDs are primary. pageIndex remains only for legacy strokes without an ID.
    private val strokesByPageId = mutableMapOf<Long, MutableList<Stroke>>()
    private val strokesByPage = mutableMapOf<Int, MutableList<Stroke>>()
    private val spatialIndexByPage = mutableMapOf<Int, MutableMap<StrokeCoordinateSpace, MutableMap<Long, MutableList<Stroke>>>>()
    private val strokeSpatialIndexEntryById = mutableMapOf<Int, StrokeSpatialIndexEntry>()
    private val strokesWithoutSpatialIndexByPage = mutableMapOf<Int, MutableMap<StrokeCoordinateSpace, MutableList<Stroke>>>()
    private val strokeCountByPageAndSpace = mutableMapOf<Int, MutableMap<StrokeCoordinateSpace, Int>>()
    // Stroke IDs are document-unique throughout DrawingData and all persistence/render indexes.
    private val strokeOrderById = mutableMapOf<Int, Long>()
    private var nextStrokeOrder = 0L
    private var historyMutationVersion = 0L
    private val historyMutationJournal = ArrayDeque<PageIndexedStrokeMutation>()
    private var historyMutationJournalStrokeCount = 0

    override val size: Int
        get() = backing.size

    override fun get(index: Int): Stroke {
        return backing[index]
    }

    override fun add(index: Int, element: Stroke) {
        val appended = index == backing.size
        backing.add(index, element)
        if (appended) {
            recordStrokeOrder(element)
            addToPageBucket(element)
            addToSpatialIndex(element)
        } else {
            rebuildIndexes()
        }
        recordHistoryMutation(
            if (appended) {
                PageIndexedStrokeMutation.Appended(nextHistoryMutationVersion(), listOf(element.historyMutationToken()))
            } else {
                PageIndexedStrokeMutation.Full(nextHistoryMutationVersion())
            },
        )
        onChanged()
    }

    override fun removeAt(index: Int): Stroke {
        val positional = ordersArePositional()
        val removed = backing[index]
        val mutationToken = removed.historyMutationToken()
        val order = strokeOrderById[removed.id]
        backing.removeAt(index)
        val orders = if (positional && order != null) longArrayOf(order) else null
        val ids = setOf(removed.id)
        removeFromPageBucket(removed, orders, ids)
        removeFromSpatialIndex(removed, orders, ids)
        strokeOrderById.remove(removed.id)
        recordHistoryMutation(
            PageIndexedStrokeMutation.Removed(nextHistoryMutationVersion(), listOf(mutationToken)),
        )
        onChanged()
        return removed
    }

    /**
     * Removes every stroke whose id is in [ids]. The resulting list, page buckets, spatial index and order map are
     * exactly what calling [removeAt] for each of them in list order leaves; only the bookkeeping is coarser: one
     * journal entry carrying all tokens, one version step and one [onChanged]. Returns the removed strokes in list
     * order.
     *
     * Phase 8C: the list and every bucket are sorted by stroke order (see [ordersArePositional]), so each removed
     * stroke is found by binary search on its order and each list is compacted once, instead of testing every
     * element of the document against [ids] (Phase 8B C3b did one such pass per index).
     */
    fun removeAllById(ids: Set<Int>): List<Stroke> {
        if (ids.isEmpty()) return emptyList()
        val positional = ordersArePositional()
        val removed: List<Stroke>
        val orders: LongArray?
        if (positional) {
            val wanted = ids.mapNotNull { strokeOrderById[it] }.toLongArray().also { it.sort() }
            val positions = positionsOf(backing, wanted)
            if (positions == null) {
                removed = removeScanning(backing, ids)
                orders = null
            } else {
                removed = positions.map { backing[it] }
                orders = wanted
                removeSortedPositions(backing, positions)
            }
        } else {
            removed = removeScanning(backing, ids)
            orders = null
        }
        if (removed.isEmpty()) return removed
        val removedIds = removed.mapTo(HashSet(removed.size * 2)) { it.id }
        val tokens = removed.map { it.historyMutationToken() }
        val ordersOf = { members: List<Int> -> orders?.let { all -> LongArray(members.size) { all[members[it]] } } }

        // Group the removed strokes (by their position in [removed], which is ascending order) per bucket.
        val byPageId = LinkedHashMap<Long, MutableList<Int>>()
        val byPage = LinkedHashMap<Int, MutableList<Int>>()
        val byCell = LinkedHashMap<Pair<Int, StrokeCoordinateSpace>, LinkedHashMap<Long, MutableList<Int>>>()
        val unindexed = LinkedHashMap<Pair<Int, StrokeCoordinateSpace>, MutableList<Int>>()
        removed.forEachIndexed { position, stroke ->
            if (stroke.pageId > 0L) byPageId.getOrPut(stroke.pageId) { ArrayList() } += position
            byPage.getOrPut(stroke.pageIndex) { ArrayList() } += position
            val entry = strokeSpatialIndexEntryById.remove(stroke.id)
            if (entry == null || entry.cellKeys.isEmpty()) {
                unindexed.getOrPut(stroke.pageIndex to stroke.coordinateSpace) { ArrayList() } += position
            } else {
                val cells = byCell.getOrPut(entry.pageIndex to entry.coordinateSpace) { LinkedHashMap() }
                entry.cellKeys.forEach { cellKey -> cells.getOrPut(cellKey) { ArrayList() } += position }
            }
        }

        byPageId.forEach { (pageId, members) ->
            val bucket = strokesByPageId[pageId] ?: return@forEach
            removeStrokes(bucket, ordersOf(members), removedIds)
            if (bucket.isEmpty()) strokesByPageId.remove(pageId)
        }
        byPage.forEach pageLoop@{ (pageIndex, members) ->
            val bucket = strokesByPage[pageIndex] ?: return@pageLoop
            removeStrokes(bucket, ordersOf(members), removedIds)
            if (bucket.isEmpty()) strokesByPage.remove(pageIndex)
            val countsBySpace = strokeCountByPageAndSpace[pageIndex] ?: return@pageLoop
            members.groupingBy { removed[it].coordinateSpace }.eachCount().forEach { (space, count) ->
                val remaining = (countsBySpace[space] ?: 0) - count
                if (remaining > 0) countsBySpace[space] = remaining else countsBySpace.remove(space)
            }
            if (countsBySpace.isEmpty()) strokeCountByPageAndSpace.remove(pageIndex)
        }
        byCell.forEach { (pageAndSpace, cells) ->
            val (pageIndex, space) = pageAndSpace
            val pageSpatialIndex = spatialIndexByPage[pageIndex]?.get(space) ?: return@forEach
            cells.forEach { (cellKey, members) ->
                val bucket = pageSpatialIndex[cellKey] ?: return@forEach
                removeStrokes(bucket, ordersOf(members), removedIds)
                if (bucket.isEmpty()) pageSpatialIndex.remove(cellKey)
            }
            if (pageSpatialIndex.isEmpty()) {
                spatialIndexByPage[pageIndex]?.remove(space)
                if (spatialIndexByPage[pageIndex].isNullOrEmpty()) spatialIndexByPage.remove(pageIndex)
            }
        }
        unindexed.forEach { (pageAndSpace, members) ->
            val (pageIndex, space) = pageAndSpace
            val bucket = strokesWithoutSpatialIndexByPage[pageIndex]?.get(space) ?: return@forEach
            removeStrokes(bucket, ordersOf(members), removedIds)
            if (bucket.isEmpty()) {
                strokesWithoutSpatialIndexByPage[pageIndex]?.remove(space)
                if (strokesWithoutSpatialIndexByPage[pageIndex].isNullOrEmpty()) strokesWithoutSpatialIndexByPage.remove(pageIndex)
            }
        }

        removedIds.forEach { strokeOrderById.remove(it) }
        recordHistoryMutation(PageIndexedStrokeMutation.Removed(nextHistoryMutationVersion(), tokens))
        onChanged()
        return removed
    }

    /**
     * True when [backing] and every bucket are sorted by strictly increasing [strokeOrderById], so a stroke's position
     * can be found by binary search on its order. Orders only grow on append ([recordStrokeOrder]), removal keeps the
     * rest, and every non-append insertion rebuilds all indexes ([rebuildIndexes]); production only appends. The one
     * case that breaks it is a duplicated stroke id (ids are document-unique, so this is a caller bug): two strokes
     * share one order entry, the map is smaller than the list, and removal falls back to scanning.
     */
    private fun ordersArePositional(): Boolean = strokeOrderById.size == backing.size

    /** Positions of [orders] (ascending) in [list], or null if one is missing, which means the invariant broke. */
    private fun positionsOf(list: List<Stroke>, orders: LongArray): IntArray? {
        val positions = IntArray(orders.size)
        var low = 0
        for (index in orders.indices) {
            val target = orders[index]
            var lo = low
            var hi = list.size - 1
            var found = -1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val order = strokeOrderById[list[mid].id] ?: return null
                when {
                    order < target -> lo = mid + 1
                    order > target -> hi = mid - 1
                    else -> {
                        found = mid
                        break
                    }
                }
            }
            if (found < 0) return null
            positions[index] = found
            low = found + 1
        }
        return positions
    }

    /** Removes the elements at [positions] (ascending, distinct) with one compaction of the tail. */
    private fun removeSortedPositions(list: MutableList<Stroke>, positions: IntArray) {
        if (positions.isEmpty()) return
        if (positions.size == 1) {
            list.removeAt(positions[0])
            return
        }
        var write = positions[0]
        var next = 0
        for (read in positions[0] until list.size) {
            if (next < positions.size && read == positions[next]) {
                next += 1
                continue
            }
            list[write++] = list[read]
        }
        list.subList(write, list.size).clear()
    }

    private fun removeScanning(list: MutableList<Stroke>, ids: Set<Int>): List<Stroke> {
        val removed = ArrayList<Stroke>()
        list.removeAll { stroke -> (stroke.id in ids).also { if (it) removed += stroke } }
        return removed
    }

    /** Removes the strokes with [orders] (ascending) from a bucket by position, or by scanning for [ids] without them. */
    private fun removeStrokes(bucket: MutableList<Stroke>, orders: LongArray?, ids: Set<Int>) {
        val positions = orders?.let { positionsOf(bucket, it) }
        if (positions != null) removeSortedPositions(bucket, positions) else bucket.removeAll { it.id in ids }
    }

    override fun set(index: Int, element: Stroke): Stroke {
        val previous = backing[index]
        if (previous == element) {
            return previous
        }
        backing[index] = element
        rebuildIndexes()
        if (previous.id != element.id || previous.pageIndex != element.pageIndex || previous !== element) {
            recordHistoryMutation(PageIndexedStrokeMutation.Full(nextHistoryMutationVersion()))
            onChanged()
        }
        return previous
    }

    override fun clear() {
        if (backing.isEmpty()) {
            return
        }
        backing.clear()
        clearIndexes()
        recordHistoryMutation(PageIndexedStrokeMutation.Full(nextHistoryMutationVersion()))
        onChanged()
    }

    override fun addAll(index: Int, elements: Collection<Stroke>): Boolean {
        if (elements.isEmpty()) {
            return false
        }
        val appended = index == backing.size
        backing.addAll(index, elements)
        if (appended) {
            elements.forEach { recordStrokeOrder(it) }
            elements.forEach { addToPageBucket(it) }
            elements.forEach { addToSpatialIndex(it) }
        } else {
            rebuildIndexes()
        }
        recordHistoryMutation(
            if (appended && elements.size <= HISTORY_MUTATION_JOURNAL_CAPACITY) {
                PageIndexedStrokeMutation.Appended(
                    nextHistoryMutationVersion(),
                    elements.map { it.historyMutationToken() },
                )
            } else {
                PageIndexedStrokeMutation.Full(nextHistoryMutationVersion())
            },
        )
        onChanged()
        return true
    }

    fun replaceAll(elements: Collection<Stroke>) {
        if (backing.size == elements.size && backing == elements) {
            return
        }
        backing.clear()
        clearIndexes()
        backing.addAll(elements)
        elements.forEach { recordStrokeOrder(it) }
        elements.forEach { addToPageBucket(it) }
        elements.forEach { addToSpatialIndex(it) }
        recordHistoryMutation(PageIndexedStrokeMutation.Full(nextHistoryMutationVersion()))
        onChanged()
    }

    /**
     * Returns the exact bounded mutation stream after [version]. A null result means the caller
     * fell behind the journal and must rebuild from the authoritative stroke list.
     *
     * Callers hold [DrawingData.lock] while consuming this snapshot, matching all render capture
     * reads of [backing].
     */
    internal fun historyMutationsSince(version: Long): PageIndexedStrokeMutationSnapshot? {
        if (version > historyMutationVersion) return null
        if (version == historyMutationVersion) {
            return PageIndexedStrokeMutationSnapshot(historyMutationVersion, backing.size, emptyList())
        }
        val firstRetainedVersion = historyMutationJournal.peekFirst()?.version ?: return null
        if (version + 1L < firstRetainedVersion) return null
        return PageIndexedStrokeMutationSnapshot(
            version = historyMutationVersion,
            strokeCount = backing.size,
            mutations = historyMutationJournal.filter { it.version > version },
        )
    }

    internal fun historyMutationVersion(): Long = historyMutationVersion

    internal fun historyOrderFor(stroke: Stroke): Long? = strokeOrderById[stroke.id]

    /** Caller holds DrawingData's read lock. The strokes with [ids], in history order; absent IDs are skipped. */
    internal fun historyStrokesById(ids: Collection<Int>): List<Stroke> {
        if (ids.isEmpty()) return emptyList()
        if (ordersArePositional()) {
            val wanted = ids.mapNotNull { strokeOrderById[it] }.toLongArray().also { it.sort() }
            positionsOf(backing, wanted)?.let { positions -> return positions.map { backing[it] } }
        }
        val wanted = ids.toHashSet()
        return backing.filter { it.id in wanted }
    }
    /** Caller holds DrawingData's read lock, as for other index reads. */
    internal fun containsHistoryStrokeId(id: Int): Boolean = id in strokeOrderById

    fun strokesInPage(pageIndex: Int, viewportRect: RectF? = null, pageRect: RectF? = null): List<Stroke> {
        val pageStrokes = strokesByPage[pageIndex] ?: return emptyList()
        val queryRect = viewportRect ?: return pageStrokes
        if (queryRect.width() <= 0f || queryRect.height() <= 0f) {
            return pageStrokes
        }

        val candidateStrokes = LinkedHashSet<Stroke>()
        collectSpatialCandidates(
            pageIndex = pageIndex,
            coordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
            queryRect = queryRect,
            collect = candidateStrokes::add,
        )

        if (hasStrokesInSpace(pageIndex, StrokeCoordinateSpace.PageLocal)) {
            val resolvedPageRect = pageRect ?: return pageStrokes
            val pageLocalQueryRect = RectF(queryRect)
            if (pageLocalQueryRect.intersect(resolvedPageRect)) {
                collectSpatialCandidates(
                    pageIndex = pageIndex,
                    coordinateSpace = StrokeCoordinateSpace.PageLocal,
                    queryRect = documentRectToPageLocal(pageLocalQueryRect, resolvedPageRect),
                    collect = candidateStrokes::add,
                )
            }
        }

        return if (candidateStrokes.isEmpty()) {
            emptyList()
        } else {
            candidateStrokes.sortedBy { strokeOrderById[it.id] ?: Long.MAX_VALUE }
        }
    }

    /**
     * Strokes of [pageIndex] that may reach [queryRect] (document space), in page order. A superset of the strokes
     * whose document bounds intersect [queryRect]; the caller still applies its exact test.
     *
     * Differs from the viewport form of [strokesInPage] in three ways, all to stay a superset: the page-local query
     * is not clipped to [pageRect] (a stroke may overhang the page), strokes are de-duplicated by id instead of by
     * data-class equality (no content hashing of ink and points), and a page with page-local strokes but no
     * [pageRect] returns the whole page. Strokes without usable bounds are always returned.
     *
     * A cell holds every stroke that touches it, thousands on a dense page, while the eraser square touches a few.
     * Indexed strokes whose own bounds miss [queryRect] (compared in the bucket's space, inclusive edges) are skipped
     * before de-duplication and sorting, so the result stays the same superset at a fraction of the cost (Phase 8C
     * record §7.4, direction ③b). Strokes without finite [Stroke.bounds] are kept as before.
     */
    fun strokesNear(pageIndex: Int, queryRect: RectF, pageRect: RectF?): List<Stroke> {
        val pageStrokes = strokesByPage[pageIndex] ?: return emptyList()
        val hasPageLocal = hasStrokesInSpace(pageIndex, StrokeCoordinateSpace.PageLocal)
        if (hasPageLocal && pageRect == null) return pageStrokes
        val candidatesById = HashMap<Int, Stroke>()
        val collect: (Stroke) -> Unit = { candidatesById[it.id] = it }
        collectSpatialCandidates(pageIndex, StrokeCoordinateSpace.DocumentGlobal, queryRect, collect, skipBoundsMissing = true)
        if (hasPageLocal && pageRect != null) {
            collectSpatialCandidates(pageIndex, StrokeCoordinateSpace.PageLocal, documentRectToPageLocal(queryRect, pageRect),
                collect, skipBoundsMissing = true)
        }
        if (candidatesById.isEmpty()) return emptyList()
        return candidatesById.values.sortedBy { strokeOrderById[it.id] ?: Long.MAX_VALUE }
    }

    fun strokesInPage(pageId: Long, pageIndexFallback: Int, viewportRect: RectF? = null, pageRect: RectF? = null): List<Stroke> {
        val pageStrokes = strokesByPageId[pageId] ?: run {
            // Strokes without a page id are placed by index. A stroke that names another page is
            // not this page's, even when its stored index (which a page move leaves stale in the
            // legacy format) says so.
            val byIndex = strokesInPage(pageIndexFallback, viewportRect, pageRect)
            return if (pageId <= 0L || byIndex.none { it.pageId > 0L }) byIndex else byIndex.filter { it.pageId <= 0L }
        }
        if (viewportRect == null || pageRect == null) return pageStrokes
        return pageStrokes.filter { stroke ->
            val bounds = strokeBounds(stroke) ?: return@filter true
            val documentBounds = if (stroke.coordinateSpace == StrokeCoordinateSpace.PageLocal) {
                RectF(bounds).apply { offset(pageRect.left, pageRect.top) }
            } else bounds
            RectF.intersects(documentBounds, viewportRect)
        }
    }

    fun maxPageIndex(): Int {
        return strokesByPage.keys.maxOrNull() ?: -1
    }

    private fun clearIndexes() {
        strokesByPage.clear()
        strokesByPageId.clear()
        spatialIndexByPage.clear()
        strokeSpatialIndexEntryById.clear()
        strokesWithoutSpatialIndexByPage.clear()
        strokeCountByPageAndSpace.clear()
        strokeOrderById.clear()
        nextStrokeOrder = 0L
    }

    private fun recordStrokeOrder(stroke: Stroke) {
        val order = nextStrokeOrder++
        strokeOrderById[stroke.id] = order
    }

    /** A non-append insertion renumbers every order, so every bucket is rebuilt in list order (see [ordersArePositional]). */
    private fun rebuildIndexes() {
        clearIndexes()
        backing.forEach { stroke ->
            recordStrokeOrder(stroke)
            addToPageBucket(stroke)
            addToSpatialIndex(stroke)
        }
    }

    private fun nextHistoryMutationVersion(): Long {
        historyMutationVersion += 1L
        return historyMutationVersion
    }

    private fun recordHistoryMutation(mutation: PageIndexedStrokeMutation) {
        if (mutation is PageIndexedStrokeMutation.Full) {
            historyMutationJournal.clear()
            historyMutationJournalStrokeCount = 0
        }
        historyMutationJournal.addLast(mutation)
        historyMutationJournalStrokeCount += mutation.strokeCount()
        while (historyMutationJournal.size > HISTORY_MUTATION_JOURNAL_CAPACITY ||
            historyMutationJournalStrokeCount > HISTORY_MUTATION_JOURNAL_CAPACITY
        ) {
            historyMutationJournalStrokeCount -= historyMutationJournal.removeFirst().strokeCount()
        }
    }

    private fun PageIndexedStrokeMutation.strokeCount(): Int = when (this) {
        is PageIndexedStrokeMutation.Appended -> strokes.size
        is PageIndexedStrokeMutation.Removed -> strokes.size
        is PageIndexedStrokeMutation.Full -> 0
    }

    private fun Stroke.historyMutationToken(): StrokeMutationToken = StrokeMutationToken(
        id = id,
        sourceInstanceId = System.identityHashCode(this),
        sourceOrder = strokeOrderById[id] ?: Long.MAX_VALUE,
    )

    private fun addToPageBucket(stroke: Stroke) {
        if (stroke.pageId > 0L) strokesByPageId.getOrPut(stroke.pageId) { mutableListOf() }.add(stroke)
        strokesByPage.getOrPut(stroke.pageIndex) { mutableListOf() }.add(stroke)
        val countsBySpace = strokeCountByPageAndSpace.getOrPut(stroke.pageIndex) { mutableMapOf() }
        countsBySpace[stroke.coordinateSpace] = (countsBySpace[stroke.coordinateSpace] ?: 0) + 1
    }

    private fun removeFromPageBucket(stroke: Stroke, orders: LongArray?, ids: Set<Int>) {
        if (stroke.pageId > 0L) {
            strokesByPageId[stroke.pageId]?.let { removeStrokes(it, orders, ids) }
            if (strokesByPageId[stroke.pageId].isNullOrEmpty()) strokesByPageId.remove(stroke.pageId)
        }
        val bucket = strokesByPage[stroke.pageIndex] ?: return
        removeStrokes(bucket, orders, ids)
        if (bucket.isEmpty()) {
            strokesByPage.remove(stroke.pageIndex)
        }

        val countsBySpace = strokeCountByPageAndSpace[stroke.pageIndex] ?: return
        val remainingCount = (countsBySpace[stroke.coordinateSpace] ?: 0) - 1
        if (remainingCount > 0) {
            countsBySpace[stroke.coordinateSpace] = remainingCount
        } else {
            countsBySpace.remove(stroke.coordinateSpace)
        }
        if (countsBySpace.isEmpty()) {
            strokeCountByPageAndSpace.remove(stroke.pageIndex)
        }
    }

    private fun addToSpatialIndex(stroke: Stroke) {
        val bounds = strokeBounds(stroke)
        if (bounds == null) {
            unindexedBucketFor(stroke.pageIndex, stroke.coordinateSpace).add(stroke)
            return
        }
        val cellKeys = cellKeysForBounds(bounds)
        if (cellKeys.isEmpty()) {
            unindexedBucketFor(stroke.pageIndex, stroke.coordinateSpace).add(stroke)
            return
        }

        strokeSpatialIndexEntryById[stroke.id] = StrokeSpatialIndexEntry(
            pageIndex = stroke.pageIndex,
            coordinateSpace = stroke.coordinateSpace,
            cellKeys = cellKeys,
        )
        val pageSpatialIndex = spatialIndexFor(stroke.pageIndex, stroke.coordinateSpace)
        cellKeys.forEach { cellKey ->
            pageSpatialIndex.getOrPut(cellKey) { mutableListOf() }.add(stroke)
        }
    }

    private fun removeFromSpatialIndex(stroke: Stroke, orders: LongArray?, ids: Set<Int>) {
        val entry = strokeSpatialIndexEntryById.remove(stroke.id)
        if (entry == null) {
            removeFromUnindexedBucket(stroke, orders, ids)
            return
        }
        val cellKeys = entry.cellKeys
        if (cellKeys.isEmpty()) {
            removeFromUnindexedBucket(stroke, orders, ids)
            return
        }

        val pageSpatialIndex = spatialIndexByPage[entry.pageIndex]?.get(entry.coordinateSpace) ?: return
        cellKeys.forEach { cellKey ->
            val bucket = pageSpatialIndex[cellKey] ?: return@forEach
            removeStrokes(bucket, orders, ids)
            if (bucket.isEmpty()) {
                pageSpatialIndex.remove(cellKey)
            }
        }
        if (pageSpatialIndex.isEmpty()) {
            spatialIndexByPage[entry.pageIndex]?.remove(entry.coordinateSpace)
            if (spatialIndexByPage[entry.pageIndex].isNullOrEmpty()) {
                spatialIndexByPage.remove(entry.pageIndex)
            }
        }
    }

    private fun removeFromUnindexedBucket(stroke: Stroke, orders: LongArray?, ids: Set<Int>) {
        val bucket = strokesWithoutSpatialIndexByPage[stroke.pageIndex]?.get(stroke.coordinateSpace) ?: return
        removeStrokes(bucket, orders, ids)
        if (bucket.isEmpty()) {
            strokesWithoutSpatialIndexByPage[stroke.pageIndex]?.remove(stroke.coordinateSpace)
            if (strokesWithoutSpatialIndexByPage[stroke.pageIndex].isNullOrEmpty()) {
                strokesWithoutSpatialIndexByPage.remove(stroke.pageIndex)
            }
        }
    }

    private fun spatialIndexFor(
        pageIndex: Int,
        coordinateSpace: StrokeCoordinateSpace,
    ): MutableMap<Long, MutableList<Stroke>> {
        return spatialIndexByPage
            .getOrPut(pageIndex) { mutableMapOf() }
            .getOrPut(coordinateSpace) { mutableMapOf() }
    }

    private fun unindexedBucketFor(
        pageIndex: Int,
        coordinateSpace: StrokeCoordinateSpace,
    ): MutableList<Stroke> {
        return strokesWithoutSpatialIndexByPage
            .getOrPut(pageIndex) { mutableMapOf() }
            .getOrPut(coordinateSpace) { mutableListOf() }
    }

    private fun hasStrokesInSpace(pageIndex: Int, coordinateSpace: StrokeCoordinateSpace): Boolean {
        return (strokeCountByPageAndSpace[pageIndex]?.get(coordinateSpace) ?: 0) > 0
    }

    private fun collectSpatialCandidates(
        pageIndex: Int,
        coordinateSpace: StrokeCoordinateSpace,
        queryRect: RectF,
        collect: (Stroke) -> Unit,
        skipBoundsMissing: Boolean = false,
    ) {
        val pageSpatialIndex = spatialIndexByPage[pageIndex]?.get(coordinateSpace)
        cellKeysForBounds(queryRect).forEach { cellKey ->
            val bucket = pageSpatialIndex?.get(cellKey) ?: return@forEach
            if (!skipBoundsMissing) {
                bucket.forEach(collect)
                return@forEach
            }
            for (index in bucket.indices) {
                val stroke = bucket[index]
                if (!boundsMiss(stroke.bounds, queryRect)) collect(stroke)
            }
        }
        // Unindexed strokes have no usable bounds: always candidates.
        strokesWithoutSpatialIndexByPage[pageIndex]?.get(coordinateSpace)?.forEach(collect)
    }

    /** True only when [bounds] is finite and lies wholly outside [query]; touching edges do not miss. */
    private fun boundsMiss(bounds: RectF?, query: RectF): Boolean {
        if (bounds == null) return false
        val left = bounds.left
        val top = bounds.top
        val right = bounds.right
        val bottom = bounds.bottom
        if (!left.isFinite() || !top.isFinite() || !right.isFinite() || !bottom.isFinite()) return false
        return right < query.left || left > query.right || bottom < query.top || top > query.bottom
    }

    /**
     * Null when the stroke has no usable bounds, including non-finite ones (NaN/infinite points): such a stroke goes
     * to the unindexed bucket and is returned by every query. A NaN bound would otherwise floor to cell 0 and be
     * reachable only near the origin, so [strokesNear] would stop being a superset.
     */
    private fun strokeBounds(stroke: Stroke): RectF? =
        rawStrokeBounds(stroke)?.takeIf { it.left.isFinite() && it.top.isFinite() && it.right.isFinite() && it.bottom.isFinite() }

    private fun rawStrokeBounds(stroke: Stroke): RectF? {
        stroke.bounds?.let { return RectF(it) }
        val points = stroke.points
        if (points.isEmpty()) {
            return null
        }

        val firstPoint = points.first()
        val bounds = RectF(firstPoint.x, firstPoint.y, firstPoint.x, firstPoint.y)
        for (index in 1 until points.size) {
            val point = points[index]
            if (point.x < bounds.left) bounds.left = point.x
            if (point.x > bounds.right) bounds.right = point.x
            if (point.y < bounds.top) bounds.top = point.y
            if (point.y > bounds.bottom) bounds.bottom = point.y
        }
        return bounds
    }

    private fun documentRectToPageLocal(rect: RectF, pageRect: RectF): RectF {
        return RectF(
            rect.left - pageRect.left,
            rect.top - pageRect.top,
            rect.right - pageRect.left,
            rect.bottom - pageRect.top,
        )
    }

    private fun cellKeysForBounds(bounds: RectF): List<Long> {
        val leftCell = floor(bounds.left / cellSizePx).toInt()
        val topCell = floor(bounds.top / cellSizePx).toInt()
        val rightEdge = bounds.right - 0.0001f
        val bottomEdge = bounds.bottom - 0.0001f
        val rightCell = floor(rightEdge / cellSizePx).toInt()
        val bottomCell = floor(bottomEdge / cellSizePx).toInt()
        if (rightCell < leftCell || bottomCell < topCell) {
            return emptyList()
        }

        val keys = ArrayList<Long>((rightCell - leftCell + 1) * (bottomCell - topCell + 1))
        for (cellX in leftCell..rightCell) {
            for (cellY in topCell..bottomCell) {
                keys += packCellKey(cellX, cellY)
            }
        }
        return keys
    }

    private fun packCellKey(cellX: Int, cellY: Int): Long {
        return (cellX.toLong() shl 32) xor (cellY.toLong() and 0xffffffffL)
    }
}

sealed class HistoryAction {
    data class AddStroke(val stroke: Stroke) : HistoryAction()
    data class RemoveStrokes(val strokes: List<Stroke>) : HistoryAction()
    data class ReplaceStrokes(val removed: List<Stroke>, val added: List<Stroke>) : HistoryAction()
    data class AddImageObject(val imageObject: ImageObjectData) : HistoryAction()
    data class RemoveImageObjects(val imageObjects: List<ImageObjectData>) : HistoryAction()
    data class ReplaceImageObject(val before: ImageObjectData, val after: ImageObjectData) : HistoryAction()
    data class ReplaceImageObjects(val before: List<ImageObjectData>, val after: List<ImageObjectData>) : HistoryAction()
    data class ReplaceMathWidgets(
        val before: List<com.lavacrafter.notes.math.MathWidget>,
        val after: List<com.lavacrafter.notes.math.MathWidget>,
    ) : HistoryAction()
    data class AddMathWidgets(val widgets: List<com.lavacrafter.notes.math.MathWidget>) : HistoryAction()
    data class RemoveMathWidgets(val widgets: List<com.lavacrafter.notes.math.MathWidget>) : HistoryAction()
    data class Composite(val actions: List<HistoryAction>) : HistoryAction()
}

class DrawingData(
    private val onContentChanged: () -> Unit = {},
) {
    val lock = ReentrantReadWriteLock()
    private val revisionCounter = AtomicLong(0L)
    val contentRevision: Long
        get() = revisionCounter.get()
    val strokes = PageIndexedStrokeList(onChanged = {
        revisionCounter.incrementAndGet()
        onContentChanged()
    })
    fun strokesInPage(pageIndex: Int, viewportRect: RectF? = null, pageRect: RectF? = null): List<Stroke> {
        return strokes.strokesInPage(pageIndex, viewportRect, pageRect)
    }

    fun strokesInPage(pageId: Long, pageIndexFallback: Int, viewportRect: RectF? = null, pageRect: RectF? = null): List<Stroke> {
        return strokes.strokesInPage(pageId, pageIndexFallback, viewportRect, pageRect)
    }

    /** See [PageIndexedStrokeList.strokesNear]. */
    fun strokesNear(pageIndex: Int, queryRect: RectF, pageRect: RectF?): List<Stroke> {
        return strokes.strokesNear(pageIndex, queryRect, pageRect)
    }

    fun maxPageIndex(): Int {
        val readLock = lock.readLock()
        readLock.lock()
        try {
            return strokes.maxPageIndex()
        } finally {
            readLock.unlock()
        }
    }
}
