// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

/** Shared quality contract for every snapshot actually displayed by the history ink layer. */
internal object HistoryTileQualityContract {
    const val MIN_VISIBLE_EFFECTIVE_DENSITY: Float = 0.85f
    const val EXACT_EFFECTIVE_DENSITY: Float = 1f
    const val DENSITY_EPSILON: Float = 0.0001f
}
