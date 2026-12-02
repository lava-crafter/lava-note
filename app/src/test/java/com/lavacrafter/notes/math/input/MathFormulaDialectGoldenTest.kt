// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math.input

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * P7-D1: the native field's output is the plugin's dialect. Each row of editor-dialect.tsv is produced
 * here from keys (or read back from existing text), and lava_math_plugin's MathEditorDialectTest checks
 * that the plugin reads every row the same as its reference.
 */
class MathFormulaDialectGoldenTest {
    private data class Row(val id: String, val lane: String, val raw: String, val reference: String)

    private val tsv = javaClass.classLoader!!.getResource("math/editor-dialect.tsv")!!.readText()
    private val rows = tsv.lines().filter { it.isNotBlank() && !it.startsWith("#") }
        .map { line -> line.split('\t').let { Row(it[0], it[1], it[2], it[3]) } }

    /** Keys typed into an empty field; `{…}` is a key that is not a character. */
    private val typed = mapOf(
        "poly" to "x^2{>}+2x-1",
        "frac_slash" to "1/x",
        "frac_operand" to "x+3/x",
        "frac_paren" to "(x+1)/x-1",
        "frac_nested" to "1/1/x",
        "pi_letter" to "2pix",
        "x_sin" to "xsin(x",
        "sinh_letters" to "sinh(x",
        "asin_letters" to "asin(x/2",
        "cos_squared" to "{cos}x{>}^2",
        "sqrt" to "{sqrt}x+1",
        "x_sqrt" to "x{sqrt}x",
        "nth_root" to "{root}3{>}x",
        "abs_nested" to "{abs}x-{abs}x-2",
        "abs_bars" to "|x|+1",
        "log_base" to "{log_}2{>}x+1",
        // P8-4: the log key (and typed log( ) is the common logarithm.
        "log10" to "log(x",
        "ln" to "ln(x",
        "sum" to "{sum}5{>}nx",
        "exp" to "e^x",
        "e_minus" to "2e-3",
        "cases" to "{cases}x{>}x<0{>}x^2",
        "cases_rows" to "{cases}-1{>}x<-1{nl}x{>}-1≤x≤1{>}1",
        "x_of_y" to "x=y^2",
        "f_of_x" to "f(x){>}=x^2",
        "min" to "min(x,1",
        "floor" to "floor(x",
        "x_digit" to "x2",
        "power_then_x" to "2^x{>}x",
        "parametric" to "({cos}t{>},{sin}t",
        "polar" to "r=2{cos}3theta",
        "polar_theta" to "r=theta",
        "implicit" to "x^3{>}+y^3{>}=3xy",
        "two_pi" to "2pi",
        "pi_half" to "pi/2",
        "sqrt_pi" to "{sqrt}2{>}pi",
        "pi_sqrt" to "pi{sqrt}2",
        "negative_fraction" to "-3/4",
    )

    private fun keys(sequence: String): MathEditState {
        var state = MathEditState.Empty
        var i = 0
        while (i < sequence.length) {
            if (sequence[i] == '{') {
                val end = sequence.indexOf('}', i)
                state = when (val key = sequence.substring(i + 1, end)) {
                    ">" -> state.moveRight()
                    "<" -> state.moveLeft()
                    "v" -> state.moveVertical(down = true)
                    "^" -> state.moveVertical(down = false)
                    "bs" -> state.backspace()
                    "nl" -> state.newCasesRow()!!
                    "frac" -> state.template(MathTemplate.FRACTION)
                    "sqrt" -> state.template(MathTemplate.SQRT)
                    "root" -> state.template(MathTemplate.NTH_ROOT)
                    "abs" -> state.template(MathTemplate.ABS)
                    "log_" -> state.template(MathTemplate.LOG_BASE)
                    "log10" -> state.template(MathTemplate.LOG10)
                    "sum" -> state.template(MathTemplate.SUM)
                    "cases" -> state.template(MathTemplate.CASES)
                    else -> state.function(key)
                }
                i = end + 1
            } else { state = state.type(sequence[i].toString()); i++ }
        }
        return state
    }

    @Test fun typedKeysWriteTheGoldenText() {
        typed.forEach { (id, sequence) ->
            val row = rows.single { it.id == id }
            assertEquals("$id: $sequence", row.raw, keys(sequence).text)
        }
    }

    /** `parse_*` rows: existing text read into the field and written back. */
    @Test fun existingTextIsWrittenBackAsTheGoldenText() {
        rows.filter { it.id.startsWith("parse_") }.forEach { row ->
            val parsed = MathFormulaParser.parse(row.reference)
            assertNotNull("${row.id}: ${row.reference}", parsed)
            assertEquals(row.id, row.raw, parsed!!.toDialect())
        }
    }

    @Test fun everyRowIsProducedAndReadsBackUnchanged() {
        val produced = typed.keys + rows.filter { it.id.startsWith("parse_") }.map { it.id }
        assertEquals(rows.map { it.id }.toSet(), produced)
        rows.forEach { row -> assertEquals(row.id, row.raw, MathFormulaParser.parse(row.raw)?.toDialect()) }
    }

    /** The plugin's copy must be the same list (the repositories sit side by side). */
    @Test fun pluginCopyIsIdentical() {
        val plugin = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "lava_math_plugin/app/src/test/resources/editor-dialect.tsv") }.firstOrNull { it.isFile }
        org.junit.Assume.assumeTrue("lava_math_plugin is not checked out beside lava_note", plugin != null)
        assertEquals(tsv, plugin!!.readText())
    }
}
