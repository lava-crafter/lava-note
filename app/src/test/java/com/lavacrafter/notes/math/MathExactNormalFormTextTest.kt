// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import com.lavacrafter.notes.data.math.MathOperator
import com.lavacrafter.notes.data.math.MathValueKind
import com.lavacrafter.notes.data.math.MathValueNode
import org.junit.Assert.assertEquals
import org.junit.Test

/** P6-2: the plugin's normal forms read as written by hand in labels and exports. */
class MathExactNormalFormTextTest {
    private fun int(n: Int) = MathValueNode(MathValueKind.INTEGER, n.toString())
    private fun rat(n: Int, d: Int) = MathValueNode(MathValueKind.RATIONAL, n.toString(), d.toString())
    private fun apply(op: MathOperator, vararg args: MathValueNode) = MathValueNode(MathValueKind.APPLY, operator = op, arguments = args.toList())
    private fun sqrt(n: Int) = apply(MathOperator.SQRT, int(n))

    @Test fun normalFormsDisplay() {
        assertEquals("√2/2", apply(MathOperator.TIMES, rat(1, 2), sqrt(2)).displayText())
        assertEquals("√2 − 1", apply(MathOperator.PLUS, sqrt(2), int(-1)).displayText())
        assertEquals("√3 − √2", apply(MathOperator.PLUS, sqrt(3), apply(MathOperator.TIMES, int(-1), sqrt(2))).displayText())
        assertEquals("(√2 + √6)/4", apply(MathOperator.TIMES, rat(1, 4), apply(MathOperator.PLUS, sqrt(2), sqrt(6))).displayText())
        assertEquals("√(10 − 2√5)/4", apply(MathOperator.TIMES, rat(1, 4),
            apply(MathOperator.SQRT, apply(MathOperator.PLUS, int(10), apply(MathOperator.TIMES, int(-2), sqrt(5))))).displayText())
        assertEquals("-(725 + 9√290)/145", apply(MathOperator.TIMES, rat(-1, 145),
            apply(MathOperator.PLUS, int(725), apply(MathOperator.TIMES, int(9), sqrt(290)))).displayText())
    }
}
