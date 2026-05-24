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
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.math.floor

class PageIndexedStrokeList(
    private val onChanged: () -> Unit,
    private val cellSizePx: Float = 256f
) : AbstractMutableList<Stroke>() {
    private val backing = mutableListOf<Stroke>()
    private val strokesByPage = mutableMapOf<Int, MutableList<Stroke>>()
    private val spatialIndexByPage = mutableMapOf<Int, MutableMap<Long, MutableList<Stroke>>>()
    private val strokeCellKeysById = mutableMapOf<Int, List<Long>>()
    private val strokesWithoutSpatialIndexByPage = mutableMapOf<Int, MutableList<Stroke>>()

    override val size: Int
        get() = backing.size

    override fun get(index: Int): Stroke {
        return backing[index]
    }

    override fun add(index: Int, element: Stroke) {
        backing.add(index, element)
        addToPageBucket(element)
        addToSpatialIndex(element)
        onChanged()
    }

    override fun removeAt(index: Int): Stroke {
        val removed = backing.removeAt(index)
        removeFromPageBucket(removed)
        removeFromSpatialIndex(removed)
        onChanged()
        return removed
    }

    override fun set(index: Int, element: Stroke): Stroke {
        val previous = backing.set(index, element)
        if (previous == element) {
            return previous
        }
        removeFromPageBucket(previous)
        removeFromSpatialIndex(previous)
        addToPageBucket(element)
        addToSpatialIndex(element)
        if (previous.id != element.id || previous.pageIndex != element.pageIndex || previous !== element) {
            onChanged()
        }
        return previous
    }

    override fun clear() {
        if (backing.isEmpty()) {
            return
        }
        backing.clear()
        strokesByPage.clear()
        spatialIndexByPage.clear()
        strokeCellKeysById.clear()
        strokesWithoutSpatialIndexByPage.clear()
        onChanged()
    }

    override fun addAll(index: Int, elements: Collection<Stroke>): Boolean {
        if (elements.isEmpty()) {
            return false
        }
        backing.addAll(index, elements)
        elements.forEach { addToPageBucket(it) }
        elements.forEach { addToSpatialIndex(it) }
        onChanged()
        return true
    }

    fun replaceAll(elements: Collection<Stroke>) {
        if (backing.size == elements.size && backing == elements) {
            return
        }
        backing.clear()
        strokesByPage.clear()
        spatialIndexByPage.clear()
        strokeCellKeysById.clear()
        strokesWithoutSpatialIndexByPage.clear()
        backing.addAll(elements)
        elements.forEach { addToPageBucket(it) }
        elements.forEach { addToSpatialIndex(it) }
        onChanged()
    }

    fun strokesInPage(pageIndex: Int, viewportRect: RectF? = null): List<Stroke> {
        val pageStrokes = strokesByPage[pageIndex] ?: return emptyList()
        val queryRect = viewportRect ?: return pageStrokes
        if (queryRect.width() <= 0f || queryRect.height() <= 0f) {
            return pageStrokes
        }

        val pageSpatialIndex = spatialIndexByPage[pageIndex] ?: return pageStrokes
        val candidateStrokes = LinkedHashSet<Stroke>()
        cellKeysForBounds(queryRect).forEach { cellKey ->
            pageSpatialIndex[cellKey]?.let { candidateStrokes.addAll(it) }
        }
        strokesWithoutSpatialIndexByPage[pageIndex]?.let { candidateStrokes.addAll(it) }
        return if (candidateStrokes.isEmpty()) {
            emptyList()
        } else {
            candidateStrokes.toList()
        }
    }

    fun visibleStrokes(viewportRect: RectF? = null): List<Stroke> {
        val queryRect = viewportRect ?: return backing.toList()
        if (queryRect.width() <= 0f || queryRect.height() <= 0f) {
            return backing.toList()
        }

        val candidateStrokes = LinkedHashSet<Stroke>()
        val cellKeys = cellKeysForBounds(queryRect)
        spatialIndexByPage.values.forEach { pageSpatialIndex ->
            cellKeys.forEach { cellKey ->
                pageSpatialIndex[cellKey]?.let { candidateStrokes.addAll(it) }
            }
        }
        strokesWithoutSpatialIndexByPage.values.forEach { candidateStrokes.addAll(it) }
        return candidateStrokes.toList()
    }

    private fun addToPageBucket(stroke: Stroke) {
        strokesByPage.getOrPut(stroke.pageIndex) { mutableListOf() }.add(stroke)
    }

    private fun removeFromPageBucket(stroke: Stroke) {
        val bucket = strokesByPage[stroke.pageIndex] ?: return
        bucket.removeAll { it.id == stroke.id }
        if (bucket.isEmpty()) {
            strokesByPage.remove(stroke.pageIndex)
        }
    }

    private fun addToSpatialIndex(stroke: Stroke) {
        val bounds = strokeBounds(stroke)
        if (bounds == null) {
            strokesWithoutSpatialIndexByPage.getOrPut(stroke.pageIndex) { mutableListOf() }.add(stroke)
            return
        }
        val cellKeys = cellKeysForBounds(bounds)
        if (cellKeys.isEmpty()) {
            strokesWithoutSpatialIndexByPage.getOrPut(stroke.pageIndex) { mutableListOf() }.add(stroke)
            return
        }

        strokeCellKeysById[stroke.id] = cellKeys
        val pageSpatialIndex = spatialIndexByPage.getOrPut(stroke.pageIndex) { mutableMapOf() }
        cellKeys.forEach { cellKey ->
            pageSpatialIndex.getOrPut(cellKey) { mutableListOf() }.add(stroke)
        }
    }

    private fun removeFromSpatialIndex(stroke: Stroke) {
        val cellKeys = strokeCellKeysById.remove(stroke.id) ?: emptyList()
        if (cellKeys.isEmpty()) {
            removeFromUnindexedBucket(stroke)
            return
        }

        val pageSpatialIndex = spatialIndexByPage[stroke.pageIndex] ?: return
        cellKeys.forEach { cellKey ->
            val bucket = pageSpatialIndex[cellKey] ?: return@forEach
            bucket.removeAll { it.id == stroke.id }
            if (bucket.isEmpty()) {
                pageSpatialIndex.remove(cellKey)
            }
        }
        if (pageSpatialIndex.isEmpty()) {
            spatialIndexByPage.remove(stroke.pageIndex)
        }
    }

    private fun removeFromUnindexedBucket(stroke: Stroke) {
        val bucket = strokesWithoutSpatialIndexByPage[stroke.pageIndex] ?: return
        bucket.removeAll { it.id == stroke.id }
        if (bucket.isEmpty()) {
            strokesWithoutSpatialIndexByPage.remove(stroke.pageIndex)
        }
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
}

class DrawingData {
    val lock = ReentrantReadWriteLock()
    private val revisionCounter = AtomicLong(0L)
    val contentRevision: Long
        get() = revisionCounter.get()
    val strokes = PageIndexedStrokeList(onChanged = {
        revisionCounter.incrementAndGet()
        Unit
    })
    val undoStack = mutableListOf<HistoryAction>()
    val redoStack = mutableListOf<HistoryAction>()

    fun strokesInPage(pageIndex: Int, viewportRect: RectF? = null): List<Stroke> {
        return strokes.strokesInPage(pageIndex, viewportRect)
    }

    fun visibleStrokes(viewportRect: RectF? = null): List<Stroke> {
        return strokes.visibleStrokes(viewportRect)
    }

    fun maxPageIndex(): Int {
        val readLock = lock.readLock()
        readLock.lock()
        try {
            return strokes.maxOfOrNull { it.pageIndex } ?: -1
        } finally {
            readLock.unlock()
        }
    }
}
