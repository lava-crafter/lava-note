// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.canvas.geometry.PageGeometry
import com.lavacrafter.notes.canvas.geometry.PageGeometryResolver
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageSpec
import com.lavacrafter.notes.model.ToolType

internal data class CanvasInputEnvironment(
    val viewportTransformProvider: () -> CanvasViewportTransform,
    val pageGeometryResolver: PageGeometryResolver,
    val currentStrokeUnitLengthCm: () -> Float,
    val selectedToolType: () -> ToolType,
    val palmRejectionEnabled: () -> Boolean,
    val twoFingerScrollOnlyEnabled: () -> Boolean = { false },
    /** False for a page whose stored content could not be loaded (#141 A3): no ink or erasing starts there. */
    val isPageWritable: (pageId: Long) -> Boolean = { true },
) {
    fun resolvePageSpecForDocumentPoint(point: Offset): PageSpec? {
        return pageGeometryResolver.resolvePageSpecForDocumentPoint(point)
    }

    fun resolvePageGeometry(pageSpec: PageSpec): PageGeometry {
        return pageGeometryResolver.resolvePageGeometry(pageSpec)
    }

    fun resolvePageGeometryForDocumentPoint(point: Offset): PageGeometry? {
        return pageGeometryResolver.resolvePageGeometryForDocumentPoint(point)
    }
}
