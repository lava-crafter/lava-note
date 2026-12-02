// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math.input

/**
 * Why a function's text cannot be drawn, read from the formula itself: the plugin only answers that it
 * cannot read it. Not exhaustive, a hint for the user (empty parts, letters the function cannot use).
 */
internal sealed interface MathFunctionProblem {
    /** The formula, or a box in it, is empty. */
    data object Missing : MathFunctionProblem
    /** An implicit equation (not y = … or x = …) with letters other than x and y. */
    data class ImplicitLetters(val letters: List<String>) : MathFunctionProblem
    /** A function with letters other than its variable. */
    data class UnknownLetters(val letters: List<String>) : MathFunctionProblem
    /** None of the above: the plugin cannot read it. */
    data object Unreadable : MathFunctionProblem

    companion object {
        private val Allowed = setOf("x", "y", "e")

        fun of(text: String): MathFunctionProblem {
            val root = MathFormulaParser.parse(text) ?: return if (text.isBlank()) Missing else Unreadable
            if (root.isEmpty || root.hasEmptySlot()) return Missing
            val nodes = root.nodes
            val equals = nodes.indexOfFirst { it is MathGlyph && it.token == "=" }
            val explicit = equals == 1 && (nodes[0] as? MathGlyph)?.token in setOf("y", "x", "r")
            // The left side of y = …, x = …, r = … (polar) is not a letter the function uses; nor is a
            // parametric pair's t, (f(t), g(t)).
            val parametric = nodes.size == 1 && (nodes[0] as? MathParen)?.body?.nodes?.any { it is MathGlyph && it.token == "," } == true
            val used = if (explicit) MathRow(nodes.drop(2)).letters() else root.letters()
            val letters = used.filterNot { it in Allowed || (parametric && it == "t") }.distinct().sorted()
            if (letters.isEmpty()) return Unreadable
            return if (equals >= 0 && !explicit) ImplicitLetters(letters) else UnknownLetters(letters)
        }
    }
}

/** A box of this formula (a fraction's part, an exponent, a root, brackets, a piecewise row…) is empty. */
internal fun MathRow.hasEmptySlot(): Boolean = nodes.any { node -> node.slots.any { it.isEmpty || it.hasEmptySlot() } }

/** Single letters used as names (variables or parameters), in order. */
internal fun MathRow.letters(): List<String> = nodes.flatMap { node ->
    if (node is MathGlyph && node.isLetter) listOf(node.token) else node.slots.flatMap { it.letters() }
}
