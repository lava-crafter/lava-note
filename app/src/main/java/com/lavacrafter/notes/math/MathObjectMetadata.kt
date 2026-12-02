// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import com.lavacrafter.notes.data.math.MathCalculation
import kotlinx.serialization.Serializable
import org.json.JSONObject

@Serializable
data class MathObjectMetadata(
    val id: String,
    val approximateCoordinates: Boolean = true,
    val rawInputs: Map<String, String> = emptyMap(),
    val calculationJson: String? = null,
    val sourceId: String = "",
    val widgetId: Long = 0,
    val scalarInputs: Map<String, MathScalarInput> = emptyMap(),
    // Recomputable caches (appended optional fields, no source version change): exact values of
    // this object's coordinates and measurements, and the construction inputs that produced them.
    val derivedValues: Map<String, MathDerivedValue> = emptyMap(),
    val exactRecipes: List<MathExactRecipe> = emptyList(),
    /** P7-C3 (source v12): the solution set of a zero, extremum or crossing point; recomputed with its construction. */
    val solution: MathSolutionInfo? = null,
) {
    fun calculationFor(expression: String): MathCalculation? = calculationJson?.let { json ->
        runCatching { MathCalculation.read(JSONObject(json)) }.getOrNull()
            ?.takeIf { it.inputHash == MathCalculation.hash(expression) }
    }
}

/**
 * Exact value of one field (a coordinate such as "x" or a measurement such as "area"), valid only
 * while the field's current Double has exactly the bits it had when the value was computed.
 */
@Serializable
data class MathDerivedValue(val projection: Double, val calculationJson: String) {
    fun calculationFor(current: Double): MathCalculation? = if (projection.toBits() != current.toBits()) null else
        runCatching { MathCalculation.read(JSONObject(calculationJson)) }.getOrNull()

    companion object {
        fun of(projection: Double, calculation: MathCalculation) = MathDerivedValue(projection, calculation.json().toString())
    }
}

/**
 * How a constructed object's fields were computed: the geometry kind and the Double operands the
 * host construction actually used. Exact operands are found again by matching those Doubles.
 */
@Serializable
data class MathExactRecipe(val kind: String, val operands: List<Double>, val outputKeys: List<String>)
