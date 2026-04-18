package com.lavacrafter.notes.data

import com.lavacrafter.notes.manager.Stroke
import java.util.concurrent.atomic.AtomicLong

class PageIndexedStrokeList(
    private val onChanged: () -> Unit
) : AbstractMutableList<Stroke>() {
    private val backing = mutableListOf<Stroke>()
    private val strokesByPage = mutableMapOf<Int, MutableList<Stroke>>()

    override val size: Int
        get() = backing.size

    override fun get(index: Int): Stroke {
        return backing[index]
    }

    override fun add(index: Int, element: Stroke) {
        backing.add(index, element)
        addToPageBucket(element)
        onChanged()
    }

    override fun removeAt(index: Int): Stroke {
        val removed = backing.removeAt(index)
        removeFromPageBucket(removed)
        onChanged()
        return removed
    }

    override fun set(index: Int, element: Stroke): Stroke {
        val previous = backing.set(index, element)
        if (previous.pageIndex != element.pageIndex) {
            removeFromPageBucket(previous)
            addToPageBucket(element)
        } else {
            val bucket = strokesByPage[element.pageIndex]
            if (bucket != null) {
                val bucketIndex = bucket.indexOfFirst { it.id == previous.id }
                if (bucketIndex >= 0) {
                    bucket[bucketIndex] = element
                } else {
                    bucket.add(element)
                }
            } else {
                strokesByPage[element.pageIndex] = mutableListOf(element)
            }
        }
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
        onChanged()
    }

    override fun addAll(index: Int, elements: Collection<Stroke>): Boolean {
        if (elements.isEmpty()) {
            return false
        }
        backing.addAll(index, elements)
        elements.forEach { addToPageBucket(it) }
        onChanged()
        return true
    }

    fun replaceAll(elements: Collection<Stroke>) {
        if (backing.size == elements.size && backing == elements) {
            return
        }
        backing.clear()
        strokesByPage.clear()
        backing.addAll(elements)
        elements.forEach { addToPageBucket(it) }
        onChanged()
    }

    fun strokesInPage(pageIndex: Int): List<Stroke> {
        return strokesByPage[pageIndex] ?: emptyList()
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
}

sealed class HistoryAction {
    data class AddStroke(val stroke: Stroke) : HistoryAction()
    data class RemoveStrokes(val strokes: List<Stroke>) : HistoryAction()
    data class ReplaceStrokes(val removed: List<Stroke>, val added: List<Stroke>) : HistoryAction()
}

class DrawingData {
    val lock = Any()
    private val revisionCounter = AtomicLong(0L)
    val contentRevision: Long
        get() = revisionCounter.get()
    val strokes = PageIndexedStrokeList {
        revisionCounter.incrementAndGet()
    }
    val undoStack = mutableListOf<HistoryAction>()
    val redoStack = mutableListOf<HistoryAction>()

    fun strokesInPage(pageIndex: Int): List<Stroke> {
        return strokes.strokesInPage(pageIndex)
    }
}
