// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

/**
 * Presentation-only seam for future workspace layout controls.
 *
 * The current controller does not expose a command for selecting a complete layout, so callers
 * must leave unsupported options out of [WorkspaceLayoutControlState.availableOptions].
 */
enum class WorkspaceLayoutOption {
    SinglePane,
    SplitLeftRight,
    SplitTopBottom,
    MultiPane,
}

data class WorkspaceLayoutControlState(
    val availableOptions: Set<WorkspaceLayoutOption> = emptySet(),
    val selectedOption: WorkspaceLayoutOption? = null,
) {
    fun isAvailable(option: WorkspaceLayoutOption): Boolean = option in availableOptions
}

typealias OnWorkspaceLayoutOptionRequested = (WorkspaceLayoutOption) -> Unit

data class WorkspaceLayoutControlContract(
    val state: WorkspaceLayoutControlState = WorkspaceLayoutControlState(),
    val onLayoutOptionRequested: OnWorkspaceLayoutOptionRequested = {},
)
