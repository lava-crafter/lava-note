package com.lavacrafter.notes.automation

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.ToolType

/** Narrow profile-only control surface backed by the real CanvasScreen state and controllers. */
internal class ProfileCanvasAutomationSession(
    val sessionId: String,
    val noteId: Long,
    val isReady: () -> Boolean,
    val isRuntimeActive: () -> Boolean,
    val strokeCount: () -> Int,
    val surfaceBoundsInRoot: () -> RectF?,
    val writablePageBoundsInRoot: () -> RectF?,
    val selectTool: (ToolType) -> Unit,
    val undo: () -> Unit,
    val beginViewportInteraction: () -> Unit,
    val panBy: (Double, Double) -> Unit,
    val jumpToPage: (Int) -> Unit,
    val zoomBy: (Float) -> Unit,
    val endViewportInteraction: () -> Unit,
    val setReadingMode: (Boolean) -> Unit,
    val requestDraw: () -> Unit,
)

/** A visible page region in root coordinates, excluding the document margin and page gaps. */
internal fun visibleWritablePageBoundsInRoot(
    layout: PageLayout,
    viewport: CanvasViewportTransform,
    surface: RectF,
): RectF? {
    if (surface.width() <= 0f || surface.height() <= 0f) return null
    val documentViewport = RectF(
        viewport.screenOriginDocumentX.toFloat(),
        viewport.screenOriginDocumentY.toFloat(),
        (viewport.screenOriginDocumentX + surface.width() / viewport.safeScale).toFloat(),
        (viewport.screenOriginDocumentY + surface.height() / viewport.safeScale).toFloat(),
    )
    return layout.visiblePageSpecs(documentViewport)
        .mapNotNull { spec ->
            val page = layout.pageRect(spec)
            val topLeft = viewport.documentToScreen(Offset(page.left, page.top))
            val bottomRight = viewport.documentToScreen(Offset(page.right, page.bottom))
            val visible = RectF(
                surface.left + topLeft.x, surface.top + topLeft.y,
                surface.left + bottomRight.x, surface.top + bottomRight.y,
            )
            if (!visible.intersect(surface)) return@mapNotNull null
            visible.apply { inset(32f, 32f) }.takeIf { it.width() > 96f && it.height() > 96f }
        }
        .maxByOrNull { it.width() * it.height() }
}
