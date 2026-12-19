// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.data.BrushKind
import com.lavacrafter.notes.ui.design.LocalLavaMotion
import com.lavacrafter.notes.ui.toolbar.toolbarBandColor
import kotlin.math.abs

/** Sizes of one pen standing in the pen shelf of the brush panel. */
internal object PenShelfMetrics {
    /** One pen per toolbar-sized slot, so a pen is as easy to hit as a toolbar button. */
    val slotWidth = 48.dp
    val penWidth = 20.dp
    val highlighterWidth = 24.dp

    /** How much of the pen shows above the shelf line. */
    val visibleHeight = 72.dp

    /** Room above the pens for the raised selected pen and its ink sample. */
    val headroom = 28.dp
    val raise = 12.dp
    val height: Dp get() = headroom + visibleHeight
}

/**
 * Width of the ink sample above the selected pen for a thickness slider [position] in 0..1: it grows
 * with the slider, and a highlighter's is broader.
 */
internal fun penShelfSampleWidth(kind: BrushKind, position: Float): Dp {
    val t = position.coerceIn(0f, 1f)
    return if (kind == BrushKind.HIGHLIGHTER) 3.dp + 5.dp * t else 1.dp + 4.dp * t
}

/**
 * Colours of the parts of a pen that do not show ink. Only ink is coloured; the rest is neutral
 * material, lighter on a dark panel so the pens keep their outline there.
 */
@Immutable
internal data class PenMaterials(
    val body: Color,
    val resin: Color,
    val metal: Color,
    val wood: Color,
    val plastic: Color,
)

internal fun penMaterials(darkPanel: Boolean): PenMaterials = if (darkPanel) {
    PenMaterials(
        body = Color(0xFF7A808A),
        resin = Color(0xFF3A3D42),
        metal = Color(0xFFD5D9DF),
        wood = Color(0xFFE3BF8F),
        plastic = Color(0xFFBEC2C8),
    )
} else {
    PenMaterials(
        body = Color(0xFF59606A),
        resin = Color(0xFF2B2D31),
        metal = Color(0xFFC4C9D0),
        wood = Color(0xFFDDB27C),
        plastic = Color(0xFFCDD1D6),
    )
}

/**
 * One pen of the pen shelf, standing nib up and cut off at the bottom edge, where the shelf line
 * runs. A pen that is not selected shows its ink on a band; the selected pen is raised, its body
 * takes the ink colour, and a short stroke above the nib shows the ink and its thickness.
 *
 * [ink] is the preset's effective colour: the pen itself is drawn opaque, the sample stroke keeps
 * the alpha (highlighters).
 */
@Composable
internal fun PenShelfPen(
    kind: BrushKind,
    ink: Color,
    selected: Boolean,
    sampleStrokeWidth: Dp,
    modifier: Modifier = Modifier,
) {
    val panel = toolbarBandColor(MaterialTheme.colorScheme)
    val darkPanel = panel.luminance() < 0.5f
    val materials = penMaterials(darkPanel)
    val outline = MaterialTheme.colorScheme.outlineVariant.takeIf { abs(ink.copy(alpha = 1f).luminance() - panel.luminance()) < 0.12f }
    val lift by animateDpAsState(
        targetValue = if (selected) PenShelfMetrics.raise else 0.dp,
        animationSpec = LocalLavaMotion.current.defaultCalmSpatial(),
        label = "pen-shelf-lift",
    )
    Canvas(modifier.size(PenShelfMetrics.slotWidth, PenShelfMetrics.height)) {
        val tipY = PenShelfMetrics.headroom.toPx() - lift.toPx()
        val centerX = size.width / 2f
        clipRect(left = -size.width, top = -size.height, right = size.width * 2f, bottom = size.height) {
            drawPen(kind, ink.copy(alpha = 1f), selected, materials, centerX, tipY, size.height, outline)
        }
        if (selected) drawInkSample(ink, sampleStrokeWidth.toPx(), centerX, tipY, darkPanel)
    }
}

internal fun DrawScope.drawPen(
    kind: BrushKind,
    ink: Color,
    selected: Boolean,
    materials: PenMaterials,
    centerX: Float,
    tipY: Float,
    bottom: Float,
    outline: Color? = null,
) {
    val pen = PenGeometry(centerX, tipY, bottom, outline)
    when (kind) {
        BrushKind.FOUNTAIN_PEN -> drawFountainPen(pen, ink, selected, materials)
        BrushKind.BALLPOINT_PEN -> drawBallpointPen(pen, ink, selected, materials)
        BrushKind.PENCIL -> drawPencil(pen, ink, selected, materials)
        BrushKind.HIGHLIGHTER -> drawHighlighter(pen, ink, selected, materials)
    }
}

/** [outline] is set when the inked body would vanish into the panel (white ink on a white panel). */
private class PenGeometry(val cx: Float, val tipY: Float, val bottom: Float, val outline: Color?)

private fun DrawScope.drawFountainPen(pen: PenGeometry, ink: Color, selected: Boolean, m: PenMaterials) {
    val u = PenShelfMetrics.penWidth.toPx()
    val cx = pen.cx
    val tip = pen.tipY
    val nibBottom = tip + 1.3f * u
    val gripTop = tip + 1.1f * u
    val barrelTop = tip + 2f * u

    drawBarrel(pen, u, barrelTop, if (selected) ink else m.body, if (selected) null else ink, neck = 0.8f * u)
    drawPart(flare(cx, gripTop, 0.6f * u, barrelTop + 0.5.dp.toPx(), 0.8f * u), m.resin, cx, 0.8f * u)
    val nib = flare(cx, tip, 0f, nibBottom, 0.64f * u, bulge = 0.55f)
    drawPart(nib, m.metal, cx, 0.64f * u, metal = true)
    // The slit and breather hole carry the ink, as a wet nib does.
    drawLine(ink, Offset(cx, tip + 0.12f * u), Offset(cx, tip + 0.82f * u), 1.dp.toPx(), StrokeCap.Round)
    drawCircle(ink, 1.4.dp.toPx(), Offset(cx, tip + 0.88f * u))
}

private fun DrawScope.drawBallpointPen(pen: PenGeometry, ink: Color, selected: Boolean, m: PenMaterials) {
    val u = PenShelfMetrics.penWidth.toPx()
    val cx = pen.cx
    val tip = pen.tipY
    val bodyColor = if (selected) ink else m.body
    val ball = 1.2.dp.toPx()
    val pointBottom = tip + 0.75f * u
    val barrelTop = tip + 2f * u

    drawBarrel(pen, u, barrelTop, bodyColor, if (selected) null else ink)
    drawPart(flare(cx, pointBottom - 1.dp.toPx(), 0.36f * u, barrelTop + 0.5.dp.toPx(), u, bulge = 0.7f), bodyColor, cx, u, pen.outline.takeIf { selected })
    drawPart(flare(cx, tip + ball, 0.14f * u, pointBottom, 0.38f * u, bulge = 0.2f), m.metal, cx, 0.38f * u, metal = true)
    drawCircle(ink, ball, Offset(cx, tip + ball))
}

private fun DrawScope.drawPencil(pen: PenGeometry, ink: Color, selected: Boolean, m: PenMaterials) {
    val u = PenShelfMetrics.penWidth.toPx()
    val cx = pen.cx
    val tip = pen.tipY
    val bodyColor = if (selected) ink else m.body
    val leadBottom = tip + 0.45f * u
    val woodBottom = tip + 1.7f * u

    drawBarrel(pen, u, woodBottom, bodyColor, if (selected) null else ink, faceted = true)
    val wood = taper(cx, leadBottom - 0.5.dp.toPx(), 0.26f * u, woodBottom + 0.5.dp.toPx(), u)
    drawPath(wood, facetBrush(m.wood, cx - u / 2f, cx + u / 2f))
    drawPath(taper(cx, tip, 0f, leadBottom, 0.26f * u, pointed = true), facetBrush(ink, cx - 0.13f * u, cx + 0.13f * u))
}

private fun DrawScope.drawHighlighter(pen: PenGeometry, ink: Color, selected: Boolean, m: PenMaterials) {
    val u = PenShelfMetrics.highlighterWidth.toPx()
    val cx = pen.cx
    val tip = pen.tipY
    val holderTop = tip + 0.55f * u
    val barrelTop = tip + 1.25f * u

    drawBarrel(pen, u, barrelTop, if (selected) ink else m.plastic, if (selected) null else ink)
    // Chisel tip, cut at an angle, pushed into the holder.
    val half = 0.22f * u
    val chisel = Path().apply {
        moveTo(cx - half, tip + 0.28f * u)
        lineTo(cx + half, tip)
        lineTo(cx + half, holderTop + 2.dp.toPx())
        lineTo(cx - half, holderTop + 2.dp.toPx())
        close()
    }
    drawPart(chisel, ink, cx, 2f * half, pen.outline)
    drawPart(flare(cx, holderTop, 0.56f * u, barrelTop + 0.5.dp.toPx(), u, bulge = 0.6f), m.plastic, cx, u)
}

/** The long body down to the shelf, with a band of ink when the pen is not selected. */
private fun DrawScope.drawBarrel(
    pen: PenGeometry,
    width: Float,
    top: Float,
    color: Color,
    band: Color?,
    faceted: Boolean = false,
    neck: Float? = null,
) {
    val left = pen.cx - width / 2f
    val right = pen.cx + width / 2f
    val shoulder = if (neck != null) 0.3f * width else 0f
    val body = Path().apply {
        if (neck == null) {
            addRect(Rect(left, top, right, pen.bottom + 1f))
        } else {
            // A rounded shoulder from the narrower grip out to the full barrel.
            moveTo(pen.cx - neck / 2f, top)
            lineTo(pen.cx + neck / 2f, top)
            cubicTo(right, top, right, top + 0.4f * shoulder, right, top + shoulder)
            lineTo(right, pen.bottom + 1f)
            lineTo(left, pen.bottom + 1f)
            lineTo(left, top + shoulder)
            cubicTo(left, top + 0.4f * shoulder, left, top, pen.cx - neck / 2f, top)
            close()
        }
    }
    val brush = { base: Color -> if (faceted) facetBrush(base, left, right) else cylinderBrush(base, left, right) }
    drawPath(body, brush(color))
    if (band != null) {
        val bandTop = top + shoulder + 3.dp.toPx()
        drawPath(Path().apply { addRect(Rect(left, bandTop, right, bandTop + 6.dp.toPx())) }, brush(band))
    } else if (pen.outline != null) {
        drawPath(body, pen.outline, style = Stroke(1.dp.toPx()))
    }
}

/** A part with a soft horizontal gradient that reads as a cylinder; no outline, as in a system icon. */
private fun DrawScope.drawPart(path: Path, base: Color, cx: Float, width: Float, outline: Color? = null, metal: Boolean = false) {
    drawPath(path, cylinderBrush(base, cx - width / 2f, cx + width / 2f, if (metal) 1.4f else 1f))
    if (outline != null) drawPath(path, outline, style = Stroke(1.dp.toPx(), join = StrokeJoin.Round))
}

/** Lit from the upper left: a broad, gentle light zone instead of a sharp highlight stripe. */
private fun cylinderBrush(base: Color, left: Float, right: Float, contrast: Float = 1f): Brush = Brush.horizontalGradient(
    0f to shade(base, -0.16f * contrast),
    0.32f to shade(base, 0.14f * contrast),
    0.6f to base,
    1f to shade(base, -0.24f * contrast),
    startX = left,
    endX = right,
)

/** Three flat faces of a hexagonal pencil: light on the left, mid in front, dark on the right. */
private fun facetBrush(base: Color, left: Float, right: Float): Brush = Brush.horizontalGradient(
    0f to shade(base, 0.16f),
    0.3f to shade(base, 0.24f),
    0.31f to shade(base, 0.02f),
    0.69f to shade(base, -0.04f),
    0.7f to shade(base, -0.24f),
    1f to shade(base, -0.32f),
    startX = left,
    endX = right,
)

private fun shade(color: Color, amount: Float): Color =
    if (amount >= 0f) lerp(color, Color.White, amount) else lerp(color, Color.Black, -amount)

private fun taper(cx: Float, top: Float, topWidth: Float, bottom: Float, bottomWidth: Float, pointed: Boolean = false) =
    Path().apply {
        if (pointed) {
            moveTo(cx, top)
        } else {
            moveTo(cx - topWidth / 2f, top)
            lineTo(cx + topWidth / 2f, top)
        }
        lineTo(cx + bottomWidth / 2f, bottom)
        lineTo(cx - bottomWidth / 2f, bottom)
        close()
    }

/**
 * A part that widens from [topWidth] to [bottomWidth] along smooth, outward-curving sides. [bulge]
 * near 0 gives a straight cone, near 1 a rounded bullet.
 */
private fun flare(cx: Float, top: Float, topWidth: Float, bottom: Float, bottomWidth: Float, bulge: Float = 0.35f) =
    Path().apply {
        val h = bottom - top
        val t = topWidth / 2f
        val b = bottomWidth / 2f
        moveTo(cx - t, top)
        lineTo(cx + t, top)
        cubicTo(cx + t + (b - t) * bulge, top + h * 0.25f, cx + b, bottom - h * (0.6f - 0.4f * (1f - bulge)), cx + b, bottom)
        lineTo(cx - b, bottom)
        cubicTo(cx - b, bottom - h * (0.6f - 0.4f * (1f - bulge)), cx - t - (b - t) * bulge, top + h * 0.25f, cx - t, top)
        close()
    }

/**
 * A short handwritten stroke above the nib, in the ink and thickness the pen writes with. Pages are
 * white in both themes, so a translucent ink is shown as it looks on the page; a dark ink on a dark
 * panel gets a faint light halo so it stays visible.
 */
private fun DrawScope.drawInkSample(ink: Color, width: Float, cx: Float, tipY: Float, darkPanel: Boolean) {
    val d = 1.dp.toPx()
    val stroke = Path().apply {
        moveTo(cx + 3f * d, tipY - 4f * d)
        cubicTo(cx + 7f * d, tipY - 13f * d, cx + 14f * d, tipY - 14f * d, cx + 14f * d, tipY - 9f * d)
        cubicTo(cx + 14f * d, tipY - 5f * d, cx + 18f * d, tipY - 5f * d, cx + 22f * d, tipY - 12f * d)
    }
    val onPage = ink.compositeOver(Color.White)
    if (darkPanel && onPage.luminance() < 0.08f) {
        drawPath(stroke, Color.White.copy(alpha = 0.28f), style = Stroke(width + 2f * d, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
    drawPath(stroke, onPage, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
}
