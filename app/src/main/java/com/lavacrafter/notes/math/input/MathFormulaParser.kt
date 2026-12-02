// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math.input

/**
 * P7-D1: reads raw dialect text back into a [MathRow] for structured editing. Returns null when the text
 * uses anything the model cannot show faithfully (an unknown command, `|x|`, `x!`, unbalanced brackets);
 * the field then edits it as raw text. The model written back with [MathRow.toDialect] means the same
 * to the plugin, but need not be the same characters (`x^2` comes back as `x^{2}`), so callers keep the
 * stored text until the user edits.
 */
object MathFormulaParser {
    fun parse(raw: String): MathRow? = try {
        Reader(stripDelimiters(fold(raw))).readAll()
    } catch (_: Unrepresentable) { null }

    private class Unrepresentable : Exception()

    private fun fold(text: String) = buildString(text.length) {
        for (c in text) append(when (c) { in '！'..'～' -> c - 0xFEE0; '　' -> ' '; '−' -> '-'; else -> c })
    }

    private fun stripDelimiters(input: String): String {
        val text = input.trim()
        return when {
            text.length > 1 && text.startsWith("$") && text.endsWith("$") -> text.substring(1, text.lastIndex).trim()
            (text.startsWith("\\(") && text.endsWith("\\)")) || (text.startsWith("\\[") && text.endsWith("\\]")) ->
                text.substring(2, text.length - 2).trim()
            else -> text
        }
    }

    private class Reader(private val input: String) {
        private var index = 0
        private var depth = 0

        fun readAll(): MathRow {
            val row = row(Stop.END)
            if (index < input.length) fail()
            return row
        }

        private enum class Stop { END, PAREN, BRACE, BRACKET, AMP, ROW_END }

        private fun fail(): Nothing = throw Unrepresentable()
        private fun peek(offset: Int = 0) = input.getOrNull(index + offset)
        private fun skipSpace() { while (index < input.length && input[index].isWhitespace()) index++ }
        private fun startsWith(text: String) = input.startsWith(text, index)

        private fun row(stop: Stop): MathRow {
            if (++depth > 64) fail()
            val nodes = mutableListOf<MathNode>()
            while (true) {
                skipSpace()
                if (index >= input.length) { if (stop == Stop.END || stop == Stop.ROW_END || stop == Stop.AMP) break else fail() }
                if (atStop(stop)) break
                nodes += atom()
            }
            depth--
            return MathRow(dropImplicitDots(nodes))
        }

        private fun atStop(stop: Stop): Boolean = when (stop) {
            Stop.END -> false
            Stop.PAREN -> peek() == ')' || startsWith("\\right)")
            Stop.BRACE -> peek() == '}'
            Stop.BRACKET -> peek() == ']'
            Stop.AMP -> peek() == '&' || startsWith("\\\\") || startsWith("\\end{cases}")
            Stop.ROW_END -> startsWith("\\\\") || startsWith("\\end{cases}")
        }

        /** A `\cdot` the writer would add back between two names is implicit multiplication. */
        private fun dropImplicitDots(nodes: List<MathNode>): List<MathNode> = nodes.filterIndexed { i, node ->
            !(node == MathGlyph(MathGlyph.CDOT) && i > 0 && i < nodes.lastIndex && needsDialectSeparator(nodes[i - 1], nodes[i + 1]))
        }

        private fun atom(): MathNode {
            val c = input[index]
            return when {
                c.isDigit() || c == '.' -> number()
                c.isAsciiLetter() -> word()
                c == '\\' -> command()
                c == '^' -> { index++; MathPower(script()) }
                c == '(' -> { index++; paren() }
                c == '{' -> { index++; val body = row(Stop.BRACE); index++; MathParen(body) }
                else -> { index++; symbol(c) }
            }
        }

        private fun symbol(c: Char): MathNode = MathGlyph(when (c) {
            '+', '-', '=', '<', '>', ',', '/' -> c.toString()
            '*', '·' -> MathGlyph.CDOT
            '×' -> "\\times"
            '÷' -> "\\div"
            '≤' -> "\\le"
            '≥' -> "\\ge"
            'π' -> MathGlyph.PI
            'θ' -> MathGlyph.THETA
            else -> fail()
        })

        /** Digits one glyph each; a scientific literal (as the dialect's tokenizer reads it) stays whole. */
        private fun number(): MathNode {
            val start = index
            var plain = index
            while (plain < input.length && (input[plain].isDigit() || input[plain] == '.')) plain++
            val end = numberEnd(start)
            if (end > plain) { index = end; return MathGlyph(input.substring(start, end)) }
            // One character at a time keeps the cursor model simple; the rest are read on the next calls.
            index = start + 1
            return MathGlyph(input[start].toString())
        }

        /** The end of the number at [from] as the dialect's tokenizer reads it (digits, dots, `e±digits`). */
        private fun numberEnd(from: Int): Int {
            var end = from
            while (end < input.length && (input[end].isDigit() || input[end] == '.')) end++
            if (input.getOrNull(end) == 'e' || input.getOrNull(end) == 'E') {
                var exponent = end + 1
                if (input.getOrNull(exponent) == '+' || input.getOrNull(exponent) == '-') exponent++
                val digits = exponent
                while (exponent < input.length && input[exponent].isDigit()) exponent++
                if (exponent > digits) return exponent
            }
            return end
        }

        private fun word(): MathNode {
            val start = index
            while (index < input.length && input[index].isAsciiLetter()) index++
            val name = input.substring(start, index)
            skipSpace()
            when {
                (name == "log" && peek() == '_') -> { index++; return log() }
                (name == "sum" && peek() == '_') -> { index++; return sum() }
                peek() == '(' && name in MathFunctions.Names -> { index++; return MathFunctionCall(name, closeParen()) }
                peek() == '(' && name == "sqrt" -> { index++; return MathRoot(null, closeParen()) }
                peek() == '(' && name == "abs" -> { index++; return MathAbs(closeParen()) }
                name == "pi" -> return MathGlyph(MathGlyph.PI)
                name == "theta" -> return MathGlyph(MathGlyph.THETA)
                name.lowercase() in Otherwise -> return MathGlyph(MathGlyph.OTHERWISE)
            }
            // A run of letters is a product of letters (the writer separates them again); a trailing
            // function name was already taken above only when it is the whole run.
            if (name.length > 1 && (name.lowercase() in MathFunctions.Names || name.lowercase() in setOf("sqrt", "abs", "surd"))) fail()
            index = start + 1
            return MathGlyph(name.take(1))
        }

        private fun command(): MathNode {
            index++
            val start = index
            while (index < input.length && input[index].isAsciiLetter()) index++
            val name = input.substring(start, index)
            if (name.isEmpty()) fail()
            return when (name) {
                "frac" -> MathFraction(braced(), braced())
                "sqrt" -> {
                    skipSpace()
                    val degree = if (peek() == '[') { index++; row(Stop.BRACKET).also { index++ } } else null
                    MathRoot(degree, braced())
                }
                "abs" -> MathAbs(argument())
                "left" -> left()
                "operatorname" -> {
                    skipSpace(); if (peek() != '{') fail(); index++
                    val close = input.indexOf('}', index).takeIf { it > 0 } ?: fail()
                    val op = input.substring(index, close).trim(); index = close + 1
                    if (op !in MathFunctions.Names) fail()
                    MathFunctionCall(op, argument())
                }
                "log" -> { skipSpace(); if (peek() == '_') { index++; log() } else MathFunctionCall("log", argument()) }
                "sum" -> { skipSpace(); if (peek() != '_') fail(); index++; sum() }
                "begin" -> cases()
                "text", "mathrm", "textrm" -> text()
                "pi" -> MathGlyph(MathGlyph.PI)
                "theta" -> MathGlyph(MathGlyph.THETA)
                "e" -> MathGlyph("e")
                "cdot" -> MathGlyph(MathGlyph.CDOT)
                "times" -> MathGlyph("\\times")
                "div" -> MathGlyph("\\div")
                "le", "leq", "leqslant" -> MathGlyph("\\le")
                "ge", "geq", "geqslant" -> MathGlyph("\\ge")
                "lt" -> MathGlyph("<")
                "gt" -> MathGlyph(">")
                "land", "wedge" -> MathGlyph(",")
                in MathFunctions.Names -> MathFunctionCall(name, argument())
                else -> fail()
            }
        }

        /** `\left( … \right)` or `\left| … \right|`. */
        private fun left(): MathNode {
            return when (peek()) {
                '(' -> { index++; paren() }
                '|' -> {
                    index++
                    val close = input.indexOf("\\right|", index).takeIf { it >= 0 } ?: fail()
                    val inner = input.substring(index, close)
                    // The dialect pairs each \left| with the first \right| after it: nested bars differ.
                    if ("\\left|" in inner) fail()
                    val body = Reader(inner).readAll()
                    index = close + "\\right|".length
                    MathAbs(body)
                }
                else -> fail()
            }
        }

        // An empty bracket before a power is the base box a power key made (written as `()^{…}`): read back
        // as such, it stays a box and takes no brackets once filled with a single name or number.
        private fun paren(): MathParen = closeParen().let { body -> MathParen(body, implicit = body.isEmpty && peek() == '^') }

        /** After `(`: the row up to `)` or `\right)`. */
        private fun closeParen(): MathRow {
            val body = row(Stop.PAREN)
            if (peek() == ')') index++ else if (startsWith("\\right)")) index += "\\right)".length else fail()
            return body
        }

        /** A `{…}` group (required by `\frac` and `\sqrt` in the dialect). */
        private fun braced(): MathRow {
            skipSpace()
            if (peek() != '{') fail()
            index++
            return row(Stop.BRACE).also { index++ }
        }

        /** A function's argument: `(…)`, `\left(…\right)` or `{…}`. */
        private fun argument(): MathRow {
            skipSpace()
            return when {
                peek() == '(' -> { index++; closeParen() }
                startsWith("\\left(") -> { index += "\\left(".length; closeParen() }
                peek() == '{' -> braced()
                else -> fail()
            }
        }

        /** The dialect's block-or-token: `{…}`, `(…)`, a name or a number. */
        private fun blockOrToken(): MathRow {
            skipSpace()
            return when {
                peek() == '{' -> braced()
                peek() == '(' -> { index++; closeParen() }
                peek()?.isAsciiLetter() == true -> {
                    val start = index
                    while (index < input.length && (input[index].isAsciiLetter() || input[index].isDigit())) index++
                    Reader(input.substring(start, index)).readAll()
                }
                peek()?.let { it.isDigit() || it == '.' || it == '-' } == true -> {
                    val start = index; index++
                    while (index < input.length && (input[index].isDigit() || input[index] == '.')) index++
                    Reader(input.substring(start, index)).readAll()
                }
                else -> fail()
            }
        }

        private fun log(): MathNode = MathLog(blockOrToken(), blockOrToken())

        private fun sum(): MathNode {
            val lower = blockOrToken()
            skipSpace(); if (peek() != '^') fail(); index++
            return MathSum(lower, blockOrToken(), blockOrToken())
        }

        /**
         * An exponent as the dialect reads it: a group, a parenthesized expression, a command with its
         * groups, a signed number or a name (with its argument when it is a function).
         */
        private fun script(): MathRow {
            skipSpace()
            val c = peek() ?: fail()
            return when {
                c == '{' -> braced()
                c == '(' -> { index++; MathRow(listOf(paren())) }
                c == '\\' -> MathRow(listOf(command()))
                // `x^-12`, `e^-x`: the sign belongs to the exponent.
                c == '+' || c == '-' -> { index++; MathRow(listOf(MathGlyph(c.toString())) + script().nodes) }
                c.isDigit() || c == '.' -> { val start = index; index = numberEnd(index); Reader(input.substring(start, index)).readAll() }
                c.isAsciiLetter() -> {
                    val start = index
                    while (index < input.length && (input[index].isAsciiLetter() || input[index].isDigit())) index++
                    val name = input.substring(start, index)
                    skipSpace()
                    if (peek() == '(' && name in MathFunctions.Names + setOf("sqrt", "abs")) {
                        index = start; MathRow(listOf(word()))
                    } else Reader(name).readAll()
                }
                else -> fail()
            }
        }

        private fun text(): MathNode {
            skipSpace(); if (peek() != '{') fail(); index++
            val close = input.indexOf('}', index).takeIf { it >= 0 } ?: fail()
            val content = input.substring(index, close)
            index = close + 1
            return if (content.trim().lowercase() in Otherwise) MathGlyph(MathGlyph.OTHERWISE) else MathGlyph("\\text{$content}")
        }

        private fun cases(): MathNode {
            skipSpace()
            if (!startsWith("{cases}")) fail()
            index += "{cases}".length
            val rows = mutableListOf<Pair<MathRow, MathRow>>()
            while (true) {
                skipSpace()
                if (startsWith("\\end{cases}")) { index += "\\end{cases}".length; break }
                if (index >= input.length) fail()
                val value = row(Stop.AMP)
                skipSpace()
                val condition = if (peek() == '&') { index++; row(Stop.ROW_END) } else MathRow.Empty
                rows += value to condition
                skipSpace()
                if (startsWith("\\\\")) index += 2
            }
            if (rows.isEmpty() || rows.size > 16) fail()
            return MathCases(rows)
        }
    }

    private val Otherwise = setOf("otherwise", "else", "sonst")
}
