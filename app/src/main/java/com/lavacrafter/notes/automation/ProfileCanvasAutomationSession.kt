package com.lavacrafter.notes.automation

import android.graphics.RectF
import com.lavacrafter.notes.model.ToolType

/** Narrow profile-only control surface backed by the real CanvasScreen state and controllers. */
internal class ProfileCanvasAutomationSession(
    val sessionId: String,
    val noteId: Long,
    val isReady: () -> Boolean,
    val isRuntimeActive: () -> Boolean,
    val strokeCount: () -> Int,
    val surfaceBoundsInRoot: () -> RectF?,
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
