// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.math.input.draw
import kotlin.math.max

@Composable
fun LatexFormulaPreview(rawInput: String) {
    val density = LocalDensity.current
    val textColor = MaterialTheme.colorScheme.onSurface.toArgb()
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val typeface = remember { Typeface.create(Typeface.SERIF, Typeface.NORMAL) }
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    val otherwise = androidx.compose.ui.res.stringResource(com.lavacrafter.notes.R.string.math_cases_otherwise)
    // P7-D1: text the formula model can show is drawn by its layout; anything else by the old preview.
    val metrics = remember { com.lavacrafter.notes.math.input.PaintMathMetrics() }
    val model = remember(rawInput) { com.lavacrafter.notes.math.input.MathFormulaParser.parse(rawInput.ifBlank { "0" }) }
    val layout = remember(rawInput, model, textColor, mutedColor, density.density, otherwise) {
        val size = 22f * density.density
        if (model != null) {
            val formula = com.lavacrafter.notes.math.input.MathFormulaLayout.of(model, size, metrics, otherwise)
            PreviewFormulaLayout(formula.width, formula.ascent, formula.descent) { canvas, x, baseline, _ ->
                formula.draw(canvas, x, baseline, metrics, textColor, mutedColor)
            }
        } else buildPreviewFormulaLayout(LatexPreviewParser(stripPreviewDelimiters(rawInput.ifBlank { "0" })).parse(), size, textColor, typeface)
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(androidx.compose.ui.res.stringResource(com.lavacrafter.notes.R.string.math_latex_preview), style = MaterialTheme.typography.labelLarge)
        // The box fits the formula: as tall as it is (nested fractions used to grow out of a 150dp box), and
        // a formula wider than the room it has is scaled down to fit. The 12dp padding on each side is in dp.
        androidx.compose.foundation.layout.BoxWithConstraints {
            val room = maxWidth.coerceAtLeast(150.dp)
            val inner = room - 32.dp
            val scale = if (layout.width <= 0f) 1f else minOf(1f, with(density) { inner.toPx() } / layout.width)
            val width = (with(density) { (layout.width * scale).toDp() } + 32.dp).coerceIn(150.dp, room)
            val height = (with(density) { (layout.height * scale).toDp() } + 30.dp).coerceAtLeast(56.dp)
            Canvas(Modifier.width(width).height(height)
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .34f), RoundedCornerShape(8.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)).padding(12.dp)) {
                val x = ((size.width - layout.width * scale) * .5f).coerceAtLeast(0f)
                val top = ((size.height - layout.height * scale) * .5f).coerceAtLeast(0f)
                drawIntoCanvas {
                    val canvas = it.nativeCanvas
                    canvas.save()
                    canvas.clipRect(0f, 0f, size.width, size.height)
                    canvas.translate(x, top)
                    canvas.scale(scale, scale)
                    layout.draw(canvas, 0f, layout.ascent, paint)
                    canvas.restore()
                }
            }
        }
    }
}

internal fun stripPreviewDelimiters(input: String): String {
    var result = input.trim()
    if (result.startsWith("$") && result.endsWith("$") && result.length > 1) result = result.substring(1, result.lastIndex)
    if (result.startsWith("\\(") && result.endsWith("\\)")) result = result.substring(2, result.length - 2)
    if (result.startsWith("\\[") && result.endsWith("\\]")) result = result.substring(2, result.length - 2)
    return result.trim()
}

internal sealed class PreviewLatexPart {
    data class Row(val parts: List<PreviewLatexPart>) : PreviewLatexPart()
    data class TextValue(val value: String) : PreviewLatexPart()
    data class Fraction(val numerator: PreviewLatexPart, val denominator: PreviewLatexPart) : PreviewLatexPart()
    data class SquareRoot(val body: PreviewLatexPart) : PreviewLatexPart()
    data class Script(val base: PreviewLatexPart, val superscript: PreviewLatexPart?, val subscript: PreviewLatexPart?) : PreviewLatexPart()
    /** P7-A piecewise: value and condition per row. */
    data class Cases(val rows: List<Pair<PreviewLatexPart, PreviewLatexPart>>) : PreviewLatexPart()
}

internal class LatexPreviewParser(private val input: String) {
    private var index = 0
    fun parse(): PreviewLatexPart = row(false)
    private fun row(stop: Boolean): PreviewLatexPart {
        val parts = mutableListOf<PreviewLatexPart>()
        while (index < input.length) { if (stop && input[index] == '}') { index++; break }; parts += atomWithScripts() }
        return PreviewLatexPart.Row(parts.ifEmpty { listOf(PreviewLatexPart.TextValue("0")) })
    }
    private fun atomWithScripts(): PreviewLatexPart {
        var base = atom(); var sup: PreviewLatexPart? = null; var sub: PreviewLatexPart? = null
        while (index < input.length && input[index] in "^_") { if (input[index++] == '^') sup = script() else sub = script() }
        return if (sup != null || sub != null) PreviewLatexPart.Script(base, sup, sub) else base
    }
    private fun atom(): PreviewLatexPart = when {
        index >= input.length -> PreviewLatexPart.TextValue("")
        input[index] == '{' -> { index++; row(true) }
        input[index] == '}' -> { index++; PreviewLatexPart.TextValue("") }
        input[index] == '\\' -> command()
        else -> text(input[index])
    }
    private fun script(): PreviewLatexPart {
        while (index < input.length && input[index].isWhitespace()) index++
        if (index >= input.length) return PreviewLatexPart.TextValue("")
        if (input[index] == '{') { index++; return row(true) }
        if (input[index] == '\\') return command()
        if (input[index] == '(') {
            val start = index
            var depth = 0
            do {
                if (input[index] == '(') depth++
                if (input[index] == ')') depth--
                index++
            } while (index < input.length && depth > 0)
            return LatexPreviewParser(input.substring(start, index)).parse()
        }
        val token = Regex("[+-]?(?:(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?|[A-Za-z][A-Za-z0-9]*)")
            .find(input, index)?.takeIf { it.range.first == index }
        if (token != null) {
            index = token.range.last + 1
            if (index < input.length && input[index] == '(' && token.value.trimStart('+', '-') in setOf(
                "sin", "cos", "tan", "asin", "acos", "atan", "sinh", "cosh", "tanh", "sec", "csc", "cot",
                "abs", "sqrt", "log", "ln", "exp", "floor", "ceil", "round", "min", "max")) {
                return PreviewLatexPart.Row(listOf(PreviewLatexPart.TextValue(token.value), script()))
            }
            return PreviewLatexPart.TextValue(previewPlainText(token.value))
        }
        return PreviewLatexPart.TextValue(input[index++].toString())
    }
    private fun command(): PreviewLatexPart {
        index++; val start = index; while (index < input.length && input[index].isLetter()) index++
        return when (val command = input.substring(start, index)) {
            "frac" -> PreviewLatexPart.Fraction(requiredGroup(), requiredGroup())
            "sqrt" -> PreviewLatexPart.SquareRoot(requiredGroup())
            "left", "right" -> PreviewLatexPart.TextValue("")
            "begin" -> environment()
            "text", "mathrm", "textrm" -> PreviewLatexPart.TextValue(rawGroup().let { " $it " })
            else -> PreviewLatexPart.TextValue(previewCommandText(command))
        }
    }
    /** The text of a `{…}` group as typed (balanced), or "" without one. */
    private fun rawGroup(): String {
        while (index < input.length && input[index].isWhitespace()) index++
        if (index >= input.length || input[index] != '{') return ""
        val start = ++index; var depth = 1
        while (index < input.length && depth > 0) { if (input[index] == '{') depth++ else if (input[index] == '}') depth--; index++ }
        return input.substring(start, (index - 1).coerceAtLeast(start))
    }
    /** `\begin{cases} … \end{cases}`: rows split at `\\`, cells at `&`; other environments as text. */
    private fun environment(): PreviewLatexPart {
        val name = rawGroup()
        val end = "\\end{$name}"
        val close = input.indexOf(end, index).takeIf { it >= 0 } ?: input.length
        val body = input.substring(index, close)
        index = (close + end.length).coerceAtMost(input.length)
        if (name != "cases") return PreviewLatexPart.TextValue(body)
        val rows = body.split("\\\\").map { it.trim() }.filter { it.isNotEmpty() }.map { row ->
            val cells = row.split('&', limit = 2)
            LatexPreviewParser(cells[0].trim()).parse() to LatexPreviewParser(cells.getOrElse(1) { "" }.trim()).parse()
        }
        return PreviewLatexPart.Cases(rows.ifEmpty { listOf(PreviewLatexPart.TextValue("") to PreviewLatexPart.TextValue("")) })
    }
    private fun requiredGroup(): PreviewLatexPart { while (index < input.length && input[index].isWhitespace()) index++; return if (index < input.length && input[index] == '{') { index++; row(true) } else atom() }
    private fun text(first: Char): PreviewLatexPart {
        val text = StringBuilder().append(first); index++
        while (index < input.length && input[index] !in setOf('\\', '{', '}', '^', '_')) text.append(input[index++])
        return PreviewLatexPart.TextValue(previewPlainText(text.toString()))
    }
}

private data class PreviewFormulaLayout(val width: Float, val ascent: Float, val descent: Float, val draw: (android.graphics.Canvas, Float, Float, Paint) -> Unit) { val height get() = ascent + descent }
private fun buildPreviewFormulaLayout(part: PreviewLatexPart, size: Float, color: Int, typeface: Typeface): PreviewFormulaLayout = when (part) {
    is PreviewLatexPart.Row -> previewRow(part.parts, size, color, typeface)
    is PreviewLatexPart.TextValue -> previewText(part.value, size, color, typeface)
    is PreviewLatexPart.Fraction -> previewFraction(part, size, color, typeface)
    is PreviewLatexPart.SquareRoot -> previewRoot(part, size, color, typeface)
    is PreviewLatexPart.Script -> previewScript(part, size, color, typeface)
    is PreviewLatexPart.Cases -> previewCases(part, size, color, typeface)
}
private fun previewCases(part: PreviewLatexPart.Cases, size: Float, color: Int, face: Typeface): PreviewFormulaLayout {
    val rows = part.rows.map { (value, condition) -> buildPreviewFormulaLayout(value, size * .86f, color, face) to buildPreviewFormulaLayout(condition, size * .86f, color, face) }
    val gap = size * .5f; val rowGap = size * .18f
    val valueWidth = rows.maxOf { it.first.width }; val conditionWidth = rows.maxOf { it.second.width }
    val heights = rows.map { max(it.first.height, it.second.height) }
    val total = heights.sum() + rowGap * (rows.size - 1)
    val brace = previewText("{", total * .9f, color, face)
    val width = brace.width + gap * .4f + valueWidth + gap + conditionWidth
    // Centred on the math axis, about a third of the font size above the baseline.
    val axis = size * .3f
    return PreviewFormulaLayout(width, total / 2 + axis, total / 2 - axis) { canvas, x, baseline, paint ->
        val top = baseline - axis - total / 2
        brace.draw(canvas, x, top + brace.ascent + (total - brace.height) / 2, paint)
        var y = top
        rows.forEachIndexed { i, (value, condition) ->
            val ascent = max(value.ascent, condition.ascent)
            value.draw(canvas, x + brace.width + gap * .4f, y + ascent, paint)
            condition.draw(canvas, x + brace.width + gap * .4f + valueWidth + gap, y + ascent, paint)
            y += heights[i] + rowGap
        }
    }
}
private fun previewRow(parts: List<PreviewLatexPart>, size: Float, color: Int, face: Typeface): PreviewFormulaLayout {
    val children = parts.map { buildPreviewFormulaLayout(it, size, color, face) }
    return PreviewFormulaLayout(children.sumOf { it.width.toDouble() }.toFloat(), children.maxOfOrNull { it.ascent } ?: size, children.maxOfOrNull { it.descent } ?: size * .24f) { canvas, x, baseline, paint -> var cursor = x; children.forEach { it.draw(canvas, cursor, baseline, paint); cursor += it.width } }
}
private fun previewText(text: String, size: Float, color: Int, face: Typeface): PreviewFormulaLayout {
    val display = text.ifEmpty { " " }; val metricsPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; this.color = color; typeface = face }; val metrics = metricsPaint.fontMetrics
    return PreviewFormulaLayout(metricsPaint.measureText(display), -metrics.ascent, metrics.descent) { canvas, x, baseline, paint -> configurePreviewPaint(paint, size, color, face, Paint.Style.FILL); canvas.drawText(display, x, baseline, paint) }
}
private fun previewFraction(part: PreviewLatexPart.Fraction, size: Float, color: Int, face: Typeface): PreviewFormulaLayout {
    val numerator = buildPreviewFormulaLayout(part.numerator, size * .86f, color, face); val denominator = buildPreviewFormulaLayout(part.denominator, size * .86f, color, face); val padding = size * .18f; val gap = size * .12f; val width = max(numerator.width, denominator.width) + padding * 2
    return PreviewFormulaLayout(width, numerator.height + gap * 2, denominator.height + gap * 2) { canvas, x, baseline, paint -> numerator.draw(canvas, x + (width - numerator.width) * .5f, baseline - gap - numerator.descent, paint); denominator.draw(canvas, x + (width - denominator.width) * .5f, baseline + gap + denominator.ascent, paint); configurePreviewPaint(paint, size, color, face, Paint.Style.STROKE); paint.strokeWidth = (size * .055f).coerceAtLeast(1f); canvas.drawLine(x + padding * .5f, baseline, x + width - padding * .5f, baseline, paint) }
}
private fun previewRoot(part: PreviewLatexPart.SquareRoot, size: Float, color: Int, face: Typeface): PreviewFormulaLayout {
    val root = previewText("√", size * 1.12f, color, face); val body = buildPreviewFormulaLayout(part.body, size, color, face); val gap = size * .08f; val width = root.width + body.width + gap
    return PreviewFormulaLayout(width, max(root.ascent, body.ascent + gap * 1.8f), max(root.descent, body.descent)) { canvas, x, baseline, paint -> root.draw(canvas, x, baseline, paint); val bodyX = x + root.width + gap; body.draw(canvas, bodyX, baseline, paint); configurePreviewPaint(paint, size, color, face, Paint.Style.STROKE); paint.strokeWidth = (size * .05f).coerceAtLeast(1f); val barY = baseline - body.ascent - gap; canvas.drawLine(bodyX, barY, bodyX + body.width, barY, paint) }
}
private fun previewScript(part: PreviewLatexPart.Script, size: Float, color: Int, face: Typeface): PreviewFormulaLayout {
    val base = buildPreviewFormulaLayout(part.base, size, color, face); val scriptSize = size * .66f; val sup = part.superscript?.let { buildPreviewFormulaLayout(it, scriptSize, color, face) }; val sub = part.subscript?.let { buildPreviewFormulaLayout(it, scriptSize, color, face) }; val width = max(sup?.width ?: 0f, sub?.width ?: 0f)
    return PreviewFormulaLayout(base.width + width, max(base.ascent, base.ascent * .72f + (sup?.height ?: 0f)), max(base.descent, base.descent + (sub?.height ?: 0f) * .72f)) { canvas, x, baseline, paint -> base.draw(canvas, x, baseline, paint); sup?.draw(canvas, x + base.width, baseline - base.ascent * .52f, paint); sub?.draw(canvas, x + base.width, baseline + base.descent + sub.ascent * .55f, paint) }
}
private fun configurePreviewPaint(paint: Paint, size: Float, color: Int, face: Typeface, style: Paint.Style) { paint.isAntiAlias = true; paint.textSize = size; paint.color = color; paint.typeface = face; paint.style = style }
private fun previewCommandText(command: String): String = when (command) { "le", "leq", "leqslant" -> "≤"; "ge", "geq", "geqslant" -> "≥"; "lt" -> "<"; "gt" -> ">"; "ne", "neq" -> "≠"; "land", "wedge" -> "∧"; "pi" -> "π"; "theta" -> "θ"; "alpha" -> "α"; "beta" -> "β"; "gamma" -> "γ"; "delta" -> "δ"; "lambda" -> "λ"; "mu" -> "μ"; "sigma" -> "σ"; "omega" -> "ω"; "cdot" -> "·"; "times" -> "×"; "div" -> "÷"; else -> command }
private fun previewPlainText(text: String): String = text.replace("\\cdot", "·").replace("\\times", "×").replace("\\div", "÷")
