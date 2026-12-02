// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import java.math.BigDecimal

data class ParsedGraphInput(
    val expression: String,
    val variableName: String,
    val orientation: GraphOrientation
)

data class MathNumericValue(
    val doubleValue: Double,
    val renderFloat: Float,
)

fun editableMathDouble(value: Double): String {
    return if (value.isFinite()) {
        BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
    } else {
        value.toString()
    }
}

const val MAX_MATH_DOCUMENT_COORDINATE = 100_000_000.0
