// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import com.lavacrafter.notes.math.MathWidget

/** What a dependency rebuild changed, and which function solving it is still waiting for. */
/** [optional]: answers (P7-C3 exact solution sets) the rebuild went without; fetching them and rebuilding again refines it. */
data class MathDependencyRebuild(val rebuilt: Boolean, val pending: Set<MathSolveProblem> = emptySet(),
    val optional: Set<MathSolveProblem> = emptySet())

/**
 * Rebuilds the math widgets that depend on changed source widget ids.
 *
 * A group whose construction needs function solving that [solver] has not finished keeps its previous
 * widgets untouched and the problems are returned as pending, so the caller can compute them and
 * rebuild the same ids again. One that only timed out or could not reach the plugin keeps its
 * previous widgets, marked [MathWidget.outdated] (shown faded).
 *
 * P7-C1: a construction without a result is kept, marked undefined ([MathUndefinedReason]): not
 * drawn, not hit, not a source for others. Its dependents become undefined too, and a later rebuild
 * that has a result (the source moved back) restores the same widgets. Dependency groups that form a
 * cycle are marked [MathUndefinedReason.CYCLE] and never rebuilt (the editor cannot make a cycle; it
 * can only come from stored data).
 */
fun rebuildDependentMathWidgets(
    widgets: MutableList<MathWidget>,
    changedWidgetIds: Set<Long>,
    solver: MathSolveCache,
    transient: Map<MathSolveProblem, MathSolveOutcome> = emptyMap(),
    preserveRebuiltWidget: (rebuilt: MathWidget, previous: MathWidget?) -> MathWidget = { rebuilt, previous ->
        previous?.let {
            rebuilt.copy(
                id = it.id,
                // The stored name stays: a rename, or a default name in another language, is not
                // replaced by the builder's default when a source moves.
                label = it.label,
                measurementDisplayMode = it.measurementDisplayMode,
                pageIndex = it.pageIndex,
            )
        } ?: rebuilt
    },
): MathDependencyRebuild {
    if (changedWidgetIds.isEmpty()) return MathDependencyRebuild(false)

    var dirtySourceIds = changedWidgetIds.toMutableSet()
    var didRebuild = false
    val pending = linkedSetOf<MathSolveProblem>()
    val optional = linkedSetOf<MathSolveProblem>()
    val cyclic = markMathDependencyCycles(widgets)
    if (cyclic) didRebuild = true

    repeat(16) {
        if (dirtySourceIds.isEmpty()) return MathDependencyRebuild(didRebuild, pending, optional)

        val snapshot = widgets.toList()
        val presentIds = snapshot.map { it.id }.toSet()
        val undefinedIds = snapshot.filter { !it.isDefined }.map { it.id }.toSet()
        // Undefined widgets stay in place (selection is by id) but offer nothing to build from.
        val buildable = snapshot.map { if (it.isDefined) it else it.copy(geoObjects = emptyList()) }
        val dependencyGroups = snapshot.withIndex()
            .mapNotNull { indexedWidget ->
                indexedWidget.value.dependency?.let { dependency -> indexedWidget.index to dependency }
            }
            // A function or curve is its own source: never rebuilt from a selection saved as a source
            // by older versions (rebuilding it without the plugin's reading deleted it).
            .filterNot { (_, dependency) -> dependency.operation == MathEditorOperation.FUNCTION || dependency.operation == MathEditorOperation.NEW_PAGE }
            .groupBy({ it.second.groupId }, { it.first to it.second })
            .values
            .map { group -> group.sortedBy { it.first } }
            .filter { group -> group.none { (index, _) -> snapshot[index].undefinedReason == MathUndefinedReason.CYCLE } }
            .filter { group ->
                group.any { (_, dependency) ->
                    dependency.sourceWidgetIds.any { sourceWidgetId -> sourceWidgetId in dirtySourceIds }
                }
            }
            .sortedByDescending { group -> group.first().first }

        if (dependencyGroups.isEmpty()) return MathDependencyRebuild(didRebuild, pending, optional)

        val nextDirtyIds = mutableSetOf<Long>()
        dependencyGroups.forEach { group ->
            val oldIndices = group.map { it.first }
            val oldWidgets = oldIndices.map { snapshot[it] }
            val dependency = oldWidgets.firstOrNull()?.dependency ?: return@forEach
            val recorder = solver.recorder(transient)
            val rebuiltWidgets = buildMathWidgetsFromDependency(
                dependency = dependency,
                widgets = buildable,
                pageIndex = oldWidgets.firstOrNull()?.pageIndex ?: 0,
                solver = recorder,
            )
            // Keep the previous widgets until every needed answer is known; a timeout or a missing
            // plugin is not evidence that the construction no longer exists.
            if (recorder.missing.isNotEmpty()) {
                pending += recorder.missing
                return@forEach
            }
            optional += recorder.optional
            if (recorder.blocked.isNotEmpty()) {
                oldIndices.forEach { index -> widgets[index] = widgets[index].copy(outdated = true) }
                didRebuild = true
                return@forEach
            }

            val sources = dependency.sourceWidgetIds
            val reason = when {
                sources.any { it !in presentIds } -> MathUndefinedReason.SOURCE_MISSING
                sources.any { it in undefinedIds } -> MathUndefinedReason.SOURCE_UNDEFINED
                else -> MathUndefinedReason.NO_RESULT
            }
            fun undefined(widget: MathWidget, why: MathUndefinedReason = reason): MathWidget {
                // Only a change of state is news for the dependents (keeps the rounds finite).
                if (widget.undefinedReason != why || widget.outdated) nextDirtyIds += widget.id
                return widget.copy(undefinedReason = why, outdated = false)
            }

            val preservedWidgets = rebuiltWidgets.mapIndexed { index, widget ->
                preserveRebuiltWidget(widget, oldWidgets.getOrNull(index)).copy(undefinedReason = null, outdated = false)
            }
            // A construction with fewer results than before (one of two crossings is gone) keeps the
            // others as undefined instead of deleting them.
            val replacement = preservedWidgets + oldWidgets.drop(preservedWidgets.size).map {
                undefined(it, if (preservedWidgets.isEmpty()) reason else MathUndefinedReason.NO_RESULT)
            }
            oldIndices.sortedDescending().forEach { index -> widgets.removeAt(index) }
            widgets.addAll(oldIndices.first().coerceAtMost(widgets.size), replacement)
            nextDirtyIds.addAll(preservedWidgets.map { it.id })
            didRebuild = true
        }

        dirtySourceIds = nextDirtyIds
    }

    return MathDependencyRebuild(didRebuild, pending, optional)
}

/**
 * P7-C1: marks every widget of a dependency group whose sources lead back to the group (a cycle) as
 * [MathUndefinedReason.CYCLE]; returns whether anything was marked.
 */
fun markMathDependencyCycles(widgets: MutableList<MathWidget>): Boolean {
    val groupOf = widgets.mapNotNull { widget -> widget.dependency?.let { widget.id to it.groupId } }.toMap()
    val sourcesOf = widgets.mapNotNull { it.dependency }.groupBy { it.groupId }
        .mapValues { (_, specs) -> specs.flatMap { it.sourceWidgetIds }.mapNotNull(groupOf::get).toSet() }
    val onCycle = mutableSetOf<Long>()
    // Depth-first search for each group: does a path of sources come back to it?
    for (start in sourcesOf.keys) {
        val seen = mutableSetOf<Long>()
        val stack = ArrayDeque(sourcesOf[start].orEmpty())
        while (stack.isNotEmpty()) {
            val next = stack.removeLast()
            if (next == start) { onCycle += start; break }
            if (seen.add(next)) stack.addAll(sourcesOf[next].orEmpty())
        }
    }
    var marked = false
    widgets.indices.forEach { index ->
        val widget = widgets[index]
        if (widget.dependency?.groupId in onCycle && widget.undefinedReason != MathUndefinedReason.CYCLE) {
            widgets[index] = widget.copy(undefinedReason = MathUndefinedReason.CYCLE, outdated = false)
            marked = true
        }
    }
    return marked
}
