// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.history

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState

/**
 * Whether the toolbar's undo and redo would do anything, re-read on the main thread each time the note's history
 * changes and when the active branch changes.
 */
@Composable
internal fun rememberHistoryAvailability(
    historyController: CanvasHistoryController,
    activeBranchId: String,
): State<HistoryAvailability> = produceState(HistoryAvailability.None, historyController, activeBranchId) {
    historyController.revision.collect { value = historyController.availability() }
}
