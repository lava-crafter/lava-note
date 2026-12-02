// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import com.lavacrafter.notes.model.CanvasViewportTransform
import kotlin.math.max
import kotlin.math.min

val mathAxisScaleOptions = listOf(
    "1x" to 1f, "2x" to 2f, "4x" to 4f, "8x" to 8f, "16x" to 16f,
    "32x" to 32f, "64x" to 64f, "128x" to 128f, "256x" to 256f,
    "512x" to 512f, "1024x" to 1024f,
)

private const val DEFAULT_MATH_WORKSPACE_SCALE = 32f
const val MAX_MATH_WORKSPACE_SCALE = 1024f

fun initialMathWorkspaceScale(viewportWidth: Float, viewportHeight: Float): Float {
    return (min(viewportWidth, viewportHeight) / 10f)
        .coerceIn(DEFAULT_MATH_WORKSPACE_SCALE, MAX_MATH_WORKSPACE_SCALE)
}

fun fitViewportToTargetRect(
    targetRect: RectF,
    viewportWidth: Float,
    viewportHeight: Float,
    paddingFactor: Float = 1.18f,
): Triple<Float, Float, Float> {
    val paddedWidth = (targetRect.width() * paddingFactor).coerceAtLeast(1f)
    val paddedHeight = (targetRect.height() * paddingFactor).coerceAtLeast(1f)
    val fittedScale = min(viewportWidth / paddedWidth, viewportHeight / paddedHeight)
        .coerceIn(0.25f, MAX_MATH_WORKSPACE_SCALE)
    return Triple(
        fittedScale,
        viewportWidth * 0.5f - targetRect.centerX() * fittedScale,
        viewportHeight * 0.5f + targetRect.centerY() * fittedScale,
    )
}

/**
 * The math page's coordinate grid, axes and number labels (P7-B2: rectangular or polar, automatic or
 * typed steps from the page's [settings]); labels are [labelSizePx] screen pixels.
 */
fun DrawScope.drawMathWorkspaceGrid(
    viewportTransform: CanvasViewportTransform,
    widthPx: Float,
    heightPx: Float,
    topInsetPx: Float,
    settings: MathCoordinateSettings? = null,
    labelSizePx: Float = 11f * density,
) {
    val topLeft = viewportTransform.screenToDocument(Offset.Zero)
    val bottomRight = viewportTransform.screenToDocument(Offset(widthPx, heightPx))
    val visible = RectF(min(topLeft.x, bottomRight.x), min(topLeft.y, bottomRight.y), max(topLeft.x, bottomRight.x), max(topLeft.y, bottomRight.y))
    val contentTop = topInsetPx.coerceIn(0f, size.height)
    val labelPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        textSize = labelSizePx; color = 0xFF5A6472.toInt()
    }
    drawIntoCanvas { composeCanvas ->
        val canvas = composeCanvas.nativeCanvas
        val saved = canvas.save()
        val labels = try {
            canvas.clipRect(0f, contentTop, size.width, size.height)
            canvas.concat(viewportTransform.documentToScreenMatrix())
            MathCoordinateGrid().draw(canvas, settings, visible, labelPaint::measureText)
        } finally {
            canvas.restoreToCount(saved)
        }
        drawMathCoordinateLabels(canvas, labels, { x, y ->
            val p = viewportTransform.documentToScreen(Offset(x.toFloat(), y.toFloat())); android.graphics.PointF(p.x, p.y)
        }, RectF(0f, contentTop, size.width, size.height), labelPaint)
    }
    if (topInsetPx > 0f) {
        drawRect(Color(0x0A000000), Offset.Zero, Size(size.width, topInsetPx))
    }
}
