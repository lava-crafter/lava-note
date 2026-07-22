package com.lavacrafter.notes.math

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.lavacrafter.notes.model.CanvasViewportTransform
import kotlin.math.abs
import kotlin.math.floor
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

fun DrawScope.drawMathWorkspaceGrid(
    viewportTransform: CanvasViewportTransform,
    widthPx: Float,
    heightPx: Float,
    topInsetPx: Float,
) {
    val topLeft = viewportTransform.screenToDocument(Offset.Zero)
    val bottomRight = viewportTransform.screenToDocument(Offset(widthPx, heightPx))
    val left = min(topLeft.x, bottomRight.x)
    val right = max(topLeft.x, bottomRight.x)
    val top = min(topLeft.y, bottomRight.y)
    val bottom = max(topLeft.y, bottomRight.y)
    val safeScale = viewportTransform.safeScale.coerceAtLeast(0.001f)
    val majorSpacing = chooseAdaptiveGridSpacing(64f, safeScale, 72f, 144f)
    val minorSpacing = chooseAdaptiveGridSpacing(majorSpacing / 4f, safeScale, 18f, 36f)
    val contentTop = topInsetPx.coerceIn(0f, size.height)
    val minorColor = Color(0xFFDFE4EA)
    val majorColor = Color(0xFFBAC5D1)
    val axisColor = Color(0xFF5A6472)

    var x = floor(left / minorSpacing) * minorSpacing
    while (x <= right + minorSpacing) {
        val screenX = viewportTransform.documentToScreen(Offset(x, 0f)).x
        val isMajor = abs(x / majorSpacing - kotlin.math.round(x / majorSpacing)) <= 0.01f
        drawLine(if (isMajor) majorColor else minorColor.copy(alpha = 0.72f), Offset(screenX, contentTop), Offset(screenX, size.height), if (isMajor) 1.4f else 0.8f)
        x += minorSpacing
    }
    var y = floor(top / minorSpacing) * minorSpacing
    while (y <= bottom + minorSpacing) {
        val screenY = viewportTransform.documentToScreen(Offset(0f, y)).y.coerceIn(contentTop, size.height)
        val isMajor = abs(y / majorSpacing - kotlin.math.round(y / majorSpacing)) <= 0.01f
        drawLine(if (isMajor) majorColor else minorColor.copy(alpha = 0.72f), Offset(0f, screenY), Offset(size.width, screenY), if (isMajor) 1.4f else 0.8f)
        y += minorSpacing
    }

    val origin = viewportTransform.documentToScreen(Offset.Zero)
    val axisX = origin.x.coerceIn(0f, size.width)
    val axisY = origin.y.coerceIn(contentTop, size.height)
    drawLine(axisColor, Offset(axisX, contentTop), Offset(axisX, size.height), 2.2f)
    drawLine(axisColor, Offset(0f, axisY), Offset(size.width, axisY), 2.2f)

    fun isMajorTick(value: Float) = abs(value / majorSpacing - kotlin.math.round(value / majorSpacing)) <= 0.02f
    val minorTickStep = (majorSpacing * 0.5f).coerceAtLeast(1f)
    var tickX = floor(left / minorTickStep) * minorTickStep
    while (tickX <= right + minorTickStep) {
        val screenX = viewportTransform.documentToScreen(Offset(tickX, 0f)).x
        if (screenX in -1f..size.width + 1f) {
            val major = isMajorTick(tickX)
            val half = if (major) 9f else 5f
            drawLine(axisColor, Offset(screenX, (axisY - half).coerceAtLeast(contentTop)), Offset(screenX, (axisY + half).coerceAtMost(size.height)), if (major) 1.6f else 1.2f)
        }
        tickX += minorTickStep
    }
    var tickY = floor(top / minorTickStep) * minorTickStep
    while (tickY <= bottom + minorTickStep) {
        val screenY = viewportTransform.documentToScreen(Offset(0f, tickY)).y
        if (screenY in contentTop - 1f..size.height + 1f) {
            val major = isMajorTick(tickY)
            val half = if (major) 9f else 5f
            drawLine(axisColor, Offset((axisX - half).coerceAtLeast(0f), screenY), Offset((axisX + half).coerceAtMost(size.width), screenY), if (major) 1.6f else 1.2f)
        }
        tickY += minorTickStep
    }
    if (topInsetPx > 0f) {
        drawRect(Color(0x0A000000), Offset.Zero, Size(size.width, topInsetPx))
    }
}
