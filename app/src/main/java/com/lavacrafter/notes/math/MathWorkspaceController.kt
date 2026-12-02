// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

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
                    // The stored names stay: the builder's default is in the fallback language (the
                    // Chinese "切线" came back as "Tangent" after its function changed).
                    label = previous.label,
                    geoObjects = rebuilt.geoObjects.mapIndexed { index, geoObject ->
                        geoObject.withPrimaryColor(
                            previous.geoObjects.getOrNull(index)?.primaryColor()
                                ?: previous.geoObjects.firstOrNull()?.primaryColor()
                                ?: geoObject.primaryColor(),
                        ).withLabelOf(previous.geoObjects.getOrNull(index))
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

/** [this] object with [previous]'s name, when [previous] is an object of the same kind. */
private fun GeoObject.withLabelOf(previous: GeoObject?): GeoObject = when {
    this is GeoObject.Point && previous is GeoObject.Point -> copy(label = previous.label)
    this is GeoObject.LineSegment && previous is GeoObject.LineSegment -> copy(label = previous.label)
    this is GeoObject.Circle && previous is GeoObject.Circle -> copy(label = previous.label)
    this is GeoObject.FunctionGraph && previous is GeoObject.FunctionGraph -> copy(label = previous.label)
    this is GeoObject.Curve && previous is GeoObject.Curve -> copy(label = previous.label)
    else -> this
}
