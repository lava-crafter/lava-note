package com.lavacrafter.notes.canvas.input

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
import com.lavacrafter.notes.model.ToolType

internal data class CanvasInputEnvironment(
    val viewportTransformProvider: () -> CanvasViewportTransform,
    val currentCanvasScale: () -> Float,
    val currentPageLayout: () -> PageLayout?,
    val currentDocumentHeightPx: () -> Float?,
    val currentViewportWidthPx: () -> Float,
    val currentViewportHeightPx: () -> Float,
    val canvasConfig: () -> CanvasConfig,
    val resolvePageSpecForPoint: (Offset) -> PageSpec?,
    val displayRefreshRate: () -> Float,
    val currentBrush: () -> Brush,
    val currentStrokeUnitLengthCm: () -> Float,
    val selectedToolType: () -> ToolType,
    val palmRejectionEnabled: () -> Boolean,
) {
    fun resolvePageRect(pageSpec: PageSpec): RectF {
        return currentPageLayout()?.pageRect(pageSpec)
            ?: RectF(0f, pageSpec.topPx, pageSpec.widthPx, pageSpec.bottomPx)
    }

    fun resolveInputAcceptRect(pageRect: RectF): RectF {
        val currentScale = currentCanvasScale().coerceAtLeast(0.001f)
        val margin = maxOf(currentBrush().size * 2f, 24f / currentScale)
        return RectF(pageRect).apply { inset(-margin, -margin) }
    }
}
