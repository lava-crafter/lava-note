// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.history

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState

/**
 * Whether the toolbar's undo and redo would do anything, re-read on the main thread each time the note's history
 * changes, when the active branch changes, and when [documentRevision] changes: loading or unloading pages and
 * deleting a page change which history entries the document still matches without touching the history.
 */
@Composable
internal fun rememberHistoryAvailability(
    historyController: CanvasHistoryController,
    activeBranchId: String,
    documentRevision: Long,
): State<HistoryAvailability> =
    produceState(HistoryAvailability.None, historyController, activeBranchId, documentRevision) {
        historyController.revision.collect { value = historyController.availability() }
    }
