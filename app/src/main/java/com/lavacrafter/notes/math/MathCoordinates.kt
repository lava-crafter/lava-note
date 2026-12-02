// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import com.lavacrafter.notes.data.math.MathCalculation
import com.lavacrafter.notes.data.math.MathCalculationStatus
import com.lavacrafter.notes.data.math.MathOperator
import com.lavacrafter.notes.data.math.MathValueKind
import com.lavacrafter.notes.data.math.MathValueNode
import java.math.BigDecimal
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlinx.serialization.Serializable

/** How a step's multiples are written: k·n/d, k·(n/d)π, or decimals. */
@Serializable
enum class MathStepKind { RATIONAL, PI, DECIMAL }

/**
 * P7-B2: a grid step as typed (raw text, kept for editing) and as the math plugin read it. Only the
 * plugin interprets the text; [kind]/[numerator]/[denominator] let labels be written exactly
 * (`π/2, π, 3π/2`, `1/3, 2/3`) without the host evaluating anything.
 */
@Serializable
data class MathStep(
    val raw: String,
    val value: Double,
    val kind: MathStepKind = MathStepKind.DECIMAL,
    val numerator: Long = 0,
    val denominator: Long = 1,
) {
    init {
        require(value.isFinite() && value > 0) { "A step is a positive number" }
        require(kind == MathStepKind.DECIMAL || (numerator > 0 && denominator > 0))
    }

    /** The k-th multiple, written as the step is. */
    fun label(k: Long): String = when (kind) {
        MathStepKind.RATIONAL -> fraction(k * numerator, denominator)
        MathStepKind.PI -> piMultiple(k * numerator, denominator)
        MathStepKind.DECIMAL -> decimal(k * value, decimalsOf(value))
    }

    companion object {
        private const val MAX_TERM = 1_000_000L

        /** The plugin's reading of [raw] as a step, or null when it is not a usable positive number. */
        fun from(raw: String, calculation: MathCalculation): MathStep? {
            val approx = calculation.approximation?.toDoubleOrNull() ?: return null
            if (calculation.status !in setOf(MathCalculationStatus.EXACT, MathCalculationStatus.APPROXIMATE)) return null
            if (!approx.isFinite() || approx < 1e-9 || approx > 1e9) return null
            val value = calculation.value.takeIf { calculation.status == MathCalculationStatus.EXACT }
            fun rational(node: MathValueNode): Pair<Long, Long>? = when (node.kind) {
                MathValueKind.INTEGER -> node.text.toLongOrNull()?.let { it to 1L }
                MathValueKind.RATIONAL -> node.text.toLongOrNull()?.let { n -> node.denominator.toLongOrNull()?.let { n to it } }
                else -> null
            }?.takeIf { (n, d) -> abs(n) <= MAX_TERM && d in 1..MAX_TERM }
            fun isPi(node: MathValueNode) = node.kind == MathValueKind.SYMBOL && node.text == "Pi"
            val exact: Pair<MathStepKind, Pair<Long, Long>>? = when {
                value == null -> null
                rational(value) != null -> MathStepKind.RATIONAL to rational(value)!!
                isPi(value) -> MathStepKind.PI to (1L to 1L)
                value.kind == MathValueKind.APPLY && value.operator == MathOperator.TIMES && value.arguments.size == 2 &&
                    value.arguments.count(::isPi) == 1 ->
                    value.arguments.first { !isPi(it) }.let(::rational)?.let { MathStepKind.PI to it }
                else -> null
            }
            return if (exact != null && exact.second.first > 0) MathStep(raw, approx, exact.first, exact.second.first, exact.second.second)
            else MathStep(raw, approx)
        }

        /** 1, 2 or 5 × 10ⁿ: the smallest at least [minPx] apart at [pxPerUnit]. */
        fun automatic(pxPerUnit: Double, minPx: Double = 72.0): MathStep {
            val target = minPx / pxPerUnit.coerceAtLeast(1e-9)
            val exponent = floor(log10(target)).toInt()
            val base = 10.0.pow(exponent)
            val mantissa = listOf(1.0, 2.0, 5.0, 10.0).first { it * base >= target * (1 - 1e-9) }
            val value = mantissa * base
            return if (exponent >= 0 && value <= 1e9) MathStep("", value, MathStepKind.RATIONAL, value.toLong(), 1)
            else MathStep("", value)
        }

        private fun gcd(a: Long, b: Long): Long = if (b == 0L) abs(a) else gcd(b, a % b)
        internal fun fraction(n: Long, d: Long): String {
            val g = gcd(n, d).coerceAtLeast(1); val a = n / g; val b = d / g
            return if (b == 1L) "$a" else "$a/$b"
        }
        internal fun piMultiple(n: Long, d: Long): String {
            if (n == 0L) return "0"
            val g = gcd(n, d).coerceAtLeast(1); val a = n / g; val b = d / g
            val coefficient = when (a) { 1L -> ""; -1L -> "-"; else -> "$a" }
            return if (b == 1L) "${coefficient}π" else "${coefficient}π/$b"
        }
        internal fun decimalsOf(value: Double): Int = BigDecimal.valueOf(value).stripTrailingZeros().scale().coerceIn(0, 10)
        internal fun decimal(value: Double, decimals: Int): String {
            if (abs(value) < 1e-12) return "0"
            return BigDecimal.valueOf(value).setScale(decimals, java.math.RoundingMode.HALF_EVEN).stripTrailingZeros().toPlainString()
        }
    }
}

/**
 * P7-B2: a math page's coordinate system, saved with the page (host-owned). A null step is automatic
 * (1, 2 or 5 × 10ⁿ for the zoom). Rectangular pages use [xStep]/[yStep]; polar pages use [xStep] as
 * the radius step and [angleStep] (radians; automatic π/12) for the radial lines. Zoom stays one scale
 * for both axes: steps only place grid lines and labels.
 */
@Serializable
data class MathCoordinateSettings(
    val polar: Boolean = false,
    val xStep: MathStep? = null,
    val yStep: MathStep? = null,
    val angleStep: MathStep? = null,
) {
    companion object {
        val Default = MathCoordinateSettings()
        val AutomaticAngle = MathStep("\\pi/12", Math.PI / 12, MathStepKind.PI, 1, 12)
    }
}

/**
 * Draws a coordinate grid and axes on a canvas whose matrix maps math coordinates to device pixels,
 * and returns where number labels go (in math coordinates) for the caller to draw at a constant
 * screen size in its own pixel space.
 */
internal class MathCoordinateGrid(
    private val minorColor: Int = 0xFFDFE4EA.toInt(),
    private val majorColor: Int = 0xFFBAC5D1.toInt(),
    private val axisColor: Int = 0xFF5A6472.toInt(),
) {
    enum class Place { BELOW_X_AXIS, LEFT_OF_Y_AXIS, ORIGIN, ANGLE }
    data class Label(val x: Double, val y: Double, val text: String, val place: Place)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val values = FloatArray(9)

    /**
     * [visible] is the math rectangle to cover; [labelWidthPx] estimates a label's width (to thin
     * labels that would overlap). Line widths are device pixels.
     */
    fun draw(canvas: Canvas, settings: MathCoordinateSettings?, visible: RectF, labelWidthPx: (String) -> Float,
        minorWidthPx: Float = .8f, majorWidthPx: Float = 1.4f, axisWidthPx: Float = 2.2f): List<Label> {
        val s = settings ?: MathCoordinateSettings.Default
        @Suppress("DEPRECATION") canvas.matrix.getValues(values)
        val pxX = hypot(values[Matrix.MSCALE_X].toDouble(), values[Matrix.MSKEW_Y].toDouble()).coerceAtLeast(1e-6)
        val pxY = hypot(values[Matrix.MSKEW_X].toDouble(), values[Matrix.MSCALE_Y].toDouble()).coerceAtLeast(1e-6)
        val labels = ArrayList<Label>()
        if (s.polar) drawPolar(canvas, s, visible, pxX, pxY, minorWidthPx, majorWidthPx, labels)
        else {
            drawLines(canvas, vertical = true, s.xStep, visible, pxX, labelWidthPx, minorWidthPx, majorWidthPx, labels)
            drawLines(canvas, vertical = false, s.yStep, visible, pxY, labelWidthPx, minorWidthPx, majorWidthPx, labels)
        }
        // Axes over the grid.
        paint.color = axisColor
        paint.strokeWidth = (axisWidthPx / pxX).toFloat()
        if (0f in visible.left..visible.right) canvas.drawLine(0f, visible.top, 0f, visible.bottom, paint)
        paint.strokeWidth = (axisWidthPx / pxY).toFloat()
        if (0f in min(visible.top, visible.bottom)..max(visible.top, visible.bottom)) canvas.drawLine(visible.left, 0f, visible.right, 0f, paint)
        labels += Label(0.0, 0.0, "0", Place.ORIGIN)
        return labels
    }

    /** Multiples of the step (or of a stride of it) spaced at least [minPx]; lines between at the step or a quarter. */
    private fun drawLines(canvas: Canvas, vertical: Boolean, typed: MathStep?, visible: RectF, pxPerUnit: Double,
        labelWidthPx: (String) -> Float, minorWidthPx: Float, majorWidthPx: Float, labels: MutableList<Label>) {
        val step = typed ?: MathStep.automatic(pxPerUnit)
        val stepPx = step.value * pxPerUnit
        val stride = strideFor(stepPx, 40.0)
        val majorPx = stepPx * stride
        val lo = (if (vertical) min(visible.left, visible.right) else min(visible.top, visible.bottom)).toDouble()
        val hi = (if (vertical) max(visible.left, visible.right) else max(visible.top, visible.bottom)).toDouble()
        // Minor lines: the step itself when strided, else a quarter step when wide enough.
        val minor = when {
            stride > 1 && stepPx >= 8 -> step.value
            stride == 1L && stepPx / 4 >= 12 -> step.value / 4
            else -> null
        }
        paint.strokeWidth = minorWidthPx / pxPerUnit.toFloat()
        if (minor != null) {
            paint.color = minorColor
            var i = ceil(lo / minor).toLong(); val last = floor(hi / minor).toLong()
            if (last - i <= 2_000) while (i <= last) { line(canvas, vertical, i * minor, visible); i++ }
        }
        paint.color = majorColor
        paint.strokeWidth = majorWidthPx / pxPerUnit.toFloat()
        val major = step.value * stride
        var k = ceil(lo / major).toLong(); val lastK = floor(hi / major).toLong()
        if (lastK - k > 2_000) return
        // Labels thinned further when their text is wider than the major spacing.
        val widest = max(labelWidthPx(step.label(lastK * stride)), labelWidthPx(step.label(k * stride)))
        val labelEvery = if (vertical) strideFor(majorPx, widest + 12.0) else strideFor(majorPx, 28.0)
        while (k <= lastK) {
            line(canvas, vertical, k * major, visible)
            if (k != 0L && k % labelEvery == 0L) {
                val v = k * major
                labels += if (vertical) Label(v, 0.0, step.label(k * stride), Place.BELOW_X_AXIS)
                else Label(0.0, v, step.label(k * stride), Place.LEFT_OF_Y_AXIS)
            }
            k++
        }
    }

    private fun line(canvas: Canvas, vertical: Boolean, at: Double, visible: RectF) {
        val v = at.toFloat()
        if (vertical) canvas.drawLine(v, visible.top, v, visible.bottom, paint) else canvas.drawLine(visible.left, v, visible.right, v, paint)
    }

    private fun drawPolar(canvas: Canvas, s: MathCoordinateSettings, visible: RectF, pxX: Double, pxY: Double,
        minorWidthPx: Float, majorWidthPx: Float, labels: MutableList<Label>) {
        val px = min(pxX, pxY)
        val radius = s.xStep ?: MathStep.automatic(px)
        val stride = strideFor(radius.value * px, 40.0)
        val r = radius.value * stride
        val left = min(visible.left, visible.right).toDouble(); val right = max(visible.left, visible.right).toDouble()
        val bottom = min(visible.top, visible.bottom).toDouble(); val top = max(visible.top, visible.bottom).toDouble()
        val far = listOf(hypot(left, bottom), hypot(left, top), hypot(right, bottom), hypot(right, top)).max()
        val nearX = if (0.0 in left..right) 0.0 else min(abs(left), abs(right))
        val nearY = if (0.0 in bottom..top) 0.0 else min(abs(bottom), abs(top))
        val near = hypot(nearX, nearY)
        paint.strokeWidth = (majorWidthPx / px).toFloat()
        paint.color = majorColor
        var k = max(1L, floor(near / r).toLong()); val lastK = ceil(far / r).toLong()
        if (lastK - k <= 2_000) while (k <= lastK) {
            canvas.drawCircle(0f, 0f, (k * r).toFloat(), paint)
            val x = k * r
            if (x in left..right) labels += Label(x, 0.0, radius.label(k * stride), Place.BELOW_X_AXIS)
            k++
        }
        // Radial lines every angle step (thinned to stay 24px apart at the label radius).
        val angle = s.angleStep ?: MathCoordinateSettings.AutomaticAngle
        val turns = (2 * Math.PI / angle.value).toLong().coerceIn(1, 720)
        val labelRadius = if (0.0 in left..right && 0.0 in bottom..top) 0.86 * minOf(-left, right, -bottom, top) else 0.0
        val labelStride = strideFor(angle.value * labelRadius * px, 36.0)
        paint.color = minorColor
        paint.strokeWidth = (minorWidthPx / px).toFloat()
        for (i in 0 until turns) {
            val theta = i * angle.value
            canvas.drawLine(0f, 0f, (far * kotlin.math.cos(theta)).toFloat(), (far * kotlin.math.sin(theta)).toFloat(), paint)
            if (labelRadius > 0 && i != 0L && i % labelStride == 0L)
                labels += Label(labelRadius * kotlin.math.cos(theta), labelRadius * kotlin.math.sin(theta), angle.label(i), Place.ANGLE)
        }
    }

    /** The smallest of 1, 2, 5, 10, 20, 50, … making [spacingPx] × stride at least [minPx]. */
    private fun strideFor(spacingPx: Double, minPx: Double): Long {
        if (spacingPx <= 0) return 1
        var base = 1L
        while (true) {
            for (m in longArrayOf(1, 2, 5)) if (spacingPx * m * base >= minPx) return m * base
            if (base > 1_000_000_000L) return base
            base *= 10
        }
    }
}

/**
 * Draws [labels] on a canvas in pixel space: [toPx] maps a math point to that space. Axis labels are
 * kept inside [areaPx] (an off-screen axis puts its labels along the nearest edge, as Desmos does).
 */
internal fun drawMathCoordinateLabels(canvas: Canvas, labels: List<MathCoordinateGrid.Label>, toPx: (Double, Double) -> android.graphics.PointF,
    areaPx: RectF, paint: Paint) {
    val fm = paint.fontMetrics
    val height = fm.descent - fm.ascent
    val pad = paint.textSize * .35f
    for (label in labels) {
        val p = toPx(label.x, label.y)
        val width = paint.measureText(label.text)
        var x: Float; var y: Float
        when (label.place) {
            MathCoordinateGrid.Place.BELOW_X_AXIS -> { x = p.x - width / 2; y = p.y + pad - fm.ascent
                y = y.clampWithin(areaPx.top + pad - fm.ascent, areaPx.bottom - pad - fm.descent) }
            MathCoordinateGrid.Place.LEFT_OF_Y_AXIS -> { x = p.x - pad - width; y = p.y - (fm.ascent + fm.descent) / 2
                x = x.clampWithin(areaPx.left + pad, areaPx.right - pad - width) }
            MathCoordinateGrid.Place.ORIGIN -> { x = p.x - pad - width; y = p.y + pad - fm.ascent }
            MathCoordinateGrid.Place.ANGLE -> { x = p.x - width / 2; y = p.y - (fm.ascent + fm.descent) / 2 }
        }
        if (x + width < areaPx.left || x > areaPx.right || y - height > areaPx.bottom || y < areaPx.top) continue
        canvas.drawText(label.text, x, y, paint)
    }
}

/** [coerceIn] that keeps [min] when the range is empty (a label larger than the area it is kept in). */
internal fun Float.clampWithin(min: Float, max: Float): Float = if (max < min) min else coerceIn(min, max)

/** [text] cut with an ellipsis to fit [maxWidth] pixels in [paint] (whole when it fits). */
internal fun fitLabel(text: String, paint: android.graphics.Paint, maxWidth: Float): String {
    if (maxWidth <= 0f || paint.measureText(text) <= maxWidth) return text
    val ellipsis = "…"
    val room = maxWidth - paint.measureText(ellipsis)
    if (room <= 0f) return ellipsis
    val count = paint.breakText(text, true, room, null)
    return text.substring(0, count) + ellipsis
}
