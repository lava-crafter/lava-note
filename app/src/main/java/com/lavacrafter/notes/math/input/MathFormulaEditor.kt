// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math.input

/** A slot inside a row: the [node] at that index of the row, and which of its slots. */
data class MathSlotRef(val node: Int, val slot: Int)

/** A caret position: the slots from the root down to a row, and the gap index in that row (0..size). */
data class MathCursor(val path: List<MathSlotRef>, val offset: Int) {
    companion object { val Start = MathCursor(emptyList(), 0) }
}

/** What the toolbox and keyboard insert as one unit. */
enum class MathTemplate { FRACTION, POWER, SQRT, NTH_ROOT, ABS, PAREN, LOG_BASE, SUM, CASES,
    /** P8-4: `^{2}` on the operand before the caret, the caret after it. */
    SQUARE,
    /** P8-4: `\log_{10}(…)`, the caret in the argument (the dialect reads a bare `\log` as ln). */
    LOG10 }

/**
 * P7-D1: the formula with its caret, and the editing operations of the native math field. Every
 * operation returns a new state; the caret always points into an existing row.
 */
data class MathEditState(val root: MathRow, val cursor: MathCursor) {
    val text: String get() = root.toDialect()

    fun row(path: List<MathSlotRef> = cursor.path): MathRow = path.fold(root) { row, ref -> row.nodes[ref.node].slots[ref.slot] }

    // ---- typing ----

    /**
     * One key as typed: a digit, letter, operator or `(`, `)`, `/`, `^`, `|`. Letters typed before `(`
     * that spell a function become that function (`sin(`); `pi` and `theta` become π and θ at once.
     */
    fun type(key: String): MathEditState = when (key) {
        "(" -> functionBeforeCursor() ?: insert(MathParen(MathRow.Empty))
        ")" -> closeGroup { node, slot -> node is MathParen || node is MathFunctionCall || (node is MathLog && slot == 1) } ?: wrapBeforeCursor()
        "|" -> closeGroup { node, _ -> node is MathAbs } ?: insert(MathAbs(MathRow.Empty))
        "/" -> fraction()
        "^" -> power(MathRow.Empty)
        "*" -> insert(MathGlyph(MathGlyph.CDOT))
        "≤", "<=" -> insert(MathGlyph("\\le"))
        "≥", ">=" -> insert(MathGlyph("\\ge"))
        "π" -> insert(MathGlyph(MathGlyph.PI))
        "θ" -> insert(MathGlyph(MathGlyph.THETA))
        else -> {
            require(key.length == 1 && (key[0].isAsciiLetter() || key[0].isDigit() || key[0] in "+-=<>,.")) { "Not a math key: $key" }
            val typed = insert(MathGlyph(key))
            if (key[0].isAsciiLetter()) typed.constantBeforeCursor() ?: typed else typed
        }
    }

    /** A function by name (a keyboard key), with the caret in its argument. */
    fun function(name: String): MathEditState {
        require(name in MathFunctions.Names)
        return insert(MathFunctionCall(name, MathRow.Empty))
    }

    fun template(template: MathTemplate): MathEditState = when (template) {
        MathTemplate.FRACTION -> fraction()
        MathTemplate.POWER -> power(MathRow.Empty)
        MathTemplate.SQUARE -> power(MathRow(listOf(MathGlyph("2"))))
        MathTemplate.LOG10 -> insert(MathLog(Ten, MathRow.Empty), slot = 1)
        MathTemplate.SQRT -> insert(MathRoot(null, MathRow.Empty))
        MathTemplate.NTH_ROOT -> insert(MathRoot(MathRow.Empty, MathRow.Empty))
        MathTemplate.ABS -> insert(MathAbs(MathRow.Empty))
        MathTemplate.PAREN -> insert(MathParen(MathRow.Empty))
        MathTemplate.LOG_BASE -> insert(MathLog(MathRow.Empty, MathRow.Empty))
        // The dialect needs `index=start` below the sum: start from n=1 with the caret on the upper bound.
        MathTemplate.SUM -> insert(MathSum(MathRow(listOf(MathGlyph("n"), MathGlyph("="), MathGlyph("1"))), MathRow.Empty, MathRow.Empty), slot = 1)
        MathTemplate.CASES -> insert(MathCases(listOf(MathRow.Empty to MathRow.Empty, MathRow.Empty to MathRow(listOf(MathGlyph(MathGlyph.OTHERWISE))))))
    }

    /** Raw dialect text inserted at the caret (paste, test input); null when it cannot be represented. */
    fun insertText(raw: String): MathEditState? {
        val parsed = MathFormulaParser.parse(raw) ?: return null
        val row = row()
        val nodes = row.nodes.subList(0, cursor.offset) + parsed.nodes + row.nodes.subList(cursor.offset, row.nodes.size)
        return replaceRow(cursor.path, MathRow(nodes), cursor.offset + parsed.nodes.size)
    }

    /** In a piecewise function: a new row after the caret's row, with the caret in its value. */
    fun newCasesRow(): MathEditState? {
        val depth = cursor.path.indices.lastOrNull { row(cursor.path.subList(0, it)).nodes[cursor.path[it].node] is MathCases } ?: return null
        val parentPath = cursor.path.subList(0, depth)
        val ref = cursor.path[depth]
        val cases = row(parentPath).nodes[ref.node] as MathCases
        if (cases.rows.size >= 16) return null
        val at = ref.slot / 2 + 1
        val rows = cases.rows.toMutableList().apply { add(at, MathRow.Empty to MathRow.Empty) }
        val updated = replaceNode(parentPath, ref.node, MathCases(rows))
        return updated.copy(cursor = MathCursor(parentPath + MathSlotRef(ref.node, at * 2), 0))
    }

    // ---- deleting ----

    fun backspace(): MathEditState {
        val row = row()
        if (cursor.offset > 0) {
            val previous = row.nodes[cursor.offset - 1]
            return if (previous.slots.isEmpty() || previous.slots.all { it.isEmpty }) removeAt(cursor.path, cursor.offset - 1)
            else moveLeft()
        }
        if (cursor.path.isEmpty()) return this
        val parentPath = cursor.path.dropLast(1)
        val ref = cursor.path.last()
        val node = row(parentPath).nodes[ref.node]
        if (node.slots.all { it.isEmpty }) return removeAt(parentPath, ref.node)
        if (node is MathCases) {
            val index = ref.slot / 2
            val (value, condition) = node.rows[index]
            if (ref.slot % 2 == 0 && value.isEmpty && condition.isEmpty && node.rows.size > 1) {
                val rows = node.rows.toMutableList().apply { removeAt(index) }
                val updated = replaceNode(parentPath, ref.node, MathCases(rows))
                return if (index == 0) updated.copy(cursor = MathCursor(parentPath + MathSlotRef(ref.node, 0), 0))
                else updated.copy(cursor = MathCursor(parentPath + MathSlotRef(ref.node, index * 2 - 1), rows[index - 1].second.nodes.size))
            }
            return moveLeft()
        }
        if (ref.slot > 0) return moveLeft()
        // At the start of a structure's first slot: take the structure apart, keeping what was typed.
        val contents = node.slots.flatMap { it.nodes }
        val parent = row(parentPath)
        val nodes = parent.nodes.subList(0, ref.node) + contents + parent.nodes.subList(ref.node + 1, parent.nodes.size)
        return replaceRow(parentPath, MathRow(nodes), ref.node)
    }

    fun clear() = MathEditState(MathRow.Empty, MathCursor.Start)

    // ---- moving ----

    fun moveLeft(): MathEditState {
        val row = row()
        if (cursor.offset > 0) {
            val node = row.nodes[cursor.offset - 1]
            if (node.slots.isEmpty()) return copy(cursor = cursor.copy(offset = cursor.offset - 1))
            val slot = node.slots.lastIndex
            return copy(cursor = MathCursor(cursor.path + MathSlotRef(cursor.offset - 1, slot), node.slots[slot].nodes.size))
        }
        if (cursor.path.isEmpty()) return this
        val ref = cursor.path.last()
        val parentPath = cursor.path.dropLast(1)
        if (ref.slot > 0) return copy(cursor = MathCursor(parentPath + ref.copy(slot = ref.slot - 1), row(parentPath + ref.copy(slot = ref.slot - 1)).nodes.size))
        // From an exponent back into the base box a power key made (a template's boxes, in order).
        val siblings = row(parentPath).nodes
        val base = siblings.getOrNull(ref.node - 1)
        if (siblings[ref.node] is MathPower && base is MathParen && base.implicit)
            return copy(cursor = MathCursor(parentPath + MathSlotRef(ref.node - 1, 0), base.body.nodes.size))
        return copy(cursor = MathCursor(parentPath, ref.node))
    }

    fun moveRight(): MathEditState {
        val row = row()
        if (cursor.offset < row.nodes.size) {
            val node = row.nodes[cursor.offset]
            if (node.slots.isEmpty()) return copy(cursor = cursor.copy(offset = cursor.offset + 1))
            return copy(cursor = MathCursor(cursor.path + MathSlotRef(cursor.offset, 0), 0))
        }
        if (cursor.path.isEmpty()) return this
        val ref = cursor.path.last()
        val parentPath = cursor.path.dropLast(1)
        val node = row(parentPath).nodes[ref.node]
        if (ref.slot < node.slots.lastIndex) return copy(cursor = MathCursor(parentPath + ref.copy(slot = ref.slot + 1), 0))
        // From the base box a power key made straight into its exponent (a template's boxes, in order).
        if (node is MathParen && node.implicit && row(parentPath).nodes.getOrNull(ref.node + 1) is MathPower)
            return copy(cursor = MathCursor(parentPath + MathSlotRef(ref.node + 1, 0), 0))
        return copy(cursor = MathCursor(parentPath, ref.node + 1))
    }

    /**
     * Up/down: between a fraction's parts, a sum's bounds and body, a piecewise function's rows, a root's
     * index and radicand, a logarithm's base and argument, and a power's base and exponent. Beside a
     * fraction or a power (outside any of these), up/down go into the numerator/exponent or denominator.
     */
    fun moveVertical(down: Boolean): MathEditState {
        for (depth in cursor.path.indices.reversed()) {
            val parentPath = cursor.path.subList(0, depth)
            val ref = cursor.path[depth]
            val target = when (val node = row(parentPath).nodes[ref.node]) {
                is MathFraction -> if (down && ref.slot == 0) 1 else if (!down && ref.slot == 1) 0 else null
                // Slots: lower bound, upper bound, body.
                is MathSum -> when (ref.slot) { 0 -> if (!down) 2 else null; 1 -> if (down) 2 else null; else -> if (down) 0 else 1 }
                is MathCases -> (ref.slot + if (down) 2 else -2).takeIf { it in node.slots.indices }
                // Slots: index, radicand.
                is MathRoot -> if (node.index == null) null else if (!down && ref.slot == 1) 0 else if (down && ref.slot == 0) 1 else null
                // Slots: base (lowered), argument.
                is MathLog -> if (down && ref.slot == 1) 0 else if (!down && ref.slot == 0) 1 else null
                is MathPower -> if (down) return copy(cursor = MathCursor(parentPath, ref.node + 1)) else null
                else -> null
            } ?: continue
            val targetPath = parentPath + ref.copy(slot = target)
            val offset = if (depth == cursor.path.lastIndex) cursor.offset else row(cursor.path.subList(0, depth + 1)).nodes.size
            return copy(cursor = MathCursor(targetPath, offset.coerceAtMost(row(targetPath).nodes.size)))
        }
        // Beside a structure in the caret's own row: into it.
        val nodes = row().nodes
        val after = nodes.getOrNull(cursor.offset)
        val before = nodes.getOrNull(cursor.offset - 1)
        fun enter(index: Int, slot: Int, atEnd: Boolean): MathEditState {
            val path = cursor.path + MathSlotRef(index, slot)
            return copy(cursor = MathCursor(path, if (atEnd) row(path).nodes.size else 0))
        }
        if (!down) {
            if (after is MathPower) return enter(cursor.offset, 0, atEnd = false)
            if (before is MathPower) return enter(cursor.offset - 1, 0, atEnd = true)
            if (nodes.getOrNull(cursor.offset + 1) is MathPower) return enter(cursor.offset + 1, 0, atEnd = false)
        }
        val fraction = when { after is MathFraction -> cursor.offset; before is MathFraction -> cursor.offset - 1; else -> null }
        if (fraction != null) return enter(fraction, if (down) 1 else 0, atEnd = fraction < cursor.offset)
        return this
    }

    fun moveHome() = copy(cursor = MathCursor.Start)
    fun moveEnd() = copy(cursor = MathCursor(emptyList(), root.nodes.size))

    // ---- internals ----

    /** Inserts [node] at the caret; a structure takes the caret into [slot] (at its end). */
    private fun insert(node: MathNode, slot: Int = 0): MathEditState {
        val row = row()
        val nodes = row.nodes.toMutableList().apply { add(cursor.offset, node) }
        val inserted = replaceRow(cursor.path, MathRow(nodes), cursor.offset + 1)
        if (node.slots.isEmpty()) return inserted
        return inserted.copy(cursor = MathCursor(cursor.path + MathSlotRef(cursor.offset, slot), node.slots[slot].nodes.size))
    }

    /**
     * An exponent on the operand before the caret; with none (at the start or after an operator) an
     * empty base box takes the caret (brackets appear only if the base needs them, see [MathParen.bare]).
     * A filled [exponent] (x²) leaves the caret after it.
     */
    private fun power(exponent: MathRow): MathEditState {
        val previous = row().nodes.getOrNull(cursor.offset - 1)
        val hasBase = previous != null && !(previous is MathGlyph && (previous.isOperator || previous.isText)) && previous !is MathCases
        if (!hasBase) {
            val at = cursor.offset
            val nodes = row().nodes.toMutableList().apply { add(at, MathParen(MathRow.Empty, implicit = true)); add(at + 1, MathPower(exponent)) }
            return replaceRow(cursor.path, MathRow(nodes), at).copy(cursor = MathCursor(cursor.path + MathSlotRef(at, 0), 0))
        }
        val inserted = insert(MathPower(exponent))
        return if (exponent.isEmpty) inserted else inserted.copy(cursor = MathCursor(cursor.path, cursor.offset + 1))
    }

    /** `)` outside any bracket: the row before the caret in brackets (an empty pair at the start). */
    private fun wrapBeforeCursor(): MathEditState {
        if (cursor.offset == 0) return insert(MathParen(MathRow.Empty))
        val nodes = row().nodes
        val wrapped = MathParen(MathRow(nodes.subList(0, cursor.offset)))
        return replaceRow(cursor.path, MathRow(listOf(wrapped) + nodes.subList(cursor.offset, nodes.size)), 1)
    }

    /** `/` takes the operand before the caret as the numerator (as far back as the last operator). */
    private fun fraction(): MathEditState {
        val row = row()
        var start = cursor.offset
        while (start > 0) {
            val node = row.nodes[start - 1]
            if ((node is MathGlyph && (node.isOperator || node.isText)) || node is MathCases) break
            start--
        }
        val numerator = MathRow(row.nodes.subList(start, cursor.offset))
        val nodes = row.nodes.subList(0, start) + MathFraction(numerator, MathRow.Empty) + row.nodes.subList(cursor.offset, row.nodes.size)
        val updated = replaceRow(cursor.path, MathRow(nodes), start + 1)
        return updated.copy(cursor = MathCursor(cursor.path + MathSlotRef(start, if (numerator.isEmpty) 0 else 1), 0))
    }

    /** `)` or `|`: the caret after the innermost enclosing group that [matches] (node, slot), or null. */
    private fun closeGroup(matches: (MathNode, Int) -> Boolean): MathEditState? {
        for (depth in cursor.path.indices.reversed()) {
            val parentPath = cursor.path.subList(0, depth)
            val ref = cursor.path[depth]
            if (matches(row(parentPath).nodes[ref.node], ref.slot)) return copy(cursor = MathCursor(parentPath, ref.node + 1))
        }
        return null
    }

    /** Letters right before the caret that spell a function, replaced by it (with `(` just typed). */
    private fun functionBeforeCursor(): MathEditState? {
        val letters = lettersBeforeCursor()
        val name = FunctionWords.firstOrNull { letters.endsWith(it) } ?: return null
        val start = cursor.offset - name.length
        val node: MathNode = when (name) {
            "sqrt" -> MathRoot(null, MathRow.Empty)
            "abs" -> MathAbs(MathRow.Empty)
            // P8-4: typed `log(` is the common logarithm, as the log key gives.
            "log" -> MathLog(Ten, MathRow.Empty)
            else -> MathFunctionCall(name, MathRow.Empty)
        }
        val row = row()
        val nodes = row.nodes.subList(0, start) + node + row.nodes.subList(cursor.offset, row.nodes.size)
        val slot = if (node is MathLog) 1 else 0
        return replaceRow(cursor.path, MathRow(nodes), start + 1).copy(cursor = MathCursor(cursor.path + MathSlotRef(start, slot), 0))
    }

    private fun constantBeforeCursor(): MathEditState? {
        val letters = lettersBeforeCursor()
        val (word, token) = listOf("theta" to MathGlyph.THETA, "pi" to MathGlyph.PI).firstOrNull { letters.endsWith(it.first) } ?: return null
        val start = cursor.offset - word.length
        val row = row()
        val nodes = row.nodes.subList(0, start) + MathGlyph(token) + row.nodes.subList(cursor.offset, row.nodes.size)
        return replaceRow(cursor.path, MathRow(nodes), start + 1)
    }

    private fun lettersBeforeCursor(): String {
        val nodes = row().nodes
        var start = cursor.offset
        while (start > 0 && (nodes[start - 1] as? MathGlyph)?.isLetter == true) start--
        return nodes.subList(start, cursor.offset).joinToString("") { (it as MathGlyph).token }
    }

    private fun removeAt(path: List<MathSlotRef>, index: Int): MathEditState {
        val nodes = row(path).nodes.toMutableList().apply { removeAt(index) }
        return replaceRow(path, MathRow(nodes), index)
    }

    private fun replaceNode(path: List<MathSlotRef>, index: Int, node: MathNode): MathEditState {
        val nodes = row(path).nodes.toMutableList().apply { set(index, node) }
        return replaceRow(path, MathRow(nodes), cursor.offset).copy(cursor = cursor)
    }

    /** The tree with the row at [path] replaced, and the caret at [offset] in that row. */
    private fun replaceRow(path: List<MathSlotRef>, row: MathRow, offset: Int): MathEditState {
        fun rebuild(current: MathRow, depth: Int): MathRow {
            if (depth == path.size) return row
            val ref = path[depth]
            val node = current.nodes[ref.node]
            val slots = node.slots.toMutableList().apply { set(ref.slot, rebuild(this[ref.slot], depth + 1)) }
            return MathRow(current.nodes.toMutableList().apply { set(ref.node, node.withSlots(slots)) })
        }
        return MathEditState(rebuild(root, 0), MathCursor(path, offset))
    }

    companion object {
        val Empty = MathEditState(MathRow.Empty, MathCursor.Start)
        private val Ten = MathRow(listOf(MathGlyph("1"), MathGlyph("0")))

        /** The stored text as a formula with the caret at its end; null when it must be edited as raw text. */
        fun fromText(raw: String): MathEditState? = MathFormulaParser.parse(raw)?.let { MathEditState(it, MathCursor(emptyList(), it.nodes.size)) }

        /** Longest first, so `asin(` and `sinh(` are not read as `a·sin(` or `sin(` after `h`. */
        private val FunctionWords = (MathFunctions.Names + setOf("sqrt", "abs")).sortedByDescending { it.length }
    }
}
