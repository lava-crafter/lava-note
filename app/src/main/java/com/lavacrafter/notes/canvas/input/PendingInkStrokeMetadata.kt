// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace

/**
 * Non-geometric metadata retained while AndroidX Ink owns an in-progress or finished stroke.
 *
 * The authoritative geometry is supplied by AndroidX Ink when the stroke finishes. This record
 * only preserves application identity and page ownership until that completed stroke is committed.
 */
internal data class PendingInkStrokeMetadata(
    val noteId: Long,
    val branchId: String,
    val strokeId: Int,
    val brush: Brush,
    val pageIndex: Int,
    val pageId: Long,
    val strokeUnitLengthCm: Float,
    val coordinateSpace: StrokeCoordinateSpace,
    val startSceneGeneration: Long? = null,
)
