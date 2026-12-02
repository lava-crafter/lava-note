// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math.input

import org.junit.Assert.assertEquals
import org.junit.Test

/** User feedback: a function that cannot be drawn says why (from the formula; the plugin gives no reason). */
class MathFunctionProblemTest {
    @Test fun emptyBoxesAreMissingParts() {
        assertEquals(MathFunctionProblem.Missing, MathFunctionProblem.of(""))
        assertEquals(MathFunctionProblem.Missing, MathFunctionProblem.of("y=\\frac{}{x}"))
        assertEquals(MathFunctionProblem.Missing, MathFunctionProblem.of("y=x^{}"))
        assertEquals(MathFunctionProblem.Missing, MathFunctionProblem.of("y=\\sqrt{}"))
    }

    @Test fun implicitEquationsOnlyTakeXAndY() {
        assertEquals(MathFunctionProblem.ImplicitLetters(listOf("a")), MathFunctionProblem.of("x^{2}+a^{2}=1"))
        assertEquals(MathFunctionProblem.ImplicitLetters(listOf("z")), MathFunctionProblem.of("x+y+z=0"))
    }

    @Test fun functionsNameTheLettersTheyCannotUse() {
        assertEquals(MathFunctionProblem.UnknownLetters(listOf("t")), MathFunctionProblem.of("y=t^{2}"))
        assertEquals(MathFunctionProblem.UnknownLetters(listOf("a", "b")), MathFunctionProblem.of("y=a\\cdot x+b"))
        // e is the constant; nothing unknown, so the plugin simply cannot read it.
        assertEquals(MathFunctionProblem.Unreadable, MathFunctionProblem.of("y=e^{x}+"))
    }

    /** Review: a polar curve's r and a parametric curve's t are not unknown letters. */
    @Test fun polarAndParametricCurvesAreNotBlamedForTheirOwnLetters() {
        assertEquals(MathFunctionProblem.Unreadable, MathFunctionProblem.of("r=\\theta+"))
        assertEquals(MathFunctionProblem.Unreadable, MathFunctionProblem.of("(\\cos(t),\\sin(t)+)"))
        assertEquals(MathFunctionProblem.UnknownLetters(listOf("a")), MathFunctionProblem.of("r=a\\cdot\\theta"))
        assertEquals(MathFunctionProblem.UnknownLetters(listOf("t")), MathFunctionProblem.of("x=t+1"))
    }
}
