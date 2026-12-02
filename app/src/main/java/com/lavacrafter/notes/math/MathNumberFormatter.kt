// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import java.math.BigDecimal
import java.math.RoundingMode

const val DEFAULT_MATH_DECIMAL_PLACES = 2
const val MIN_MATH_DECIMAL_PLACES = 0
const val MAX_MATH_DECIMAL_PLACES = 10

object MathNumberFormatter {
    fun format(value: Double, decimalPlaces: Int = DEFAULT_MATH_DECIMAL_PLACES): String {
        if (!value.isFinite()) return value.toString()
        val digits = decimalPlaces.coerceIn(MIN_MATH_DECIMAL_PLACES, MAX_MATH_DECIMAL_PLACES)
        val rounded = BigDecimal.valueOf(value)
            .setScale(digits, RoundingMode.HALF_UP)
            .stripTrailingZeros()
        return if (rounded.signum() == 0) "0" else rounded.toPlainString()
    }
}

@JvmInline
value class MathRenderConfig private constructor(
    val decimalPlaces: Int,
) {
    companion object {
        val Default = MathRenderConfig(DEFAULT_MATH_DECIMAL_PLACES)

        fun fromDecimalPlaces(decimalPlaces: Int): MathRenderConfig = MathRenderConfig(
            decimalPlaces.coerceIn(MIN_MATH_DECIMAL_PLACES, MAX_MATH_DECIMAL_PLACES),
        )
    }
}
