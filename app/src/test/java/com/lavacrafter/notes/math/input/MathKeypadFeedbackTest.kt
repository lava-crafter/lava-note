// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math.input

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

/** P8-4 (user feedback): the keys that did the wrong thing, and the caret after any editing. */
class MathKeypadFeedbackTest {
    private fun type(text: String, from: MathEditState = MathEditState.Empty) = text.fold(from) { s, c -> s.type(c.toString()) }
    private val metrics = object : MathTextMetrics {
        override fun width(text: String, size: Float, italic: Boolean) = text.length * size * .5f
        override fun ascent(size: Float) = size * .8f
        override fun descent(size: Float) = size * .2f
    }

    @Test fun squareSquaresTheOperandAndLeavesTheCaretAfterIt() {
        val squared = type("+1", type("x").template(MathTemplate.SQUARE))
        assertEquals("x^{2}+1", squared.text)
        // With no operand an empty bracket is the base and takes the caret.
        val bare = type("a+b", MathEditState.Empty.template(MathTemplate.SQUARE))
        assertEquals("(a+b)^{2}", bare.text)
        assertEquals("2+y^{2}", type("2+").template(MathTemplate.SQUARE).type("y").text)
    }

    /** User feedback: x² and xⁿ give the same result whether the base is typed before or after the key. */
    @Test fun powerKeysGiveTheSameFormulaInEitherOrder() {
        for (template in listOf(MathTemplate.SQUARE, MathTemplate.POWER)) {
            fun keyFirst(base: String) = type(base, MathEditState.Empty.template(template)).let { if (template == MathTemplate.POWER) it.moveRight().type("3") else it }
            fun baseFirst(base: String) = type(base).template(template).let { if (template == MathTemplate.POWER) it.type("3") else it }
            for (base in listOf("x", "12", "y")) assertEquals("$template $base", baseFirst(base).text, keyFirst(base).text)
        }
        // A base that needs brackets keeps them (shown and written), whichever key made it.
        assertEquals("(x+1)^{2}", type("x+1", MathEditState.Empty.template(MathTemplate.SQUARE)).text)
        assertEquals("(2x)^{2}", type("2x", MathEditState.Empty.template(MathTemplate.SQUARE)).text)
        // A letter typed before a bare base stays separate from it (x then 2² is x·2², not the name x2).
        val before = MathEditState.Empty.template(MathTemplate.SQUARE).type("2").moveHome().type("x")
        assertEquals("x\\cdot2^{2}", before.text)
        assertEquals(before.text, MathEditState.fromText(before.text)!!.text)
        // The empty base is a box, not a pair of brackets.
        val layout = MathFormulaLayout.of(MathEditState.Empty.template(MathTemplate.POWER).root, 20f, metrics)
        assertTrue(layout.ops.none { it is MathDrawOp.Stroke })
        assertEquals(2, layout.ops.count { it is MathDrawOp.Placeholder })
        // Review: read back from its text (a reopened draft), the empty base is still the box.
        val reread = MathEditState.fromText(MathEditState.Empty.template(MathTemplate.POWER).text)!!
        assertTrue(MathFormulaLayout.of(reread.root, 20f, metrics).ops.none { it is MathDrawOp.Stroke })
        assertEquals("x^{}", reread.copy(cursor = MathCursor(listOf(MathSlotRef(0, 0)), 0)).type("x").text)
    }

    @Test fun aPowerWithoutABaseStartsWithAnEmptyBracket() {
        val state = MathEditState.Empty.template(MathTemplate.POWER)
        assertEquals("()^{}", state.text)
        assertEquals(MathCursor(listOf(MathSlotRef(0, 0)), 0), state.cursor)
        assertEquals("x^{3}", type("x").template(MathTemplate.POWER).type("3").text)
    }

    @Test fun logIsTheCommonLogarithm() {
        assertEquals("\\log_{10}(x)", MathEditState.Empty.template(MathTemplate.LOG10).type("x").text)
        // Typed letters with a bracket mean the same.
        assertEquals("\\log_{10}(x)", type("log(x").text)
        // Stored text keeps its meaning (a bare \log is the natural logarithm in the dialect).
        assertEquals("\\log(x)", MathEditState.fromText("\\log(x)")!!.text)
    }

    @Test fun upAndDownReachExponentsIndicesBasesAndBounds() {
        // Base and exponent: up from after the power, down back out.
        var state = type("x^2").moveRight()
        state = state.moveVertical(down = false).type("1")
        assertEquals("x^{21}", state.text)
        assertEquals("x^{21}y", state.moveVertical(down = true).type("y").text)
        // Before the base: up goes into its exponent.
        assertEquals("x^{52}", type("x^2").moveRight().moveHome().moveVertical(down = false).type("5").text)
        // A root's index and radicand.
        state = MathEditState.Empty.template(MathTemplate.NTH_ROOT).moveRight().type("8")
        assertEquals("\\sqrt[]{8}", state.text)
        assertEquals("\\sqrt[3]{8}", state.moveVertical(down = false).type("3").text)
        // A logarithm's base and argument.
        state = MathEditState.Empty.template(MathTemplate.LOG10).type("x").moveVertical(down = true).type("0")
        assertEquals("\\log_{100}(x)", state.text)
        assertEquals("\\log_{100}(x\\cdot y)", state.moveVertical(down = false).type("y").text)
        // A sum's body to its bounds.
        state = MathEditState.Empty.template(MathTemplate.SUM).type("5").moveRight().type("n")
        assertEquals("\\sum_{n=1}^{5}{n}", state.text)
        assertEquals("\\sum_{n=1}^{56}{n}", state.moveVertical(down = false).type("6").text)
        assertEquals(listOf(MathSlotRef(0, 0)), state.moveVertical(down = true).cursor.path)
        // Beside a fraction: into its numerator or denominator.
        state = MathEditState.fromText("\\frac{1}{2}")!!
        assertEquals("\\frac{1}{23}", state.moveVertical(down = true).type("3").text)
        assertEquals("\\frac{14}{2}", state.moveVertical(down = false).type("4").text)
    }

    @Test fun afterAnyEditingTheCaretHasAPlaceInsideTheFormula() {
        val keys = listOf<(MathEditState) -> MathEditState>(
            { it.type("x") }, { it.type("2") }, { it.type("+") }, { it.type("(") }, { it.type(")") }, { it.type("/") }, { it.type("|") },
            { it.type("π") }, { it.function("sin") }, { it.backspace() }, { it.moveLeft() }, { it.moveRight() },
            { it.moveVertical(true) }, { it.moveVertical(false) }, { it.newCasesRow() ?: it },
        ) + MathTemplate.entries.map { template -> { s: MathEditState -> s.template(template) } }
        val random = Random(84)
        repeat(400) { run ->
            var state = MathEditState.Empty
            repeat(40) { step ->
                state = keys[random.nextInt(keys.size)](state)
                val layout = MathFormulaLayout.of(state.root, 20f, metrics)
                val caret = layout.caret(state.cursor)
                assertNotNull("run $run step $step: ${state.text} at ${state.cursor}", caret)
                // Inside the formula's box, at least one line high (as the field draws it).
                assertTrue("run $run step $step: ${state.text} caret $caret in ${layout.ascent}/${layout.descent}", caret!!.top >= -maxOf(layout.ascent, metrics.ascent(20f)) - .01f &&
                    caret.bottom <= maxOf(layout.descent, metrics.descent(20f)) + .01f)
                // What is written reads back as the same formula.
                assertEquals(state.text, MathFormulaParser.parse(state.text)?.toDialect() ?: state.text)
            }
        }
    }
}
