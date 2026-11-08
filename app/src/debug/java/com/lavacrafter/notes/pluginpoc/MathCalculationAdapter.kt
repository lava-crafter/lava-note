package com.lavacrafter.notes.pluginpoc

import com.lavacrafter.notes.data.math.*
import com.lavacrafter.plugin.math.MathResult
import com.lavacrafter.plugin.math.MathValue

internal fun MathResult.toHost(): MathCalculation {
    fun convert(node: MathValue): MathValueNode = MathValueNode(MathValueKind.valueOf(node.kind.name), node.text, node.denominator,
        node.operator?.let { MathOperator.valueOf(it.name) }, node.arguments.map(::convert))
    return MathCalculation(revision, inputHash, engine, MathCalculationStatus.valueOf(status.name), value?.let(::convert),
        approximation, precisionBits, domain, conditions.toList(), message)
}
