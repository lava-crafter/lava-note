// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math.compute

import android.content.Context
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.data.math.MathValueNode
import com.lavacrafter.notes.math.*
import com.lavacrafter.plugin.math.GeometryEval
import com.lavacrafter.plugin.math.MathProtocol
import com.lavacrafter.plugin.math.MathValue
import kotlinx.coroutines.CancellationException
import java.util.concurrent.atomic.AtomicLong

/**
 * Computes exact construction and measurement values in the math plugin and keeps the answers
 * by item content. Only Ready and Unsupported answers are kept; timeouts and an unreachable plugin
 * are retried on a later pass, and meanwhile the affected values simply stay approximate.
 */
internal class MathExactGeometrySolver(private val evaluate: suspend (List<MathExactItem>) -> List<MathExactOutcome>) {
    constructor(client: MathInputClient) : this({ items -> client.evaluateGeometry(items) })

    private val cache = object : LinkedHashMap<MathExactItem, MathExactOutcome>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<MathExactItem, MathExactOutcome>?) = size > 512
    }

    @Synchronized fun known(item: MathExactItem): MathExactOutcome? = cache[item]

    suspend fun resolve(items: Collection<MathExactItem>) {
        val sendable = items.distinct().filter { known(it) == null }.filter { item ->
            (item.toWireOrNull() != null).also { ok -> if (!ok) synchronized(this) { cache[item] = MathExactOutcome(MathSolveStatus.UNSUPPORTED) } }
        }
        for (batch in sendable.exactBatches()) {
            try {
                val outcomes = evaluate(batch)
                check(outcomes.size == batch.size) { "Geometry outcome count mismatch" }
                synchronized(this) {
                    batch.zip(outcomes).forEach { (item, outcome) ->
                        if (outcome.status == MathSolveStatus.READY || outcome.status == MathSolveStatus.UNSUPPORTED) cache[item] = outcome
                    }
                }
            } catch (cancel: CancellationException) { throw cancel
            } catch (_: Exception) { /* plugin unavailable: values stay approximate until a later pass */ }
        }
    }

    /** Runs enrichment passes until nothing new is asked (chains need one pass per level). */
    suspend fun enrich(widgets: List<MathWidget>, rounds: Int = 4): List<MathWidget> {
        var current = widgets
        repeat(rounds) {
            val recorder = MathExactRecorder(::known)
            val next = exactGeometryPass(current, recorder)
            if (recorder.missing.isEmpty()) return next
            resolve(recorder.missing)
            current = next
        }
        return exactGeometryPass(current, ::known)
    }

    companion object {
        fun from(context: Context): MathExactGeometrySolver =
            (context.applicationContext as? LavaNoteApplication)?.appContainer?.mathExactGeometrySolver
                ?: MathExactGeometrySolver(MathInputClient(context))
    }
}

private fun List<MathExactItem>.exactBatches(): List<List<MathExactItem>> {
    val batches = mutableListOf<MutableList<MathExactItem>>()
    var chars = 0
    for (item in this) {
        val size = item.operands.sumOf { (it as? MathExactOperand.Raw)?.input?.length ?: 0 }
        val current = batches.lastOrNull()
        if (current == null || current.size == GeometryEval.MAX_ITEMS || chars + size > MathProtocol.MAX_TOTAL_INPUT_CHARS) {
            batches += mutableListOf(item); chars = size
        } else { current += item; chars += size }
    }
    return batches
}

internal fun MathValueNode.toWire(): MathValue = MathValue(MathValue.Kind.valueOf(kind.name), text, denominator,
    operator?.let { MathValue.Operator.valueOf(it.name) }, arguments.map { it.toWire() })

internal fun MathExactItem.toWireOrNull(): GeometryEval.Item? = try {
    GeometryEval.Item(GeometryEval.Kind.valueOf(kind.name), operands.map { operand ->
        when (operand) {
            is MathExactOperand.Raw -> GeometryEval.Operand.raw(operand.input)
            is MathExactOperand.Exact -> GeometryEval.Operand.value(operand.value.toWire())
            is MathExactOperand.Approximate -> GeometryEval.Operand.approximate(operand.value)
        }
    })
} catch (_: IllegalArgumentException) { null }

private val geometryRevisions = AtomicLong()
internal fun nextGeometryRevision(): Long = geometryRevisions.incrementAndGet()

internal fun GeometryEval.Result.toHostOutcomes(request: GeometryEval.Request, revision: Long, expectedEngine: String): List<MathExactOutcome> {
    require(engine == expectedEngine) { "Math engine changed during geometry evaluation" }
    requireMatches(request, revision)
    return solutions.map { solution ->
        when (solution.status) {
            GeometryEval.READY -> MathExactOutcome(MathSolveStatus.READY, solution.candidates.map { candidate -> candidate.map { it.toHostCalculation() } })
            GeometryEval.TIMEOUT -> MathExactOutcome(MathSolveStatus.TIMEOUT)
            else -> MathExactOutcome(MathSolveStatus.UNSUPPORTED)
        }
    }
}
