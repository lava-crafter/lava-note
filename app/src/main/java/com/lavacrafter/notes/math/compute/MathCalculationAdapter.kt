// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math.compute

import com.lavacrafter.notes.data.math.*
import com.lavacrafter.plugin.math.MathResult
import com.lavacrafter.plugin.math.MathValue

internal fun MathResult.toHostCalculation(): MathCalculation {
    fun convert(node: MathValue): MathValueNode = MathValueNode(MathValueKind.valueOf(node.kind.name), node.text, node.denominator,
        node.operator?.let { MathOperator.valueOf(it.name) }, node.arguments.map(::convert))
    return MathCalculation(revision, inputHash, engine, MathCalculationStatus.valueOf(status.name), value?.let(::convert),
        approximation, precisionBits, domain, conditions.toList(), message)
}

internal fun com.lavacrafter.plugin.math.ScalarBatch.toHostCalculations(
    inputs: List<String>, revision: Long, engine: String,
): List<MathCalculation> {
    require(results.size == inputs.size) { "Scalar result count mismatch" }
    results.forEachIndexed { index, result ->
        require(result.revision == revision && result.inputHash == MathCalculation.hash(inputs[index]) && result.engine == engine) {
            "Scalar result identity mismatch"
        }
    }
    return results.map { it.toHostCalculation() }
}
