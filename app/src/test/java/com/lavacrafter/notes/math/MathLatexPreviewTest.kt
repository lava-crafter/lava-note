// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import org.junit.Assert.*
import org.junit.Test

class MathLatexPreviewTest {
    @Test
    fun stripPreviewDelimiters_removesSupportedOuterDelimitersOnly() {
        assertEquals("x^2", stripPreviewDelimiters(" \$x^2\$ "))
        assertEquals("\\frac{1}{2}", stripPreviewDelimiters("\\( \\frac{1}{2} \\)"))
        assertEquals("x+y", stripPreviewDelimiters("\\[x+y\\]"))
        assertEquals("\$x", stripPreviewDelimiters("\$x"))
    }

    @Test fun unbracedPowerDoesNotMoveFollowingSubtractionIntoTheExponent() {
        val fraction = (LatexPreviewParser("\\frac{y^2-1}{y-1}").parse() as PreviewLatexPart.Row).parts.single() as PreviewLatexPart.Fraction
        val numerator = fraction.numerator as PreviewLatexPart.Row
        val power = numerator.parts[0] as PreviewLatexPart.Script
        assertEquals(PreviewLatexPart.TextValue("y"), power.base)
        assertEquals(PreviewLatexPart.TextValue("2"), power.superscript)
        assertEquals(PreviewLatexPart.TextValue("-1"), numerator.parts[1])
    }
    @Test fun numericGroupedAndCommandScriptsStopBeforeTheNextBaselineTerm() {
        listOf("x^-12+1" to "+1", "x^1e-3+1" to "+1", "x^(1+2)*y" to "*y", "x^{2-1}+y" to "+y",
            "x^\\sqrt{2}+y" to "+y", "x^sin(x)+1" to "+1").forEach { (input, following) ->
            val row = LatexPreviewParser(input).parse() as PreviewLatexPart.Row
            assertEquals(input, 2, row.parts.size)
            assertTrue(input, row.parts.first() is PreviewLatexPart.Script)
            assertEquals(input, PreviewLatexPart.TextValue(following), row.parts.last())
        }
    }

    /** P7-A: a piecewise function previews as rows of value and condition, with comparison symbols. */
    @Test fun casesPreviewAsRowsOfValueAndCondition() {
        val row = LatexPreviewParser("y=\\begin{cases} x^2 & x \\le 0 \\\\ \\frac{1}{x} & \\text{otherwise} \\end{cases}+1").parse() as PreviewLatexPart.Row
        val cases = row.parts.filterIsInstance<PreviewLatexPart.Cases>().single()
        assertEquals(2, cases.rows.size)
        assertTrue((cases.rows[0].first as PreviewLatexPart.Row).parts.single() is PreviewLatexPart.Script)
        assertEquals(listOf(PreviewLatexPart.TextValue("x "), PreviewLatexPart.TextValue("≤"), PreviewLatexPart.TextValue(" 0")),
            (cases.rows[0].second as PreviewLatexPart.Row).parts)
        assertTrue((cases.rows[1].first as PreviewLatexPart.Row).parts.single() is PreviewLatexPart.Fraction)
        assertEquals(PreviewLatexPart.TextValue(" otherwise "), (cases.rows[1].second as PreviewLatexPart.Row).parts.single())
        // Text after the environment continues the row.
        assertEquals(PreviewLatexPart.TextValue("+1"), row.parts.last())
    }
}
