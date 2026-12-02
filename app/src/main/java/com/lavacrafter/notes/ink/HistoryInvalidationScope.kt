// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import com.lavacrafter.notes.manager.Stroke

sealed class HistoryInvalidationScope {
    object None : HistoryInvalidationScope()

    object Full : HistoryInvalidationScope()

    /** Only the page-demand path may request reuse; History verifies each page against both scenes. */
    object PageMaterialization : HistoryInvalidationScope()

    data class StrokeMutation(
        // Preserve every declared operation, including transient write-then-erase pairs. The
        // frozen-scene factory validates these against the ordered, bounded mutation journal;
        // netting IDs here would lose the region proof needed by mixed edit repair.
        val addedStrokes: List<Stroke> = emptyList(),
        val removedStrokes: List<Stroke> = emptyList(),
        /** True when history may retain old tiles and bridge the append with its vector tail. */
        val appendSafeBaseAllowed: Boolean = false,
        /**
         * The owner's hidden stroke set changed (a lasso selection being moved, #164). Hiding changes no
         * stroke, so it has no journal entry; the factory checks [HiddenStrokeChange] against the hidden IDs
         * of both scene identities instead, and turns it into scene removals/additions.
         */
        val hiddenChange: HiddenStrokeChange? = null,
    ) : HistoryInvalidationScope()

    /** Sorted hidden stroke IDs before and after the declared step(s). */
    data class HiddenStrokeChange(
        val before: List<Int>,
        val after: List<Int>,
    )

    fun merge(other: HistoryInvalidationScope): HistoryInvalidationScope {
        return when {
            this is None -> other
            other is None -> this
            this is Full || other is Full -> Full
            this is PageMaterialization && other is PageMaterialization -> PageMaterialization
            this is StrokeMutation && other is StrokeMutation -> StrokeMutation(
                addedStrokes = this.addedStrokes + other.addedStrokes,
                removedStrokes = this.removedStrokes + other.removedStrokes,
                appendSafeBaseAllowed = this.appendSafeBaseAllowed && other.appendSafeBaseAllowed,
                // [this] is the older pending scope: keep where the hidden set started and where it ended.
                hiddenChange = when {
                    this.hiddenChange == null -> other.hiddenChange
                    other.hiddenChange == null -> this.hiddenChange
                    else -> HiddenStrokeChange(this.hiddenChange.before, other.hiddenChange.after)
                },
            )
            else -> Full
        }
    }

    companion object {
        fun strokeAdded(stroke: Stroke): HistoryInvalidationScope {
            return StrokeMutation(addedStrokes = listOf(stroke))
        }

        fun handoffStrokeAdded(stroke: Stroke): HistoryInvalidationScope {
            return StrokeMutation(addedStrokes = listOf(stroke), appendSafeBaseAllowed = true)
        }

        fun strokesAdded(strokes: List<Stroke>): HistoryInvalidationScope {
            return if (strokes.isEmpty()) None else StrokeMutation(addedStrokes = strokes)
        }

        fun strokesRemoved(strokes: List<Stroke>): HistoryInvalidationScope {
            return if (strokes.isEmpty()) None else StrokeMutation(removedStrokes = strokes)
        }

        /** Hiding is not append-safe: hidden strokes leave tiles that already contain them. */
        fun hiddenStrokesChanged(before: List<Int>, after: List<Int>): HistoryInvalidationScope {
            return if (before == after) None else StrokeMutation(hiddenChange = HiddenStrokeChange(before, after))
        }

        fun strokesReplaced(removed: List<Stroke>, added: List<Stroke>): HistoryInvalidationScope {
            return if (removed.isEmpty() && added.isEmpty()) {
                None
            } else {
                StrokeMutation(addedStrokes = added, removedStrokes = removed)
            }
        }
    }
}
