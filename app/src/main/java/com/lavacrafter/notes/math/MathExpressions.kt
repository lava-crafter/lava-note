package com.lavacrafter.notes.math
/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/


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
