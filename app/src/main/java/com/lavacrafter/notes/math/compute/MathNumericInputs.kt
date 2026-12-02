// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math.compute

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.data.math.*
import com.lavacrafter.notes.math.*
import com.lavacrafter.plugin.math.MathProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class MathNumericInputs(
    val inputs: Set<String>,
    val calculations: Map<String, MathCalculation> = emptyMap(),
    val ready: Boolean = false,
    val unavailable: Boolean = false,
    val knownProjections: Map<String, Double> = emptyMap(),
) {
    fun scalar(raw: String, range: ClosedFloatingPointRange<Double>? = null): MathNumericValue? {
        if (!ready) return null
        val result = calculations[raw]
        if (result != null && result.status !in setOf(MathCalculationStatus.EXACT, MathCalculationStatus.APPROXIMATE)) return null
        val value = (result?.approximation?.toDoubleOrNull() ?: knownProjections[raw])?.takeIf(Double::isFinite) ?: return null
        if (range != null && value !in range) return null
        return value.toFloat().takeIf(Float::isFinite)?.let { MathNumericValue(value, it) }
    }
    fun coordinate(raw: String) = scalar(raw, -MAX_MATH_DOCUMENT_COORDINATE..MAX_MATH_DOCUMENT_COORDINATE)
    fun point(x: String, y: String): MathPoint? = coordinate(x)?.let { a -> coordinate(y)?.let { b -> MathPoint(a.doubleValue, b.doubleValue) } }
    fun integer(raw: String, minimum: Int = Int.MIN_VALUE): Int? {
        val number = scalar(raw)?.doubleValue ?: return null
        return number.takeIf { it == kotlin.math.round(it) && it >= minimum && it <= Int.MAX_VALUE }?.toInt()
    }
    fun source(raw: String): MathScalarInput? = scalar(raw)?.let { MathScalarInput(raw, it.doubleValue, calculations[raw]?.json()?.toString()) }

    companion object {
        suspend fun resolve(inputs: Set<String>, evaluate: suspend (List<String>) -> List<MathCalculation>): MathNumericInputs {
            val values = linkedMapOf<String, MathCalculation>()
            val batches = mutableListOf<List<String>>()
            var batch = mutableListOf<String>()
            var chars = 0
            for (raw in inputs.filter { it.isNotBlank() && it.length <= MathProtocol.MAX_INPUT_CHARS }) {
                if (batch.size == MathProtocol.MAX_INPUTS || chars + raw.length > MathProtocol.MAX_TOTAL_INPUT_CHARS) {
                    batches += batch; batch = mutableListOf(); chars = 0
                }
                batch += raw; chars += raw.length
            }
            if (batch.isNotEmpty()) batches += batch
            for (part in batches) {
                val results = evaluate(part)
                currentCoroutineContext().ensureActive()
                require(results.size == part.size)
                results.forEachIndexed { index, result ->
                    require(result.inputHash == MathCalculation.hash(part[index]))
                    values[part[index]] = result
                }
            }
            return MathNumericInputs(inputs, values, ready = true)
        }
    }
}

@Composable
internal fun rememberMathNumericInputs(expressions: Collection<String>, knownProjections: Map<String, Double> = emptyMap()): MathNumericInputs {
    val context = LocalContext.current.applicationContext
    val client = remember(context) { (context as? LavaNoteApplication)?.appContainer?.mathInputClient ?: MathInputClient(context) }
    val inputs = expressions.filter(String::isNotBlank).toSet()
    var state by remember(inputs) { mutableStateOf(MathNumericInputs(inputs,
        ready = inputs.all(knownProjections::containsKey), knownProjections = knownProjections)) }
    LaunchedEffect(inputs, client) {
        if (inputs.isEmpty()) return@LaunchedEffect
        delay(120)
        state = try { MathNumericInputs.resolve(inputs) { client.evaluate(it, 0) }.copy(knownProjections = knownProjections) }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { MathNumericInputs(inputs, ready = true,
            unavailable = !inputs.all(knownProjections::containsKey), knownProjections = knownProjections) }
    }
    return state
}
