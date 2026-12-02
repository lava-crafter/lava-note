// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

/** Distinguishes viewport presentation from permission to rasterize new history tiles. */
enum class HistoryViewportInteraction {
    Settled,
    Pan,
    FastPanOrFling,
    Zoom,
}
