// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math.input

import org.junit.Assert.*
import org.junit.Test

/** P7-D1: editing, reading back and laying out the native field's formula. */
class MathFormulaEditorTest {
    private fun type(text: String, from: MathEditState = MathEditState.Empty) = text.fold(from) { s, c -> s.type(c.toString()) }

    @Test fun backspaceEmptiesAStructureBeforeRemovingIt() {
        var state = MathEditState.Empty.template(MathTemplate.SQRT).type("x")
        state = state.backspace()
        assertEquals("\\sqrt{}", state.text)
        state = state.backspace()
        assertEquals("", state.text)
        assertEquals(MathCursor.Start, state.cursor)
    }

    @Test fun backspaceAfterAFilledStructureGoesIntoIt() {
        var state = type("x^2").moveRight()
        assertEquals("x^{2}", state.text)
        state = state.backspace()
        assertEquals("x^{2}", state.text)
        state = state.backspace().backspace()
        assertEquals("x", state.text)
        assertEquals(MathCursor(emptyList(), 1), state.cursor)
    }

    @Test fun backspaceAtTheStartOfAStructureKeepsItsContents() {
        var state = MathEditState.Empty.template(MathTemplate.SQRT)
        state = type("x+1", state).moveLeft().moveLeft().moveLeft()
        assertEquals(MathCursor(listOf(MathSlotRef(0, 0)), 0), state.cursor)
        state = state.backspace()
        assertEquals("x+1", state.text)
        assertEquals(MathCursor(emptyList(), 0), state.cursor)
    }

    @Test fun anEmptyPiecewiseRowIsRemovedByBackspace() {
        var state = MathEditState.Empty.template(MathTemplate.CASES).type("x").moveRight().type("x").type("<").type("0")
        state = state.newCasesRow()!!
        assertEquals(3, (state.root.nodes.single() as MathCases).rows.size)
        state = state.backspace()
        assertEquals("\\begin{cases} x & x<0 \\\\  & \\text{otherwise} \\end{cases}", state.text)
        assertEquals(MathCursor(listOf(MathSlotRef(0, 1)), 3), state.cursor)
    }

    @Test fun upAndDownMoveBetweenAFractionsParts() {
        var state = type("1/x")
        assertEquals(1, state.cursor.path.single().slot)
        state = state.moveVertical(down = false)
        assertEquals(MathCursor(listOf(MathSlotRef(0, 0)), 1), state.cursor)
        state = state.moveVertical(down = true)
        assertEquals(MathCursor(listOf(MathSlotRef(0, 1)), 1), state.cursor)
        // Down out of an exponent leaves it.
        assertEquals(MathCursor(emptyList(), 2), type("x^2").moveVertical(down = true).cursor)
    }

    @Test fun leftAndRightVisitEveryGapOnce() {
        val start = MathEditState.fromText("\\frac{1}{x}+\\sqrt{2}")!!.moveHome()
        val visited = generateSequence(start) { s -> s.moveRight().takeIf { it.cursor != s.cursor } }.map { it.cursor }.toList()
        // root 0, num 0..1, den 0..1, root 1, '+'→2, sqrt radicand 0..1, root 3
        assertEquals(10, visited.size)
        assertEquals(visited.size, visited.toSet().size)
        val back = generateSequence(MathEditState(start.root, visited.last())) { s -> s.moveLeft().takeIf { it.cursor != s.cursor } }.map { it.cursor }.toList()
        assertEquals(visited.reversed(), back)
    }

    @Test fun closingKeysLeaveTheirGroupOrWrapWhatIsBefore() {
        assertEquals("(x)+1", type("(x)+1").text)
        // P8-4: outside any bracket, `)` brackets what was typed before it.
        assertEquals("(x+1)", type("x+1)").text)
        assertEquals("\\abs{x}2", type("|x|2").text)
    }

    @Test fun lettersSpellFunctionsOnlyWithTheirBracket() {
        assertEquals("s\\cdot i\\cdot n", type("sin").text)
        assertEquals("\\sin(x)", type("sin(x").text)
        assertEquals("\\theta", type("theta").text)
        assertEquals("\\sqrt{x}", type("sqrt(x").text)
    }

    @Test fun pastedTextGoesInAtTheCaret() {
        val state = type("x+").insertText("\\frac{1}{2}")!!.type("y")
        assertEquals("x+\\frac{1}{2}y", state.text)
        assertNull(type("x").insertText("|x|"))
    }

    @Test fun textTheModelCannotShowStaysRaw() {
        listOf("|x|", "x!", "\\lfloor x\\rfloor", "\\foo{x}", "(x", "x)", "\\sin x", "\\left|x-\\left|x\\right|\\right|", "Sin(x)", "\\frac12", "x_1")
            .forEach { assertNull(it, MathFormulaParser.parse(it)) }
    }

    @Test fun explicitDotsTheWriterWouldAddAreImplicit() {
        assertEquals(listOf(MathGlyph("x"), MathGlyph("y")), MathFormulaParser.parse("x\\cdot y")!!.nodes)
        assertEquals(3, MathFormulaParser.parse("2\\cdot x")!!.nodes.size)
    }

    // ---- layout ----

    private val metrics = object : MathTextMetrics {
        override fun width(text: String, size: Float, italic: Boolean) = text.length * size * .5f
        override fun ascent(size: Float) = size * .8f
        override fun descent(size: Float) = size * .2f
    }

    @Test fun everyCaretPositionHasAPlaceAndTheRootRunsLeftToRight() {
        val state = MathEditState.fromText("y=\\frac{x^{2}+1}{\\sqrt[3]{x}}+\\sum_{n=1}^{5}{n\\cdot x}-\\begin{cases} x & x<0 \\\\ 1 & \\text{otherwise} \\end{cases}")!!.moveHome()
        val layout = MathFormulaLayout.of(state.root, 20f, metrics)
        val cursors = generateSequence(state) { s -> s.moveRight().takeIf { it.cursor != s.cursor } }.map { it.cursor }.toList()
        cursors.forEach { assertNotNull(it.toString(), layout.caret(it)) }
        val root = cursors.filter { it.path.isEmpty() }.map { layout.caret(it)!!.x }
        assertEquals(root.sorted(), root)
        assertTrue(layout.width > 0 && layout.ascent > 0 && layout.descent > 0)
    }

    @Test fun aTapGoesToTheSlotUnderIt() {
        val root = MathFormulaParser.parse("1+\\frac{23}{456}")!!
        val layout = MathFormulaLayout.of(root, 20f, metrics)
        val numerator = layout.rows.getValue(listOf(MathSlotRef(2, 0)))
        val denominator = layout.rows.getValue(listOf(MathSlotRef(2, 1)))
        assertTrue(numerator.bottom <= denominator.top)
        assertEquals(MathCursor(listOf(MathSlotRef(2, 1)), 3), layout.hitTest(denominator.right - 1f, (denominator.top + denominator.bottom) / 2))
        assertEquals(MathCursor(listOf(MathSlotRef(2, 0)), 0), layout.hitTest(numerator.left + 1f, (numerator.top + numerator.bottom) / 2))
        assertEquals(MathCursor(emptyList(), 0), layout.hitTest(-50f, 0f))
        assertEquals(MathCursor(emptyList(), 3), layout.hitTest(layout.width + 50f, 0f))
    }

    @Test fun emptySlotsDrawPlaceholdersButAnEmptyFieldDoesNot() {
        val template = MathEditState.Empty.template(MathTemplate.FRACTION)
        assertEquals(2, MathFormulaLayout.of(template.root, 20f, metrics).ops.count { it is MathDrawOp.Placeholder })
        val empty = MathFormulaLayout.of(MathRow.Empty, 20f, metrics)
        assertTrue(empty.ops.isEmpty())
        assertNotNull(empty.caret(MathCursor.Start))
    }
}
