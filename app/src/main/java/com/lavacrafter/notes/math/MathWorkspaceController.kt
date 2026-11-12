package com.lavacrafter.notes.math

import android.graphics.Color

/** Keeps workspace-only widget invariants and dependent reconstruction in one place. */
fun normalizeMathWorkspaceWidget(widget: MathWidget): MathWidget {
    return widget.copy(
        backgroundColor = Color.TRANSPARENT,
        gridVisible = false,
        axisVisible = false,
        storageRole = MathWidgetStorageRole.WORKSPACE,
    )
}

fun rebuildMathWorkspaceDependentWidgets(
    widgets: MutableList<MathWidget>,
    changedWidgetIds: Set<Long>,
    solver: MathSolveCache,
    transient: Map<MathSolveProblem, MathSolveOutcome> = emptyMap(),
): MathDependencyRebuild {
    return rebuildDependentMathWidgets(widgets, changedWidgetIds, solver, transient) { rebuilt, previous ->
        normalizeMathWorkspaceWidget(
            if (previous == null) {
                rebuilt
            } else {
                rebuilt.copy(
                    id = previous.id,
                    geoObjects = rebuilt.geoObjects.mapIndexed { index, geoObject ->
                        geoObject.withPrimaryColor(
                            previous.geoObjects.getOrNull(index)?.primaryColor()
                                ?: previous.geoObjects.firstOrNull()?.primaryColor()
                                ?: geoObject.primaryColor(),
                        )
                    },
                    measurementDisplayMode = previous.measurementDisplayMode,
                    pageIndex = previous.pageIndex,
                    workspaceId = previous.workspaceId,
                    workspacePageId = previous.workspacePageId,
                )
            },
        )
    }
}
