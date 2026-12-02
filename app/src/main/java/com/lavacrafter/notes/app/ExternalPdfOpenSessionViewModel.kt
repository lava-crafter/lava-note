// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Activity-session-only placement state. Imported notes themselves remain persisted in the library. */
internal class ExternalPdfOpenSessionViewModel : ViewModel() {
    private val _pendingPlacementNoteIds = MutableStateFlow<Set<Long>>(emptySet())
    val pendingPlacementNoteIds = _pendingPlacementNoteIds.asStateFlow()

    fun markPendingPlacement(noteId: Long) {
        _pendingPlacementNoteIds.value += noteId
    }

    fun markPlaced(noteId: Long) {
        _pendingPlacementNoteIds.value -= noteId
    }

    fun markDismissed(noteId: Long) {
        _pendingPlacementNoteIds.value -= noteId
    }
}
