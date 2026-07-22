package com.lavacrafter.notes.math

import com.lavacrafter.notes.math.MathWidget

/**
 * Utility to rebuild math widgets that depend on changed source widget ids.
 * Pulled out from CanvasScreen to reduce composable file size and allow reuse.
 */
fun rebuildDependentMathWidgets(
    widgets: MutableList<MathWidget>,
    changedWidgetIds: Set<Long>,
    preserveRebuiltWidget: (rebuilt: MathWidget, previous: MathWidget?) -> MathWidget = { rebuilt, previous ->
        previous?.let {
            rebuilt.copy(
                id = it.id,
                measurementDisplayMode = it.measurementDisplayMode,
                pageIndex = it.pageIndex,
            )
        } ?: rebuilt
    },
): Boolean {
    if (changedWidgetIds.isEmpty()) return false

    var dirtySourceIds = changedWidgetIds.toMutableSet()
    var didRebuild = false

    repeat(16) {
        if (dirtySourceIds.isEmpty()) return didRebuild

        val snapshot = widgets.toList()
        val dependencyGroups = snapshot.withIndex()
            .mapNotNull { indexedWidget ->
                indexedWidget.value.dependency?.let { dependency -> indexedWidget.index to dependency }
            }
            .groupBy({ it.second.groupId }, { it.first to it.second })
            .values
            .map { group -> group.sortedBy { it.first } }
            .filter { group ->
                group.any { (_, dependency) ->
                    dependency.sourceWidgetIds.any { sourceWidgetId -> sourceWidgetId in dirtySourceIds }
                }
            }
            .sortedByDescending { group -> group.first().first }

        if (dependencyGroups.isEmpty()) return didRebuild

        val nextDirtyIds = mutableSetOf<Long>()
        dependencyGroups.forEach { group ->
            val oldIndices = group.map { it.first }
            val oldWidgets = oldIndices.map { snapshot[it] }
            val dependency = oldWidgets.firstOrNull()?.dependency ?: return@forEach
            val rebuiltWidgets = buildMathWidgetsFromDependency(
                dependency = dependency,
                widgets = snapshot,
                pageIndex = oldWidgets.firstOrNull()?.pageIndex ?: 0
            )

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

    return didRebuild
}
