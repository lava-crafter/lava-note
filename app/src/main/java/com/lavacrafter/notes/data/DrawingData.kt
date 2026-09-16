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
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.math.floor

class PageIndexedStrokeList(
    private val onChanged: (appendedStrokes: List<Stroke>?) -> Unit,
    private val cellSizePx: Float = 256f
) : AbstractMutableList<Stroke>() {
    private data class StrokeSpatialIndexEntry(
        val pageIndex: Int,
        val coordinateSpace: StrokeCoordinateSpace,
        val cellKeys: List<Long>,
    )

    private val backing = mutableListOf<Stroke>()
    // Stable page IDs are primary. pageIndex remains only for legacy strokes without an ID.
    private val strokesByPageId = mutableMapOf<Long, MutableList<Stroke>>()
    private val pageIndicesByPageId = mutableMapOf<Long, MutableMap<Int, Int>>()
    private val strokesByPage = mutableMapOf<Int, MutableList<Stroke>>()
    private val spatialIndexByPage = mutableMapOf<Int, MutableMap<StrokeCoordinateSpace, MutableMap<Long, MutableList<Stroke>>>>()
    private val strokeSpatialIndexEntryById = mutableMapOf<Int, StrokeSpatialIndexEntry>()
    private val strokesWithoutSpatialIndexByPage = mutableMapOf<Int, MutableMap<StrokeCoordinateSpace, MutableList<Stroke>>>()
    private val strokeCountByPageAndSpace = mutableMapOf<Int, MutableMap<StrokeCoordinateSpace, Int>>()
    private val strokeOrderById = mutableMapOf<Int, Long>()
    private val strokeById = mutableMapOf<Int, Stroke>()
    private var nextStrokeOrder = 0L

    override val size: Int
        get() = backing.size

    override fun get(index: Int): Stroke {
        return backing[index]
    }

    override fun add(index: Int, element: Stroke) {
        val appended = index == backing.size
        backing.add(index, element)
        recordStrokeOrder(element)
        addToPageBucket(element)
        addToSpatialIndex(element)
        onChanged(if (appended) listOf(element) else null)
    }

    override fun removeAt(index: Int): Stroke {
        val removed = backing.removeAt(index)
        removeFromPageBucket(removed)
        removeFromSpatialIndex(removed)
        strokeOrderById.remove(removed.id)
        strokeById.remove(removed.id)
        onChanged(null)
        return removed
    }

    override fun set(index: Int, element: Stroke): Stroke {
        val previous = backing.set(index, element)
        if (previous == element) {
            return previous
        }
        removeFromPageBucket(previous)
        removeFromSpatialIndex(previous)
        strokeOrderById.remove(previous.id)
        strokeById.remove(previous.id)
        recordStrokeOrder(element)
        addToPageBucket(element)
        addToSpatialIndex(element)
        if (previous.id != element.id || previous.pageIndex != element.pageIndex || previous !== element) {
            onChanged(null)
        }
        return previous
    }

    override fun clear() {
        if (backing.isEmpty()) {
            return
        }
        backing.clear()
        clearIndexes()
        onChanged(null)
    }

    override fun addAll(index: Int, elements: Collection<Stroke>): Boolean {
        if (elements.isEmpty()) {
            return false
        }
        val appended = index == backing.size
        backing.addAll(index, elements)
        elements.forEach { recordStrokeOrder(it) }
        elements.forEach { addToPageBucket(it) }
        elements.forEach { addToSpatialIndex(it) }
        onChanged(if (appended) elements.toList() else null)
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
        onChanged(null)
    }

    fun containsStrokeId(id: Int): Boolean = strokeById.containsKey(id)

    fun strokesByIds(ids: Collection<Int>): List<Stroke> = ids.mapNotNull(strokeById::get)

    fun removeById(id: Int): Boolean {
        if (!strokeById.containsKey(id)) return false
        val index = backing.indexOfFirst { it.id == id }
        if (index < 0) return false
        removeAt(index)
        return true
    }

    fun removeByIds(ids: Set<Int>): Boolean {
        if (ids.isEmpty() || ids.none(strokeById::containsKey)) return false
        val removed = backing.filter { it.id in ids }
        backing.removeAll { it.id in ids }
        removed.forEach { stroke ->
            removeFromPageBucket(stroke)
            removeFromSpatialIndex(stroke)
            strokeOrderById.remove(stroke.id)
            strokeById.remove(stroke.id)
        }
        onChanged(null)
        return true
    }

    fun strokesInPage(pageIndex: Int, viewportRect: RectF? = null, pageRect: RectF? = null): List<Stroke> {
        val pageStrokes = strokesByPage[pageIndex] ?: return emptyList()
        val queryRect = viewportRect ?: return pageStrokes
        if (queryRect.width() <= 0f || queryRect.height() <= 0f) {
            return pageStrokes
        }

        val candidateStrokes = LinkedHashSet<Stroke>()
        if (!collectSpatialCandidates(
            pageIndex = pageIndex,
            coordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
            queryRect = queryRect,
            candidates = candidateStrokes,
        )) return pageStrokes

        if (hasStrokesInSpace(pageIndex, StrokeCoordinateSpace.PageLocal)) {
            val resolvedPageRect = pageRect ?: return pageStrokes
            val pageLocalQueryRect = RectF(queryRect)
            if (pageLocalQueryRect.intersect(resolvedPageRect)) {
                if (!collectSpatialCandidates(
                    pageIndex = pageIndex,
                    coordinateSpace = StrokeCoordinateSpace.PageLocal,
                    queryRect = documentRectToPageLocal(pageLocalQueryRect, resolvedPageRect),
                    candidates = candidateStrokes,
                )) return pageStrokes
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
        val candidateStrokes = LinkedHashSet<Stroke>()
        pageIndicesByPageId[pageId]?.keys.orEmpty().forEach { pageIndex ->
            if (!collectSpatialCandidates(
                pageIndex = pageIndex,
                coordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
                queryRect = viewportRect,
                candidates = candidateStrokes,
            )) return pageStrokes
            if (hasStrokesInSpace(pageIndex, StrokeCoordinateSpace.PageLocal)) {
                val pageLocalQueryRect = RectF(viewportRect)
                if (pageLocalQueryRect.intersect(pageRect)) {
                    if (!collectSpatialCandidates(
                        pageIndex = pageIndex,
                        coordinateSpace = StrokeCoordinateSpace.PageLocal,
                        queryRect = documentRectToPageLocal(pageLocalQueryRect, pageRect),
                        candidates = candidateStrokes,
                    )) return pageStrokes
                }
            }
        }
        return candidateStrokes.asSequence()
            .filter { it.pageId == pageId }
            .sortedBy { strokeOrderById[it.id] ?: Long.MAX_VALUE }
            .toList()
    }

    fun maxPageIndex(): Int {
        return strokesByPage.keys.maxOrNull() ?: -1
    }

    private fun clearIndexes() {
        strokesByPage.clear()
        strokesByPageId.clear()
        pageIndicesByPageId.clear()
        spatialIndexByPage.clear()
        strokeSpatialIndexEntryById.clear()
        strokesWithoutSpatialIndexByPage.clear()
        strokeCountByPageAndSpace.clear()
        strokeOrderById.clear()
        strokeById.clear()
        nextStrokeOrder = 0L
    }

    private fun recordStrokeOrder(stroke: Stroke) {
        strokeOrderById[stroke.id] = nextStrokeOrder++
        strokeById[stroke.id] = stroke
    }

    private fun addToPageBucket(stroke: Stroke) {
        if (stroke.pageId > 0L) {
            strokesByPageId.getOrPut(stroke.pageId) { mutableListOf() }.add(stroke)
            val counts = pageIndicesByPageId.getOrPut(stroke.pageId) { mutableMapOf() }
            counts[stroke.pageIndex] = (counts[stroke.pageIndex] ?: 0) + 1
        }
        strokesByPage.getOrPut(stroke.pageIndex) { mutableListOf() }.add(stroke)
        val countsBySpace = strokeCountByPageAndSpace.getOrPut(stroke.pageIndex) { mutableMapOf() }
        countsBySpace[stroke.coordinateSpace] = (countsBySpace[stroke.coordinateSpace] ?: 0) + 1
    }

    private fun removeFromPageBucket(stroke: Stroke) {
        if (stroke.pageId > 0L) {
            strokesByPageId[stroke.pageId]?.removeAll { it.id == stroke.id }
            if (strokesByPageId[stroke.pageId].isNullOrEmpty()) strokesByPageId.remove(stroke.pageId)
            val pageIndexCounts = pageIndicesByPageId[stroke.pageId]
            val remainingAtIndex = (pageIndexCounts?.get(stroke.pageIndex) ?: 0) - 1
            if (remainingAtIndex > 0) {
                pageIndexCounts?.set(stroke.pageIndex, remainingAtIndex)
            } else {
                pageIndexCounts?.remove(stroke.pageIndex)
            }
            if (pageIndexCounts.isNullOrEmpty()) pageIndicesByPageId.remove(stroke.pageId)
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
        if (cellKeys.isNullOrEmpty()) {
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
    ): Boolean {
        val pageSpatialIndex = spatialIndexByPage[pageIndex]?.get(coordinateSpace)
        val cellKeys = cellKeysForBounds(queryRect) ?: return false
        cellKeys.forEach { cellKey ->
            pageSpatialIndex?.get(cellKey)?.let { candidates.addAll(it) }
        }
        strokesWithoutSpatialIndexByPage[pageIndex]?.get(coordinateSpace)?.let { candidates.addAll(it) }
        return true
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

    private fun cellKeysForBounds(bounds: RectF): List<Long>? {
        val leftCell = floor(bounds.left / cellSizePx).toInt()
        val topCell = floor(bounds.top / cellSizePx).toInt()
        val rightEdge = bounds.right - 0.0001f
        val bottomEdge = bounds.bottom - 0.0001f
        val rightCell = floor(rightEdge / cellSizePx).toInt()
        val bottomCell = floor(bottomEdge / cellSizePx).toInt()
        if (rightCell < leftCell || bottomCell < topCell) {
            return emptyList()
        }

        val width = rightCell.toLong() - leftCell.toLong() + 1L
        val height = bottomCell.toLong() - topCell.toLong() + 1L
        if (width <= 0L || height <= 0L || width > MAX_SPATIAL_CELLS ||
            height > MAX_SPATIAL_CELLS || width * height > MAX_SPATIAL_CELLS
        ) return null

        val keys = ArrayList<Long>((width * height).toInt())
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

    private companion object {
        const val MAX_SPATIAL_CELLS = 4096L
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

class DrawingData {
    val lock = ReentrantReadWriteLock()
    private val revisionCounter = AtomicLong(0L)
    private data class StrokeMutationRecord(val revision: Long, val appendedStrokes: List<Stroke>?)
    private val mutationRecords = ArrayDeque<StrokeMutationRecord>()
    val contentRevision: Long
        get() = revisionCounter.get()
    val strokes = PageIndexedStrokeList(onChanged = { appendedStrokes ->
        val revision = revisionCounter.incrementAndGet()
        synchronized(mutationRecords) {
            mutationRecords.addLast(StrokeMutationRecord(revision, appendedStrokes))
            while (mutationRecords.size > MAX_MUTATION_RECORDS) mutationRecords.removeFirst()
        }
    })

    /** Returns a proven append-only delta, or null when intervening mutations were destructive. */
    internal fun appendedStrokesSince(contentRevision: Long): List<Stroke>? {
        val currentRevision = revisionCounter.get()
        if (contentRevision >= currentRevision) return null
        return synchronized(mutationRecords) {
            val records = mutationRecords.filter { it.revision > contentRevision }
            if (records.isEmpty() || records.first().revision != contentRevision + 1L ||
                records.last().revision != currentRevision ||
                records.zipWithNext().any { (left, right) -> right.revision != left.revision + 1L }
            ) return@synchronized null
            val appended = ArrayList<Stroke>()
            records.forEach { record ->
                val delta = record.appendedStrokes ?: return@synchronized null
                appended.addAll(delta)
            }
            appended.takeIf { it.isNotEmpty() }
        }
    }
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

    private companion object {
        const val MAX_MUTATION_RECORDS = 512
    }
}
