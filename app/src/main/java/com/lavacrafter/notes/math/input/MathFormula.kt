// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math.input

/**
 * P7-D1: the structured formula behind the native math field. A [MathRow] is one editable slot (the
 * whole input, a numerator, an exponent, …); structures hold their slots in cursor order. The model is
 * immutable: editing returns a new tree. [toDialect] writes the plugin's raw input dialect, which stays
 * the only stored form (the model is rebuilt from it with [MathFormulaParser]).
 */
data class MathRow(val nodes: List<MathNode> = emptyList()) {
    val isEmpty get() = nodes.isEmpty()
    fun toDialect(): String = MathDialectWriter().also { it.row(this) }.text()
    companion object { val Empty = MathRow() }
}

sealed interface MathNode {
    /** Child slots in cursor order (left to right, top to bottom). */
    val slots: List<MathRow>
    /** The same structure with new slots (same count). */
    fun withSlots(slots: List<MathRow>): MathNode
}

/**
 * A single symbol. [token] is its dialect text: a letter, a digit, `.`, an operator (`+`, `-`, `=`, `<`,
 * `>`, `,`, `/`, `\cdot`, `\times`, `\div`, `\le`, `\ge`), a constant (`\pi`, `\theta`), a
 * `\text{…}` cell (a piecewise `otherwise`) or a scientific literal read from existing text (`2e-3`).
 */
data class MathGlyph(val token: String) : MathNode {
    override val slots: List<MathRow> get() = emptyList()
    override fun withSlots(slots: List<MathRow>) = this
    val isLetter get() = token.length == 1 && token[0].isAsciiLetter()
    val isDigit get() = token.length == 1 && (token[0].isDigit() || token[0] == '.')
    val isConstant get() = token == PI || token == THETA
    val isScientific get() = token.length > 1 && (token[0].isDigit() || token[0] == '.')
    val isText get() = token.startsWith("\\text{")
    /** Binary/relation operators: where a fraction's numerator or a cases condition stops. */
    val isOperator get() = token in Operators
    companion object {
        const val PI = "\\pi"
        const val THETA = "\\theta"
        const val CDOT = "\\cdot"
        const val OTHERWISE = "\\text{otherwise}"
        val Operators = setOf("+", "-", "=", "<", ">", ",", "/", CDOT, "\\times", "\\div", "\\le", "\\ge")
        val Relations = setOf("=", "<", ">", "\\le", "\\ge")
    }
}

/** `name(argument)`; the name is one of [MathFunctions.Names]. */
data class MathFunctionCall(val name: String, val argument: MathRow) : MathNode {
    override val slots get() = listOf(argument)
    override fun withSlots(slots: List<MathRow>) = copy(argument = slots.single())
}

/** A bracket pair `( … )`. */
/**
 * Brackets. [implicit]: the base a power key made when there was no operand before the caret (x², xⁿ
 * pressed first). Its brackets are shown and written only when the base needs them ([bare] is false):
 * an empty base is a plain box and `y` then `²` reads `y²` whichever was typed first.
 */
data class MathParen(val body: MathRow, val implicit: Boolean = false) : MathNode {
    override val slots get() = listOf(body)
    override fun withSlots(slots: List<MathRow>) = copy(body = slots.single())
    /** An implicit base that needs no brackets: empty, one number, one letter or constant, |a| or (…). */
    val bare get() = implicit && body.nodes.let { nodes ->
        nodes.isEmpty() || nodes.all { it is MathGlyph && (it.isDigit || it.isScientific) } ||
            (nodes.size == 1 && nodes[0].let { it is MathAbs || (it is MathParen && !it.implicit) || (it is MathGlyph && (it.isLetter || it.isConstant)) })
    }
}

data class MathFraction(val numerator: MathRow, val denominator: MathRow) : MathNode {
    override val slots get() = listOf(numerator, denominator)
    override fun withSlots(slots: List<MathRow>) = MathFraction(slots[0], slots[1])
}

/** An exponent on the node before it (`^{…}`). */
data class MathPower(val exponent: MathRow) : MathNode {
    override val slots get() = listOf(exponent)
    override fun withSlots(slots: List<MathRow>) = copy(exponent = slots.single())
}

/** `\sqrt{…}`, or `\sqrt[index]{…}` when [index] is not null. */
data class MathRoot(val index: MathRow?, val radicand: MathRow) : MathNode {
    override val slots get() = listOfNotNull(index, radicand)
    override fun withSlots(slots: List<MathRow>) = if (index == null) copy(radicand = slots.single()) else MathRoot(slots[0], slots[1])
}

data class MathAbs(val body: MathRow) : MathNode {
    override val slots get() = listOf(body)
    override fun withSlots(slots: List<MathRow>) = copy(body = slots.single())
}

/** `\log_{base}(argument)`. */
data class MathLog(val base: MathRow, val argument: MathRow) : MathNode {
    override val slots get() = listOf(base, argument)
    override fun withSlots(slots: List<MathRow>) = MathLog(slots[0], slots[1])
}

/** `\sum_{lower}^{upper}{body}`; [lower] is `index=start`. */
data class MathSum(val lower: MathRow, val upper: MathRow, val body: MathRow) : MathNode {
    override val slots get() = listOf(lower, upper, body)
    override fun withSlots(slots: List<MathRow>) = MathSum(slots[0], slots[1], slots[2])
}

/** `\begin{cases} value & condition \\ … \end{cases}`; slots are value, condition of each row in turn. */
data class MathCases(val rows: List<Pair<MathRow, MathRow>>) : MathNode {
    override val slots get() = rows.flatMap { listOf(it.first, it.second) }
    override fun withSlots(slots: List<MathRow>) = MathCases(slots.chunked(2) { it[0] to it[1] })
}

object MathFunctions {
    /** Written with a backslash (standard LaTeX operator names the dialect reads). */
    val Latex = listOf("sin", "cos", "tan", "sec", "csc", "cot", "sinh", "cosh", "tanh", "ln", "log", "exp")
    /** Written plainly: the dialect does not read `\arcsin`, `\lfloor`, `\min`. */
    val Plain = listOf("asin", "acos", "atan", "floor", "ceil", "round", "min", "max")
    val Names = (Latex + Plain).toSet()
}

internal fun Char.isAsciiLetter() = this in 'a'..'z' || this in 'A'..'Z'

/** True when the dialect would read [previous] and [next] side by side as one name or number. */
internal fun needsDialectSeparator(previous: MathNode, next: MathNode): Boolean {
    val wordEnd = previous is MathGlyph && (previous.isLetter || previous.isConstant || previous.isScientific)
    val wordStart = when (next) {
        is MathGlyph -> next.isLetter || next.isDigit || next.isConstant || next.isScientific
        is MathFunctionCall, is MathRoot, is MathAbs, is MathLog -> true
        else -> false
    }
    if (wordEnd && wordStart) return true
    val digitBefore = previous is MathGlyph && previous.isDigit
    return digitBefore && next is MathGlyph && (next.isScientific || next.token == "e" || next.token == "E")
}

/**
 * Writes the dialect. The plugin reads a run of letters/digits as one name (`x\sin(x)` would be the
 * name `xsin`, `\pi x` the name `pix`, `x2` the name `x2`), so a `\cdot` separates a letter or constant
 * from a following letter, digit, constant or function; a digit before the letter `e` is separated too
 * (`2e-3` would read as a scientific literal). Command names get a space before a following letter.
 */
internal class MathDialectWriter {
    private val out = StringBuilder()
    fun text() = out.toString()

    fun row(row: MathRow) {
        var previous: MathNode? = null
        for (node in row.nodes) {
            // A base written without its brackets is separated by its own first and last nodes.
            val bare = (node as? MathParen)?.takeIf { it.bare && !it.body.isEmpty }?.body?.nodes
            if (previous != null && needsDialectSeparator(previous, bare?.first() ?: node)) append(MathGlyph.CDOT)
            node(node)
            previous = bare?.last() ?: node
        }
    }

    private fun node(node: MathNode) {
        when (node) {
            is MathGlyph -> append(node.token)
            is MathFunctionCall -> { append(if (node.name in MathFunctions.Latex) "\\${node.name}" else node.name); group('(', node.argument, ')') }
            is MathParen -> if (node.bare && !node.body.isEmpty) row(node.body) else group('(', node.body, ')')
            is MathFraction -> { append("\\frac"); group('{', node.numerator, '}'); group('{', node.denominator, '}') }
            is MathPower -> { append("^"); group('{', node.exponent, '}') }
            is MathRoot -> { append("\\sqrt"); node.index?.let { group('[', it, ']') }; group('{', node.radicand, '}') }
            is MathAbs -> { append("\\abs"); group('{', node.body, '}') }
            is MathLog -> { append("\\log_"); group('{', node.base, '}'); group('(', node.argument, ')') }
            is MathSum -> { append("\\sum_"); group('{', node.lower, '}'); append("^"); group('{', node.upper, '}'); group('{', node.body, '}') }
            is MathCases -> {
                append("\\begin{cases} ")
                node.rows.forEachIndexed { i, (value, condition) ->
                    if (i > 0) append(" \\\\ ")
                    row(value); append(" & "); row(condition)
                }
                append(" \\end{cases}")
            }
        }
    }

    private fun group(open: Char, row: MathRow, close: Char) { append(open.toString()); row(row); append(close.toString()) }

    private fun append(text: String) {
        if (text.isEmpty()) return
        if (text[0].isAsciiLetter() && CommandEnd.containsMatchIn(out)) out.append(' ')
        out.append(text)
    }

    private companion object { val CommandEnd = Regex("\\\\[A-Za-z]+$") }
}
