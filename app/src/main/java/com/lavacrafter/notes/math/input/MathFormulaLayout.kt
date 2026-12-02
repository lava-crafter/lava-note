// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math.input

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Font metrics the layout needs; Android measures with a Paint, tests with fixed widths. */
interface MathTextMetrics {
    fun width(text: String, size: Float, italic: Boolean): Float
    fun ascent(size: Float): Float
    fun descent(size: Float): Float
}

enum class MathInk { NORMAL, MUTED }

/** What the layout draws, in layout coordinates (x from the left edge, y down, baseline at 0). */
sealed interface MathDrawOp {
    data class Text(val text: String, val x: Float, val baseline: Float, val size: Float, val italic: Boolean, val ink: MathInk = MathInk.NORMAL) : MathDrawOp
    data class Stroke(val points: List<Float>, val width: Float) : MathDrawOp
    /** An empty slot. */
    data class Placeholder(val left: Float, val top: Float, val right: Float, val bottom: Float) : MathDrawOp
}

/**
 * Where a row sits: its caret gaps (one per offset), vertical extent and the baseline; [left]/[right]
 * span its box (an empty slot's placeholder is wider than its single gap).
 */
data class MathRowGeometry(val path: List<MathSlotRef>, val gaps: List<Float>, val baseline: Float, val top: Float, val bottom: Float,
    val left: Float = gaps.first(), val right: Float = gaps.last())

/** A caret: a vertical bar at [x] from [top] to [bottom]. */
data class MathCaret(val x: Float, val top: Float, val bottom: Float)

/**
 * P7-D1: a laid-out formula. Variables are italic, digits, names and operators upright; binary
 * operators get space around them; fractions, roots, bars, brackets and braces grow with their contents;
 * an empty slot is a placeholder box. [rows] give the caret positions and tap targets of every slot.
 */
class MathFormulaLayout private constructor(
    val width: Float, val ascent: Float, val descent: Float,
    val ops: List<MathDrawOp>, val rows: Map<List<MathSlotRef>, MathRowGeometry>,
) {
    val height get() = ascent + descent

    fun caret(cursor: MathCursor): MathCaret? {
        val row = rows[cursor.path] ?: return null
        val x = row.gaps.getOrNull(cursor.offset) ?: return null
        return MathCaret(x, row.top, row.bottom)
    }

    /** The caret in the row at [path] nearest to [x] (up/down keep the caret's horizontal place). */
    fun nearest(path: List<MathSlotRef>, x: Float): MathCursor? {
        val row = rows[path] ?: return null
        return MathCursor(path, row.gaps.indices.minBy { abs(row.gaps[it] - x) })
    }

    /** The caret nearest to a tap at ([x], [y]) in layout coordinates. */
    fun hitTest(x: Float, y: Float): MathCursor {
        // The innermost row under the point (the smallest box), else the nearest row by distance.
        val slack = 2f
        val inside = rows.values.filter { x >= it.left - slack && x <= it.right + slack && y >= it.top - slack && y <= it.bottom + slack }
        val row = inside.minByOrNull { (it.right - it.left) * (it.bottom - it.top) }
            ?: rows.values.minBy { distance(it, x, y) }
        val offset = row.gaps.indices.minBy { abs(row.gaps[it] - x) }
        return MathCursor(row.path, offset)
    }

    private fun distance(row: MathRowGeometry, x: Float, y: Float): Float {
        val dx = max(0f, max(row.left - x, x - row.right))
        val dy = max(0f, max(row.top - y, y - row.bottom))
        return dx * dx + dy * dy
    }

    companion object {
        /**
         * Lays out [root] at font [size]. [otherwise] is the label of a piecewise default row; an empty
         * root draws no placeholder unless [placeholderWhenEmpty].
         */
        fun of(root: MathRow, size: Float, metrics: MathTextMetrics, otherwise: String = "otherwise",
            placeholderWhenEmpty: Boolean = false): MathFormulaLayout {
            val builder = Builder(metrics, otherwise)
            val box = builder.row(root, emptyList(), size, placeholder = placeholderWhenEmpty)
            val ops = mutableListOf<MathDrawOp>()
            val rows = mutableMapOf<List<MathSlotRef>, MathRowGeometry>()
            box.place(0f, 0f, ops, rows)
            return MathFormulaLayout(box.width, box.ascent, box.descent, ops, rows)
        }
    }

    private class Box(val width: Float, val ascent: Float, val descent: Float,
        val place: (x: Float, baseline: Float, ops: MutableList<MathDrawOp>, rows: MutableMap<List<MathSlotRef>, MathRowGeometry>) -> Unit)

    private class Builder(val metrics: MathTextMetrics, val otherwise: String) {
        fun axis(size: Float) = size * .3f
        fun stroke(size: Float) = max(1f, size * .055f)

        fun row(row: MathRow, path: List<MathSlotRef>, size: Float, placeholder: Boolean = true): Box {
            if (row.isEmpty) {
                val w = if (placeholder) size * .62f else size * .08f
                val a = metrics.ascent(size) * .82f; val d = metrics.descent(size) * .4f
                // P8-4: the box is as tall as the caret it holds (a line); it was the placeholder's height,
                // so a caret in an empty slot at a formula's top or bottom stuck out and was clipped.
                return Box(w, metrics.ascent(size), metrics.descent(size)) { x, baseline, ops, rows ->
                    if (placeholder) ops += MathDrawOp.Placeholder(x + size * .06f, baseline - a, x + w - size * .06f, baseline + d)
                    // An empty slot has one gap; the caret sits in the middle of its box.
                    rows[path] = MathRowGeometry(path, listOf(x + w / 2), baseline, baseline - metrics.ascent(size), baseline + metrics.descent(size), x, x + w)
                }
            }
            val boxes = ArrayList<Box>(row.nodes.size)
            row.nodes.forEachIndexed { i, node ->
                val previous = row.nodes.getOrNull(i - 1)
                boxes += node(node, previous, boxes.lastOrNull(), path, i, size)
            }
            val ascent = max(boxes.maxOf { it.ascent }, metrics.ascent(size))
            val descent = max(boxes.maxOf { it.descent }, metrics.descent(size))
            val width = boxes.sumOf { it.width.toDouble() }.toFloat()
            return Box(width, ascent, descent) { x, baseline, ops, rows ->
                val gaps = ArrayList<Float>(boxes.size + 1)
                var cursor = x
                gaps += cursor
                boxes.forEach { it.place(cursor, baseline, ops, rows); cursor += it.width; gaps += cursor }
                rows[path] = MathRowGeometry(path, gaps, baseline, baseline - ascent, baseline + descent)
            }
        }

        private fun text(text: String, size: Float, italic: Boolean, ink: MathInk = MathInk.NORMAL, before: Float = 0f, after: Float = 0f): Box {
            val w = metrics.width(text, size, italic)
            return Box(before + w + after, metrics.ascent(size), metrics.descent(size)) { x, baseline, ops, _ ->
                ops += MathDrawOp.Text(text, x + before, baseline, size, italic, ink)
            }
        }

        private fun node(node: MathNode, previous: MathNode?, previousBox: Box?, parent: List<MathSlotRef>, index: Int, size: Float): Box {
            fun slot(i: Int, s: Float = size) = row(node.slots[i], parent + MathSlotRef(index, i), s)
            val small = max(size * .7f, 6f)
            return when (node) {
                is MathGlyph -> glyph(node, previous, size)
                is MathFunctionCall -> sequence(text(node.name, size, false), bracketed(slot(0), size, "(", ")"))
                is MathParen -> if (node.bare) slot(0) else bracketed(slot(0), size, "(", ")")
                is MathAbs -> bars(slot(0), size)
                is MathFraction -> fraction(slot(0, max(size * .9f, 6f)), slot(1, max(size * .9f, 6f)), size)
                is MathPower -> power(slot(0, small), previousBox, size)
                is MathRoot -> root(node.index?.let { slot(0, max(size * .55f, 6f)) }, slot(if (node.index == null) 0 else 1), size)
                is MathLog -> sequence(text("log", size, false), lowered(slot(0, small), size), bracketed(slot(1), size, "(", ")"))
                is MathSum -> sum(slot(0, small), slot(1, small), slot(2), size)
                is MathCases -> cases(node, parent, index, size)
            }
        }

        private fun glyph(glyph: MathGlyph, previous: MathNode?, size: Float): Box {
            val token = glyph.token
            val binary = previous != null && !(previous is MathGlyph && previous.isOperator)
            val space = size * .22f
            return when {
                glyph.isLetter -> text(token, size, true)
                token == MathGlyph.THETA -> text("θ", size, true)
                token == MathGlyph.PI -> text("π", size, false)
                glyph.isDigit || glyph.isScientific -> text(token, size, false)
                token == MathGlyph.OTHERWISE -> text(otherwise, size * .9f, false, MathInk.MUTED, before = space / 2)
                glyph.isText -> text(token.removePrefix("\\text{").removeSuffix("}"), size * .9f, false, MathInk.MUTED)
                token == "," -> text(",", size, false, after = space)
                token == "/" -> text("/", size, false)
                token == "-" && !binary -> text("−", size, false)
                else -> text(OperatorText[token] ?: token, size, false, before = if (binary || token in MathGlyph.Relations) space else 0f, after = space)
            }
        }

        private fun sequence(vararg parts: Box): Box = Box(parts.sumOf { it.width.toDouble() }.toFloat(), parts.maxOf { it.ascent }, parts.maxOf { it.descent }) { x, baseline, ops, rows ->
            var cursor = x
            parts.forEach { it.place(cursor, baseline, ops, rows); cursor += it.width }
        }

        /** Brackets as text when the content is one line high, else stretched strokes. */
        private fun bracketed(body: Box, size: Float, open: String, close: String): Box {
            val plain = body.ascent <= metrics.ascent(size) * 1.05f && body.descent <= metrics.descent(size) * 1.05f
            if (plain) return sequence(text(open, size, false), body, text(close, size, false))
            val pad = size * .06f
            val ascent = body.ascent + pad; val descent = body.descent + pad
            val w = size * .32f
            return Box(w + body.width + w, ascent, descent) { x, baseline, ops, rows ->
                ops += paren(x + w * .8f, x + w * .25f, baseline - ascent, baseline + descent, stroke(size))
                body.place(x + w, baseline, ops, rows)
                val right = x + w + body.width
                ops += paren(right + w * .2f, right + w * .75f, baseline - ascent, baseline + descent, stroke(size))
            }
        }

        private fun paren(tipX: Float, bulgeX: Float, top: Float, bottom: Float, width: Float): MathDrawOp {
            val points = ArrayList<Float>(26)
            for (i in 0..12) {
                val t = i / 12f
                val y = top + (bottom - top) * t
                val bend = 4 * t * (1 - t)
                points += tipX + (bulgeX - tipX) * bend; points += y
            }
            return MathDrawOp.Stroke(points, width)
        }

        private fun bars(body: Box, size: Float): Box {
            val pad = size * .08f; val w = size * .3f
            val ascent = max(body.ascent, metrics.ascent(size) * .9f) + pad; val descent = max(body.descent, metrics.descent(size)) + pad
            return Box(w + body.width + w, ascent, descent) { x, baseline, ops, rows ->
                ops += MathDrawOp.Stroke(listOf(x + w / 2, baseline - ascent, x + w / 2, baseline + descent), stroke(size))
                body.place(x + w, baseline, ops, rows)
                val right = x + w + body.width + w / 2
                ops += MathDrawOp.Stroke(listOf(right, baseline - ascent, right, baseline + descent), stroke(size))
            }
        }

        private fun fraction(numerator: Box, denominator: Box, size: Float): Box {
            val gap = size * .14f; val pad = size * .12f
            val width = max(numerator.width, denominator.width) + pad * 2
            val axis = axis(size)
            val ascent = axis + gap + numerator.descent + numerator.ascent
            val descent = -axis + gap + denominator.ascent + denominator.descent
            return Box(width, ascent, max(descent, metrics.descent(size))) { x, baseline, ops, rows ->
                val bar = baseline - axis
                numerator.place(x + (width - numerator.width) / 2, bar - gap - numerator.descent, ops, rows)
                denominator.place(x + (width - denominator.width) / 2, bar + gap + denominator.ascent, ops, rows)
                ops += MathDrawOp.Stroke(listOf(x + pad / 2, bar, x + width - pad / 2, bar), stroke(size))
            }
        }

        /** The exponent's baseline is raised so it sits by the top of the node before it. */
        private fun power(exponent: Box, base: Box?, size: Float): Box {
            val baseAscent = base?.ascent ?: metrics.ascent(size)
            val raise = max(size * .42f, baseAscent - exponent.ascent * .55f)
            return Box(exponent.width + size * .04f, max(metrics.ascent(size), raise + exponent.ascent), max(0f, exponent.descent - raise)) { x, baseline, ops, rows ->
                exponent.place(x + size * .02f, baseline - raise, ops, rows)
            }
        }

        private fun lowered(subscript: Box, size: Float): Box {
            val drop = size * .28f
            return Box(subscript.width + size * .04f, max(0f, subscript.ascent - drop), subscript.descent + drop) { x, baseline, ops, rows ->
                subscript.place(x + size * .02f, baseline + drop, ops, rows)
            }
        }

        private fun root(index: Box?, radicand: Box, size: Float): Box {
            val gap = size * .12f
            val ascent = radicand.ascent + gap * 1.6f; val descent = radicand.descent
            val hook = size * .55f
            val indexWidth = index?.let { max(0f, it.width - hook * .45f) } ?: 0f
            val width = indexWidth + hook + radicand.width + gap
            val indexRaise = index?.let { ascent * .45f + it.descent } ?: 0f
            return Box(width, max(ascent, index?.let { indexRaise + it.ascent } ?: 0f), descent) { x, baseline, ops, rows ->
                index?.place(x, baseline - indexRaise, ops, rows)
                val left = x + indexWidth
                val top = baseline - ascent + stroke(size) / 2
                val bottom = baseline + descent
                ops += MathDrawOp.Stroke(listOf(
                    left, baseline - axis(size) * 1.2f,
                    left + hook * .25f, baseline - axis(size) * 1.5f,
                    left + hook * .55f, bottom,
                    left + hook, top,
                    left + hook + radicand.width + gap, top), stroke(size))
                radicand.place(left + hook, baseline, ops, rows)
            }
        }

        private fun sum(lower: Box, upper: Box, body: Box, size: Float): Box {
            val sigma = text("Σ", size * 1.4f, false)
            val column = max(sigma.width, max(lower.width, upper.width))
            val gap = size * .1f
            // Σ sits on a baseline a little below the row's; its top is about cap height above that.
            val drop = size * .12f
            val sigmaTop = size * 1.4f * .72f - drop
            val ascent = max(body.ascent, sigmaTop + gap + upper.descent + upper.ascent)
            val descent = max(body.descent, drop + gap + lower.ascent + lower.descent)
            val space = size * .12f
            return Box(column + space + body.width, ascent, descent) { x, baseline, ops, rows ->
                sigma.place(x + (column - sigma.width) / 2, baseline + drop, ops, rows)
                upper.place(x + (column - upper.width) / 2, baseline - sigmaTop - gap - upper.descent, ops, rows)
                lower.place(x + (column - lower.width) / 2, baseline + drop + gap + lower.ascent, ops, rows)
                body.place(x + column + space, baseline, ops, rows)
            }
        }

        private fun cases(node: MathCases, parent: List<MathSlotRef>, index: Int, size: Float): Box {
            val cellSize = max(size * .9f, 6f)
            val cells = node.rows.mapIndexed { r, (value, condition) ->
                row(value, parent + MathSlotRef(index, r * 2), cellSize) to row(condition, parent + MathSlotRef(index, r * 2 + 1), cellSize)
            }
            val rowGap = size * .22f; val columnGap = size * .7f
            val valueWidth = cells.maxOf { it.first.width }; val conditionWidth = cells.maxOf { it.second.width }
            val heights = cells.map { max(it.first.ascent, it.second.ascent) + max(it.first.descent, it.second.descent) }
            val total = heights.sum() + rowGap * (cells.size - 1)
            val brace = size * .5f
            val axis = axis(size)
            return Box(brace + valueWidth + columnGap + conditionWidth + size * .1f, total / 2 + axis, total / 2 - axis) { x, baseline, ops, rows ->
                val top = baseline - axis - total / 2
                ops += braceStroke(x + brace * .75f, x + brace * .2f, top, top + total, stroke(size))
                var y = top
                cells.forEachIndexed { r, (value, condition) ->
                    val rowBaseline = y + max(value.ascent, condition.ascent)
                    value.place(x + brace, rowBaseline, ops, rows)
                    condition.place(x + brace + valueWidth + columnGap, rowBaseline, ops, rows)
                    y += heights[r] + rowGap
                }
            }
        }

        private fun braceStroke(outerX: Float, tipX: Float, top: Float, bottom: Float, width: Float): MathDrawOp {
            val mid = (top + bottom) / 2; val inner = (outerX + tipX) / 2
            val r = min((bottom - top) * .08f, outerX - tipX)
            return MathDrawOp.Stroke(listOf(
                outerX, top, inner, top + r, inner, mid - r, tipX, mid,
                inner, mid + r, inner, bottom - r, outerX, bottom), width)
        }

        companion object {
            val OperatorText = mapOf(MathGlyph.CDOT to "·", "\\times" to "×", "\\div" to "÷", "\\le" to "≤", "\\ge" to "≥", "-" to "−")
        }
    }
}
