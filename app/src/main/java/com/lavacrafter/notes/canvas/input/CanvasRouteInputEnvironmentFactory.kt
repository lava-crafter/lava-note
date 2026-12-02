// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import com.lavacrafter.notes.canvas.geometry.PageGeometryResolver
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.ToolType

internal object CanvasRouteInputEnvironmentFactory {
    fun create(
        viewportTransformProvider: () -> CanvasViewportTransform,
        currentCanvasScaleProvider: () -> Float,
        currentPageLayoutProvider: () -> PageLayout?,
        currentDocumentHeightPxProvider: () -> Float?,
        currentViewportWidthPxProvider: () -> Float,
        currentViewportHeightPxProvider: () -> Float,
        canvasConfigProvider: () -> CanvasConfig,
        currentBrushProvider: () -> Brush,
        currentStrokeUnitLengthCmProvider: () -> Float,
        selectedToolTypeProvider: () -> ToolType,
        palmRejectionEnabledProvider: () -> Boolean,
        twoFingerScrollOnlyEnabledProvider: () -> Boolean = { false },
        pageWritableProvider: (pageId: Long) -> Boolean = { true },
    ): CanvasInputEnvironment {
        return CanvasInputEnvironment(
            viewportTransformProvider = viewportTransformProvider,
            pageGeometryResolver = PageGeometryResolver(
                pageLayoutProvider = currentPageLayoutProvider,
                currentDocumentHeightPxProvider = currentDocumentHeightPxProvider,
                canvasConfigProvider = canvasConfigProvider,
                currentScaleProvider = currentCanvasScaleProvider,
                currentBrushProvider = currentBrushProvider,
            ),
            currentStrokeUnitLengthCm = currentStrokeUnitLengthCmProvider,
            selectedToolType = selectedToolTypeProvider,
            palmRejectionEnabled = palmRejectionEnabledProvider,
            twoFingerScrollOnlyEnabled = twoFingerScrollOnlyEnabledProvider,
            isPageWritable = pageWritableProvider,
        )
    }
}
