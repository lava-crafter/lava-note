package com.lavacrafter.notes.math

import com.lavacrafter.notes.math.MathWidget

/** What a dependency rebuild changed, and which function solving it is still waiting for. */
data class MathDependencyRebuild(val rebuilt: Boolean, val pending: Set<MathSolveProblem> = emptySet())

/**
 * Utility to rebuild math widgets that depend on changed source widget ids.
 * Pulled out from CanvasScreen to reduce composable file size and allow reuse.
 *
 * A group whose construction needs function solving that [solver] has not finished, or that only
 * timed out or could not reach the plugin, keeps its previous widgets untouched (neither moved nor
 * removed). Unfinished problems are returned as pending so the caller can compute them and rebuild
 * the same ids again.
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

    repeat(16) {
        if (dirtySourceIds.isEmpty()) return MathDependencyRebuild(didRebuild, pending)

        val snapshot = widgets.toList()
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
            .filter { group ->
                group.any { (_, dependency) ->
                    dependency.sourceWidgetIds.any { sourceWidgetId -> sourceWidgetId in dirtySourceIds }
                }
            }
            .sortedByDescending { group -> group.first().first }

        if (dependencyGroups.isEmpty()) return MathDependencyRebuild(didRebuild, pending)

        val nextDirtyIds = mutableSetOf<Long>()
        dependencyGroups.forEach { group ->
            val oldIndices = group.map { it.first }
            val oldWidgets = oldIndices.map { snapshot[it] }
            val dependency = oldWidgets.firstOrNull()?.dependency ?: return@forEach
            val recorder = solver.recorder(transient)
            val rebuiltWidgets = buildMathWidgetsFromDependency(
                dependency = dependency,
                widgets = snapshot,
                pageIndex = oldWidgets.firstOrNull()?.pageIndex ?: 0,
                solver = recorder,
            )
            // Keep the previous widgets until every needed answer is known; a timeout or a missing
            // plugin is not evidence that the construction no longer exists.
            if (recorder.missing.isNotEmpty() || recorder.blocked.isNotEmpty()) {
                pending += recorder.missing
                return@forEach
            }

            oldIndices.sortedDescending().forEach { index ->
                widgets.removeAt(index)
            }

            if (rebuiltWidgets.isEmpty()) {
                nextDirtyIds.addAll(oldWidgets.map { it.id })
                didRebuild = true
                return@forEach
            }

            val preservedWidgets = rebuiltWidgets.mapIndexed { index, widget ->
                preserveRebuiltWidget(widget, oldWidgets.getOrNull(index))
            }

            widgets.addAll(oldIndices.first(), preservedWidgets)
            nextDirtyIds.addAll(preservedWidgets.map { it.id })
            if (oldWidgets.size > preservedWidgets.size) {
                nextDirtyIds.addAll(oldWidgets.drop(preservedWidgets.size).map { it.id })
            }
            didRebuild = true
        }

        dirtySourceIds = nextDirtyIds
    }

    return MathDependencyRebuild(didRebuild, pending)
}
