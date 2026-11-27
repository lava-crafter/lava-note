package com.lavacrafter.notes.canvas.history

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

import com.lavacrafter.notes.data.HistoryAction
import com.lavacrafter.notes.manager.Stroke

/**
 * The undo entry of one eraser gesture (Phase 8C record §3.6) and the hits not yet merged into it (Phase 10 W5).
 * Once the first hit has pushed [action], the fields are read and written under [state]'s mutation lock.
 */
internal class EraseGestureUndo {
    /** The history [action] was pushed to; null until the gesture's first hit. */
    var state: CanvasHistoryState? = null

    var action: HistoryAction.RemoveStrokes? = null

    /** The stroke order ([com.lavacrafter.notes.data.PageIndexedStrokeList.historyOrderFor]) of each of [action]'s strokes, ascending. */
    var orders: LongArray = LongArray(0)

    /**
     * Hits after the first, not yet in [action], in arrival order. They are merged into [action] once, by [flushInto],
     * instead of rebuilding the whole entry on every hit.
     */
    val pending = ArrayList<Stroke>()
    private var pendingOrders = LongArray(16)

    fun buffer(strokes: List<Stroke>, strokeOrders: LongArray) {
        val start = pending.size
        if (pendingOrders.size < start + strokes.size) {
            pendingOrders = pendingOrders.copyOf(maxOf(pendingOrders.size * 2, start + strokes.size))
        }
        strokeOrders.copyInto(pendingOrders, start, 0, strokes.size)
        pending.addAll(strokes)
    }

    /**
     * Merges the buffered hits into [action], wherever it now is on [history]'s stacks. Caller holds the history's
     * mutation lock. An entry no longer on either stack (dropped by the undo limit or cleared) takes nothing.
     */
    fun flushInto(history: CanvasHistoryState) {
        val open = action ?: return
        if (pending.isEmpty()) return
        val count = pending.size
        val byOrder = (0 until count).sortedBy { pendingOrders[it] }
        val (mergedStrokes, mergedOrders) = mergeByOrder(
            open.strokes,
            orders,
            byOrder.map { pending[it] },
            LongArray(count) { pendingOrders[byOrder[it]] },
        )
        pending.clear()
        val merged = HistoryAction.RemoveStrokes(mergedStrokes)
        listOf(history.undoStack, history.redoStack).forEach { stack ->
            val index = stack.indexOfLast { it === open }
            if (index >= 0) stack[index] = merged
        }
        action = merged
        orders = mergedOrders
    }

    /** Merges two lists already sorted by their orders; on a tie the earlier list's stroke comes first. */
    private fun mergeByOrder(
        first: List<Stroke>,
        firstOrders: LongArray,
        second: List<Stroke>,
        secondOrders: LongArray,
    ): Pair<List<Stroke>, LongArray> {
        val strokes = ArrayList<Stroke>(first.size + second.size)
        val merged = LongArray(first.size + second.size)
        var i = 0
        var j = 0
        while (i < first.size || j < second.size) {
            val takeFirst = j >= second.size || (i < first.size && firstOrders[i] <= secondOrders[j])
            if (takeFirst) {
                merged[strokes.size] = firstOrders[i]
                strokes += first[i++]
            } else {
                merged[strokes.size] = secondOrders[j]
                strokes += second[j++]
            }
        }
        return strokes to merged
    }
}
