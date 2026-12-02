// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.pdf

internal data class PdfSnapshotUiUpdate(
    val scheduleViewportPlan: Boolean,
    val invalidateCanvas: Boolean,
) {
    val hasWork: Boolean
        get() = scheduleViewportPlan || invalidateCanvas
}

internal object PdfSnapshotUiUpdatePolicy {
    val NONE = PdfSnapshotUiUpdate(
        scheduleViewportPlan = false,
        invalidateCanvas = false,
    )

}
