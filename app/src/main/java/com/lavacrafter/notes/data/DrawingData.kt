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
        if (appended) recordStrokeOrder(element) else rebuildStrokeOrder()
        addToPageBucket(element)
        addToSpatialIndex(element)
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
        val removed = backing.removeAt(index)
        val mutationToken = removed.historyMutationToken()
        removeFromPageBucket(removed)
        removeFromSpatialIndex(removed)
        strokeOrderById.remove(removed.id)
        recordHistoryMutation(
            PageIndexedStrokeMutation.Removed(nextHistoryMutationVersion(), listOf(mutationToken)),
        )
        onChanged()
        return removed
    }

    override fun set(index: Int, element: Stroke): Stroke {
        val previous = backing[index]
        if (previous == element) {
            return previous
        }
        backing[index] = element
        removeFromPageBucket(previous)
        removeFromSpatialIndex(previous)
        strokeOrderById.remove(previous.id)
        rebuildStrokeOrder()
        addToPageBucket(element)
        addToSpatialIndex(element)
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
        if (appended) elements.forEach { recordStrokeOrder(it) } else rebuildStrokeOrder()
        elements.forEach { addToPageBucket(it) }
        elements.forEach { addToSpatialIndex(it) }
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
            candidates = candidateStrokes,
        )

        if (hasStrokesInSpace(pageIndex, StrokeCoordinateSpace.PageLocal)) {
            val resolvedPageRect = pageRect ?: return pageStrokes
            val pageLocalQueryRect = RectF(queryRect)
            if (pageLocalQueryRect.intersect(resolvedPageRect)) {
                collectSpatialCandidates(
                    pageIndex = pageIndex,
                    coordinateSpace = StrokeCoordinateSpace.PageLocal,
                    queryRect = documentRectToPageLocal(pageLocalQueryRect, resolvedPageRect),
                    candidates = candidateStrokes,
                )
            }
        }

        return if (candidateStrokes.isEmpty()) {
            emptyList()
        } else {
            candidateStrokes.sortedBy { strokeOrderById[it.id] ?: Long.MAX_VALUE }
        }
    }

    fun strokesInPage(pageId: Long, pageIndexFallback: Int, viewportRect: RectF? = null, pageRect: RectF? = null): List<Stroke> {
        val pageStrokes = strokesByPageId[pageId]
            ?: return strokesInPage(pageIndexFallback, viewportRect, pageRect)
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

    private fun rebuildStrokeOrder() {
        strokeOrderById.clear()
        nextStrokeOrder = 0L
        backing.forEach(::recordStrokeOrder)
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

    private fun removeFromPageBucket(stroke: Stroke) {
        if (stroke.pageId > 0L) {
            strokesByPageId[stroke.pageId]?.removeAll { it.id == stroke.id }
            if (strokesByPageId[stroke.pageId].isNullOrEmpty()) strokesByPageId.remove(stroke.pageId)
        }
        val bucket = strokesByPage[stroke.pageIndex] ?: return
        bucket.removeAll { it.id == stroke.id }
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

    private fun removeFromSpatialIndex(stroke: Stroke) {
        val entry = strokeSpatialIndexEntryById.remove(stroke.id)
        if (entry == null) {
            removeFromUnindexedBucket(stroke)
            return
        }
        val cellKeys = entry.cellKeys
        if (cellKeys.isEmpty()) {
            removeFromUnindexedBucket(stroke)
            return
        }

        val pageSpatialIndex = spatialIndexByPage[entry.pageIndex]?.get(entry.coordinateSpace) ?: return
        cellKeys.forEach { cellKey ->
            val bucket = pageSpatialIndex[cellKey] ?: return@forEach
            bucket.removeAll { it.id == stroke.id }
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

    private fun removeFromUnindexedBucket(stroke: Stroke) {
        val bucket = strokesWithoutSpatialIndexByPage[stroke.pageIndex]?.get(stroke.coordinateSpace) ?: return
        bucket.removeAll { it.id == stroke.id }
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
        candidates: LinkedHashSet<Stroke>,
    ) {
        val pageSpatialIndex = spatialIndexByPage[pageIndex]?.get(coordinateSpace)
        cellKeysForBounds(queryRect).forEach { cellKey ->
            pageSpatialIndex?.get(cellKey)?.let { candidates.addAll(it) }
        }
        strokesWithoutSpatialIndexByPage[pageIndex]?.get(coordinateSpace)?.let { candidates.addAll(it) }
    }

    private fun strokeBounds(stroke: Stroke): RectF? {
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
