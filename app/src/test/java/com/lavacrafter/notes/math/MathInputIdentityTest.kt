// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import com.lavacrafter.notes.data.math.MathCalculationStatus
import com.lavacrafter.notes.math.compute.toHostCalculations
import com.lavacrafter.plugin.math.*
import org.junit.Assert.*
import org.junit.Test

class MathInputIdentityTest {
    private fun result(input: String, revision: Long = 7, engine: String = "core") = MathResult(
        revision, CurveBatch.hashExpression(input), engine, MathResult.Status.EXACT, MathValue.rational("1", "2"),
        "0.5", 53, "real", emptyList(), "")

    @Test fun rawInputHashesAndOrderAreCheckedBeforeAdaptingTransport() {
        val inputs = listOf("\\frac{1}{2}", "1/2")
        val batch = ScalarBatch(inputs.map { result(it) })
        val adapted = batch.toHostCalculations(inputs, 7, "core")
        assertEquals(2, adapted.size)
        assertTrue(adapted.all { it.status == MathCalculationStatus.EXACT })
        assertThrows(IllegalArgumentException::class.java) { batch.toHostCalculations(inputs.reversed(), 7, "core") }
    }
    @Test fun oldRevisionOtherEngineAndMissingFieldCannotBePublished() {
        val batch = ScalarBatch(listOf(result("1/2")))
        assertThrows(IllegalArgumentException::class.java) { batch.toHostCalculations(listOf("1/2"), 8, "core") }
        assertThrows(IllegalArgumentException::class.java) { batch.toHostCalculations(listOf("1/2"), 7, "other") }
        assertThrows(IllegalArgumentException::class.java) { batch.toHostCalculations(listOf("1/2", "1/2"), 7, "core") }
    }
}
