// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.history

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.combine

/**
 * Whether the toolbar's undo and redo would do anything, re-read on the main thread each time the note's history
 * changes, when the active branch changes, and when [documentRevision] changes: loading or unloading pages and
 * deleting a page change which history entries the document still matches without touching the history.
 *
 * [documentRevision] is read inside the effect, not while composing: it also advances with every stroke, and the
 * caller is the whole canvas screen, which must not recompose for each one.
 */
@Composable
internal fun rememberHistoryAvailability(
    historyController: CanvasHistoryController,
    activeBranchId: String,
    documentRevision: () -> Long,
): State<HistoryAvailability> {
    val currentDocumentRevision by rememberUpdatedState(documentRevision)
    return produceState(HistoryAvailability.None, historyController, activeBranchId) {
        combine(historyController.revision, snapshotFlow { currentDocumentRevision() }) { _, _ -> }
            .collect { value = historyController.availability() }
    }
}
