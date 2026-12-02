// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math.compute

import android.os.SystemClock
import com.lavacrafter.notes.data.math.MathOperator
import com.lavacrafter.notes.data.math.MathValueKind
import com.lavacrafter.notes.data.math.MathValueNode
import com.lavacrafter.notes.math.displayText
import com.lavacrafter.plugin.math.GraphAnalysis
import com.lavacrafter.plugin.math.MathValue

/** How a function's variable is restricted: x ≠ 1, x ≥ 2, … */
internal enum class MathConditionRelation(val symbol: String) {
    NOT_EQUAL("≠"), GREATER(">"), GREATER_EQUAL("≥"), LESS("<"), LESS_EQUAL("≤")
}

internal data class MathFunctionCondition(val relation: MathConditionRelation, val bound: MathValueNode, val approximate: Double)

/** A removable hole at (axis, value) in the function's own direction. */
internal data class MathFunctionHole(val axis: MathValueNode, val value: MathValueNode, val axisApproximate: Double, val valueApproximate: Double)

/**
 * P6-3: the plugin's real-domain analysis of one function input (math2/6). Derived from the raw
 * input only, kept in memory, never saved; [complete] is false when some restriction was not found.
 */
internal data class MathFunctionAnalysis(
    val variable: String,
    val complete: Boolean,
    val conditions: List<MathFunctionCondition>,
    val holes: List<MathFunctionHole>,
) {
    /** "x ≠ 1, x ≥ 2", empty when there are none. */
    fun conditionsText(): String = conditions.joinToString(", ") { "$variable ${it.relation.symbol} ${it.bound.displayText()}" }

    companion object {
        val None = MathFunctionAnalysis("x", true, emptyList(), emptyList())
    }
}

/** A hole's exact coordinates as drawn: (x, y) whatever the function's direction. */
internal fun MathFunctionHole.coordinateText(xOfY: Boolean): String {
    val axisText = axis.displayText(); val valueText = value.displayText()
    return if (xOfY) "($valueText, $axisText)" else "($axisText, $valueText)"
}

internal fun GraphAnalysis.toHostAnalysis(): MathFunctionAnalysis? {
    if (status != GraphAnalysis.READY) return null
    fun convert(node: MathValue): MathValueNode = MathValueNode(MathValueKind.valueOf(node.kind.name), node.text, node.denominator,
        node.operator?.let { MathOperator.valueOf(it.name) }, node.arguments.map(::convert))
    val relations = mapOf(GraphAnalysis.NOT_EQUAL to MathConditionRelation.NOT_EQUAL, GraphAnalysis.GREATER to MathConditionRelation.GREATER,
        GraphAnalysis.GREATER_EQUAL to MathConditionRelation.GREATER_EQUAL, GraphAnalysis.LESS to MathConditionRelation.LESS,
        GraphAnalysis.LESS_EQUAL to MathConditionRelation.LESS_EQUAL)
    return MathFunctionAnalysis(variable, complete,
        conditions.map { MathFunctionCondition(relations.getValue(it.relation), convert(it.bound), it.approximate) },
        holes.map { MathFunctionHole(convert(it.axis), convert(it.value), it.axisApproximate, it.valueApproximate) })
}

/**
 * Analyses by (input, default variable), shared by every preparer in the process: they do not depend on
 * the viewport. A failure (plugin missing, or older than math2/6) is remembered for a minute so drawing
 * does not rebind the service for every frame.
 */
internal class MathFunctionAnalysisCache(private val analyze: suspend (String, String) -> MathFunctionAnalysis?) {
    private val entries = object : LinkedHashMap<Pair<String, String>, Pair<MathFunctionAnalysis?, Long>>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, String>, Pair<MathFunctionAnalysis?, Long>>) = size > 256
    }

    suspend fun get(input: String, defaultVariable: String): MathFunctionAnalysis? {
        val key = input to defaultVariable
        synchronized(entries) {
            entries[key]?.let { (analysis, at) -> if (analysis != null || SystemClock.elapsedRealtime() - at < 60_000) return analysis }
        }
        val analysis = try { analyze(input, defaultVariable) }
            catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (_: Exception) { null }
        synchronized(entries) { entries[key] = analysis to SystemClock.elapsedRealtime() }
        return analysis
    }
}
