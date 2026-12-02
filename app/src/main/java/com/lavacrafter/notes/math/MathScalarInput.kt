// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import com.lavacrafter.notes.data.math.MathCalculation
import kotlinx.serialization.Serializable
import org.json.JSONObject

@Serializable
data class MathScalarInput(val raw: String, val projection: Double, val calculationJson: String? = null) {
    init { require(projection.isFinite()) }
    fun rawFor(value: Double): String = if (projection.toBits() == value.toBits()) raw else editableMathDouble(value)

    fun calculation(): MathCalculation? = calculationJson?.let {
        runCatching { MathCalculation.read(JSONObject(it)) }.getOrNull()
            ?.takeIf { result -> result.inputHash == MathCalculation.hash(raw) }
    }

    fun normalized(value: Double, revision: Long): MathScalarInput = if (projection.toBits() == value.toBits()) {
        copy(calculationJson = calculation()?.copy(revision = revision)?.json()?.toString())
    } else MathScalarInput(editableMathDouble(value), value)
}
