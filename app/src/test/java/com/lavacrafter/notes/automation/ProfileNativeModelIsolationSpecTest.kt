// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileNativeModelIsolationSpecTest {
    private fun resolve(
        arm: String? = "decoded-data",
        runId: String = "run-1",
        mode: ProfileMemoryDiagnosticMode = ProfileMemoryDiagnosticMode.MEMORY_ONLY,
        debuggable: Boolean = true,
        density: Int = 5000,
        calibration: String? = null,
        window: String? = null,
        healthRequested: Boolean = false
    ) = ProfileNativeModelIsolationSpec.resolve(arm, runId, mode, debuggable, density, calibration, window, healthRequested)

    @Test fun validArmsProduceStableSpecsAndFileNames() {
        for (arm in ProfileNativeModelIsolationArm.entries) {
            val spec = resolve(arm = arm.wireName)
            assertEquals(arm, spec.arm)
            assertEquals(5000, spec.density)
            assertEquals("phase6-native-model-isolation-run-1-${arm.wireName}.json", spec.fileName)
            assertTrue(spec.fileName.length <= 255)
        }
        assertEquals("phase6-native-model-isolation-v1", ProfileNativeModelIsolationSpec.CONTRACT)
    }

    @Test fun rejectsMissingOrUnknownArm() {
        listOf(null, "none", "unknown").forEach { arm -> assertThrows(IllegalArgumentException::class.java) { resolve(arm = arm) } }
    }

    @Test fun rejectsConflictingModeAndOptions() {
        assertThrows(IllegalArgumentException::class.java) { resolve(mode = ProfileMemoryDiagnosticMode.FULL) }
        assertThrows(IllegalArgumentException::class.java) { resolve(mode = ProfileMemoryDiagnosticMode.NONE) }
        assertThrows(IllegalArgumentException::class.java) { resolve(debuggable = false) }
        listOf(1000, 0).forEach { assertThrows(IllegalArgumentException::class.java) { resolve(density = it) } }
        assertThrows(IllegalArgumentException::class.java) { resolve(calibration = "standard") }
        assertThrows(IllegalArgumentException::class.java) { resolve(window = "single-cycle") }
        assertThrows(IllegalArgumentException::class.java) { resolve(healthRequested = true) }
    }

    @Test fun rejectsUnsafeOrInvalidRunIds() {
        listOf("", "../escape", "run\n", "a".repeat(97)).forEach { runId ->
            assertThrows(IllegalArgumentException::class.java) { resolve(runId = runId) }
        }
    }

    @Test fun independentInputRequiresExplicitSafeIdAndKeepsOldContractSeparate() {
        val old = resolve()
        assertEquals(ProfileNativeModelIsolationSpec.CONTRACT, old.contract)
        assertEquals(null, old.preparedInputId)
        val current = old.withPreparedInput("frozen-note-1")
        assertEquals(ProfileNativeModelIsolationSpec.CONTRACT_V2, current.contract)
        assertEquals("phase6-native-model-isolation-v2-run-1-decoded-data.json", current.fileName)
        listOf(null, "", "../escape", "x\n", "a".repeat(97)).forEach {
            assertThrows(IllegalArgumentException::class.java) { old.withPreparedInput(it) }
        }
    }
}
