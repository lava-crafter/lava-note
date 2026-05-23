package com.lavacrafter.notes.canvas.input

/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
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
        resolvePageSpecForPoint: (Offset) -> PageSpec?,
        displayRefreshRateProvider: () -> Float,
        currentBrushProvider: () -> Brush,
        currentStrokeUnitLengthCmProvider: () -> Float,
        selectedToolTypeProvider: () -> ToolType,
        palmRejectionEnabledProvider: () -> Boolean,
    ): CanvasInputEnvironment {
        return CanvasInputEnvironment(
            viewportTransformProvider = viewportTransformProvider,
            currentCanvasScale = currentCanvasScaleProvider,
            currentPageLayout = currentPageLayoutProvider,
            currentDocumentHeightPx = currentDocumentHeightPxProvider,
            currentViewportWidthPx = currentViewportWidthPxProvider,
            currentViewportHeightPx = currentViewportHeightPxProvider,
            canvasConfig = canvasConfigProvider,
            resolvePageSpecForPoint = resolvePageSpecForPoint,
            displayRefreshRate = displayRefreshRateProvider,
            currentBrush = currentBrushProvider,
            currentStrokeUnitLengthCm = currentStrokeUnitLengthCmProvider,
            selectedToolType = selectedToolTypeProvider,
            palmRejectionEnabled = palmRejectionEnabledProvider,
        )
    }
}
