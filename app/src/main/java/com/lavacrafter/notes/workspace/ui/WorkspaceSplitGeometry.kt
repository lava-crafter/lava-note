// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

internal data class WorkspaceSplitGeometry(
    val extentPx: Float,
    val firstPaneExtentPx: Float,
    val secondPaneExtentPx: Float,
    val boundaryPx: Float,
    val keyboardStepPx: Float,
)

internal fun resolveWorkspaceSplitGeometry(
    extentPx: Float,
    ratio: Float,
): WorkspaceSplitGeometry {
    val boundaryPx = extentPx * ratio
    return WorkspaceSplitGeometry(
        extentPx = extentPx,
        firstPaneExtentPx = boundaryPx,
        secondPaneExtentPx = extentPx - boundaryPx,
        boundaryPx = boundaryPx,
        keyboardStepPx = extentPx * 0.05f,
    )
}
