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
